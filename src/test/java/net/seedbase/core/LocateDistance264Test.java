package net.seedbase.core;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The distance printed by {@code /seedbase locate} far from spawn (issue #22). */
class LocateDistance264Test {

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void distanceDoesNotOverflowForFarCoordinates() {
        StructureCalculator.StructureLocation loc =
                new StructureCalculator.StructureLocation(StructureType.STRONGHOLD, 23290, -21, -385, 23290 >> 4, -385 >> 4);
        assertEquals(76711L, loc.horizontalDistanceTo(100_000, 0));

        StructureCalculator.StructureLocation edge =
                new StructureCalculator.StructureLocation(StructureType.VILLAGE, -29_999_984, 64, 29_999_984, 0, 0);
        assertEquals(Math.round(Math.hypot(59_999_968.0, 59_999_968.0)), edge.horizontalDistanceTo(29_999_984, -29_999_984));
    }

    @Test
    void locateStrongholdDistanceFromFarOrigin() {
        long seed = 12345L;
        int originX = 100_000;
        int originZ = 0;

        StructureCalculator.StructureLocation loc =
                StructureCalculator.findNearest(seed, StructureType.STRONGHOLD, originX, originZ, 8000);
        assertNotNull(loc);

        double dx = (double) loc.blockX() - originX;
        double dz = (double) loc.blockZ() - originZ;
        assertEquals(Math.round(Math.hypot(dx, dz)), loc.horizontalDistanceTo(originX, originZ));
    }
}
