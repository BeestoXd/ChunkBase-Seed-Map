package net.seedbase.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.TextureResources;

/** The red arrow that marks the player on the world map and points where they look. */
final class PlayerArrow {
    /** Half the width of the picture, in pixels. */
    static final int REACH = 28;
    private static final int SAMPLES = 4;
    private static final int RED = 0xCC1919;
    /** Outline of the arrow pointing up, around the player's position. */
    private static final double[][] SHAPE = {{0.0, -22.0}, {13.0, 5.0}, {0.0, -1.5}, {-13.0, 5.0}};
    private static final double SHADOW_DROP = 2.5;

    private static TextureResources texture;

    private PlayerArrow() {}

    /** Draws the arrow around the pose origin. */
    static void draw(GuiGraphicsExtractor context, double degreesFromNorth) {
        if (texture == null) texture = create();
        context.pose().pushMatrix();
        context.pose().rotate((float) Math.toRadians(degreesFromNorth));
        context.blit(texture.textureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR), -REACH, -REACH, REACH, REACH, 0.0f, 1.0f, 0.0f, 1.0f);
        context.pose().popMatrix();
    }

    private static TextureResources create() {
        int size = REACH * 2;
        try (NativeImage image = new NativeImage(size, size, true)) {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    image.setPixel(x, y, pixel(x - REACH, y - REACH));
                }
            }
            return TextureResources.from2dImage(() -> "seedbase_player_arrow", image);
        }
    }

    /** Smoothed pixel: the red arrow over a dark copy of itself a little further down. */
    static int pixel(int x, int y) {
        double red = coverage(x, y);
        double dark = Math.max(red, coverage(x, y - SHADOW_DROP) * 0.9);
        if (dark <= 0.0) return 0;
        double share = red / dark;
        int alpha = (int) Math.round(dark * 255.0);
        return alpha << 24 | (int) ((RED >> 16 & 255) * share) << 16 | (int) ((RED >> 8 & 255) * share) << 8 | (int) ((RED & 255) * share);
    }

    private static double coverage(double x, double y) {
        int inside = 0;
        for (int sy = 0; sy < SAMPLES; sy++) {
            for (int sx = 0; sx < SAMPLES; sx++) {
                if (contains(x + (sx + 0.5) / SAMPLES, y + (sy + 0.5) / SAMPLES)) inside++;
            }
        }
        return (double) inside / (SAMPLES * SAMPLES);
    }

    static boolean contains(double x, double y) {
        boolean inside = false;
        for (int i = 0, j = SHAPE.length - 1; i < SHAPE.length; j = i++) {
            double[] a = SHAPE[i];
            double[] b = SHAPE[j];
            if (a[1] > y != b[1] > y && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) inside = !inside;
        }
        return inside;
    }
}
