package net.seedbase.gui;

import net.seedbase.gui.SurfaceShading.Ambience;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceShadingTest {
    private static final int GRASS = SurfaceShading.multiply(0x979797, 0x91BD59);

    private static int pixel(int rgb, Ambience ambience, float relief, float light) {
        SurfaceShading.Blend blend = new SurfaceShading.Blend();
        blend.reset();
        blend.add(rgb, 1.0f, ambience, relief, light);
        return blend.toArgb();
    }

    private static void assertNear(int expected, int actual, int tolerance) {
        for (int shift = 0; shift <= 16; shift += 8) {
            int difference = Math.abs((expected >> shift & 255) - (actual >> shift & 255));
            assertTrue(difference <= tolerance, () -> "expected #%06x, got #%06x".formatted(expected, actual & 0xFFFFFF));
        }
    }

    private static void assertRelief(int eighteenths, int north, int northWest) {
        assertEquals(eighteenths / 18.0f, SurfaceShading.relief(north, northWest), 1.0e-6f, north + "/" + northWest);
    }

    @Test
    void reliefIsLitFromTheNorth() {
        assertRelief(18, 0, 0);
        assertRelief(21, 1, 1);
        assertRelief(20, 2, 2);
        assertRelief(19, 6, 6);
        assertRelief(18, 7, 7);
        assertRelief(10, -1, 0);
        assertRelief(10, -20, -20);
    }

    @Test
    void sidewaysStepsDrawContourLinesInBothDirections() {
        int[] expected = {18, 15, 14, 13, 12, 12, 12, 11, 11};
        for (int side = 0; side < expected.length; side++) {
            assertRelief(expected[side], 0, side);
            assertRelief(expected[side], 0, -side);
        }
        assertRelief(19, 1, 0);
        assertRelief(19, 1, 2);
        assertRelief(16, 1, 3);
        assertRelief(18, 2, 0);
    }

    /** Colours measured on a plains hill at noon. */
    @Test
    void plainsGrassMatchesMeasuredColours() {
        assertNear(0x5B7A3C, pixel(GRASS, Ambience.OVERWORLD, SurfaceShading.FLAT, 1.0f), 4);
        assertNear(0x6B9047, pixel(GRASS, Ambience.OVERWORLD, SurfaceShading.relief(1, 1), 1.0f), 7);
        assertNear(0x4C6733, pixel(GRASS, Ambience.OVERWORLD, SurfaceShading.relief(0, 1), 1.0f), 4);
        assertNear(0x334624, pixel(GRASS, Ambience.OVERWORLD, SurfaceShading.relief(-1, -1), 1.0f), 4);
    }

    @Test
    void nightIsDarkButTorchesStayBright() {
        float day = SurfaceShading.brightness(Ambience.OVERWORLD, 0, 15, SurfaceShading.daylight(1.0f));
        float night = SurfaceShading.brightness(Ambience.OVERWORLD, 0, 15, SurfaceShading.daylight(0.24f));
        float torch = SurfaceShading.brightness(Ambience.OVERWORLD, 14, 15, SurfaceShading.daylight(0.24f));
        assertEquals(1.0f, day, 1.0e-4f);
        assertEquals(0.375f, night, 0.01f);
        assertTrue(torch > 0.9f);
        assertEquals(1.0f, SurfaceShading.brightness(Ambience.END, 0, 0, 0.0f), 1.0e-4f);
    }

    /** Colours measured on Nether ground at light levels 0 and 10, and on open lava. */
    @Test
    void netherMatchesMeasuredColours() {
        int netherrack = 0x622626;
        float dark = SurfaceShading.brightness(Ambience.NETHER, 0, 0, 1.0f) * SurfaceShading.depth(40);
        assertNear(0x300F0F, pixel(netherrack, Ambience.NETHER, SurfaceShading.FLAT, dark), 2);
        assertEquals(0.79f, SurfaceShading.brightness(Ambience.NETHER, 10, 0, 1.0f), 0.01f);

        SurfaceShading.Blend blend = new SurfaceShading.Blend();
        blend.reset();
        blend.addGlowing(0xD9691B, SurfaceShading.lavaGlow(SurfaceShading.FLAT));
        assertNear(0xFF8D22, blend.toArgb(), 3);
        blend.reset();
        blend.addGlowing(0xD9691B, SurfaceShading.lavaGlow(SurfaceShading.relief(-1, -1)));
        assertNear(0xFE7A1E, blend.toArgb(), 3);
    }

    @Test
    void depthOnlyDarkensBelowSeaLevel() {
        assertEquals(1.0f, SurfaceShading.depth(63));
        assertEquals(1.0f, SurfaceShading.depth(200));
        assertEquals(62.0f / 63.0f, SurfaceShading.depth(62), 1.0e-6f);
        assertEquals(0.9f, SurfaceShading.depth(-60));
    }

    /** Colours measured on a sandy river bed one and five blocks below the surface. */
    @Test
    void waterLetsShallowGroundThrough() {
        assertNear(0x5E76A3, riverBed(1), 5);
        assertNear(0x506897, riverBed(5), 5);
    }

    private static int riverBed(int waterDepth) {
        SurfaceShading.Blend blend = new SurfaceShading.Blend();
        int water = SurfaceShading.multiply(0xB3B3B3, 0x3F76E4);
        blend.reset();
        blend.add(water, 0.706f, Ambience.OVERWORLD, SurfaceShading.FLAT, SurfaceShading.FLUID_BRIGHTNESS);
        blend.add(0xDBCFA3, 1.0f, Ambience.OVERWORLD, SurfaceShading.FLAT,
                SurfaceShading.brightness(Ambience.OVERWORLD, 0, 15 - waterDepth, 1.0f));
        return blend.toArgb();
    }

    @Test
    void nothingShowsBelowAnOpaqueLayer() {
        SurfaceShading.Blend blend = new SurfaceShading.Blend();
        blend.reset();
        blend.add(0x808080, 1.0f, Ambience.END, SurfaceShading.FLAT, 1.0f);
        int before = blend.toArgb();
        blend.add(0xFFFFFF, 1.0f, Ambience.END, SurfaceShading.relief(1, 1), 1.0f);
        assertEquals(before, blend.toArgb());
    }
}
