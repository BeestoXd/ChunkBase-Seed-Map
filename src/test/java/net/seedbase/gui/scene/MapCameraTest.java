package net.seedbase.gui.scene;

import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapCameraTest {
    private static final int W = 480;
    private static final int H = 264;

    private static MapCamera camera(double yaw, double pitch, double zoom) {
        return new MapCamera(100.0, 64.0, -50.0, 64.0, zoom, yaw, pitch, W, H);
    }

    /** Switching from the flat map to 3D must not move anything on the ground. */
    @Test
    void straightDownMatchesTheFlatMap() {
        MapCamera camera = camera(0.0, MapCamera.STRAIGHT_DOWN, 1.5);
        for (double[] at : new double[][]{{100, -50}, {180, -50}, {100, -120}, {20, 10}}) {
            double[] flat = {W / 2.0 + (at[0] - 100.0) * 1.5, H / 2.0 + (at[1] + 50.0) * 1.5};
            assertArrayEquals(flat, camera.toScreen(at[0], 64.0, at[1]), 1.0e-6);
        }
    }

    @Test
    void screenAndGroundAreInverse() {
        MapCamera camera = camera(37.0, 48.0, 2.0);
        for (double[] at : new double[][]{{240, 132}, {10, 250}, {470, 200}, {300, 90}}) {
            double[] ground = camera.toGround(at[0], at[1], 64.0);
            assertArrayEquals(at, camera.toScreen(ground[0], 64.0, ground[1]), 1.0e-6);
        }
    }

    @Test
    void yawTurnsClockwise() {
        double[] east = camera(90.0, 60.0, 2.0).toScreen(130.0, 64.0, -50.0);
        assertEquals(W / 2.0, east[0], 1.0e-6);
        assertTrue(east[1] < H / 2.0, "facing east, a point to the east is further up the screen");
    }

    @Test
    void theGraphicsMatrixAgreesWithTheProjection() {
        MapCamera camera = camera(-25.0, 40.0, 3.0);
        double x = 112.0;
        double y = 80.0;
        double z = -61.0;
        Vector4f view = camera.viewRotation().transform(new Vector4f(
                (float) (x - camera.eyeX()), (float) (y - camera.eyeY()), (float) (z - camera.eyeZ()), 1.0f
        ));
        double focal = H / 2.0 / Math.tan(Math.toRadians(MapCamera.FIELD_OF_VIEW / 2.0));
        double[] expected = camera.toScreen(x, y, z);
        assertEquals(expected[0], W / 2.0 + view.x / -view.z * focal, 1.0e-2);
        assertEquals(expected[1], H / 2.0 - view.y / -view.z * focal, 1.0e-2);
    }

    @Test
    void aFlyingCameraLooksFromWhereItIs() {
        MapCamera camera = MapCamera.at(10.0, 90.0, 20.0, 64.0, 30.0, -10.0, W, H);
        assertEquals(10.0, camera.eyeX(), 1.0e-9);
        assertEquals(90.0, camera.eyeY(), 1.0e-9);
        assertEquals(20.0, camera.eyeZ(), 1.0e-9);
        assertTrue(camera.targetY() > 90.0, "a negative pitch looks up");
    }

    @Test
    void pointsBehindTheCameraAreNotOnScreen() {
        MapCamera camera = camera(0.0, 30.0, 4.0);
        assertNull(camera.toScreen(camera.eyeX(), camera.eyeY() + 5.0, camera.eyeZ() + 40.0));
        assertFalse(camera.sees(camera.eyeX(), camera.eyeY(), camera.eyeZ() + 100.0, 12.0));
        assertTrue(camera.sees(100.0, 64.0, -50.0, 1.0));
    }

    @Test
    void theHorizonStaysWithinReach() {
        double[] box = camera(0.0, 15.0, 2.0).groundBounds();
        for (double edge : box) assertTrue(Math.abs(edge) < 5000.0);
        assertTrue(box[0] < 100.0 && box[2] > 100.0 && box[1] < -50.0 && box[3] > -50.0);
    }
}
