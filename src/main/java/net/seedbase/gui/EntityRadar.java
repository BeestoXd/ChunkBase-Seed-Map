package net.seedbase.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.seedbase.core.ServerRules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dots for the entities around the player, on the minimap and the world map: mobs, dropped items and everything else
 * have their own color. Dots of entities below the player get darker with depth.
 */
public final class EntityRadar {
    static final int MOB = 0xFFFF55;
    static final int ITEM = 0xFF0000;
    static final int OTHER = 0xAA00AA;
    static final int PLAYER = 0xFFFFFF;

    /** Entities further above or below the player than this are not shown. */
    static final double HEIGHT_RANGE = 20.0;
    /** Up to this many blocks below the player a dot keeps its full color. */
    private static final double SAME_LEVEL = 5.0;
    private static final float JUST_BELOW = 0.75f;
    private static final float FAR_BELOW = 0.25f;

    /** Width of a dot's picture, in pixels. */
    static final int DOT_SIZE = 12;

    /** One entity on the map. */
    public record Dot(double x, double y, double z, int color) {}

    private static final Map<Integer, TextureResources> DOTS = new HashMap<>();

    private EntityRadar() {}

    /** Everything the radar shows right now. */
    public static List<Dot> scan(ClientLevel level, LocalPlayer player, float partialTick) {
        List<Dot> dots = new ArrayList<>();
        if (!ServerRules.allows(ServerRules.Feature.RADAR)) return dots;
        double playerY = player.getPosition(partialTick).y;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == player || entity.isInvisibleTo(player)) continue;
            Vec3 at = entity.getPosition(partialTick);
            float brightness = brightness(at.y - playerY);
            if (brightness > 0.0f) {
                dots.add(new Dot(at.x, at.y, at.z, scale(colorOf(entity), brightness)));
            }
        }
        return dots;
    }

    private static int colorOf(Entity entity) {
        if (entity instanceof Player) return PLAYER;
        if (entity instanceof ItemEntity) return ITEM;
        return entity instanceof LivingEntity && !(entity instanceof ArmorStand) ? MOB : OTHER;
    }

    /** Brightness of a dot by how far above the player the entity is, or 0 when it is out of range. */
    static float brightness(double above) {
        if (Math.abs(above) > HEIGHT_RANGE) return 0.0f;
        double below = -above;
        if (below < SAME_LEVEL) return 1.0f;
        return (float) (JUST_BELOW - (JUST_BELOW - FAR_BELOW) * (below - SAME_LEVEL) / (HEIGHT_RANGE - SAME_LEVEL));
    }

    static int scale(int rgb, float brightness) {
        int red = Math.round((rgb >> 16 & 255) * brightness);
        int green = Math.round((rgb >> 8 & 255) * brightness);
        int blue = Math.round((rgb & 255) * brightness);
        return red << 16 | green << 8 | blue;
    }

    /** Draws a dot around the pose origin, {@link #DOT_SIZE} units wide. */
    public static void draw(GuiGraphicsExtractor context, int color) {
        TextureResources texture = DOTS.computeIfAbsent(color, EntityRadar::createDot);
        int half = DOT_SIZE / 2;
        context.blit(texture.textureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST), -half, -half, half, half, 0.0f, 1.0f, 0.0f, 1.0f);
    }

    private static TextureResources createDot(int color) {
        try (NativeImage image = new NativeImage(DOT_SIZE, DOT_SIZE, true)) {
            for (int y = 0; y < DOT_SIZE; y++) {
                for (int x = 0; x < DOT_SIZE; x++) {
                    image.setPixel(x, y, dotPixel(x, y, color));
                }
            }
            return TextureResources.from2dImage(() -> "seedbase_radar_dot", image);
        }
    }

    /** A small diamond with a soft black outline. */
    static int dotPixel(int x, int y, int color) {
        int fromCenterX = (int) Math.abs(x + 0.5 - DOT_SIZE / 2.0);
        int fromCenterY = (int) Math.abs(y + 0.5 - DOT_SIZE / 2.0);
        boolean tip = Math.min(fromCenterX, fromCenterY) == 0;
        return switch (fromCenterX + fromCenterY) {
            case 0, 1 -> 0xFF000000 | color;
            case 2 -> 0xFF000000 | scale(color, 0.75f);
            case 3 -> 0xFF000000 | scale(color, 0.25f);
            case 4 -> tip ? 0x80000000 : 0xBC000000;
            case 5 -> tip ? 0 : 0x3C000000;
            default -> 0;
        };
    }
}
