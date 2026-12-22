package net.seedbase.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MinimapLayoutTest {
    private static final double EPS = 1.0e-6;

    @Test
    void sizeFollowsTheWindowHeight() {
        assertEquals(new MinimapLayout(2, 86, 0.5f), MinimapLayout.forWindowHeight(720, MinimapLayout.SURFACE_SCALE));
        assertEquals(new MinimapLayout(2, 127, 0.5f), MinimapLayout.forWindowHeight(1057, MinimapLayout.SURFACE_SCALE));
        assertEquals(94, MinimapLayout.forWindowHeight(720, MinimapLayout.SURFACE_SCALE).frameSize());
        assertEquals(1.0, MinimapLayout.forWindowHeight(1057, MinimapLayout.SURFACE_SCALE).pixelsPerBlock(), EPS);
    }

    @Test
    void mapCentreAlwaysLandsOnAWholePixel() {
        for (int height = 1; height <= 4400; height++) {
            MinimapLayout layout = MinimapLayout.forWindowHeight(height, MinimapLayout.SURFACE_SCALE);
            double centrePixels = layout.halfMap() * layout.unitPixels();
            assertEquals(Math.rint(centrePixels), centrePixels, EPS, "height " + height);
        }
    }

    @Test
    void facingDirectionPointsUp() {
        for (float yaw = -360f; yaw <= 360f; yaw += 7.5f) {
            double rad = Math.toRadians(yaw);
            double[] up = MinimapLayout.rotate(-Math.sin(rad), Math.cos(rad), MinimapLayout.mapRotation(yaw));
            assertArrayEquals(new double[]{0.0, -1.0}, up, EPS, "yaw " + yaw);
        }
    }

    @Test
    void facingNorthKeepsTheMapUpright() {
        assertArrayEquals(new double[]{3.0, 4.0}, MinimapLayout.rotate(3.0, 4.0, MinimapLayout.mapRotation(180f)), EPS);
    }

    @Test
    void compassLettersSlideAlongTheMapEdge() {
        double limit = MinimapLayout.forWindowHeight(720, MinimapLayout.SURFACE_SCALE).compassLimit();
        double rotation = MinimapLayout.mapRotation(215f);
        double[] n = MinimapLayout.rotate(0.0, -1.0, rotation);
        double[] north = MinimapLayout.projectToSquare(n[0], n[1], limit);
        // Turning right by 35 degrees moves N left along the top edge.
        assertEquals(-limit, north[1], EPS);
        assertEquals(-limit * Math.tan(Math.toRadians(35.0)), north[0], EPS);
    }

    @Test
    void farMarkersStopAtTheFrameInTheirOwnDirection() {
        assertArrayEquals(new double[]{10.0, -5.0}, MinimapLayout.clampToSquare(10.0, -5.0, 46.0), EPS);
        double[] far = MinimapLayout.clampToSquare(920.0, -460.0, 46.0);
        assertArrayEquals(new double[]{46.0, -23.0}, far, EPS);
    }

    @Test
    void viewRadiusReachesTheMapCorners() {
        MinimapLayout layout = MinimapLayout.forWindowHeight(1057, MinimapLayout.SURFACE_SCALE);
        double corner = Math.hypot(layout.halfMap(), layout.halfMap()) / layout.unitsPerBlock();
        assertTrue(layout.viewRadiusBlocks() >= corner);
        assertTrue(layout.viewRadiusBlocks() < corner + 1.0);
    }
}
