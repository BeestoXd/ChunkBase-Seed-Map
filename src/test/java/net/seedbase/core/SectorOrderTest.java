package net.seedbase.core;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectorOrderTest {
    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void wideQueriesVisitEverySectorOnceStartingAtTheCenter() {
        int minX = -30, minZ = 5, maxX = 21, maxZ = 30;
        int[] order = StructureCalculator.sectorsNearestCenterFirst(minX, minZ, maxX, maxZ);
        int spanX = maxX - minX + 1;
        int spanZ = maxZ - minZ + 1;
        assertEquals(spanX * spanZ, order.length);

        Set<Integer> seen = new HashSet<>();
        double midX = (spanX - 1) * 0.5;
        double midZ = (spanZ - 1) * 0.5;
        double lastDist = -1.0;
        for (int packed : order) {
            int dx = packed >>> 16;
            int dz = packed & 0xFFFF;
            assertTrue(dx < spanX && dz < spanZ);
            assertTrue(seen.add(packed), "sector visited twice");
            double dist = (dx - midX) * (dx - midX) + (dz - midZ) * (dz - midZ);
            assertTrue(dist >= lastDist, "sectors must go outwards from the center");
            lastDist = dist;
        }
    }

    @Test
    void largestCachedQueryStillPacksIntoSixteenBits() {
        int[] order = StructureCalculator.sectorsNearestCenterFirst(0, 0, 4095, 0);
        assertEquals(4096, order.length);
        Set<Integer> xs = new HashSet<>();
        for (int packed : order) {
            xs.add(packed >>> 16);
        }
        assertEquals(4096, xs.size());
    }
}
