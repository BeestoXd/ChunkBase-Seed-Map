package net.seedbase.gui;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.SeedManager;
import net.seedbase.core.ServerRules;
import net.seedbase.core.SlimeChunkCalculator;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureType;
import net.seedbase.waypoint.WaypointHudRenderer;
import net.seedbase.waypoint.WaypointManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Corner minimap that turns with the player: bevelled square frame, sliding compass letters, a cross for the
 * player, and coordinates centred underneath.
 */
public class MinimapHudRenderer implements HudElement {
    private static final int MAP_BACKGROUND = 0xFF14171C;
    private static final int SLIME_CHUNK_TINT = 0x4000FF66;
    private static final int COMPASS_BOX = 0x905555FF;
    private static final int TRACKED_BOX = 0xE6000000;
    /** Grey levels of the frame rings from the outside in: top and left sides, then bottom and right sides. */
    private static final int[] FRAME_LIT = {0x00, 0x93, 0x5D, 0x10};
    private static final int[] FRAME_SHADE = {0x00, 0x47, 0x7E, 0x2B};
    private static final int FRAME_GLINT = 0xCE;
    /** Icon sprites are 22 pixels wide, so 11 units shows them pixel for pixel at a two-pixel unit. */
    private static final int ICON_SIZE = StructureIconRenderer.ICON_SIZE / 2;
    private static final int TRACKED_BOX_SIZE = ICON_SIZE + 2;
    private static final int TEXT_GAP = 5;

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
        if (!SeedConfigManager.isMinimapEnabled() || !ServerRules.allows(ServerRules.Feature.MINIMAP)) return;
        if (client.gui.screen() != null && !(client.gui.screen() instanceof net.minecraft.client.gui.screens.ChatScreen)) return;
        if (client.getDebugOverlay().showDebugScreen()) return;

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

        float partialTick = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 pos = client.player.getPosition(partialTick);
        double rotation = MinimapLayout.mapRotation(client.player.getViewYRot(partialTick));

        SurfaceMapManager blockMap = SurfaceMapManager.getInstance();
        boolean caveMode = blockMap.track(client.level, client.player, partialTick);
        MinimapLayout layout = MinimapLayout.forWindowHeight(
                client.getWindow().getHeight(), caveMode ? MinimapLayout.CAVE_SCALE : MinimapLayout.SURFACE_SCALE
        );
        float unit = (float) layout.unitPixels() / client.getWindow().getGuiScale();
        int mapStart = MinimapLayout.MARGIN + MinimapLayout.FRAME;
        float center = (float) (mapStart + layout.halfMap());

        // The scissor only takes whole GUI pixels, so it is rounded outwards; the frame covers the overhang.
        int clipStart = (int) Math.floor(mapStart * unit);
        int clipEnd = (int) Math.ceil((mapStart + layout.mapSize()) * unit);
        context.enableScissor(clipStart, clipStart, clipEnd, clipEnd);
        context.pose().pushMatrix();
        context.pose().scale(unit, unit);

        context.pose().pushMatrix();
        context.pose().translate(center, center);
        int reach = (int) Math.ceil(layout.halfMap()) + MinimapLayout.FRAME;
        context.fill(-reach, -reach, reach, reach, MAP_BACKGROUND);

        Set<StructureType> enabled = SeedConfigManager.getMinimapStructures();
        WaypointManager.Waypoint tracked = WaypointManager.getInstance().getActiveWaypoint();
        if (tracked != null && tracked.dimension() != dim) {
            tracked = null;
        }
        renderTerrain(context, layout, blockMap, seed, dim, pos, rotation, enabled);
        renderStructures(context, layout, seed, dim, pos, rotation, enabled, tracked);
        if (SeedConfigManager.mapOptions().entityRadar) {
            renderEntities(context, layout, client, pos, rotation, partialTick);
        }
        renderPlayerCross(context);
        context.pose().popMatrix();
        context.disableScissor();

