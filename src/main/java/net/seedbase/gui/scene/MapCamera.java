package net.seedbase.gui.scene;

import org.joml.Matrix4f;

/**
 * Where the world map looks from. It aims at a point on the ground and is described like the flat map: that point is
 * at the center of the screen, and the zoom is the size of a block there. Straight down and facing north it shows the
 * same thing as the flat map, with perspective.
 *
 * <p>Sizes are in GUI pixels, angles in degrees. Yaw 0 has north at the top of the screen and grows clockwise.
 */
public final class MapCamera {
    public static final float FIELD_OF_VIEW = 50.0f;
    public static final float STRAIGHT_DOWN = 90.0f;
    public static final float MIN_PITCH = 15.0f;
    private static final double TAN_HALF_FOV = Math.tan(Math.toRadians(FIELD_OF_VIEW / 2.0));
    /** Rays closer to the horizon than this hit the ground too far away to matter. */
    private static final double GROUND_REACH = 1024.0;

    private final double targetX;
    private final double targetY;
    private final double targetZ;
    private final double groundY;
    private final double zoom;
    private final double yaw;
    private final double pitch;
    private final double width;
    private final double height;

    private final double sinYaw;
    private final double cosYaw;
    private final double sinPitch;
    private final double cosPitch;
    private final double distance;

    /** @param groundY height of the plane that stands for the flat map */
    public MapCamera(
            double targetX, double targetY, double targetZ, double groundY, double zoom, double yaw, double pitch, double width, double height
    ) {
        this.groundY = groundY;
        this.targetX = targetX;
        this.targetY = targetY;
        this.targetZ = targetZ;
        this.zoom = zoom;
        this.yaw = yaw;
        this.pitch = pitch;
        this.width = width;
        this.height = height;
        this.sinYaw = Math.sin(Math.toRadians(yaw));
        this.cosYaw = Math.cos(Math.toRadians(yaw));
        this.sinPitch = Math.sin(Math.toRadians(pitch));
        this.cosPitch = Math.cos(Math.toRadians(pitch));
        this.distance = focalLength() / zoom;
    }

    /** Screen pixels a block-sized object spans at one block's distance. */
    private double focalLength() {
        return height / 2.0 / TAN_HALF_FOV;
    }

    /** A camera at a point in the air, for flying. The pitch may be negative to look up. */
    public static MapCamera at(double eyeX, double eyeY, double eyeZ, double groundY, double yaw, double pitch, double width, double height) {
        double cos = Math.cos(Math.toRadians(pitch));
        return new MapCamera(
                eyeX + cos * Math.sin(Math.toRadians(yaw)), eyeY - Math.sin(Math.toRadians(pitch)), eyeZ - cos * Math.cos(Math.toRadians(yaw)),
                groundY, height / 2.0 / TAN_HALF_FOV, yaw, pitch, width, height
        );
    }

    public double targetX() {
        return targetX;
    }

    public double targetY() {
        return targetY;
    }

    public double targetZ() {
        return targetZ;
    }

    public double groundY() {
        return groundY;
    }

    public double zoom() {
        return zoom;
    }

    public double yaw() {
        return yaw;
    }

    public double pitch() {
        return pitch;
    }

    public double distance() {
        return distance;
    }

    /** Direction the camera looks in, as a unit vector. */
    private double lookX() {
        return cosPitch * sinYaw;
    }

    private double lookY() {
        return -sinPitch;
    }

    private double lookZ() {
        return -cosPitch * cosYaw;
    }

    public double eyeX() {
        return targetX - lookX() * distance;
    }

    public double eyeY() {
        return targetY - lookY() * distance;
    }

    public double eyeZ() {
        return targetZ - lookZ() * distance;
    }

    /** Rotates the world, already moved so the eye is at the origin, into view space. */
    public Matrix4f viewRotation() {
        return new Matrix4f().rotationX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw));
    }

    /** Screen position of a world point, or null when it is behind the camera. */
    public double[] toScreen(double x, double y, double z) {
        double dx = x - eyeX();
        double dy = y - eyeY();
        double dz = z - eyeZ();
        double depth = dx * lookX() + dy * lookY() + dz * lookZ();
        if (depth < 0.05) return null;
        double right = dx * cosYaw + dz * sinYaw;
        double up = dx * sinPitch * sinYaw + dy * cosPitch - dz * sinPitch * cosYaw;
        double scale = focalLength() / depth;
        return new double[]{width / 2.0 + right * scale, height / 2.0 - up * scale};
    }

    /** World X and Z under a screen position on the horizontal plane at {@code planeY}. */
    public double[] toGround(double screenX, double screenY, double planeY) {
        double right = (screenX - width / 2.0) / focalLength();
        double up = (height / 2.0 - screenY) / focalLength();
        double dirX = lookX() + right * cosYaw + up * sinPitch * sinYaw;
        double dirY = lookY() + up * cosPitch;
        double dirZ = lookZ() + right * sinYaw - up * sinPitch * cosYaw;
        double drop = planeY - eyeY();
        double along = dirY < -1.0e-6 && drop < 0.0 ? drop / dirY : Double.MAX_VALUE;
        double flat = Math.hypot(dirX, dirZ);
        double reach = Math.max(GROUND_REACH, distance * 3.0);
        if (along * flat > reach) along = reach / Math.max(flat, 1.0e-6);
        return new double[]{eyeX() + dirX * along, eyeZ() + dirZ * along};
    }

    /** Smallest box on the ground that holds everything on screen: min X, min Z, max X, max Z. */
    public double[] groundBounds() {
        double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int corner = 0; corner < 4; corner++) {
            double[] at = toGround((corner & 1) * width, (corner >> 1) * height, groundY);
            box[0] = Math.min(box[0], at[0]);
            box[1] = Math.min(box[1], at[1]);
            box[2] = Math.max(box[2], at[0]);
            box[3] = Math.max(box[3], at[1]);
        }
        return box;
    }

    /** Whether any part of a sphere can be on screen. */
    public boolean sees(double x, double y, double z, double radius) {
        double dx = x - eyeX();
        double dy = y - eyeY();
        double dz = z - eyeZ();
        double depth = dx * lookX() + dy * lookY() + dz * lookZ();
        if (depth < -radius) return false;
        double right = Math.abs(dx * cosYaw + dz * sinYaw);
        double up = Math.abs(dx * sinPitch * sinYaw + dy * cosPitch - dz * sinPitch * cosYaw);
        double halfHeight = depth * TAN_HALF_FOV;
        double halfWidth = halfHeight * width / height;
        // The side planes lean outwards, so the radius counts a little more than once.
        double slack = radius * 1.5;
        return right <= halfWidth + slack && up <= halfHeight + slack;
    }
}
