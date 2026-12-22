package net.seedbase.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeTileStepTest {
    @Test
    void tilePixelsAreNeverSmallerThanScreenPixels() {
        assertEquals(1, BiomeTileManager.selectBlockStep(3.0));
        assertEquals(1, BiomeTileManager.selectBlockStep(1.0));
        assertEquals(2, BiomeTileManager.selectBlockStep(0.5));
        assertEquals(4, BiomeTileManager.selectBlockStep(0.3));
        for (double zoom = 8.0; zoom > 1.0 / 64.0; zoom /= 1.2) {
            double width = BiomeTileManager.selectBlockStep(zoom) * zoom;
            assertTrue(width >= 0.98, "tile pixels " + width + " wide at zoom " + zoom);
        }
    }

    @Test
    void theCoarsestTilesCoverTheWidestView() {
        assertEquals(128, BiomeTileManager.selectBlockStep(0.0001));
    }
}
