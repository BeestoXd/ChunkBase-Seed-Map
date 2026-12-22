package net.seedbase.gui;

/**
 * Light and relief of the block map. The ground is lit from the north at 45 degrees and the light falls in steps of
 * 1/18, which gives hills their contour lines.
 */
public final class SurfaceShading {
    private SurfaceShading() {}

    /** Relief factor of level ground, and of layers that show none. */
    public static final float FLAT = 1.0f;

    /** Direct light follows the relief, ambient light does not. The floor is the least a block is lit. */
    public enum Ambience {
        OVERWORLD(0.375f, 0.92f, 0.92f, 0.92f, -0.005f, 0.02f, 0.068f),
        NETHER(0.46f, 0.92f, 0.85f, 0.85f, 0.08f, -0.04f, -0.04f),
        END(1.0f, 0.92f, 0.92f, 0.92f, 0.08f, 0.08f, 0.08f);

        final float floor;
        final float directRed;
        final float directGreen;
        final float directBlue;
        final float ambientRed;
        final float ambientGreen;
        final float ambientBlue;

        Ambience(
                float floor, float directRed, float directGreen, float directBlue,
                float ambientRed, float ambientGreen, float ambientBlue
        ) {
            this.floor = floor;
            this.directRed = directRed;
            this.directGreen = directGreen;
            this.directBlue = directBlue;
            this.ambientRed = ambientRed;
            this.ambientGreen = ambientGreen;
            this.ambientBlue = ambientBlue;
        }
    }

    /** Texture averages come out darker than the block looks in the world, so the whole map is lifted a little. */
    private static final float GAIN = 1.1668f;
    private static final float UNLIT = 0.375f;
    /** The game's sky light factor at midnight. */
    private static final float NIGHT_SKY = 0.24f;
    private static final int SEA_LEVEL = 63;
    private static final float LOWEST_DEPTH = 0.9f;
    /** Light level from which a block counts as glowing: it keeps its own colour whatever the light around it. */
    static final int GLOWING = 10;
    /** Fluid surfaces are shown a little darker than their texture. */
    static final float FLUID_BRIGHTNESS = 0.85f;

    /**
     * Relief factor of a block: 1 on level ground, up to 21/18 facing the light and 10/18 facing away from it.
     *
     * @param north     height minus the northern neighbour's
     * @param northWest height minus the north-western neighbour's
     */
    public static float relief(int north, int northWest) {
        if (north < 0) return 10 / 18.0f;
        int side = north - northWest;
        if (side == 0 && north <= 1) return north == 0 ? FLAT : 21 / 18.0f;
        double facing = (1 + north) / Math.sqrt(2.0 * (1 + north * north + side * side));
        // Steps that land exactly on a boundary belong to the darker level.
        return (float) Math.floor(11.0 + 10.0 * facing - 1.0e-6) / 18.0f;
    }

    /** Glow strength of lava, which keeps a faint relief unlike other glowing blocks. */
    public static float lavaGlow(float relief) {
        return 0.80f + 0.35f * relief;
    }

    /** Land below sea level gets slightly darker with depth. */
    public static float depth(int y) {
        return Math.clamp((float) y / SEA_LEVEL, LOWEST_DEPTH, 1.0f);
    }

    /** Brightness of a block from its block light and sky light levels (0 to 15). */
    public static float brightness(Ambience ambience, int blockLight, int skyLight, float daylight) {
        float level = Math.max(blockLight, skyLight * daylight) / 15.0f;
        return Math.max(ambience.floor, UNLIT + (1.0f - UNLIT) * level);
    }

    /** Turns the game's sky light factor into the share of sky light the map shows: 1 by day, 0 at midnight. */
    public static float daylight(float skyLightFactor) {
        return Math.clamp((skyLightFactor - NIGHT_SKY) / (1.0f - NIGHT_SKY), 0.0f, 1.0f);
    }

    /**
     * Mixes the layers of one map pixel from the top down. Translucent layers let the rest through; the first
     * opaque layer ends the column.
     */
    public static final class Blend {
        private float red;
        private float green;
        private float blue;
        private float remaining;

        public boolean isEmpty() {
            return remaining == 1.0f;
        }

        public void reset() {
            red = green = blue = 0.0f;
            remaining = 1.0f;
        }

        public void add(int rgb, float alpha, Ambience ambience, float relief, float light) {
            float weight = remaining * alpha * light * GAIN;
            red += (rgb >> 16 & 255) * weight * (ambience.directRed * relief + ambience.ambientRed);
            green += (rgb >> 8 & 255) * weight * (ambience.directGreen * relief + ambience.ambientGreen);
            blue += (rgb & 255) * weight * (ambience.directBlue * relief + ambience.ambientBlue);
            remaining *= 1.0f - alpha;
        }

        /** Adds a glowing block, which hides everything below it. */
        public void addGlowing(int rgb, float strength) {
            float weight = remaining * GAIN * strength;
            red += (rgb >> 16 & 255) * weight;
            green += (rgb >> 8 & 255) * weight;
            blue += (rgb & 255) * weight;
            remaining = 0.0f;
        }

        public int toArgb() {
            return 0xFF000000 | channel(red) << 16 | channel(green) << 8 | channel(blue);
        }

        private static int channel(float value) {
            return Math.clamp(Math.round(value), 0, 255);
        }
    }

    /** Multiplies two colours channel by channel; the alpha of both is ignored. */
    public static int multiply(int rgb, int tint) {
        int r = Math.round((rgb >> 16 & 255) * (tint >> 16 & 255) / 255.0f);
        int g = Math.round((rgb >> 8 & 255) * (tint >> 8 & 255) / 255.0f);
        int b = Math.round((rgb & 255) * (tint & 255) / 255.0f);
        return r << 16 | g << 8 | b;
    }
}
