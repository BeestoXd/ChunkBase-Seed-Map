package net.seedbase.gui.map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapIconTest {
    @Test
    void everyIconFitsItsButton() {
        for (MapIcon icon : MapIcon.values()) {
            int filled = 0;
            for (int y = -1; y < 40; y++) {
                for (int x = -1; x < 40; x++) {
                    if (!icon.filled(x, y)) continue;
                    filled++;
                    assertTrue(x < MapIcon.SIZE - 1 && y < MapIcon.SIZE - 1, icon + " has no room for its shadow");
                }
            }
            assertTrue(filled > 0, icon + " is empty");
        }
    }

    @Test
    void theShadowFallsToTheLowerRight() {
        assertEquals(1, MapIcon.ZOOM_OUT.pixel(4, 7, 1, 2));
        assertEquals(2, MapIcon.ZOOM_OUT.pixel(5, 8, 1, 2));
        assertEquals(0, MapIcon.ZOOM_OUT.pixel(4, 8, 1, 2));
        assertEquals(0, MapIcon.ZOOM_OUT.pixel(3, 6, 1, 2));
    }
}
