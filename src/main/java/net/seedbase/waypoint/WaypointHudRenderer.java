package net.seedbase.waypoint;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.seedbase.core.StructureType;
import net.seedbase.gui.DirectionPointerRenderer;
import net.seedbase.gui.StructureIconRenderer;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public class WaypointHudRenderer implements HudElement {
    /** Blocks above the ground a tracked biome's marker floats at. */
    private static final double BIOME_MARKER_LIFT = 4.0;

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null) return;
        if (client.gui != null && client.gui.hud != null && client.gui.hud.isHidden()) return;

        WaypointManager.Waypoint wp = WaypointManager.getInstance().getActiveWaypoint();
        if (wp == null) return;

        StructureType.Dimension playerDim = switch (client.player.level().dimension().identifier().getPath()) {
            case "the_nether" -> StructureType.Dimension.NETHER;
            case "the_end" -> StructureType.Dimension.END;
            default -> StructureType.Dimension.OVERWORLD;
        };
        if (playerDim != wp.dimension()) return;

        Camera camera = client.gameRenderer.mainCamera();
        if (camera == null) return;

        Vec3 camPos = camera.position();
        double exactTargetX = wp.x() + 0.5;
        double exactTargetY = wp.y() + 1.0;
        double exactTargetZ = wp.z() + 0.5;
        if (client.level != null) {
            if (wp.type() == StructureType.WITCH_HUT) {
                double[] loadedRoof = net.seedbase.core.StructureCalculator.findWitchHutRoofCenterInLoadedChunk(
                        client.level, wp.x(), wp.z()
                );
                if (loadedRoof != null) {
                    exactTargetX = loadedRoof[0];
                    exactTargetY = loadedRoof[1] + 0.35;
                    exactTargetZ = loadedRoof[2];
                } else {
                    long seed = net.seedbase.core.SeedManager.getInstance().getActiveSeed();
                    if (seed != 0L) {
                        double[] roofXZ = net.seedbase.core.WitchHutLocator.getExactRoofCenterXZ(
                                seed, wp.x() >> 4, wp.z() >> 4
                        );
                        exactTargetX = roofXZ[0];
                        exactTargetZ = roofXZ[1];
                    }
                    exactTargetY = wp.y() + 0.35;
                }
            } else if (wp.type() == StructureType.BIOME) {
                // A biome pin marks an area, not a block, so its marker floats clear of the ground (#58).
                int groundY = wp.y();
                int cx = wp.x() >> 4;
                int cz = wp.z() >> 4;
                boolean underground = net.seedbase.core.BiomeLocator.byDisplayName(wp.name())
                        .map(net.seedbase.core.BiomeLocator::isCaveBiome).orElse(false);
                if (!underground && wp.dimension() != StructureType.Dimension.NETHER
                        && client.level.getChunkSource().hasChunk(cx, cz)) {
                    int ground = client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, wp.x(), wp.z());
                    if (ground > client.level.getMinY()) {
                        groundY = ground;
                    }
                }
                exactTargetY = groundY + BIOME_MARKER_LIFT;
            } else if (wp.isMarker() || net.seedbase.core.StructureCalculator.isSurfaceStructure(wp.type())) {
                int cx = wp.x() >> 4;
                int cz = wp.z() >> 4;
                if (client.level.getChunkSource().hasChunk(cx, cz)) {
                    int ground = client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, wp.x(), wp.z());
                    if (ground > client.level.getMinY()) {
                        exactTargetY = ground + 1.0;
                    }
                }
            } else if (wp.type() == StructureType.RUINED_PORTAL) {
                int loadedY = net.seedbase.core.StructureCalculator.findRuinedPortalYInLoadedChunk(client.level, wp.x(), wp.z());
                if (loadedY != Integer.MIN_VALUE) {
                    exactTargetY = loadedY + 1.0;
                }
            } else if (wp.type() == StructureType.MINESHAFT) {
                net.minecraft.core.BlockPos railPos = net.seedbase.core.StructureCalculator.findNearestMineshaftPosInLoadedChunks(
                        client.level, wp.x(), wp.y(), wp.z()
                );
                if (railPos != null) {
                    exactTargetX = railPos.getX() + 0.5;
                    exactTargetY = railPos.getY() + 1.0;
                    exactTargetZ = railPos.getZ() + 0.5;
                }
            } else if (wp.type() == StructureType.DUNGEON) {
                int loadedY = net.seedbase.core.StructureCalculator.findSpawnerYInLoadedChunk(client.level, wp.x(), wp.z());
                if (loadedY != Integer.MIN_VALUE) {
                    exactTargetY = loadedY + 1.0;
                }
            } else if (wp.type() == StructureType.IGLOO) {
                int loadedY = net.seedbase.core.StructureCalculator.findIglooRoofYInLoadedChunk(
                        client.level, wp.x(), wp.z()
                );
                int targetY = (loadedY != Integer.MIN_VALUE) ? loadedY : wp.y();
                exactTargetY = targetY + 0.35;
            } else if (wp.type() == StructureType.BURIED_TREASURE || wp.type() == StructureType.GOLDEN_APPLE) {
                net.minecraft.core.BlockPos chestPos = net.seedbase.core.StructureCalculator.findChestPosInLoadedChunk(
                        client.level, wp.type(), wp.x(), wp.y(), wp.z()
                );
                if (chestPos != null) {
                    exactTargetX = chestPos.getX() + 0.5;
                    exactTargetY = chestPos.getY() + 1.35;
                    exactTargetZ = chestPos.getZ() + 0.5;
                } else {
                    exactTargetY = wp.y() + 1.35;
                }
            } else if (wp.type() == StructureType.END_GATEWAY) {
                exactTargetY = wp.y() + 0.5;
            } else if (wp.type() == StructureType.END_CITY
                    && wp.name() != null
                    && wp.name().toLowerCase(java.util.Locale.ROOT).contains("with ship")) {
                exactTargetY = wp.y() + 0.5;
                int cx = wp.x() >> 4;
                int cz = wp.z() >> 4;
                if (client.level.getChunkSource().hasChunk(cx, cz)) {
                    var searchBox = new net.minecraft.world.phys.AABB(
                            wp.x() - 1.5, wp.y() - 1.5, wp.z() - 1.5,
                            wp.x() + 2.5, wp.y() + 2.5, wp.z() + 2.5
                    );
                    var frames = client.level.getEntitiesOfClass(
                            net.minecraft.world.entity.decoration.ItemFrame.class, searchBox
                    );
                    net.minecraft.world.entity.decoration.ItemFrame bestFrame = null;
                    double bestDist = Double.MAX_VALUE;
                    for (var frame : frames) {
                        boolean hasElytra = frame.getItem().is(net.minecraft.world.item.Items.ELYTRA);
                        double d = frame.distanceToSqr(wp.x() + 0.5, wp.y() + 0.5, wp.z() + 0.5);
                        if (hasElytra) {
                            bestFrame = frame;
                            break;
                        }
                        if (d < bestDist) {
                            bestDist = d;
                            bestFrame = frame;
                        }
                    }
                    if (bestFrame != null) {
                        exactTargetX = bestFrame.getX();
                        exactTargetY = bestFrame.getY();
                        exactTargetZ = bestFrame.getZ();
                    }
                }
            }
        }
        double dx = exactTargetX - camPos.x;
        double dy = exactTargetY - camPos.y;
        double dz = exactTargetZ - camPos.z;
        double distBlocks = Math.sqrt(dx * dx + dy * dy + dz * dz);

        Vector3f dir = new Vector3f((float) dx, (float) dy, (float) dz);
        Quaternionf invRot = new Quaternionf(camera.rotation()).conjugate();
        invRot.transform(dir);

        int guiW = context.guiWidth();
        int guiH = context.guiHeight();

        float fovYRad = (float) Math.toRadians(client.options.fov().get());
        float halfTan = (float) Math.tan(fovYRad / 2.0f);
        float aspect = (float) guiW / (float) guiH;

        double screenX;
        double screenY;
        boolean inFront = (dir.z < -0.1f);

        if (inFront) {
            double depth = -dir.z;
            double normX = (dir.x / depth) / (halfTan * aspect);
            double normY = (dir.y / depth) / halfTan;
            screenX = (guiW / 2.0) + normX * (guiW / 2.0);
            screenY = (guiH / 2.0) - normY * (guiH / 2.0);
        } else {
            screenX = (guiW / 2.0) - (dir.x * 1000.0);
            screenY = (guiH / 2.0) + (dir.y * 1000.0);
        }

        int pad = 40;
        boolean onScreen = inFront && (screenX >= pad && screenX <= guiW - pad && screenY >= pad && screenY <= guiH - pad);

        double clampAngle = 0;
        if (!onScreen) {
            double centerX = guiW / 2.0;
            double centerY = guiH / 2.0;
            if (inFront) {
                clampAngle = Math.atan2(screenY - centerY, screenX - centerX);
            } else {
                clampAngle = Math.atan2(dir.y, -dir.x);
            }

            double maxDistX = centerX - pad;
            double maxDistY = centerY - pad;

            double cos = Math.cos(clampAngle);
            double sin = Math.sin(clampAngle);

            double scaleX = Math.abs(cos) > 1e-5 ? maxDistX / Math.abs(cos) : maxDistX;
            double scaleY = Math.abs(sin) > 1e-5 ? maxDistY / Math.abs(sin) : maxDistY;
            double scale = Math.min(scaleX, scaleY);

            screenX = centerX + cos * scale;
            screenY = centerY + sin * scale;
        }

        renderWaypointMarker(context, client.font, wp, (int) Math.round(screenX), (int) Math.round(screenY), distBlocks, onScreen, clampAngle);
    }

    /** The map icon of a tracked target, picking the variant (mob, village biome, ship) from its name. */
    private static final Identifier MARKER_ICON = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/marker-icon.png");

    public static Identifier iconFor(WaypointManager.Waypoint wp) {
        if (wp.isMarker()) return MARKER_ICON;
        String name = wp.name() != null ? wp.name().toLowerCase(java.util.Locale.ROOT) : "waypoint";
        StructureType renderType = wp.type();
        if (renderType == null && wp.name() != null) {
            String lower = wp.name().toLowerCase(java.util.Locale.ROOT);
            for (StructureType st : StructureType.values()) {
                if (lower.contains(st.getId().toLowerCase(java.util.Locale.ROOT)) || lower.contains(st.getDisplayName().toLowerCase(java.util.Locale.ROOT))) {
                    renderType = st;
                    break;
                }
            }
        }
        if (renderType == null) {
            renderType = StructureType.VILLAGE;
        }

        Identifier icon = renderType.getIconTexture();
        if (renderType == StructureType.DUNGEON && name != null) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("skeleton")) {
                icon = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-skeleton-icon.png");
            } else if (lower.contains("spider")) {
                icon = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-spider-icon.png");
            } else if (lower.contains("zombie")) {
                icon = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-zombie-icon.png");
            }
        } else if (renderType == StructureType.VILLAGE && name != null) {
            icon = net.seedbase.core.VillageLocator.getIconForVillageName(name);
        } else if (renderType == StructureType.END_CITY) {
            icon = net.seedbase.core.EndCityLocator.getIconForEndCityName(name);
        } else if (renderType == StructureType.BIOME) {
            var biome = net.seedbase.core.BiomeLocator.byDisplayName(name);
            if (biome.isPresent()) {
                icon = biome.get().icon();
            }
        }
        return icon;
    }

    private void renderWaypointMarker(
            GuiGraphicsExtractor context, Font font, WaypointManager.Waypoint wp, int screenX, int screenY, double distBlocks, boolean onScreen, double clampAngle
    ) {
        String name = wp.name() != null ? wp.name().toLowerCase(java.util.Locale.ROOT) : "waypoint";
        String distStr = distBlocks < 1000.0
                ? String.format("%.1fm", distBlocks).replace('.', ',')
                : String.format("%.1fkm", distBlocks / 1000.0).replace('.', ',');

        int iconSize = 22;
        int iconX = screenX - iconSize / 2;
        int iconY = screenY - 32;

        // Offscreen pointer indicator (sleek directional triangle pointing toward waypoint)
        if (!onScreen) {
            int arrowX = (int) Math.round(screenX + Math.cos(clampAngle) * 18);
            int arrowY = (int) Math.round(screenY + Math.sin(clampAngle) * 18);
            DirectionPointerRenderer.renderAnglePointerTriangle(context, arrowX, arrowY, clampAngle, 10.0f, 4.5f);
        }

        // 1. Top structure icon badge directly from textures/icons (no letter boxes)
        context.fill(iconX - 2, iconY - 2, iconX + iconSize + 2, iconY + iconSize + 2, 0xD014171C);
        context.fill(iconX - 1, iconY - 1, iconX + iconSize + 1, iconY + iconSize + 1, 0xFF354452);

        Identifier icon = iconFor(wp);
        StructureIconRenderer.renderIcon(context, icon, iconX, iconY, iconSize, iconSize, false);

        // 2. Middle name tag ("village")
        int nameW = font.width(name);
        int tagY = iconY + iconSize + 3;
        context.fill(screenX - nameW / 2 - 3, tagY - 1, screenX + nameW / 2 + 3, tagY + 9, 0xB0000000);
        context.centeredText(font, Component.literal(name), screenX, tagY, 0xFFFFFFFF);

        // 3. Bottom distance tag ("26,9m" or "671,8m" in bold)
        int distW = font.width("§l" + distStr);
        int distY = tagY + 10;
        context.fill(screenX - distW / 2 - 4, distY - 1, screenX + distW / 2 + 4, distY + 10, 0xD0141414);
        context.centeredText(font, Component.literal("§l" + distStr), screenX, distY, 0xFFFFFFFF);
    }
}
