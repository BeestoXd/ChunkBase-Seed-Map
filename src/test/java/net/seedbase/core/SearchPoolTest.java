package net.seedbase.core;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchPoolTest {
    private static final long SEED = -1957703069225567757L;

    @TempDir
    Path dir;

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void parallelWorkStaysOnAFewLowPriorityThreads() {
        Set<Thread> used = ConcurrentHashMap.newKeySet();
        int sum = SearchPool.run(() -> IntStream.range(0, 2_000).parallel().map(i -> {
            used.add(Thread.currentThread());
            return SearchPool.run(() -> 1);
        }).sum());
        assertEquals(2_000, sum);
        assertTrue(used.size() <= SearchPool.THREADS, used.size() + " threads");
        for (Thread thread : used) {
            assertTrue(thread.getName().startsWith("SeedBase-Search"), thread.getName());
            assertEquals(Thread.MIN_PRIORITY, thread.getPriority());
        }
    }

    @Test
    void aCancelledDungeonSearchStopsAtOnce() {
        BiomeMapProvider.getInstance().ensureReady(SEED, StructureType.Dimension.OVERWORLD);
        long start = System.nanoTime();
        DungeonLocator.findDungeonsInRegion(SEED, 9_000, 9_000, 9_255, 9_255, () -> true);
        assertTrue(System.nanoTime() - start < 5_000_000_000L, "65,536 chunks would take the better part of an hour");
    }

    @Test
    void previewedWorldsLeaveNoFiles() throws IOException {
        StructureDiskCache cache = new StructureDiskCache(dir);
        try {
            StructureDiskCache.keepOffDisk(SEED);
            List<StructureCalculator.StructureLocation> found = search(cache, SEED);
            assertEquals(1, found.size());
            assertEquals(found, search(cache, SEED), "still remembered in memory");
            assertFalse(hasFiles());
            search(cache, SEED + 1);
            assertTrue(hasFiles(), "other worlds are saved as usual");
        } finally {
            StructureDiskCache.keepOffDisk(0L);
        }
    }

    private boolean hasFiles() throws IOException {
        try (var files = Files.walk(dir)) {
            return files.anyMatch(Files::isRegularFile);
        }
    }

    private static List<StructureCalculator.StructureLocation> search(StructureDiskCache cache, long seed) {
        return cache.getOrComputeSector(seed, StructureType.Dimension.OVERWORLD, 0, 0, 1L, List.of(StructureType.VILLAGE),
                (s, dimension, minX, minZ, maxX, maxZ, types, cancelled) ->
                        List.of(new StructureCalculator.StructureLocation(StructureType.VILLAGE, 40, 70, 40, 2, 2, null, null)),
                () -> false);
    }

    @Test
    void theEnginesComeBackAfterTheyWereReleased() {
        assertFalse(UndergroundStructureOverlay.engineRegistryAccess() == null);
        UndergroundStructureOverlay.release();
        assertFalse(UndergroundStructureOverlay.engineRegistryAccess() == null);
    }
}
