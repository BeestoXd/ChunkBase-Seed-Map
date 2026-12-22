package net.seedbase.core;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;
import net.seedbase.SeedBaseMod;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Persistent disk-backed structure cache partitioned into 64x64-chunk (1024x1024-block) sector
 * files under {@code config/seedbase/cache/<dimension>/<seed>/s.<sx>.<sz>.bin}, with 64-bit
 * sub-cell masks tracking 8x8-chunk coverage per {@link StructureType}.
 */
public final class StructureDiskCache {
    public static final int REGION_SHIFT = 3;
    public static final int REGION_SIZE = 1 << REGION_SHIFT; // 8 chunks (sub-cell)
    public static final int SECTOR_SHIFT = 6;
    public static final int SECTOR_SIZE = 1 << SECTOR_SHIFT; // 64 chunks (8x8 sub-cells)
    public static final long ALL_CELLS_MASK = -1L;

    private static final String AUX_TEMPLE_GAPPLE_ID = "golden_apple_temple";
    private static final int FILE_MAGIC = 0x53424344; // "SBCD"
    private static final int FILE_VERSION = 2;
    private static final int MAX_HOT_SECTORS = 1024;
    private static final int LOCK_STRIPES = 64;
    private static final int MAX_PALETTE_ENTRIES = 65536;
    private static final int MAX_SECTIONS_PER_FILE = 512;
    private static final int MAX_LOCATIONS_PER_SECTION = 65536;
    private static final long UNKNOWN_RECORD_BYTES = 22L;

    private static final AtomicLong TMP_SEQ = new AtomicLong();
    private static volatile StructureDiskCache testInstance;

    private static final class InstanceHolder {
        private static final StructureDiskCache INSTANCE = new StructureDiskCache(resolveDefaultRootDir());
    }

    /** Callback used to compute missing cacheable structure types for a chunk box. */
    @FunctionalInterface
    public interface RegionBatchComputer {
        List<StructureCalculator.StructureLocation> compute(
                long worldSeed,
                StructureType.Dimension dimension,
                int minChunkX,
                int minChunkZ,
                int maxChunkX,
                int maxChunkZ,
                List<StructureType> missingTypes
        );
    }

    /** Cancellable callback used to compute missing cacheable structure types for a chunk box. */
    @FunctionalInterface
    public interface CancellableBatchComputer {
        List<StructureCalculator.StructureLocation> compute(
                long worldSeed,
                StructureType.Dimension dimension,
                int minChunkX,
                int minChunkZ,
                int maxChunkX,
                int maxChunkZ,
                List<StructureType> missingTypes,
                BooleanSupplier cancelled
        );
    }

    /** Cancellable callback used to compute Desert Temple Golden Apples for zoomed-out views. */
    @FunctionalInterface
    public interface TempleGappleComputer {
        List<StructureCalculator.StructureLocation> compute(
                long worldSeed,
                int minChunkX,
                int minChunkZ,
                int maxChunkX,
                int maxChunkZ,
                BooleanSupplier cancelled
        );
    }

    public record CacheStats(long hotHits, long diskReads, long diskWrites, long regionComputes, int hotRegionCount) {}

    /** Disk-usage and scanned-structure summary for one cached world seed across all dimensions. */
    public record ScannedSeedEntry(
            long seed,
            long totalBytes,
            int regionFileCount,
            Map<StructureType.Dimension, Integer> regionsByDimension,
            Map<StructureType.Dimension, Integer> structuresByDimension,
            Map<StructureType, Integer> structureCounts,
            int totalStructures,
            long lastModifiedMillis
    ) {}

    public record DeleteResult(boolean deleted, int filesRemoved, long bytesFreed, String errorMessage) {}

    private record SectorKey(long seed, StructureType.Dimension dimension, int sectorX, int sectorZ) {}

    private record TypeBucket(int version, long coveredMask, List<StructureCalculator.StructureLocation> locations) {}

    private static final class SectorData {
        private final EnumMap<StructureType, TypeBucket> buckets;
        private final TypeBucket templeGapples;

        private SectorData(EnumMap<StructureType, TypeBucket> buckets, TypeBucket templeGapples) {
            this.buckets = buckets;
            this.templeGapples = templeGapples;
        }

        private static SectorData empty() {
            return new SectorData(new EnumMap<>(StructureType.class), null);
        }

        private long validMask(StructureType type) {
            TypeBucket b = buckets.get(type);
            if (b == null || b.version() != getLocatorVersion(type)) {
                return 0L;
            }
            return b.coveredMask();
        }

        private boolean hasAllValid(List<StructureType> types, long neededMask) {
            for (int i = 0; i < types.size(); i++) {
                if ((validMask(types.get(i)) & neededMask) != neededMask) {
                    return false;
                }
            }
            return true;
        }

        private long validTempleGappleMask() {
            if (templeGapples == null || templeGapples.version() != getLocatorVersion(StructureType.GOLDEN_APPLE)) {
                return 0L;
            }
            return templeGapples.coveredMask();
        }

        private void collectMatching(List<StructureType> types, List<StructureCalculator.StructureLocation> out) {
            for (int i = 0; i < types.size(); i++) {
                TypeBucket b = buckets.get(types.get(i));
                if (b != null && !b.locations().isEmpty()) {
                    out.addAll(b.locations());
                }
            }
        }
    }

    private static volatile long offDiskSeed = 0L;

