package net.seedbase.gui;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.network.chat.Component;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.SeedManager;
import net.seedbase.core.SlimeChunkCalculator;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureType;
import net.seedbase.waypoint.WaypointManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MinimapHudRenderer implements HudElement {
    private record MinimapQuery(
            long seed,
            StructureType.Dimension dim,
            int minCX,
            int minCZ,
            int maxCX,
            int maxCZ,
            Set<StructureType> features
    ) {}

    private record MinimapResult(
            long seed,
            StructureType.Dimension dim,
            List<StructureCalculator.StructureLocation> structures
    ) {}

    private volatile MinimapQuery targetQuery = null;
    private volatile MinimapResult cachedResult = null;
    private final AtomicBoolean updatePending = new AtomicBoolean(false);
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-Minimap-Worker");
        t.setDaemon(true);
        return t;
    });

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null) return;
        if (client.gui != null && client.gui.hud != null && client.gui.hud.isHidden()) return;
        if (!SeedConfigManager.isMinimapEnabled()) return;
        if (client.gui.screen() != null && !(client.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen)) return;

        int mapX = 8;
        int mapY = 8;
        int mapSize = 104;
        int halfSize = mapSize / 2;
        int centerX = mapX + halfSize;
        int centerY = mapY + halfSize;

        Font font = client.font;

        // 1. Outer drop shadow and sleek border frame (matching Xaero style)
        context.fill(mapX - 2, mapY - 2, mapX + mapSize + 2, mapY + mapSize + 2, 0x90000000);
        context.fill(mapX - 1, mapY - 1, mapX + mapSize + 1, mapY + mapSize + 1, 0xFF2A3644);
        context.fill(mapX, mapY, mapX + mapSize, mapY + mapSize, 0xFF14171C);

        // 2. Enable scissor clipping so terrain and icons stay neatly inside the minimap
        context.enableScissor(mapX, mapY, mapX + mapSize, mapY + mapSize);

        long seed = SeedManager.getInstance().getActiveSeed();
        if (seed == 0L) {
            SeedManager.getInstance().updateWorldContext(client);
            seed = SeedManager.getInstance().getActiveSeed();
        }

        StructureType.Dimension dim = switch (client.player.level().dimension().identifier().getPath()) {
            case "the_nether" -> StructureType.Dimension.NETHER;
            case "the_end" -> StructureType.Dimension.END;
            default -> StructureType.Dimension.OVERWORLD;
        };

        double playerX = client.player.getX();
        double playerZ = client.player.getZ();
        float zoom = 1.0f; // 1 block = 1 pixel (LOD 0 cached GPU tiles)

        // 3. Render Real Biomes from active seed via crisp cached GPU tiles
        if (seed != 0L) {
            BiomeTileManager.getInstance().renderRegion(
                    context, seed, dim, mapX, mapY, mapSize, mapSize, playerX, playerZ, zoom
            );
        }

        Set<StructureType> enabled = SeedConfigManager.getEnabledStructures();

        // 4. Render Slime Chunks (Overworld only)
        if (dim == StructureType.Dimension.OVERWORLD && seed != 0L && enabled.contains(StructureType.SLIME_CHUNK)) {
            int minChunkX = (int) Math.floor((playerX - halfSize / zoom) / 16.0);
            int maxChunkX = (int) Math.ceil((playerX + halfSize / zoom) / 16.0);
            int minChunkZ = (int) Math.floor((playerZ - halfSize / zoom) / 16.0);
            int maxChunkZ = (int) Math.ceil((playerZ + halfSize / zoom) / 16.0);

            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                    if (SlimeChunkCalculator.isSlimeChunk(seed, cx, cz)) {
                        int sx1 = (int) Math.round(centerX + (cx * 16 - playerX) * zoom);
                        int sz1 = (int) Math.round(centerY + (cz * 16 - playerZ) * zoom);
                        int sx2 = (int) Math.round(centerX + ((cx + 1) * 16 - playerX) * zoom);
                        int sz2 = (int) Math.round(centerY + ((cz + 1) * 16 - playerZ) * zoom);
                        context.fill(sx1, sz1, sx2, sz2, 0x4000FF66);
                    }
                }
            }
        }

        // 5. Render Nearby Structure Icons (async off render thread so HUD never hitches)
        if (seed == 0L || enabled.isEmpty()) {
            targetQuery = null;
            cachedResult = null;
        } else {
            int edgePad = (dim == StructureType.Dimension.END) ? 10 : 2;
            int minChunkX = (int) Math.floor((playerX - halfSize / zoom) / 16.0) - edgePad;
            int maxChunkX = (int) Math.ceil((playerX + halfSize / zoom) / 16.0) + edgePad;
            int minChunkZ = (int) Math.floor((playerZ - halfSize / zoom) / 16.0) - edgePad;
            int maxChunkZ = (int) Math.ceil((playerZ + halfSize / zoom) / 16.0) + edgePad;

            MinimapQuery query = new MinimapQuery(seed, dim, minChunkX, minChunkZ, maxChunkX, maxChunkZ, enabled);
            if (!query.equals(targetQuery)) {
                targetQuery = query;
                if (updatePending.compareAndSet(false, true)) {
                    worker.submit(this::computeStructuresWorker);
                }
            }

            MinimapResult snapshot = cachedResult;
            if (snapshot != null && snapshot.seed() == seed && snapshot.dim() == dim) {
                boolean showCompleted = CompletedManager.getInstance().isShowCompleted();
                for (StructureCalculator.StructureLocation loc : snapshot.structures()) {
                    if (!enabled.contains(loc.type())) continue;

                    int sx = (int) Math.round(centerX + (loc.blockX() - playerX) * zoom);
                    int sy = (int) Math.round(centerY + (loc.blockZ() - playerZ) * zoom);
                    if (sx < mapX - 8 || sx > mapX + mapSize + 8 || sy < mapY - 8 || sy > mapY + mapSize + 8) {
                        continue;
                    }

                    boolean isComp = CompletedManager.getInstance().isCompleted(seed, dim, loc.blockX(), loc.blockZ());
                    if (isComp && !showCompleted) continue;

                    // Waypoint beacon glow if tracked
                    boolean isWp = WaypointManager.getInstance().isWaypointAt(loc.blockX(), loc.blockZ());
                    if (isWp) {
                        long time = System.currentTimeMillis();
                        int pulse = (int) (Math.sin(time / 200.0) * 40 + 200);
                        int ringColor = (pulse << 24) | 0x00FF88;
                        context.fill(sx - 8, sy - 8, sx + 8, sy - 6, ringColor);
                        context.fill(sx - 8, sy + 6, sx + 8, sy + 8, ringColor);
                        context.fill(sx - 8, sy - 8, sx - 6, sy + 8, ringColor);
                        context.fill(sx + 6, sy - 8, sx + 8, sy + 8, ringColor);
                    }

                    StructureIconRenderer.renderIcon(context, loc.getIcon(), sx - 6, sy - 6, 12, 12, false, isComp);
                }
            }
        }

        // 6. Active Waypoint border pointer (if waypoint is beyond minimap radius)
        WaypointManager.Waypoint wp = WaypointManager.getInstance().getActiveWaypoint();
        if (wp != null && wp.dimension() == dim) {
            double wdx = (wp.x() - playerX) * zoom;
            double wdz = (wp.z() - playerZ) * zoom;
            double wDist = Math.sqrt(wdx * wdx + wdz * wdz);
            if (wDist > halfSize - 8) {
                double angle = Math.atan2(wdz, wdx);
                int pX = (int) Math.round(centerX + Math.cos(angle) * (halfSize - 8));
                int pY = (int) Math.round(centerY + Math.sin(angle) * (halfSize - 8));
                DirectionPointerRenderer.renderAnglePointerTriangle(context, pX, pY, angle, 8f, 4f);
            }
        }

        // 7. Center Player Skin Head & Direction Triangle Pointer
        int headSize = 10;
        int headX = centerX - headSize / 2;
        int headY = centerY - headSize / 2;
        context.fill(headX - 1, headY - 1, headX + headSize + 1, headY + headSize + 1, 0xFFFFFFFF);
        PlayerFaceExtractor.extractRenderState(context, client.player.getSkin(), headX, headY, headSize);

        // Crisp symmetric directional triangle pointer pointing in player facing direction (yaw)
        float playerYaw = client.player.getYRot();
        DirectionPointerRenderer.renderPlayerDirectionTriangle(context, centerX, centerY, playerYaw, 6.2f, 13.8f, 3.6f);

        // Subtle inner rim vignette inside the frame matching Xaero bevel
        context.fill(mapX, mapY, mapX + mapSize, mapY + 1, 0x38000000);
        context.fill(mapX, mapY + mapSize - 1, mapX + mapSize, mapY + mapSize, 0x38000000);
        context.fill(mapX, mapY + 1, mapX + 1, mapY + mapSize - 1, 0x38000000);
        context.fill(mapX + mapSize - 1, mapY + 1, mapX + mapSize, mapY + mapSize - 1, 0x38000000);

        context.disableScissor();

        // 8. Cardinal Directions (Compass N, E, S, W evenly inset along border)
        context.centeredText(font, Component.literal("§c§lN"), centerX, mapY + 3, 0xFFFF4444);
        context.centeredText(font, Component.literal("§f§lE"), mapX + mapSize - 7, centerY - 4, 0xFFE0E0E0);
        context.centeredText(font, Component.literal("§f§lS"), centerX, mapY + mapSize - 11, 0xFFE0E0E0);
        context.centeredText(font, Component.literal("§f§lW"), mapX + 7, centerY - 4, 0xFFE0E0E0);

        // 9. Info Below Minimap (Coordinates & Current Biome)
        int infoY = mapY + mapSize + 4;
        String coordStr = String.format("%d, %d, %d", client.player.getBlockX(), client.player.getBlockY(), client.player.getBlockZ());
        context.fill(mapX, infoY, mapX + font.width(coordStr) + 6, infoY + 10, 0x80000000);
        context.text(font, Component.literal("§f" + coordStr), mapX + 3, infoY + 1, 0xFFFFFFFF, true);

        String biomeName = null;
        if (seed != 0L) {
            // The loaded client chunk carries the exact per-block biome the server generated.
            net.minecraft.core.BlockPos playerPos = client.player.blockPosition();
            if (client.level != null && client.level.hasChunkAt(playerPos)) {
                biomeName = BiomeMapProvider.getInstance().formatBiomeName(
                        client.level.getBiome(playerPos).unwrapKey().map(k -> k.identifier().getPath()).orElse(null)
                );
            }
            if (biomeName == null) {
                biomeName = BiomeMapProvider.getInstance().getExactSurfaceBiomeName(client.player.getBlockX(), client.player.getBlockZ());
            }
        }
        if (biomeName != null) {
            int biomeY = infoY + 11;
            context.fill(mapX, biomeY, mapX + font.width(biomeName) + 6, biomeY + 10, 0x80000000);
            context.text(font, Component.literal("§b" + biomeName), mapX + 3, biomeY + 1, 0xFF64B5F6, true);
        }
    }

    private void computeStructuresWorker() {
        while (updatePending.getAndSet(false)) {
            try {
                MinimapQuery q = targetQuery;
                if (q == null || q.seed() == 0L || q.features().isEmpty()) {
                    cachedResult = null;
                    continue;
                }
                List<StructureCalculator.StructureLocation> found = StructureCalculator.findStructuresInRegion(
                        q.seed(), q.dim(), q.minCX(), q.minCZ(), q.maxCX(), q.maxCZ(),
                        new ArrayList<>(q.features())
                );
                MinimapQuery latest = targetQuery;
                if (latest != null && q.seed() == latest.seed() && q.dim() == latest.dim()) {
                    cachedResult = new MinimapResult(q.seed(), q.dim(), List.copyOf(found));
                }
            } catch (Exception ignored) {}
        }
    }
}
