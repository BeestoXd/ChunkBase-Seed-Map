package net.seedbase.gui;

/**
 * Size and geometry of the corner minimap, measured in units of {@link #unitPixels} screen pixels.
 * The unit follows the window height instead of the GUI Scale option, so the minimap keeps the same size on
 * screen whatever that option is set to.
 *
 * @param unitPixels    screen pixels per unit
 * @param mapSize       width and height of the map area inside the frame, in units
 * @param unitsPerBlock map scale
 */
public record MinimapLayout(int unitPixels, int mapSize, float unitsPerBlock) {
    /** Gap between the frame and the screen edges. */
    public static final int MARGIN = 5;
    /** Frame thickness on each side of the map area. */
    public static final int FRAME = 4;
    /** Two blocks per unit, which is one pixel per block at the usual two-pixel unit. */
    public static final float SURFACE_SCALE = 0.5f;
    /** Caves are narrow, so they are shown twice as large. */
    public static final float CAVE_SCALE = 1.0f;

    private static final double MAP_SHARE_OF_HEIGHT = 0.24;
    /** The compass letters sit this far inside the map edge, tracked markers this far outside it. */
    private static final double COMPASS_INSET = 5.0;
    private static final double MARKER_OUTSET = 3.0;

    public static MinimapLayout forWindowHeight(int windowHeight, float unitsPerBlock) {
        int unit = Math.max(2, windowHeight / 480);
        int size = Math.max(32, (int) Math.round(windowHeight * MAP_SHARE_OF_HEIGHT / unit));
        // An odd size with an odd unit would put the map centre on half a pixel and blur everything drawn from it.
        if ((unit & 1) == 1 && (size & 1) == 1) {
            size++;
        }
        return new MinimapLayout(unit, size, unitsPerBlock);
    }

    public int frameSize() {
        return mapSize + FRAME * 2;
    }

    public double halfMap() {
        return mapSize / 2.0;
    }

    public double compassLimit() {
        return halfMap() - COMPASS_INSET;
    }

    public double markerLimit() {
        return halfMap() + MARKER_OUTSET;
    }

    public double pixelsPerBlock() {
        return unitsPerBlock * unitPixels;
    }

    /** Blocks from the player to the map corners, the farthest any rotation can show. */
    public int viewRadiusBlocks() {
        return (int) Math.ceil(halfMap() * Math.sqrt(2.0) / unitsPerBlock);
    }

    /** Rounds a unit coordinate to a whole screen pixel. */
    public float snap(double units) {
        return (float) Math.round(units * unitPixels) / unitPixels;
    }

    /** Clockwise screen rotation, in radians, that turns the map so the player's facing direction points up. */
    public static double mapRotation(float yaw) {
        return Math.toRadians(180.0 - yaw);
    }

    /** Screen offset {x, y} of a world offset (east, south) on a map turned by {@code rotation}. */
    public static double[] rotate(double east, double south, double rotation) {
        double sin = Math.sin(rotation);
        double cos = Math.cos(rotation);
        return new double[]{east * cos - south * sin, east * sin + south * cos};
    }

    /** Pulls a point outside the square of half-size {@code limit} back to its edge, along the line to the centre. */
    public static double[] clampToSquare(double x, double y, double limit) {
        double reach = Math.max(Math.abs(x), Math.abs(y));
        if (reach <= limit) {
            return new double[]{x, y};
        }
        double scale = limit / reach;
        return new double[]{x * scale, y * scale};
    }

    /** Pushes a direction out to the edge of the square of half-size {@code limit}. */
    public static double[] projectToSquare(double x, double y, double limit) {
        double reach = Math.max(Math.abs(x), Math.abs(y));
        if (reach < 1.0e-9) {
            return new double[]{0.0, 0.0};
        }
        double scale = limit / reach;
        return new double[]{x * scale, y * scale};
    }
}