    private final Path rootDir;
    private final Object hotLock = new Object();
    private final Object[] regionLocks = new Object[LOCK_STRIPES];
    private final Set<Path> cleanedLegacyDirs = ConcurrentHashMap.newKeySet();
    private final Map<SectorKey, SectorData> hotSectors = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<SectorKey, SectorData> eldest) {
            return size() > MAX_HOT_SECTORS;
        }
    };

    private final AtomicLong hotHits = new AtomicLong();
    private final AtomicLong diskReads = new AtomicLong();
    private final AtomicLong diskWrites = new AtomicLong();
    private final AtomicLong regionComputes = new AtomicLong();

    StructureDiskCache(Path rootDir) {
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir");
        for (int i = 0; i < LOCK_STRIPES; i++) {
            regionLocks[i] = new Object();
        }
    }

    public static StructureDiskCache getInstance() {
        StructureDiskCache override = testInstance;
        return override != null ? override : InstanceHolder.INSTANCE;
    }

    static void setTestInstance(StructureDiskCache instance) {
        testInstance = instance;
    }

    private static Path resolveDefaultRootDir() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve("seedbase").resolve("cache");
        } catch (Throwable ignored) {
            return Path.of("config", "seedbase", "cache");
        }
    }

    public static int chunkToRegionCoord(int chunkCoord) {
        return chunkCoord >> REGION_SHIFT;
    }

    public static int chunkToSectorCoord(int chunkCoord) {
        return chunkCoord >> SECTOR_SHIFT;
    }

    public static long computeCellRectMask(int loCellX, int hiCellX, int loCellZ, int hiCellZ) {
        if (loCellX <= 0 && hiCellX >= 7 && loCellZ <= 0 && hiCellZ >= 7) {
            return ALL_CELLS_MASK;
        }
        int x0 = Math.max(0, loCellX);
        int x1 = Math.min(7, hiCellX);
        int z0 = Math.max(0, loCellZ);
        int z1 = Math.min(7, hiCellZ);
        if (x0 > x1 || z0 > z1) {
            return 0L;
        }
        long zRowMask = ((1L << (z1 - z0 + 1)) - 1L) << z0;
        long mask = 0L;
        for (int lx = x0; lx <= x1; lx++) {
            mask |= (zRowMask << (lx << 3));
        }
        return mask;
    }

    private static long cellBitForChunk(int chunkX, int chunkZ, int sectorMinChunkX, int sectorMinChunkZ) {
        int lx = (chunkX - sectorMinChunkX) >> REGION_SHIFT;
        int lz = (chunkZ - sectorMinChunkZ) >> REGION_SHIFT;
        if (lx < 0 || lx > 7 || lz < 0 || lz > 7) {
            return 0L;
        }
        return 1L << ((lx << 3) | lz);
    }

    /** Seeds being probed by the seed finder: computed in memory only, never read from or written to disk. */
    private static final java.util.Set<Long> TRANSIENT_SEEDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public static void beginTransient(long worldSeed) {
        TRANSIENT_SEEDS.add(worldSeed);
    }

    public static void endTransient(long worldSeed) {
        TRANSIENT_SEEDS.remove(worldSeed);
    }

    public static boolean isTransient(long worldSeed) {
        return !TRANSIENT_SEEDS.isEmpty() && TRANSIENT_SEEDS.contains(worldSeed);
    }

    public static boolean isCacheable(StructureType type) {
        return type != null && type != StructureType.BIOME && type != StructureType.SLIME_CHUNK;
    }

    public static int getLocatorVersion(StructureType type) {
        if (type == null) {
            return 1;
        }
        return switch (type) {
            case GOLDEN_APPLE -> 5;
            // OCEAN_RUIN 4, IGLOO 3, FOSSIL 3, LAVA_POOL 3: names carry the kind (#66).
            case END_CITY, CAVE, DUNGEON, OCEAN_RUIN -> 4;
            // VILLAGE 3: abandoned villages are named "Zombie ... Village" (#64).
            case END_GATEWAY, RAVINE, IRON_VEIN, COPPER_VEIN, AMETHYST_GEODE, VILLAGE, IGLOO, FOSSIL, LAVA_POOL -> 3;
            default -> 2;
        };
    }

    /**
     * Resolves all cacheable {@code types} for a single 8x8-chunk sub-region, delegating to the
     * enclosing 64x64-chunk sector file while computing only that 8x8 sub-cell if missing.
     */
    public List<StructureCalculator.StructureLocation> getOrComputeRegion(
            long worldSeed,
            StructureType.Dimension dimension,
            int regionX,
            int regionZ,
            List<StructureType> cacheableTypes,
            RegionBatchComputer computer
    ) {
        int sectorX = regionX >> 3;
        int sectorZ = regionZ >> 3;
        int lx = regionX & 7;
        int lz = regionZ & 7;
        long cellMask = 1L << ((lx << 3) | lz);
        List<StructureCalculator.StructureLocation> sectorLocs = getOrComputeSector(
                worldSeed,
                dimension,
                sectorX,
                sectorZ,
                cellMask,
                cacheableTypes,
                (seed, dim, minCX, minCZ, maxCX, maxCZ, missing, cancelled) ->
                        computer.compute(seed, dim, minCX, minCZ, maxCX, maxCZ, missing),
                () -> false
        );
        int minCX = regionX << REGION_SHIFT;
        int maxCX = minCX + REGION_SIZE - 1;
        int minCZ = regionZ << REGION_SHIFT;
        int maxCZ = minCZ + REGION_SIZE - 1;
        List<StructureCalculator.StructureLocation> filtered = new ArrayList<>();
        for (int i = 0; i < sectorLocs.size(); i++) {
            StructureCalculator.StructureLocation loc = sectorLocs.get(i);
            if (loc.chunkX() >= minCX && loc.chunkX() <= maxCX && loc.chunkZ() >= minCZ && loc.chunkZ() <= maxCZ) {
                filtered.add(loc);
            }
        }
        return filtered;
    }

    /**
     * Resolves all cacheable {@code cacheableTypes} across the requested 8x8-chunk sub-cells
     * ({@code neededMask}) of a 64x64-chunk sector, loading from hot RAM or disk and persisting
     * any newly computed sub-cells atomically. Never writes partial results if {@code cancelled}.
     */
    public List<StructureCalculator.StructureLocation> getOrComputeSector(
            long worldSeed,
            StructureType.Dimension dimension,
            int sectorX,
            int sectorZ,
            long neededMask,
            List<StructureType> cacheableTypes,
            CancellableBatchComputer computer,
            BooleanSupplier cancelled
    ) {
        if (cacheableTypes.isEmpty() || neededMask == 0L || cancelled.getAsBoolean()) {
            return List.of();
        }

        SectorKey key = new SectorKey(worldSeed, dimension, sectorX, sectorZ);
        synchronized (hotLock) {
            SectorData cached = hotSectors.get(key);
            if (cached != null && cached.hasAllValid(cacheableTypes, neededMask)) {
                hotHits.incrementAndGet();
                List<StructureCalculator.StructureLocation> out = new ArrayList<>();
                cached.collectMatching(cacheableTypes, out);
                return out;
            }
        }

        Object lock = regionLocks[(key.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPES];
        synchronized (lock) {
            if (cancelled.getAsBoolean()) {
                return List.of();
            }
            SectorData current;
            boolean loadedFromDisk = false;
            synchronized (hotLock) {
                current = hotSectors.get(key);
            }
            if (current != null && current.hasAllValid(cacheableTypes, neededMask)) {
                hotHits.incrementAndGet();
                List<StructureCalculator.StructureLocation> out = new ArrayList<>();
                current.collectMatching(cacheableTypes, out);
                return out;
            }

            Path file = getSectorFile(key);
            if (current == null) {
                current = readSectorFile(file, sectorX, sectorZ);
                if (current != null) {
                    loadedFromDisk = true;
                    diskReads.incrementAndGet();
                } else {
                    current = SectorData.empty();
                }
            }

            Map<Long, List<StructureType>> byMissingMask = null;
            for (int i = 0; i < cacheableTypes.size(); i++) {
                StructureType type = cacheableTypes.get(i);
                long missing = neededMask & ~current.validMask(type);
                if (missing != 0L) {
                    if (byMissingMask == null) {
                        byMissingMask = new LinkedHashMap<>(4);
                    }
                    byMissingMask.computeIfAbsent(missing, ignored -> new ArrayList<>(cacheableTypes.size())).add(type);
                }
            }

            boolean modified = false;
            int sectorMinCX = sectorX << SECTOR_SHIFT;
            int sectorMinCZ = sectorZ << SECTOR_SHIFT;

            if (byMissingMask != null) {
                for (Map.Entry<Long, List<StructureType>> entry : byMissingMask.entrySet()) {
                    if (cancelled.getAsBoolean()) {
                        return List.of();
                    }
                    long missingMask = entry.getKey();
                    List<StructureType> batchTypes = entry.getValue();

                    int loX = 7, hiX = 0, loZ = 7, hiZ = 0;
                    for (int bit = 0; bit < 64; bit++) {
                        if ((missingMask & (1L << bit)) != 0L) {
                            int lx = bit >>> 3;
                            int lz = bit & 7;
                            if (lx < loX) loX = lx;
                            if (lx > hiX) hiX = lx;
                            if (lz < loZ) loZ = lz;
                            if (lz > hiZ) hiZ = lz;
                        }
                    }

                    long boxMask = computeCellRectMask(loX, hiX, loZ, hiZ);
                    int boxMinCX = sectorMinCX + (loX << REGION_SHIFT);
                    int boxMaxCX = sectorMinCX + (hiX << REGION_SHIFT) + REGION_SIZE - 1;
                    int boxMinCZ = sectorMinCZ + (loZ << REGION_SHIFT);
                    int boxMaxCZ = sectorMinCZ + (hiZ << REGION_SHIFT) + REGION_SIZE - 1;

                    List<StructureCalculator.StructureLocation> computed = computer.compute(
                            worldSeed, dimension, boxMinCX, boxMinCZ, boxMaxCX, boxMaxCZ, batchTypes, cancelled
                    );
                    if (cancelled.getAsBoolean()) {
                        return List.of();
                    }

                    regionComputes.incrementAndGet();
                    current = mergeSectorTypes(current, batchTypes, boxMask, computed, sectorMinCX, sectorMinCZ);
                    modified = true;
                }
            }

            if (modified) {
                cleanLegacyRegionFilesOnce(file.getParent());
                writeSectorFileAtomic(key, file, current, sectorMinCX, sectorMinCZ);
                diskWrites.incrementAndGet();
            }

            if (loadedFromDisk || modified) {
                synchronized (hotLock) {
                    hotSectors.put(key, current);
                }
            }

            List<StructureCalculator.StructureLocation> out = new ArrayList<>();
            current.collectMatching(cacheableTypes, out);
            return out;
        }
    }

    /**
     * Resolves and persists Desert Temple Golden Apples for a 64x64-chunk sector so zoomed-out
     * Overworld Golden Apple scans load from disk without marking Dungeon Golden Apples as scanned.
     */
    public List<StructureCalculator.StructureLocation> getOrComputeTempleGoldenApplesInSector(
            long worldSeed,
            int sectorX,
            int sectorZ,
            long neededMask,
            TempleGappleComputer computer,
            BooleanSupplier cancelled
    ) {
        if (worldSeed == 0L || neededMask == 0L || cancelled.getAsBoolean()) {
            return List.of();
        }

        SectorKey key = new SectorKey(worldSeed, StructureType.Dimension.OVERWORLD, sectorX, sectorZ);
        synchronized (hotLock) {
            SectorData cached = hotSectors.get(key);
            if (cached != null && (cached.validTempleGappleMask() & neededMask) == neededMask) {
                hotHits.incrementAndGet();
                return cached.templeGapples != null ? cached.templeGapples.locations() : List.of();
            }
        }

        Object lock = regionLocks[(key.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPES];
        synchronized (lock) {
            if (cancelled.getAsBoolean()) {
                return List.of();
            }
            SectorData current;
            boolean loadedFromDisk = false;
            synchronized (hotLock) {
                current = hotSectors.get(key);
            }
            if (current != null && (current.validTempleGappleMask() & neededMask) == neededMask) {
                hotHits.incrementAndGet();
                return current.templeGapples != null ? current.templeGapples.locations() : List.of();
            }

            Path file = getSectorFile(key);
            if (current == null) {
                current = readSectorFile(file, sectorX, sectorZ);
                if (current != null) {
                    loadedFromDisk = true;
                    diskReads.incrementAndGet();
                } else {
                    current = SectorData.empty();
                }
            }

            long haveMask = current.validTempleGappleMask();
            long missingMask = neededMask & ~haveMask;
            int sectorMinCX = sectorX << SECTOR_SHIFT;
            int sectorMinCZ = sectorZ << SECTOR_SHIFT;

            if (missingMask != 0L) {
                int loX = 7, hiX = 0, loZ = 7, hiZ = 0;
                for (int bit = 0; bit < 64; bit++) {
                    if ((missingMask & (1L << bit)) != 0L) {
                        int lx = bit >>> 3;
                        int lz = bit & 7;
                        if (lx < loX) loX = lx;
                        if (lx > hiX) hiX = lx;
                        if (lz < loZ) loZ = lz;
                        if (lz > hiZ) hiZ = lz;
                    }
                }
                long boxMask = computeCellRectMask(loX, hiX, loZ, hiZ);
                int boxMinCX = sectorMinCX + (loX << REGION_SHIFT);
                int boxMaxCX = sectorMinCX + (hiX << REGION_SHIFT) + REGION_SIZE - 1;
                int boxMinCZ = sectorMinCZ + (loZ << REGION_SHIFT);
                int boxMaxCZ = sectorMinCZ + (hiZ << REGION_SHIFT) + REGION_SIZE - 1;

                List<StructureCalculator.StructureLocation> computed = computer.compute(
                        worldSeed, boxMinCX, boxMinCZ, boxMaxCX, boxMaxCZ, cancelled
                );
                if (cancelled.getAsBoolean()) {
                    return List.of();
                }

                regionComputes.incrementAndGet();
                current = mergeTempleGapples(current, boxMask, computed, sectorMinCX, sectorMinCZ);
                cleanLegacyRegionFilesOnce(file.getParent());
                writeSectorFileAtomic(key, file, current, sectorMinCX, sectorMinCZ);
                diskWrites.incrementAndGet();
            }

            if (loadedFromDisk || missingMask != 0L) {
                synchronized (hotLock) {
                    hotSectors.put(key, current);
                }
            }

            return current.templeGapples != null ? current.templeGapples.locations() : List.of();
        }
    }

    /** Drops in-memory hot sectors without touching sector files on disk. */
    public void clearHotMemoryCache() {
        synchronized (hotLock) {
            hotSectors.clear();
        }
    }

    public int getHotRegionCount() {
        synchronized (hotLock) {
            return hotSectors.size();
        }
    }

    public CacheStats getStats() {
        return new CacheStats(
                hotHits.get(),
                diskReads.get(),
                diskWrites.get(),
                regionComputes.get(),
                getHotRegionCount()
        );
    }

    /**
     * Collects already-cached locations for {@code type} within the given chunk bounds from hot RAM
     * and existing sector files on disk without computing any uncached sectors.
     */
    public List<StructureCalculator.StructureLocation> findCachedLocationsInBounds(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            StructureType type
    ) {
        if (worldSeed == 0L || dimension == null || !isCacheable(type)
                || minChunkX > maxChunkX || minChunkZ > maxChunkZ) {
            return List.of();
        }

        int minSecX = chunkToSectorCoord(minChunkX);
        int maxSecX = chunkToSectorCoord(maxChunkX);
        int minSecZ = chunkToSectorCoord(minChunkZ);
        int maxSecZ = chunkToSectorCoord(maxChunkZ);

        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        Set<Long> visitedSectors = new HashSet<>();

        synchronized (hotLock) {
            for (Map.Entry<SectorKey, SectorData> entry : hotSectors.entrySet()) {
                SectorKey k = entry.getKey();
                if (k.seed() != worldSeed || k.dimension() != dimension) continue;
                if (k.sectorX() < minSecX || k.sectorX() > maxSecX
                        || k.sectorZ() < minSecZ || k.sectorZ() > maxSecZ) {
                    continue;
                }
                SectorData data = entry.getValue();
                if (data != null && data.validMask(type) != 0L) {
                    visitedSectors.add(((long) k.sectorX() << 32) | (k.sectorZ() & 0xFFFFFFFFL));
                    TypeBucket bucket = data.buckets.get(type);
                    if (bucket != null) {
                        for (StructureCalculator.StructureLocation loc : bucket.locations()) {
                            if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                                    && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                                results.add(loc);
                            }
                        }
                    }
                }
            }
        }

        Path seedDir = rootDir.resolve(dimension.name().toLowerCase(Locale.ROOT)).resolve(Long.toString(worldSeed));
        if (!Files.isDirectory(seedDir)) {
            return results;
        }

        List<Path> files;
        try (var stream = Files.list(seedDir)) {
            files = stream.toList();
        } catch (IOException ignored) {
            return results;
        }

        for (int i = 0; i < files.size(); i++) {
            Path p = files.get(i);
            int[] coords = parseSectorFileName(p.getFileName() != null ? p.getFileName().toString() : "");
            if (coords == null) continue;
            int sx = coords[0];
            int sz = coords[1];
            if (sx < minSecX || sx > maxSecX || sz < minSecZ || sz > maxSecZ) {
                continue;
            }
            long packedSec = ((long) sx << 32) | (sz & 0xFFFFFFFFL);
            if (!visitedSectors.add(packedSec)) {
                continue;
            }

            SectorData data = readSectorFile(p, sx, sz);
            if (data != null && data.validMask(type) != 0L) {
                TypeBucket bucket = data.buckets.get(type);
                if (bucket != null) {
                    for (StructureCalculator.StructureLocation loc : bucket.locations()) {
                        if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                                && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                            results.add(loc);
                        }
                    }
                }
            }
        }
        return results;
    }

    public void resetStats() {
        hotHits.set(0L);
        diskReads.set(0L);
        diskWrites.set(0L);
        regionComputes.set(0L);
    }

    public Path getRootDir() {
        return rootDir;
    }

    public Path getRegionFilePath(long worldSeed, StructureType.Dimension dimension, int regionX, int regionZ) {
        return getSectorFile(new SectorKey(worldSeed, dimension, regionX >> 3, regionZ >> 3));
    }

    /**
     * Scans {@link #rootDir} across Overworld, Nether, and The End, returning one summary entry
     * per seed with disk size, sector counts per dimension, and discovered structure counts.
     */
    public List<ScannedSeedEntry> listScannedSeeds() throws IOException {
        if (!Files.exists(rootDir)) {
            return List.of();
        }
        if (!Files.isDirectory(rootDir)) {
            throw new IOException("Cache root is not a directory: " + rootDir);
        }

        final class Accumulator {
            long totalBytes;
            int totalRegions;
            int totalStructures;
            long newestModifiedMs;
            final EnumMap<StructureType.Dimension, Integer> regionsPerDim = new EnumMap<>(StructureType.Dimension.class);
            final EnumMap<StructureType.Dimension, Integer> structuresPerDim = new EnumMap<>(StructureType.Dimension.class);
            final EnumMap<StructureType, Integer> structureCounts = new EnumMap<>(StructureType.class);
        }

        Map<Long, Accumulator> bySeed = new HashMap<>();
        for (StructureType.Dimension dim : StructureType.Dimension.values()) {
            Path dimDir = rootDir.resolve(dim.name().toLowerCase(Locale.ROOT));
            if (!Files.isDirectory(dimDir)) {
                continue;
            }
            try (var seedDirs = Files.list(dimDir)) {
                List<Path> candidates = seedDirs.toList();
                for (int i = 0; i < candidates.size(); i++) {
                    Path seedDir = candidates.get(i);
                    if (!Files.isDirectory(seedDir)) {
                        continue;
                    }
                    Path fileNamePath = seedDir.getFileName();
                    if (fileNamePath == null) {
                        continue;
                    }
                    long seed;
                    try {
                        seed = Long.parseLong(fileNamePath.toString());
                    } catch (NumberFormatException ignored) {
                        continue;
                    }

                    cleanLegacyRegionFilesOnce(seedDir);

                    long dimBytes = 0L;
                    int dimSectors = 0;
                    int dimStructures = 0;
                    long dimModifiedMs = 0L;
                    EnumMap<StructureType, Integer> dimTypeCounts = new EnumMap<>(StructureType.class);

                    try (var files = Files.list(seedDir)) {
                        List<Path> entries = files.toList();
                        for (int j = 0; j < entries.size(); j++) {
                            Path file = entries.get(j);
                            if (!Files.isRegularFile(file)) {
                                continue;
                            }
                            Path namePath = file.getFileName();
                            String fileName = namePath != null ? namePath.toString() : "";
                            int[] sectorCoords = parseSectorFileName(fileName);
                            if (sectorCoords == null) {
                                continue;
                            }
                            try {
                                dimBytes += Files.size(file);
                                dimSectors++;
                                long modified = Files.getLastModifiedTime(file).toMillis();
                                if (modified > dimModifiedMs) {
                                    dimModifiedMs = modified;
                                }
                                dimStructures += accumulateFileStructureCounts(file, dimTypeCounts);
                            } catch (java.nio.file.NoSuchFileException ignored) {
                            }
                        }
                    }

                    if (dimSectors > 0) {
                        Accumulator acc = bySeed.computeIfAbsent(seed, ignored -> new Accumulator());
                        acc.totalBytes += dimBytes;
                        acc.totalRegions += dimSectors;
                        acc.totalStructures += dimStructures;
                        acc.regionsPerDim.merge(dim, dimSectors, Integer::sum);
                        acc.structuresPerDim.merge(dim, dimStructures, Integer::sum);
                        for (Map.Entry<StructureType, Integer> te : dimTypeCounts.entrySet()) {
                            acc.structureCounts.merge(te.getKey(), te.getValue(), Integer::sum);
                        }
                        if (dimModifiedMs > acc.newestModifiedMs) {
                            acc.newestModifiedMs = dimModifiedMs;
                        }
                    }
                }
            }
        }

        if (bySeed.isEmpty()) {
            return List.of();
        }

        List<ScannedSeedEntry> result = new ArrayList<>(bySeed.size());
        for (Map.Entry<Long, Accumulator> entry : bySeed.entrySet()) {
            Accumulator acc = entry.getValue();
            result.add(new ScannedSeedEntry(
                    entry.getKey(),
                    acc.totalBytes,
                    acc.totalRegions,
                    Collections.unmodifiableMap(acc.regionsPerDim),
                    Collections.unmodifiableMap(acc.structuresPerDim),
                    Collections.unmodifiableMap(acc.structureCounts),
                    acc.totalStructures,
                    acc.newestModifiedMs
            ));
        }

        result.sort(Comparator
                .comparingLong(ScannedSeedEntry::lastModifiedMillis).reversed()
                .thenComparing(Comparator.comparingLong(ScannedSeedEntry::totalBytes).reversed())
                .thenComparingLong(ScannedSeedEntry::seed));
        return Collections.unmodifiableList(result);
    }

    private static int accumulateFileStructureCounts(Path file, EnumMap<StructureType, Integer> outCounts) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 4096))) {
            int magic = in.readInt();
            int formatVersion = in.readInt();
            if (magic != FILE_MAGIC || formatVersion != FILE_VERSION) {
                return 0;
            }
            int paletteCount = in.readInt();
            if (paletteCount < 0 || paletteCount > MAX_PALETTE_ENTRIES) {
                return 0;
            }
            for (int i = 0; i < paletteCount; i++) {
                in.readUTF();
            }
            int sectionCount = in.readInt();
            if (sectionCount < 0 || sectionCount > MAX_SECTIONS_PER_FILE) {
                return 0;
            }

            long fullGappleMask = 0L;
            int fullGappleCount = -1;
            long templeGappleMask = 0L;
            List<int[]> templeGappleRelChunks = null;
            int totalAdded = 0;

            for (int s = 0; s < sectionCount; s++) {
                String sectionId = in.readUTF();
                int locatorVersion = in.readInt();
                long coveredMask = in.readLong();
                int locCount = in.readInt();
                if (locCount < 0 || locCount > MAX_LOCATIONS_PER_SECTION) {
                    return totalAdded;
                }

                if (AUX_TEMPLE_GAPPLE_ID.equals(sectionId)) {
                    if (locatorVersion == getLocatorVersion(StructureType.GOLDEN_APPLE) && coveredMask != 0L) {
                        templeGappleMask = coveredMask;
                        if (locCount > 0) {
                            templeGappleRelChunks = new ArrayList<>(locCount);
                            for (int i = 0; i < locCount; i++) {
                                in.readInt();
                                in.readInt();
                                in.readInt();
                                int relCX = in.readUnsignedByte();
                                int relCZ = in.readUnsignedByte();
                                in.readInt();
                                in.readInt();
                                templeGappleRelChunks.add(new int[]{relCX, relCZ});
                            }
                            continue;
                        }
                    }
                    skipBytesExact(in, (long) locCount * UNKNOWN_RECORD_BYTES);
                    continue;
                }

                StructureType type = StructureType.fromId(sectionId);
                skipBytesExact(in, (long) locCount * UNKNOWN_RECORD_BYTES);
                if (type == null || !isCacheable(type) || locatorVersion != getLocatorVersion(type) || coveredMask == 0L) {
                    continue;
                }
                if (type == StructureType.GOLDEN_APPLE) {
                    fullGappleMask = coveredMask;
                    fullGappleCount = locCount;
                }
                outCounts.merge(type, locCount, Integer::sum);
                totalAdded += locCount;
            }

            if (templeGappleMask != 0L) {
                long extraMask = templeGappleMask & ~fullGappleMask;
                if (extraMask != 0L) {
                    int extraApples = 0;
                    if (templeGappleRelChunks != null) {
                        for (int i = 0; i < templeGappleRelChunks.size(); i++) {
                            int[] rc = templeGappleRelChunks.get(i);
                            int bit = ((rc[0] >> REGION_SHIFT) << 3) | (rc[1] >> REGION_SHIFT);
                            if ((extraMask & (1L << bit)) != 0L) {
                                extraApples++;
                            }
                        }
                    }
                    if (extraApples > 0 || fullGappleCount < 0) {
                        outCounts.merge(StructureType.GOLDEN_APPLE, extraApples, Integer::sum);
                        totalAdded += extraApples;
                    }
                }
            }
            return totalAdded;
        } catch (Exception ignored) {
            return 0;
        }
    }

    /**
     * Deletes all persisted disk cache files for {@code worldSeed} across every dimension
     * and clears matching hot in-memory entries.
     */
    public DeleteResult deleteSeedCache(long worldSeed) {
        DeleteResult result = deleteSeedUnderAllStripes(worldSeed, 0);
        if (result.deleted() && isActiveSeed(worldSeed)) {
            BiomeMapProvider.clearHotStructureCaches();
        }
        return result;
    }

    private static boolean isActiveSeed(long worldSeed) {
        if (worldSeed == BiomeMapProvider.getInstance().getActiveSeed()) {
            return true;
        }
        try {
            return worldSeed == SeedManager.getInstance().getActiveSeed();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private DeleteResult deleteSeedUnderAllStripes(long worldSeed, int stripeIndex) {
        if (stripeIndex < LOCK_STRIPES) {
            synchronized (regionLocks[stripeIndex]) {
                return deleteSeedUnderAllStripes(worldSeed, stripeIndex + 1);
            }
        }
        synchronized (hotLock) {
            hotSectors.keySet().removeIf(k -> k.seed() == worldSeed);
        }
        return deleteSeedDirectoriesOnDisk(worldSeed);
    }

    private DeleteResult deleteSeedDirectoriesOnDisk(long worldSeed) {
        String seedFolder = Long.toString(worldSeed);
        int filesRemoved = 0;
        long bytesFreed = 0L;

        try {
            for (StructureType.Dimension dim : StructureType.Dimension.values()) {
                Path seedDir = rootDir.resolve(dim.name().toLowerCase(Locale.ROOT)).resolve(seedFolder);
                cleanedLegacyDirs.remove(seedDir);
                if (!Files.exists(seedDir)) {
                    continue;
                }
                List<Path> toDelete;
                try (var walk = Files.walk(seedDir)) {
                    toDelete = walk.sorted(Comparator.reverseOrder()).toList();
                }
                for (int i = 0; i < toDelete.size(); i++) {
                    Path p = toDelete.get(i);
                    if (Files.isRegularFile(p)) {
                        long sz = Files.size(p);
                        if (Files.deleteIfExists(p)) {
                            filesRemoved++;
                            bytesFreed += sz;
                        }
                    } else {
                        Files.deleteIfExists(p);
                    }
                }
            }
            return new DeleteResult(true, filesRemoved, bytesFreed, null);
        } catch (IOException e) {
            SeedBaseMod.LOGGER.warn("[SeedBase] Failed to delete disk cache for seed {}: {}", worldSeed, e.getMessage());
            String err = (e.getMessage() != null && !e.getMessage().isBlank())
                    ? e.getMessage()
                    : e.getClass().getSimpleName();
            return new DeleteResult(false, filesRemoved, bytesFreed, err);
        }
    }

    public static String formatByteSize(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private Path getSectorFile(SectorKey key) {
        String dimFolder = key.dimension().name().toLowerCase(Locale.ROOT);
        String seedFolder = Long.toString(key.seed());
        String fileName = "s." + key.sectorX() + "." + key.sectorZ() + ".bin";
        return rootDir.resolve(dimFolder).resolve(seedFolder).resolve(fileName);
    }

    private static int[] parseSectorFileName(String name) {
        if (!name.startsWith("s.") || !name.endsWith(".bin")) {
            return null;
        }
        int firstDot = 1;
        int secondDot = name.indexOf('.', firstDot + 1);
        int thirdDot = name.indexOf('.', secondDot + 1);
        if (secondDot <= firstDot + 1 || thirdDot != name.length() - 4) {
            return null;
        }
        try {
            int sx = Integer.parseInt(name.substring(firstDot + 1, secondDot));
            int sz = Integer.parseInt(name.substring(secondDot + 1, thirdDot));
            return new int[]{sx, sz};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void cleanLegacyRegionFilesOnce(Path seedDir) {
        if (seedDir == null || !cleanedLegacyDirs.add(seedDir) || !Files.isDirectory(seedDir)) {
            return;
        }
        try (var stream = Files.list(seedDir)) {
            List<Path> list = stream.toList();
            for (int i = 0; i < list.size(); i++) {
                Path p = list.get(i);
                Path fn = p.getFileName();
                String name = fn != null ? fn.toString() : "";
                if (name.startsWith("r.") && name.endsWith(".bin")) {
                    deleteQuietly(p);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static SectorData mergeSectorTypes(
            SectorData base,
            List<StructureType> batchTypes,
            long boxMask,
            List<StructureCalculator.StructureLocation> computed,
            int sectorMinCX,
            int sectorMinCZ
    ) {
        EnumMap<StructureType, TypeBucket> merged = new EnumMap<>(StructureType.class);
        merged.putAll(base.buckets);

        EnumMap<StructureType, List<StructureCalculator.StructureLocation>> grouped = new EnumMap<>(StructureType.class);
        for (int i = 0; i < batchTypes.size(); i++) {
            StructureType type = batchTypes.get(i);
            List<StructureCalculator.StructureLocation> list = new ArrayList<>();
            long keepMask = base.validMask(type) & ~boxMask;
            if (keepMask != 0L) {
                TypeBucket old = base.buckets.get(type);
                if (old != null) {
                    for (StructureCalculator.StructureLocation loc : old.locations()) {
                        if ((cellBitForChunk(loc.chunkX(), loc.chunkZ(), sectorMinCX, sectorMinCZ) & keepMask) != 0L) {
                            list.add(loc);
                        }
                    }
                }
            }
            grouped.put(type, list);
        }

        if (computed != null) {
            int sectorMaxCX = sectorMinCX + SECTOR_SIZE - 1;
            int sectorMaxCZ = sectorMinCZ + SECTOR_SIZE - 1;
            for (int i = 0; i < computed.size(); i++) {
                StructureCalculator.StructureLocation loc = computed.get(i);
                if (loc == null) continue;
                List<StructureCalculator.StructureLocation> list = grouped.get(loc.type());
                if (list == null) continue;
                int cx = loc.chunkX();
                int cz = loc.chunkZ();
                if (cx >= sectorMinCX && cx <= sectorMaxCX && cz >= sectorMinCZ && cz <= sectorMaxCZ
                        && (cellBitForChunk(cx, cz, sectorMinCX, sectorMinCZ) & boxMask) != 0L) {
                    list.add(loc);
                }
            }
        }

        for (Map.Entry<StructureType, List<StructureCalculator.StructureLocation>> entry : grouped.entrySet()) {
            StructureType type = entry.getKey();
            List<StructureCalculator.StructureLocation> list = entry.getValue();
            List<StructureCalculator.StructureLocation> immutable = list.isEmpty()
                    ? List.of()
                    : Collections.unmodifiableList(list);
            long newMask = base.validMask(type) | boxMask;
            merged.put(type, new TypeBucket(getLocatorVersion(type), newMask, immutable));
        }

        return new SectorData(merged, base.templeGapples);
    }

    private static SectorData mergeTempleGapples(
            SectorData base,
            long boxMask,
            List<StructureCalculator.StructureLocation> computed,
            int sectorMinCX,
            int sectorMinCZ
    ) {
        List<StructureCalculator.StructureLocation> list = new ArrayList<>();
        long keepMask = base.validTempleGappleMask() & ~boxMask;
        if (keepMask != 0L && base.templeGapples != null) {
            for (StructureCalculator.StructureLocation loc : base.templeGapples.locations()) {
                if ((cellBitForChunk(loc.chunkX(), loc.chunkZ(), sectorMinCX, sectorMinCZ) & keepMask) != 0L) {
                    list.add(loc);
                }
            }
        }

        if (computed != null) {
            int sectorMaxCX = sectorMinCX + SECTOR_SIZE - 1;
            int sectorMaxCZ = sectorMinCZ + SECTOR_SIZE - 1;
            for (int i = 0; i < computed.size(); i++) {
                StructureCalculator.StructureLocation loc = computed.get(i);
                if (loc == null || loc.type() != StructureType.GOLDEN_APPLE) continue;
                int cx = loc.chunkX();
                int cz = loc.chunkZ();
                if (cx >= sectorMinCX && cx <= sectorMaxCX && cz >= sectorMinCZ && cz <= sectorMaxCZ
                        && (cellBitForChunk(cx, cz, sectorMinCX, sectorMinCZ) & boxMask) != 0L) {
                    list.add(loc);
                }
            }
        }

        List<StructureCalculator.StructureLocation> immutable = list.isEmpty()
                ? List.of()
                : Collections.unmodifiableList(list);
        long newMask = base.validTempleGappleMask() | boxMask;
        TypeBucket updated = new TypeBucket(getLocatorVersion(StructureType.GOLDEN_APPLE), newMask, immutable);
        return new SectorData(new EnumMap<>(base.buckets), updated);
    }

    private SectorData readSectorFile(Path file, int sectorX, int sectorZ) {
        if (!Files.exists(file)) {
            return null;
        }
        int minChunkX = sectorX << SECTOR_SHIFT;
        int minChunkZ = sectorZ << SECTOR_SHIFT;

        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 8192))) {
            int magic = in.readInt();
            int formatVersion = in.readInt();
            if (magic != FILE_MAGIC || formatVersion != FILE_VERSION) {
                deleteQuietly(file);
                return null;
            }

            int paletteCount = in.readInt();
            if (paletteCount < 0 || paletteCount > MAX_PALETTE_ENTRIES) {
                throw new IOException("Corrupt palette count: " + paletteCount);
            }
            String[] palette = new String[paletteCount];
            for (int i = 0; i < paletteCount; i++) {
                palette[i] = in.readUTF();
            }

            int sectionCount = in.readInt();
            if (sectionCount < 0 || sectionCount > MAX_SECTIONS_PER_FILE) {
                throw new IOException("Corrupt section count: " + sectionCount);
            }

            EnumMap<StructureType, TypeBucket> buckets = new EnumMap<>(StructureType.class);
            TypeBucket templeGapples = null;

            for (int s = 0; s < sectionCount; s++) {
                String sectionId = in.readUTF();
                int locatorVersion = in.readInt();
                long coveredMask = in.readLong();
                int locCount = in.readInt();
                if (locCount < 0 || locCount > MAX_LOCATIONS_PER_SECTION) {
                    throw new IOException("Corrupt location count for " + sectionId + ": " + locCount);
                }

                boolean isAuxTemple = AUX_TEMPLE_GAPPLE_ID.equals(sectionId);
                StructureType type = isAuxTemple ? StructureType.GOLDEN_APPLE : StructureType.fromId(sectionId);
                if (type == null || !isCacheable(type) || locatorVersion != getLocatorVersion(type) || coveredMask == 0L) {
                    skipBytesExact(in, (long) locCount * UNKNOWN_RECORD_BYTES);
                    continue;
                }

                List<StructureCalculator.StructureLocation> list = locCount == 0
                        ? List.of()
                        : new ArrayList<>(locCount);
                for (int i = 0; i < locCount; i++) {
                    int blockX = in.readInt();
                    int blockY = in.readInt();
                    int blockZ = in.readInt();
                    int relChunkX = in.readUnsignedByte();
                    int relChunkZ = in.readUnsignedByte();
                    if (relChunkX >= SECTOR_SIZE || relChunkZ >= SECTOR_SIZE) {
                        throw new IOException("Corrupt relative chunk coords: " + relChunkX + "," + relChunkZ);
                    }
                    int nameIdx = in.readInt();
                    int iconIdx = in.readInt();

                    String customName = decodePaletteString(palette, nameIdx);
                    String iconStr = decodePaletteString(palette, iconIdx);
                    Identifier customIcon = iconStr != null ? Identifier.tryParse(iconStr) : null;

                    list.add(new StructureCalculator.StructureLocation(
                            type,
                            blockX,
                            blockY,
                            blockZ,
                            minChunkX + relChunkX,
                            minChunkZ + relChunkZ,
                            customName,
                            customIcon
                    ));
                }
                TypeBucket bucket = new TypeBucket(
                        locatorVersion,
                        coveredMask,
                        list.isEmpty() ? List.of() : Collections.unmodifiableList(list)
                );
                if (isAuxTemple) {
                    templeGapples = bucket;
                } else {
                    buckets.put(type, bucket);
                }
            }
            return new SectorData(buckets, templeGapples);
        } catch (Exception e) {
            SeedBaseMod.LOGGER.warn("[SeedBase] Failed to read disk cache sector {}; will recompute ({})", file, e.getMessage());
            deleteQuietly(file);
            return null;
        }
    }

    /** Keeps what is found for one seed in memory only, for worlds that are just being previewed. 0 stands for none. */
    public static void keepOffDisk(long seed) {
        offDiskSeed = seed;
    }

    private void writeSectorFileAtomic(SectorKey key, Path file, SectorData data, int minChunkX, int minChunkZ) {
        if (key.seed() == offDiskSeed) return;
        Path parent = file.getParent();
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp." + TMP_SEQ.incrementAndGet());
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }

            List<String> palette = new ArrayList<>();
            Map<String, Integer> paletteIndex = new HashMap<>();
            for (TypeBucket bucket : data.buckets.values()) {
                internBucketStrings(bucket, palette, paletteIndex);
            }
            if (data.templeGapples != null) {
                internBucketStrings(data.templeGapples, palette, paletteIndex);
            }

            int totalSections = data.buckets.size() + (data.templeGapples != null ? 1 : 0);
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 8192))) {
                out.writeInt(FILE_MAGIC);
                out.writeInt(FILE_VERSION);

                out.writeInt(palette.size());
                for (int i = 0; i < palette.size(); i++) {
                    out.writeUTF(palette.get(i));
                }

                out.writeInt(totalSections);
                for (Map.Entry<StructureType, TypeBucket> entry : data.buckets.entrySet()) {
                    writeSection(out, entry.getKey().getId(), entry.getValue(), minChunkX, minChunkZ, paletteIndex);
                }
                if (data.templeGapples != null) {
                    writeSection(out, AUX_TEMPLE_GAPPLE_ID, data.templeGapples, minChunkX, minChunkZ, paletteIndex);
                }
            }

            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            SeedBaseMod.LOGGER.warn("[SeedBase] Failed to write disk cache sector {}: {}", file, e.getMessage());
        } finally {
            deleteQuietly(tmp);
        }
    }

    private static void internBucketStrings(TypeBucket bucket, List<String> palette, Map<String, Integer> paletteIndex) {
        for (StructureCalculator.StructureLocation loc : bucket.locations()) {
            internPaletteString(loc.customName(), palette, paletteIndex);
            if (loc.customIcon() != null) {
                internPaletteString(loc.customIcon().toString(), palette, paletteIndex);
            }
        }
    }

    private static void writeSection(
            DataOutputStream out,
            String sectionId,
            TypeBucket bucket,
            int minChunkX,
            int minChunkZ,
            Map<String, Integer> paletteIndex
    ) throws IOException {
        out.writeUTF(sectionId);
        out.writeInt(bucket.version());
        out.writeLong(bucket.coveredMask());
        List<StructureCalculator.StructureLocation> locs = bucket.locations();
        out.writeInt(locs.size());
        for (int i = 0; i < locs.size(); i++) {
            StructureCalculator.StructureLocation loc = locs.get(i);
            out.writeInt(loc.blockX());
            out.writeInt(loc.blockY());
            out.writeInt(loc.blockZ());
            out.writeByte(loc.chunkX() - minChunkX);
            out.writeByte(loc.chunkZ() - minChunkZ);
            out.writeInt(lookupPaletteIndex(loc.customName(), paletteIndex));
            out.writeInt(loc.customIcon() != null ? lookupPaletteIndex(loc.customIcon().toString(), paletteIndex) : 0);
        }
    }

    private static void internPaletteString(String value, List<String> palette, Map<String, Integer> indexMap) {
        if (value == null) {
            return;
        }
        indexMap.computeIfAbsent(value, k -> {
            palette.add(k);
            return palette.size();
        });
    }

    private static int lookupPaletteIndex(String value, Map<String, Integer> indexMap) {
        if (value == null) {
            return 0;
        }
        Integer idx = indexMap.get(value);
        return idx != null ? idx : 0;
    }

    private static String decodePaletteString(String[] palette, int oneBasedIdx) throws IOException {
        if (oneBasedIdx == 0) {
            return null;
        }
        if (oneBasedIdx < 0 || oneBasedIdx > palette.length) {
            throw new IOException("Corrupt palette index: " + oneBasedIdx);
        }
        return palette[oneBasedIdx - 1];
    }

    private static void skipBytesExact(DataInputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (in.read() < 0) {
                    throw new EOFException("Unexpected EOF while skipping section");
                }
                remaining--;
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}
