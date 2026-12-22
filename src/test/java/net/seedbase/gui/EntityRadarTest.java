package net.seedbase.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntityRadarTest {
    /** Shades measured with cows placed at known heights around the player. */
    @Test
    void dotsDarkenBelowThePlayer() {
        assertEquals(1.0f, EntityRadar.brightness(0.0));
        assertEquals(1.0f, EntityRadar.brightness(20.0));
        assertEquals(1.0f, EntityRadar.brightness(-4.0));
        assertEquals(0.75f, EntityRadar.brightness(-5.0), 0.01f);
        assertEquals(0.58f, EntityRadar.brightness(-10.0), 0.01f);
        assertEquals(0.31f, EntityRadar.brightness(-18.0), 0.01f);
        assertEquals(0.25f, EntityRadar.brightness(-20.0), 0.01f);
    }

    @Test
    void entitiesOutOfReachAreHidden() {
        assertEquals(0.0f, EntityRadar.brightness(20.1));
        assertEquals(0.0f, EntityRadar.brightness(-20.1));
    }

    @Test
    void dotIsAnOutlinedDiamond() {
        int middle = EntityRadar.DOT_SIZE / 2;
        assertEquals(0xFFFFFF55, EntityRadar.dotPixel(middle, middle, EntityRadar.MOB));
        assertEquals(0xFFBFBF40, EntityRadar.dotPixel(middle + 2, middle, EntityRadar.MOB));
        assertEquals(0xFF404015, EntityRadar.dotPixel(middle, middle - 4, EntityRadar.MOB));
        assertEquals(0, EntityRadar.dotPixel(0, 0, EntityRadar.MOB));
        for (int y = 0; y < EntityRadar.DOT_SIZE; y++) {
            for (int x = 0; x < EntityRadar.DOT_SIZE; x++) {
                int mirrored = EntityRadar.dotPixel(EntityRadar.DOT_SIZE - 1 - x, EntityRadar.DOT_SIZE - 1 - y, EntityRadar.ITEM);
                assertEquals(mirrored, EntityRadar.dotPixel(x, y, EntityRadar.ITEM));
            }
        }
    }
}