        context.pose().pushMatrix();
        context.pose().translate(MinimapLayout.MARGIN, MinimapLayout.MARGIN);
        renderFrame(context, layout.frameSize());
        context.pose().popMatrix();

        context.pose().pushMatrix();
        context.pose().translate(center, center);
        if (tracked != null) {
            renderTracked(context, layout, seed, dim, pos, rotation, tracked);
        }
        renderCompass(context, client.font, layout, rotation);
        context.pose().popMatrix();

        int textY = MinimapLayout.MARGIN + layout.frameSize() + TEXT_GAP;
        String coords = client.player.getBlockX() + ", " + client.player.getBlockY() + ", " + client.player.getBlockZ();
        renderInfoLine(context, client.font, coords, center, textY);
        String biomeName = currentBiomeName(client, seed);
        if (biomeName != null) {
            renderInfoLine(context, client.font, biomeName, center, textY + client.font.lineHeight + 1);
        }
        context.pose().popMatrix();
    }

    /**
     * The map itself, drawn in block units on a pose that turns with the player. Real blocks cover the seed map
     * wherever chunks have been loaded; slime chunks tint both.
     */
    private static void renderTerrain(
            GuiGraphicsExtractor context, MinimapLayout layout, SurfaceMapManager blockMap, long seed, StructureType.Dimension dim,
            Vec3 pos, double rotation, Set<StructureType> enabled
    ) {
        int originX = (int) Math.floor(pos.x);
        int originZ = (int) Math.floor(pos.z);
        int radius = layout.viewRadiusBlocks() + 1;

        context.pose().pushMatrix();
        context.pose().rotate((float) rotation);
        context.pose().scale(layout.unitsPerBlock(), layout.unitsPerBlock());
        context.pose().translate((float) (originX - pos.x), (float) (originZ - pos.z));
        BiomeTileManager.getInstance().renderAround(
                context, seed, dim, originX, originZ, radius, layout.pixelsPerBlock()
        );
        blockMap.scan(originX, originZ, radius);
        blockMap.render(context, originX, originZ, radius);

        if (seed != 0L && dim == StructureType.Dimension.OVERWORLD && enabled.contains(StructureType.SLIME_CHUNK)) {
            for (int cx = (originX - radius) >> 4; cx <= (originX + radius) >> 4; cx++) {
                for (int cz = (originZ - radius) >> 4; cz <= (originZ + radius) >> 4; cz++) {
                    if (SlimeChunkCalculator.isSlimeChunk(seed, cx, cz)) {
                        int x = cx * 16 - originX;
                        int z = cz * 16 - originZ;
                        context.fill(x, z, x + 16, z + 16, SLIME_CHUNK_TINT);
                    }
                }
            }
        }
        context.pose().popMatrix();
    }

    /** Structure icons stay upright while the map turns. They are searched for off the render thread. */
    private void renderStructures(
            GuiGraphicsExtractor context, MinimapLayout layout, long seed, StructureType.Dimension dim,
            Vec3 pos, double rotation, Set<StructureType> enabled, WaypointManager.Waypoint tracked
    ) {
        if (seed == 0L || enabled.stream().allMatch(StructureType::isMapLayer)) {
            targetQuery = null;
            cachedResult = null;
            return;
        }

        int radius = layout.viewRadiusBlocks();
        int edgePad = (dim == StructureType.Dimension.END) ? 10 : 2;
        MinimapQuery query = new MinimapQuery(
                seed, dim,
                (int) Math.floor((pos.x - radius) / 16.0) - edgePad,
                (int) Math.floor((pos.z - radius) / 16.0) - edgePad,
                (int) Math.ceil((pos.x + radius) / 16.0) + edgePad,
                (int) Math.ceil((pos.z + radius) / 16.0) + edgePad,
                enabled
        );
        if (!query.equals(targetQuery)) {
            targetQuery = query;
            if (updatePending.compareAndSet(false, true)) {
                worker.submit(this::computeStructuresWorker);
            }
        }

        MinimapResult snapshot = cachedResult;
        if (snapshot == null || snapshot.seed() != seed || snapshot.dim() != dim) return;

        CompletedManager completedManager = CompletedManager.getInstance();
        boolean showCompleted = completedManager.isShowCompleted();
        List<StructureCalculator.StructureLocation> visible = new ArrayList<>();
        for (StructureCalculator.StructureLocation loc : snapshot.structures()) {
            if (!enabled.contains(loc.type())) continue;
            if (tracked != null && loc.blockX() == tracked.x() && loc.blockZ() == tracked.z()) continue;
            if (!showCompleted && completedManager.isCompleted(seed, dim, loc.blockX(), loc.blockZ())) continue;
            visible.add(loc);
        }

        // Icons that would overlap collapse into one. Grouping uses world blocks, so turning never reshuffles it.
        int count = visible.size();
        int[] xs = new int[count];
        int[] zs = new int[count];
        for (int i = 0; i < count; i++) {
            xs[i] = visible.get(i).blockX();
            zs[i] = visible.get(i).blockZ();
        }
        int[] anchorOf = MarkerClusterer.cluster(xs, zs, count, (int) (ICON_SIZE / layout.unitsPerBlock()));

        double limit = layout.halfMap() + ICON_SIZE;
        for (int i = 0; i < count; i++) {
            if (anchorOf[i] != i) continue;
            StructureCalculator.StructureLocation loc = visible.get(i);
            double[] at = mapOffset(layout, loc.blockX(), loc.blockZ(), pos, rotation);
            if (Math.abs(at[0]) > limit || Math.abs(at[1]) > limit) continue;
            boolean completed = completedManager.isCompleted(seed, dim, loc.blockX(), loc.blockZ());
            renderIconAt(context, layout, loc.getIcon(), at, completed);
        }
    }

    private static void renderEntities(
            GuiGraphicsExtractor context, MinimapLayout layout, Minecraft client, Vec3 pos, double rotation, float partialTick
    ) {
        double limit = layout.halfMap() + EntityRadar.DOT_SIZE;
        // A dot is as many pixels wide as its picture at the usual two-pixel unit.
        float scale = (float) Math.max(1, layout.unitPixels() / 2) / layout.unitPixels();
        for (EntityRadar.Dot dot : EntityRadar.scan(client.level, client.player, partialTick)) {
            double[] at = MinimapLayout.rotate(
                    (dot.x() - pos.x) * layout.unitsPerBlock(), (dot.z() - pos.z) * layout.unitsPerBlock(), rotation
            );
            if (Math.abs(at[0]) > limit || Math.abs(at[1]) > limit) continue;
            context.pose().pushMatrix();
            context.pose().translate(layout.snap(at[0]), layout.snap(at[1]));
            context.pose().scale(scale, scale);
            EntityRadar.draw(context, dot.color());
            context.pose().popMatrix();
        }
    }

    /** The tracked target sits in a dark box and, when off the map, waits on the frame in its direction. */
    private static void renderTracked(
            GuiGraphicsExtractor context, MinimapLayout layout, long seed, StructureType.Dimension dim,
            Vec3 pos, double rotation, WaypointManager.Waypoint tracked
    ) {
        double[] offset = mapOffset(layout, tracked.x(), tracked.z(), pos, rotation);
        double[] at = MinimapLayout.clampToSquare(offset[0], offset[1], layout.markerLimit());

        context.pose().pushMatrix();
        context.pose().translate(layout.snap(at[0] - TRACKED_BOX_SIZE / 2.0), layout.snap(at[1] - TRACKED_BOX_SIZE / 2.0));
        context.fill(0, 0, TRACKED_BOX_SIZE, TRACKED_BOX_SIZE, TRACKED_BOX);
        context.pose().popMatrix();

        boolean completed = CompletedManager.getInstance().isCompleted(seed, dim, tracked.x(), tracked.z());
        renderIconAt(context, layout, WaypointHudRenderer.iconFor(tracked), at, completed);
    }

    private static double[] mapOffset(MinimapLayout layout, int blockX, int blockZ, Vec3 pos, double rotation) {
        return MinimapLayout.rotate(
                (blockX + 0.5 - pos.x) * layout.unitsPerBlock(),
                (blockZ + 0.5 - pos.z) * layout.unitsPerBlock(),
                rotation
        );
    }

    private static void renderIconAt(
            GuiGraphicsExtractor context, MinimapLayout layout, Identifier icon, double[] at, boolean completed
    ) {
        context.pose().pushMatrix();
        context.pose().translate(layout.snap(at[0] - ICON_SIZE / 2.0), layout.snap(at[1] - ICON_SIZE / 2.0));
        StructureIconRenderer.renderIcon(context, icon, 0, 0, ICON_SIZE, ICON_SIZE, false, completed);
        context.pose().popMatrix();
    }

    /** A five-unit cross: white next to the middle, inverted at the middle and tips so it shows on any terrain. */
    private static void renderPlayerCross(GuiGraphicsExtractor context) {
        context.pose().pushMatrix();
        context.pose().translate(-2.5f, -2.5f);
        context.fill(2, 1, 3, 2, 0xFFFFFFFF);
        context.fill(2, 3, 3, 4, 0xFFFFFFFF);
        context.fill(1, 2, 2, 3, 0xFFFFFFFF);
        context.fill(3, 2, 4, 3, 0xFFFFFFFF);
        context.fill(GuiPipeline.INVERT, 2, 2, 3, 3, -1);
        context.fill(GuiPipeline.INVERT, 2, 0, 3, 1, -1);
        context.fill(GuiPipeline.INVERT, 2, 4, 3, 5, -1);
        context.fill(GuiPipeline.INVERT, 0, 2, 1, 3, -1);
        context.fill(GuiPipeline.INVERT, 4, 2, 5, 3, -1);
        context.pose().popMatrix();
    }

    /** Four one-unit rings: a black outline, a raised grey bevel two units wide, and a dark inner edge. */
    private static void renderFrame(GuiGraphicsExtractor context, int size) {
        for (int ring = 0; ring < MinimapLayout.FRAME; ring++) {
            int lit = FRAME_LIT[ring];
            int shade = FRAME_SHADE[ring];
            int end = size - ring;
            context.fill(ring, ring, end - 1, ring + 1, grey(lit));
            context.fill(ring, ring + 1, ring + 1, end - 1, grey(lit));
            context.fill(ring + 1, end - 1, end, end, grey(shade));
            context.fill(end - 1, ring + 1, end, end - 1, grey(shade));
            int mitre = grey((lit + shade) / 2);
            context.fill(end - 1, ring, end, ring + 1, mitre);
            context.fill(ring, end - 1, ring + 1, end, mitre);
        }
        context.fill(1, 1, 2, 2, grey(FRAME_GLINT));
    }

    private static int grey(int level) {
        return 0xFF000000 | level << 16 | level << 8 | level;
    }

    private static void renderCompass(GuiGraphicsExtractor context, Font font, MinimapLayout layout, double rotation) {
        renderCompassLetter(context, font, layout, "N", 0, -1, rotation);
        renderCompassLetter(context, font, layout, "E", 1, 0, rotation);
        renderCompassLetter(context, font, layout, "S", 0, 1, rotation);
        renderCompassLetter(context, font, layout, "W", -1, 0, rotation);
    }

    private static void renderCompassLetter(
            GuiGraphicsExtractor context, Font font, MinimapLayout layout, String letter, int east, int south, double rotation
    ) {
        double[] direction = MinimapLayout.rotate(east, south, rotation);
        double[] at = MinimapLayout.projectToSquare(direction[0], direction[1], layout.compassLimit());
        // Letters are half the size of the text under the map: one font pixel per screen pixel at a two-pixel unit.
        float scale = (float) Math.max(1, layout.unitPixels() / 2) / layout.unitPixels();
        context.pose().pushMatrix();
        context.pose().translate(layout.snap(at[0]) - 5 * scale, layout.snap(at[1]) - 5 * scale);
        context.pose().scale(scale, scale);
        context.fill(0, 0, 9, 9, COMPASS_BOX);
        context.text(font, letter, 2, 1, 0xFFFFFFFF, false);
        context.pose().popMatrix();
    }

    private static void renderInfoLine(GuiGraphicsExtractor context, Font font, String text, float center, int y) {
        int x = Math.max(2, (int) Math.floor(center - font.width(text) / 2.0));
        context.text(font, text, x, y, 0xFFFFFFFF, true);
    }

    private static String currentBiomeName(Minecraft client, long seed) {
        if (seed == 0L) return null;
        // The loaded client chunk carries the exact per-block biome the server generated.
        net.minecraft.core.BlockPos playerPos = client.player.blockPosition();
        String biomeName = null;
        if (client.level.hasChunkAt(playerPos)) {
            biomeName = BiomeMapProvider.getInstance().formatBiomeName(
                    client.level.getBiome(playerPos).unwrapKey().map(k -> k.identifier().getPath()).orElse(null)
            );
        }
        if (biomeName == null) {
            biomeName = BiomeMapProvider.getInstance().getExactSurfaceBiomeName(client.player.getBlockX(), client.player.getBlockZ());
        }
        return biomeName;
    }

    private void computeStructuresWorker() {
        while (updatePending.getAndSet(false)) {
            try {
                MinimapQuery q = targetQuery;
                if (q == null || q.seed() == 0L || q.features().isEmpty()) {
                    cachedResult = null;
                    continue;
                }
                // Slow structures come second, so they don't hold up the others.
                List<StructureCalculator.StructureLocation> found = new ArrayList<>(search(q, false));
                boolean slow = q.features().stream().anyMatch(StructureType::isSlowToFind);
                if (slow) {
                    MinimapResult shown = cachedResult;
                    List<StructureCalculator.StructureLocation> interim = new ArrayList<>(found);
                    if (shown != null && shown.seed() == q.seed() && shown.dim() == q.dim()) {
                        for (StructureCalculator.StructureLocation old : shown.structures()) {
                            if (old.type().isSlowToFind()) interim.add(old);
                        }
                    }
                    publish(q, interim);
                    found.addAll(search(q, true));
                }
                publish(q, found);
            } catch (Exception ignored) {}
        }
    }

    private List<StructureCalculator.StructureLocation> search(MinimapQuery q, boolean slow) {
        List<StructureType> types = q.features().stream().filter(t -> t.isSlowToFind() == slow).toList();
        return StructureCalculator.findStructuresInRegion(
                q.seed(), q.dim(), q.minCX(), q.minCZ(), q.maxCX(), q.maxCZ(), types, () -> isOutdated(q)
        );
    }

    /**
     * Whether a search is no longer worth finishing: the world or the picked structures changed, the minimap was
     * switched off, or the player got so far away that nothing of it would be on the map.
     */
    private boolean isOutdated(MinimapQuery q) {
        MinimapQuery latest = targetQuery;
        return latest == null || q.seed() != latest.seed() || q.dim() != latest.dim() || !q.features().equals(latest.features())
                || q.maxCX() < latest.minCX() || q.minCX() > latest.maxCX() || q.maxCZ() < latest.minCZ() || q.minCZ() > latest.maxCZ();
    }

    private void publish(MinimapQuery q, List<StructureCalculator.StructureLocation> found) {
        if (!isOutdated(q)) {
            cachedResult = new MinimapResult(q.seed(), q.dim(), List.copyOf(found));
        }
    }
}
