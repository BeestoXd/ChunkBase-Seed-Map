package net.seedbase.core;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

import java.util.*;
import java.util.function.BooleanSupplier;

public final class StructureCalculator {
    private StructureCalculator() {}

    public record StructureLocation(StructureType type, int blockX, int blockY, int blockZ, int chunkX, int chunkZ, String customName, Identifier customIcon) {
        public StructureLocation(StructureType type, int blockX, int blockY, int blockZ, int chunkX, int chunkZ, String customName) {
            this(type, blockX, blockY, blockZ, chunkX, chunkZ, customName, null);
        }

        public StructureLocation(StructureType type, int blockX, int blockY, int blockZ, int chunkX, int chunkZ) {
            this(type, blockX, blockY, blockZ, chunkX, chunkZ, null, null);
        }

        public String displayName() {
            return customName != null ? customName : type.getDisplayName();
        }

        /** Horizontal distance in blocks from (x, z), rounded; computed in double so far origins do not overflow. */
        public long horizontalDistanceTo(int x, int z) {
            return Math.round(Math.hypot((double) blockX - x, (double) blockZ - z));
        }

        public Identifier getIcon() {
            return customIcon != null ? customIcon : type.getIconTexture();
        }
    }

    private static final Map<StructureType, ResourceKey<StructureSet>> STRUCTURE_SETS = new EnumMap<>(StructureType.class);

    static {
        STRUCTURE_SETS.put(StructureType.VILLAGE, BuiltinStructureSets.VILLAGES);
        STRUCTURE_SETS.put(StructureType.CAMP, BuiltinStructureSets.ABANDONED_CAMP);
        STRUCTURE_SETS.put(StructureType.TRIAL_CHAMBER, BuiltinStructureSets.TRIAL_CHAMBERS);
        STRUCTURE_SETS.put(StructureType.TRAIL_RUINS, BuiltinStructureSets.TRAIL_RUINS);
        STRUCTURE_SETS.put(StructureType.ANCIENT_CITY, BuiltinStructureSets.ANCIENT_CITIES);
        STRUCTURE_SETS.put(StructureType.PILLAGER_OUTPOST, BuiltinStructureSets.PILLAGER_OUTPOSTS);
        STRUCTURE_SETS.put(StructureType.MANSION, BuiltinStructureSets.WOODLAND_MANSIONS);
        STRUCTURE_SETS.put(StructureType.RUINED_PORTAL, BuiltinStructureSets.RUINED_PORTALS);
        STRUCTURE_SETS.put(StructureType.DESERT_TEMPLE, BuiltinStructureSets.DESERT_PYRAMIDS);
        STRUCTURE_SETS.put(StructureType.MONUMENT, BuiltinStructureSets.OCEAN_MONUMENTS);
        STRUCTURE_SETS.put(StructureType.JUNGLE_TEMPLE, BuiltinStructureSets.JUNGLE_TEMPLES);
        STRUCTURE_SETS.put(StructureType.SHIPWRECK, BuiltinStructureSets.SHIPWRECKS);
        STRUCTURE_SETS.put(StructureType.WITCH_HUT, BuiltinStructureSets.SWAMP_HUTS);
        STRUCTURE_SETS.put(StructureType.OCEAN_RUIN, BuiltinStructureSets.OCEAN_RUINS);
        STRUCTURE_SETS.put(StructureType.IGLOO, BuiltinStructureSets.IGLOOS);
        STRUCTURE_SETS.put(StructureType.NETHER_FORTRESS, BuiltinStructureSets.NETHER_COMPLEXES);
        STRUCTURE_SETS.put(StructureType.BASTION, BuiltinStructureSets.NETHER_COMPLEXES);
        STRUCTURE_SETS.put(StructureType.END_CITY, BuiltinStructureSets.END_CITIES);
        STRUCTURE_SETS.put(StructureType.NETHER_FOSSIL, BuiltinStructureSets.NETHER_FOSSILS);
        STRUCTURE_SETS.put(StructureType.MINESHAFT, BuiltinStructureSets.MINESHAFTS);
        STRUCTURE_SETS.put(StructureType.BURIED_TREASURE, BuiltinStructureSets.BURIED_TREASURES);
        STRUCTURE_SETS.put(StructureType.RUINED_PORTAL_NETHER, BuiltinStructureSets.RUINED_PORTALS);
    }

    /**
     * Finds structure candidates within chunk coordinate bounds, backed by 64x64-chunk
     * persistent sector files up to 65km x 65km per query.
     */
    private static final long DISK_CACHE_MAX_SECTORS_PER_QUERY = 4_096L;

    public static List<StructureLocation> findStructuresInRegion(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes
    ) {
        return findStructuresInRegion(worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, filterTypes, () -> false);
    }

    public static List<StructureLocation> findStructuresInRegion(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes,
            BooleanSupplier cancelled
    ) {
        return findStructuresInRegion(worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, filterTypes, cancelled, null);
    }

    /**
     * Same as {@link #findStructuresInRegion(long, StructureType.Dimension, int, int, int, int, List, BooleanSupplier)},
     * but works through the sectors nearest the center of the rectangle first and reports what it has found after
     * each batch, so a wide map view can show structures before the whole query finishes.
     */
    public static List<StructureLocation> findStructuresInRegion(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes,
            BooleanSupplier cancelled,
            RegionProgress progress
    ) {
        return SearchPool.run(() -> searchRegion(
                worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, filterTypes, cancelled, progress
        ));
    }

    private static List<StructureLocation> searchRegion(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes,
            BooleanSupplier cancelled,
            RegionProgress progress
    ) {
        List<StructureLocation> results = new ArrayList<>();
        if (worldSeed == 0L || dimension == null || filterTypes == null || filterTypes.isEmpty()
                || minChunkX > maxChunkX || minChunkZ > maxChunkZ || cancelled.getAsBoolean()) {
            return results;
        }

        List<StructureType> cacheableTypes = new ArrayList<>(filterTypes.size());
        for (int i = 0; i < filterTypes.size(); i++) {
            StructureType type = filterTypes.get(i);
            if (type != null && type.getDimension() == dimension
                    && StructureDiskCache.isCacheable(type) && !cacheableTypes.contains(type)) {
                cacheableTypes.add(type);
            }
        }
        if (cacheableTypes.isEmpty()) {
            return results;
        }
        if (StructureDiskCache.isTransient(worldSeed)) {
            // The seed finder probes thousands of seeds; keep them out of the per-seed cache folders.
            return computeUncachedRange(worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, cacheableTypes, cancelled);
        }

        int minCellX = StructureDiskCache.chunkToRegionCoord(minChunkX);
        int maxCellX = StructureDiskCache.chunkToRegionCoord(maxChunkX);
        int minCellZ = StructureDiskCache.chunkToRegionCoord(minChunkZ);
        int maxCellZ = StructureDiskCache.chunkToRegionCoord(maxChunkZ);

        int minSecX = StructureDiskCache.chunkToSectorCoord(minChunkX);
        int maxSecX = StructureDiskCache.chunkToSectorCoord(maxChunkX);
        int minSecZ = StructureDiskCache.chunkToSectorCoord(minChunkZ);
        int maxSecZ = StructureDiskCache.chunkToSectorCoord(maxChunkZ);

        long secSpanX = (long) maxSecX - (long) minSecX + 1L;
        long secSpanZ = (long) maxSecZ - (long) minSecZ + 1L;
        if (secSpanX > DISK_CACHE_MAX_SECTORS_PER_QUERY
                || secSpanZ > DISK_CACHE_MAX_SECTORS_PER_QUERY
                || secSpanX * secSpanZ > DISK_CACHE_MAX_SECTORS_PER_QUERY) {
            return computeUncachedRange(worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, cacheableTypes, cancelled);
        }

        StructureDiskCache diskCache = StructureDiskCache.getInstance();
        int totalSectors = (int) (secSpanX * secSpanZ);
        if (totalSectors <= 2) {
            for (int sx = minSecX; sx <= maxSecX; sx++) {
                for (int sz = minSecZ; sz <= maxSecZ; sz++) {
                    if (cancelled.getAsBoolean()) {
                        return results;
                    }
                    long neededMask = StructureDiskCache.computeCellRectMask(
                            minCellX - (sx << 3), maxCellX - (sx << 3),
                            minCellZ - (sz << 3), maxCellZ - (sz << 3)
                    );
                    List<StructureLocation> sectorLocs = diskCache.getOrComputeSector(
                            worldSeed, dimension, sx, sz, neededMask, cacheableTypes,
                            StructureCalculator::computeUncachedRange, cancelled
                    );
                    addBoundedRegionLocations(sectorLocs, minChunkX, minChunkZ, maxChunkX, maxChunkZ, results);
                }
            }
            return results;
        }

        int spanX = (int) secSpanX;
        int spanZ = (int) secSpanZ;
        int[] order = sectorsNearestCenterFirst(minSecX, minSecZ, maxSecX, maxSecZ);
        boolean[] done = new boolean[order.length];
        int batchSize = Math.max(8, Runtime.getRuntime().availableProcessors() * 4);
        for (int start = 0; start < order.length; start += batchSize) {
            int end = Math.min(order.length, start + batchSize);
            List<List<StructureLocation>> perSector = java.util.Arrays.stream(order, start, end)
                    .parallel()
                    .mapToObj(packed -> {
                        if (cancelled.getAsBoolean()) {
                            return List.<StructureLocation>of();
                        }
                        int sx = minSecX + (packed >>> 16);
                        int sz = minSecZ + (packed & 0xFFFF);
                        long neededMask = StructureDiskCache.computeCellRectMask(
                                minCellX - (sx << 3), maxCellX - (sx << 3),
                                minCellZ - (sz << 3), maxCellZ - (sz << 3)
                        );
                        return diskCache.getOrComputeSector(
                                worldSeed, dimension, sx, sz, neededMask, cacheableTypes,
                                StructureCalculator::computeUncachedRange, cancelled
                        );
                    })
                    .toList();
            if (cancelled.getAsBoolean()) {
                return results;
            }
            for (int i = 0; i < perSector.size(); i++) {
                addBoundedRegionLocations(perSector.get(i), minChunkX, minChunkZ, maxChunkX, maxChunkZ, results);
            }
            for (int i = start; i < end; i++) {
                done[(order[i] >>> 16) * spanZ + (order[i] & 0xFFFF)] = true;
            }
            if (progress != null && end < order.length) {
                progress.accept(results, (chunkX, chunkZ) -> {
                    int dx = StructureDiskCache.chunkToSectorCoord(chunkX) - minSecX;
                    int dz = StructureDiskCache.chunkToSectorCoord(chunkZ) - minSecZ;
                    return dx >= 0 && dz >= 0 && dx < spanX && dz < spanZ && done[dx * spanZ + dz];
                });
            }
        }
        return results;
    }

    /**
     * Receives the structures found so far while a wide query is still running. The list is the query's own
     * working list: copy it before handing it to another thread. {@code done} tells which chunks the list
     * already covers completely.
     */
    @FunctionalInterface
    public interface RegionProgress {
        void accept(List<StructureLocation> foundSoFar, ChunkCoverage done);
    }

    @FunctionalInterface
    public interface ChunkCoverage {
        boolean covers(int chunkX, int chunkZ);
    }

    /**
     * Orders the sectors of a rectangle by distance from its center so a wide map view fills in from the
     * middle outwards. Each entry packs the sector offset from {@code (minSecX, minSecZ)} as {@code dx << 16 | dz}.
     */
    static int[] sectorsNearestCenterFirst(int minSecX, int minSecZ, int maxSecX, int maxSecZ) {
        int spanX = maxSecX - minSecX + 1;
        int spanZ = maxSecZ - minSecZ + 1;
        long[] keyed = new long[spanX * spanZ];
        double midX = (spanX - 1) * 0.5;
        double midZ = (spanZ - 1) * 0.5;
        int n = 0;
        for (int dx = 0; dx < spanX; dx++) {
            for (int dz = 0; dz < spanZ; dz++) {
                double ox = dx - midX;
                double oz = dz - midZ;
                long dist = Math.round((ox * ox + oz * oz) * 4.0);
                keyed[n++] = (dist << 32) | ((long) dx << 16) | dz;
            }
        }
        java.util.Arrays.sort(keyed);
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = (int) (keyed[i] & 0xFFFFFFFFL);
        }
        return order;
    }

    private static void addBoundedRegionLocations(
            List<StructureLocation> regionLocs,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureLocation> out
    ) {
        for (int i = 0; i < regionLocs.size(); i++) {
            StructureLocation loc = regionLocs.get(i);
            if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                    && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                out.add(loc);
            }
        }
    }

    public static List<StructureLocation> findDesertTempleGoldenApplesInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ
    ) {
        return findDesertTempleGoldenApplesInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, () -> false);
    }

    public static List<StructureLocation> findDesertTempleGoldenApplesInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            BooleanSupplier cancelled
    ) {
        if (worldSeed == 0L || minChunkX > maxChunkX || minChunkZ > maxChunkZ || cancelled.getAsBoolean()) {
            return List.of();
        }

        int minCellX = StructureDiskCache.chunkToRegionCoord(minChunkX);
        int maxCellX = StructureDiskCache.chunkToRegionCoord(maxChunkX);
        int minCellZ = StructureDiskCache.chunkToRegionCoord(minChunkZ);
        int maxCellZ = StructureDiskCache.chunkToRegionCoord(maxChunkZ);

        int minSecX = StructureDiskCache.chunkToSectorCoord(minChunkX);
        int maxSecX = StructureDiskCache.chunkToSectorCoord(maxChunkX);
        int minSecZ = StructureDiskCache.chunkToSectorCoord(minChunkZ);
        int maxSecZ = StructureDiskCache.chunkToSectorCoord(maxChunkZ);

        long secSpanX = (long) maxSecX - (long) minSecX + 1L;
        long secSpanZ = (long) maxSecZ - (long) minSecZ + 1L;
        if (secSpanX > DISK_CACHE_MAX_SECTORS_PER_QUERY
                || secSpanZ > DISK_CACHE_MAX_SECTORS_PER_QUERY
                || secSpanX * secSpanZ > DISK_CACHE_MAX_SECTORS_PER_QUERY) {
            BiomeMapProvider.getInstance().ensureReady(worldSeed, StructureType.Dimension.OVERWORLD);
            return GoldenAppleLocator.findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, false, cancelled);
        }

        StructureDiskCache diskCache = StructureDiskCache.getInstance();
        int totalSectors = (int) (secSpanX * secSpanZ);
        int spanZ = (int) secSpanZ;
        List<List<StructureLocation>> perSector = java.util.stream.IntStream.range(0, totalSectors)
                .parallel()
                .mapToObj(idx -> {
                    if (cancelled.getAsBoolean()) {
                        return List.<StructureLocation>of();
                    }
                    int sx = minSecX + (idx / spanZ);
                    int sz = minSecZ + (idx % spanZ);
                    long neededMask = StructureDiskCache.computeCellRectMask(
                            minCellX - (sx << 3), maxCellX - (sx << 3),
                            minCellZ - (sz << 3), maxCellZ - (sz << 3)
                    );
                    return diskCache.getOrComputeTempleGoldenApplesInSector(
                            worldSeed, sx, sz, neededMask,
                            (s, x0, z0, x1, z1, c) -> {
                                BiomeMapProvider.getInstance().ensureReady(s, StructureType.Dimension.OVERWORLD);
                                return GoldenAppleLocator.findInRegion(s, x0, z0, x1, z1, false, c);
                            },
                            cancelled
                    );
                })
                .toList();
        if (cancelled.getAsBoolean()) {
            return List.of();
        }
        List<StructureLocation> results = new ArrayList<>();
        for (int i = 0; i < perSector.size(); i++) {
            addBoundedRegionLocations(perSector.get(i), minChunkX, minChunkZ, maxChunkX, maxChunkZ, results);
        }
        return results;
    }

    /**
     * Resolves Golden Apples for zoomed-out map views up to 10km+: combines all Desert Temple
     * Golden Apples in bounds with any already-cached Dungeon Golden Apples on disk.
     */
    public static List<StructureLocation> findZoomedOutGoldenApplesInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            BooleanSupplier cancelled
    ) {
        if (worldSeed == 0L || minChunkX > maxChunkX || minChunkZ > maxChunkZ || cancelled.getAsBoolean()) {
            return List.of();
        }
        List<StructureLocation> templeApples = SearchPool.run(() -> findDesertTempleGoldenApplesInRegion(
                worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, cancelled
        ));
        if (cancelled.getAsBoolean()) {
            return List.of();
        }
        List<StructureLocation> cachedApples = StructureDiskCache.getInstance().findCachedLocationsInBounds(
                worldSeed, StructureType.Dimension.OVERWORLD,
                minChunkX, minChunkZ, maxChunkX, maxChunkZ,
                StructureType.GOLDEN_APPLE
        );
        if (cachedApples.isEmpty()) {
            return templeApples;
        }
        List<StructureLocation> combined = new ArrayList<>(templeApples.size() + cachedApples.size());
        Set<String> seenCoords = new HashSet<>((templeApples.size() + cachedApples.size()) * 2);
        for (int i = 0; i < templeApples.size(); i++) {
            StructureLocation loc = templeApples.get(i);
            seenCoords.add(loc.blockX() + ":" + loc.blockY() + ":" + loc.blockZ());
            combined.add(loc);
        }
        for (int i = 0; i < cachedApples.size(); i++) {
            StructureLocation loc = cachedApples.get(i);
            if ("Golden Apple (Desert Temple)".equals(loc.customName())) {
                continue;
            }
            if (seenCoords.add(loc.blockX() + ":" + loc.blockY() + ":" + loc.blockZ())) {
                combined.add(loc);
            }
        }
        return combined;
    }

    static List<StructureLocation> computeUncachedRange(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes
    ) {
        return computeUncachedRange(worldSeed, dimension, minChunkX, minChunkZ, maxChunkX, maxChunkZ, filterTypes, () -> false);
    }

    static List<StructureLocation> computeUncachedRange(
            long worldSeed,
            StructureType.Dimension dimension,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureType> filterTypes,
            BooleanSupplier cancelled
    ) {
        List<StructureLocation> results = new ArrayList<>();
        if (worldSeed == 0L || dimension == null || filterTypes == null || filterTypes.isEmpty()
                || minChunkX > maxChunkX || minChunkZ > maxChunkZ) {
            return results;
        }

        BiomeMapProvider.getInstance().ensureReady(worldSeed, dimension);

        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        HolderLookup.RegistryLookup<StructureSet> setLookup = null;
        if (lookup != null) {
            try {
                setLookup = lookup.lookupOrThrow(Registries.STRUCTURE_SET);
            } catch (Exception ignored) {}
        }

        if (dimension == StructureType.Dimension.OVERWORLD) {
            boolean hasIron = filterTypes.contains(StructureType.IRON_VEIN);
            boolean hasCopper = filterTypes.contains(StructureType.COPPER_VEIN);
            if (hasIron || hasCopper) {
                results.addAll(findOreVeinsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, hasIron, hasCopper));
            }
            if (filterTypes.contains(StructureType.DUNGEON)) {
                results.addAll(DungeonLocator.findDungeonsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, cancelled));
            }
            if (filterTypes.contains(StructureType.BURIED_TREASURE)) {
                results.addAll(BuriedTreasureLocator.findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ));
            }
            if (filterTypes.contains(StructureType.GOLDEN_APPLE)) {
                results.addAll(GoldenAppleLocator.findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, true, cancelled));
            }
            if (filterTypes.contains(StructureType.RAVINE)) {
                results.addAll(CarverLocator.findRavinesInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ));
            }
            if (filterTypes.contains(StructureType.CAVE)) {
                results.addAll(CarverLocator.findCavesInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ));
            }
            boolean wantGeode = filterTypes.contains(StructureType.AMETHYST_GEODE);
            boolean wantFossil = filterTypes.contains(StructureType.FOSSIL);
            boolean wantWell = filterTypes.contains(StructureType.DESERT_WELL);
            boolean wantLava = filterTypes.contains(StructureType.LAVA_POOL);
            if (wantGeode || wantFossil || wantWell || wantLava) {
                results.addAll(WorldFeatureLocator.findInRegion(
                        worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ,
                        wantGeode, wantFossil, wantWell, wantLava
                ));
            }
        }

        for (StructureType type : filterTypes) {
            if (type.getDimension() != dimension) {
                continue;
            }

            if (isDirectFeature(type)) {
                continue;
            }

            if (type == StructureType.STRONGHOLD) {
                results.addAll(findStrongholdsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ));
                continue;
            }

            if (type == StructureType.END_GATEWAY) {
                results.addAll(EndGatewayLocator.findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, cancelled));
                continue;
            }

            ResourceKey<StructureSet> setKey = STRUCTURE_SETS.get(type);
            if (setLookup != null && setKey != null) {
                try {
                    var setHolder = setLookup.get(setKey);
                    if (setHolder.isPresent() && setHolder.get().value().placement() instanceof RandomSpreadStructurePlacement rs) {
                        int spacing = rs.spacing();
                        if (spacing > 0) {
                            StructureSet set = setHolder.get().value();
                            int minRegionX = Math.floorDiv(minChunkX, spacing);
                            int maxRegionX = Math.floorDiv(maxChunkX, spacing);
                            int minRegionZ = Math.floorDiv(minChunkZ, spacing);
                            int maxRegionZ = Math.floorDiv(maxChunkZ, spacing);

                            for (int rx = minRegionX; rx <= maxRegionX; rx++) {
                                if (cancelled.getAsBoolean()) break;
                                for (int rz = minRegionZ; rz <= maxRegionZ; rz++) {
                                    ChunkPos chunk = rs.getPotentialStructureChunk(worldSeed, rx * spacing, rz * spacing);
                                    if (chunk.x() >= minChunkX && chunk.x() <= maxChunkX &&
                                        chunk.z() >= minChunkZ && chunk.z() <= maxChunkZ) {

                                        if (!rs.applyAdditionalChunkRestrictions(chunk.x(), chunk.z(), worldSeed)) {
                                            continue;
                                        }

                                        locateStructureSetChunk(type, worldSeed, set, chunk.x(), chunk.z())
                                                .ifPresent(results::add);
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        return results;
    }

    private static boolean isDirectFeature(StructureType type) {
        return switch (type) {
            case BIOME, SLIME_CHUNK, IRON_VEIN, COPPER_VEIN, DUNGEON, BURIED_TREASURE,
                 GOLDEN_APPLE, RAVINE, CAVE, AMETHYST_GEODE, FOSSIL, DESERT_WELL, LAVA_POOL -> true;
            default -> false;
        };
    }

    private static Optional<StructureLocation> locateStructureSetChunk(
            StructureType type, long worldSeed, StructureSet set, int chunkX, int chunkZ
    ) {
        return switch (type) {
            case RUINED_PORTAL, RUINED_PORTAL_NETHER -> RuinedPortalLocator.locateInChunk(type, worldSeed, set, chunkX, chunkZ);
            case MINESHAFT -> MineshaftLocator.locateInChunk(worldSeed, set, chunkX, chunkZ);
            case VILLAGE -> VillageLocator.locateInChunk(worldSeed, set, chunkX, chunkZ);
            case PILLAGER_OUTPOST -> PillagerOutpostLocator.locateInChunk(worldSeed, set, chunkX, chunkZ);
            case ANCIENT_CITY -> AncientCityLocator.locateInChunk(worldSeed, set, chunkX, chunkZ);
            case CAMP -> VanillaJigsawLocators.locateCamp(worldSeed, set, chunkX, chunkZ);
            case TRIAL_CHAMBER -> VanillaJigsawLocators.locateTrialChamber(worldSeed, set, chunkX, chunkZ);
            case TRAIL_RUINS -> VanillaJigsawLocators.locateTrailRuins(worldSeed, set, chunkX, chunkZ);
            case MANSION -> WoodlandMansionLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            case MONUMENT -> OceanMonumentLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            case JUNGLE_TEMPLE -> JunglePyramidLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            case DESERT_TEMPLE -> DesertTempleLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            case WITCH_HUT -> WitchHutLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            case SHIPWRECK -> SurfaceAndOceanLocators.locateShipwreck(worldSeed, set, chunkX, chunkZ);
            case OCEAN_RUIN -> SurfaceAndOceanLocators.locateOceanRuin(worldSeed, set, chunkX, chunkZ);
            case IGLOO -> SurfaceAndOceanLocators.locateIgloo(worldSeed, chunkX, chunkZ);
            case NETHER_FORTRESS, BASTION -> NetherStructureLocator.locateNetherComplex(worldSeed, set, chunkX, chunkZ)
                    .filter(loc -> loc.type() == type);
            case NETHER_FOSSIL -> NetherStructureLocator.locateNetherFossil(worldSeed, chunkX, chunkZ);
            case END_CITY -> EndCityLocator.locateInChunk(worldSeed, chunkX, chunkZ);
            default -> Optional.empty();
        };
    }

    public static boolean isSurfaceStructure(StructureType type) {
        return switch (type) {
            // A tracked place that is no structure has no type.
            case null -> false;
            case VILLAGE, PILLAGER_OUTPOST, DESERT_TEMPLE, JUNGLE_TEMPLE, WITCH_HUT, MANSION, DESERT_WELL, CAMP -> true;
            default -> false;
        };
    }

    public static int getStructureHeight(long worldSeed, StructureType type, int blockX, int blockZ) {
        return switch (type) {
            case TRIAL_CHAMBER -> -20;
            case ANCIENT_CITY -> -51;
            case STRONGHOLD -> 24;
            case MINESHAFT -> calculateMineshaftHeight(worldSeed, blockX, blockZ);
            case AMETHYST_GEODE -> 0;
            case IRON_VEIN -> -30;
            case COPPER_VEIN -> 24;
            case CAVE, RAVINE, DUNGEON -> 30;
            case NETHER_FORTRESS -> 59;
            case BASTION -> 33;
            case NETHER_FOSSIL, RUINED_PORTAL_NETHER -> 50;
            case END_CITY, END_GATEWAY -> 60;
            case BURIED_TREASURE -> BiomeMapProvider.getInstance().getHeight(blockX, blockZ) - 3;
            case OCEAN_RUIN -> BiomeMapProvider.getInstance().getOceanFloorHeight(blockX, blockZ);
            case MONUMENT -> 61;
            case RUINED_PORTAL -> calculateRuinedPortalHeight(worldSeed, blockX, blockZ);
            default -> BiomeMapProvider.getInstance().getHeight(blockX, blockZ);
        };
    }

    public static int calculateMineshaftHeight(long worldSeed, int blockX, int blockZ) {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.level != null) {
            int loadedY = findMineshaftYInLoadedChunk(client.level, blockX, blockZ);
            if (loadedY != Integer.MIN_VALUE) {
                return loadedY;
            }
        }

        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup != null) {
            try {
                var setOpt = lookup.lookupOrThrow(Registries.STRUCTURE_SET).get(BuiltinStructureSets.MINESHAFTS);
                if (setOpt.isPresent()) {
                    var exact = MineshaftLocator.locateInChunk(worldSeed, setOpt.get().value(), chunkX, chunkZ);
                    if (exact.isPresent()) {
                        return exact.get().blockY();
                    }
                }
            } catch (Exception ignored) {}
        }

        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
        random.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        random.nextDouble();
        return Mth.randomBetweenInclusive(random, -45, 25);
    }

    private static long cachedMineshaftKey = Long.MIN_VALUE;
    private static int cachedMineshaftTargetY = Integer.MIN_VALUE;
    private static BlockPos cachedMineshaftPos = null;
    private static long cachedMineshaftTimeMs = 0L;

    public static int findMineshaftYInLoadedChunk(Level level, int targetX, int targetZ) {
        if (level == null) return Integer.MIN_VALUE;
        BlockPos found = findNearestMineshaftPosInLoadedChunks(level, targetX, 0, targetZ, true);
        return found != null ? found.getY() : Integer.MIN_VALUE;
    }

    /**
     * Scans nearby loaded chunks around a predicted Mineshaft point to locate the nearest
     * physical rail block (or oak/cobweb/spawner corridor piece), keeping a 500ms cache so HUD
     * rendering avoids rescanning loaded chunks every frame.
     */
    public static BlockPos findNearestMineshaftPosInLoadedChunks(Level level, int targetX, int targetY, int targetZ) {
        return findNearestMineshaftPosInLoadedChunks(level, targetX, targetY, targetZ, false);
    }

    private static BlockPos findNearestMineshaftPosInLoadedChunks(Level level, int targetX, int targetY, int targetZ, boolean wideY) {
        if (level == null) return null;
        long key = ((long) targetX & 0xFFFFFFFFL) ^ (((long) targetZ & 0xFFFFFFFFL) << 32);
        long now = System.currentTimeMillis();
        if (!wideY && key == cachedMineshaftKey && targetY == cachedMineshaftTargetY && (now - cachedMineshaftTimeMs) < 500L) {
            return cachedMineshaftPos;
        }

        int centerChunkX = targetX >> 4;
        int centerChunkZ = targetZ >> 4;
        int minYLimit = wideY ? level.getMinY() : Math.max(level.getMinY(), targetY - 18);
        int maxYLimit = wideY ? 120 : Math.min(level.getMaxY() - 1, targetY + 18);

        BlockPos bestRail = null;
        double bestRailDistSq = Double.POSITIVE_INFINITY;
        BlockPos bestFallback = null;
        double bestFallbackDistSq = Double.POSITIVE_INFINITY;

        for (int cx = centerChunkX - 2; cx <= centerChunkX + 2; cx++) {
            for (int cz = centerChunkZ - 2; cz <= centerChunkZ + 2; cz++) {
                if (!level.getChunkSource().hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                if (chunk == null) continue;

                var sections = chunk.getSections();
                int baseX = cx << 4;
                int baseZ = cz << 4;
                for (int sIdx = 0; sIdx < sections.length; sIdx++) {
                    var sec = sections[sIdx];
                    if (sec == null || sec.hasOnlyAir()) continue;
                    int secMinY = chunk.getSectionYFromSectionIndex(sIdx) << 4;
                    if (secMinY + 15 < minYLimit || secMinY > maxYLimit) continue;

                    for (int y = 0; y < 16; y++) {
                        int worldY = secMinY + y;
                        if (worldY < minYLimit || worldY > maxYLimit) continue;
                        double dy = worldY - targetY;

                        for (int x = 0; x < 16; x++) {
                            int worldX = baseX + x;
                            double dx = worldX - targetX;
                            for (int z = 0; z < 16; z++) {
                                var state = sec.getBlockState(x, y, z);
                                if (state.isAir()) continue;

                                int worldZ = baseZ + z;
                                double dz = worldZ - targetZ;
                                double distSq = wideY ? (dx * dx + dz * dz) : (dx * dx + dy * dy + dz * dz);

                                if (state.is(Blocks.RAIL) || state.is(Blocks.POWERED_RAIL)
                                        || state.is(Blocks.DETECTOR_RAIL) || state.is(Blocks.ACTIVATOR_RAIL)) {
                                    if (distSq < bestRailDistSq) {
                                        bestRailDistSq = distSq;
                                        bestRail = new BlockPos(worldX, worldY, worldZ);
                                    }
                                } else if (bestRail == null && worldY <= 58 && (state.is(Blocks.SPAWNER)
                                        || state.is(Blocks.COBWEB)
                                        || ((worldY <= 52 || !wideY) && (state.is(Blocks.OAK_PLANKS) || state.is(Blocks.DARK_OAK_PLANKS))))) {
                                    if (distSq < bestFallbackDistSq) {
                                        bestFallbackDistSq = distSq;
                                        bestFallback = new BlockPos(worldX, worldY, worldZ);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        BlockPos result = (bestRail != null) ? bestRail : bestFallback;
        if (!wideY) {
            cachedMineshaftKey = key;
            cachedMineshaftTargetY = targetY;
            cachedMineshaftPos = result;
            cachedMineshaftTimeMs = now;
        }
        return result;
    }

    public static int getStructureHeight(StructureType type, int blockX, int blockZ) {
        long seed = SeedManager.getInstance().getActiveSeed();
        return getStructureHeight(seed, type, blockX, blockZ);
    }

    public static int calculateRuinedPortalHeight(long worldSeed, int blockX, int blockZ) {
        // 1. If chunk is loaded in client level, check for real obsidian blocks
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.level != null) {
            int loadedY = findRuinedPortalYInLoadedChunk(client.level, blockX, blockZ);
            if (loadedY != Integer.MIN_VALUE) {
                return loadedY;
            }
        }

        // 2. Procedural calculation based on vanilla RuinedPortalStructure logic
        String biome = BiomeMapProvider.getInstance().getBiomeIdentifier(blockX, blockZ);
        int surfaceY = BiomeMapProvider.getInstance().getHeight(blockX, blockZ);
        int chunkX = blockX >> 4;
        int chunkZ = blockZ >> 4;

        if (biome != null && (biome.contains("ocean") || biome.contains("swamp"))) {
            return BiomeMapProvider.getInstance().getOceanFloorHeight(blockX, blockZ);
        } else if (biome != null && biome.equals("desert")) {
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
            random.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
            random.nextFloat(); // air pocket
            boolean giant = random.nextFloat() < 0.05f;
            random.nextInt(giant ? 3 : 10);
            random.nextInt(4);
            random.nextFloat();
            int ySpan = giant ? 25 : 12;
            int base = surfaceY - ySpan;
            return base + Mth.randomBetweenInclusive(random, 2, 8);
        } else if (biome != null && (biome.contains("mountain") || biome.contains("peaks") || biome.contains("slopes"))) {
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
            random.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
            float r = random.nextFloat();
            if (r < 0.5f) {
                int ySpan = 14;
                int max = surfaceY - ySpan;
                return (max > 70) ? Mth.randomBetweenInclusive(random, 70, max) : max;
            } else {
                return surfaceY;
            }
        } else {
            // Standard Ruined Portal (plains, savanna, forest, taiga, etc.):
            // 50% UNDERGROUND, 50% ON_LAND_SURFACE
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
            random.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
            float r = random.nextFloat();
            if (r < 0.5f) {
                // UNDERGROUND
                boolean giant = random.nextFloat() < 0.05f;
                random.nextInt(giant ? 3 : 10);
                random.nextInt(4);
                random.nextFloat();
                int ySpan = giant ? 25 : 14;
                int minInterval = -49;
                int maxInterval = Math.max(minInterval, surfaceY - ySpan);
                return Mth.randomBetweenInclusive(random, minInterval, maxInterval);
            } else {
                // ON_LAND_SURFACE
                return surfaceY;
            }
        }
    }

    public static int findRuinedPortalYInLoadedChunk(Level level, int blockX, int blockZ) {
        if (level == null) return Integer.MIN_VALUE;

        int minCx = (blockX - 10) >> 4;
        int maxCx = (blockX + 10) >> 4;
        int minCz = (blockZ - 10) >> 4;
        int maxCz = (blockZ + 10) >> 4;

        int bestY = Integer.MIN_VALUE;
        int bestDistSq = Integer.MAX_VALUE;

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!level.getChunkSource().hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                if (chunk == null) continue;

                int baseX = cx << 4;
                int baseZ = cz << 4;
                var sections = chunk.getSections();
                for (int sIdx = sections.length - 1; sIdx >= 0; sIdx--) {
                    var sec = sections[sIdx];
                    if (sec == null || sec.hasOnlyAir()) continue;

                    int secMinY = chunk.getSectionYFromSectionIndex(sIdx) << 4;
                    for (int y = 15; y >= 0; y--) {
                        int worldY = secMinY + y;
                        for (int x = 0; x < 16; x++) {
                            int dx = (baseX + x) - blockX;
                            if (Math.abs(dx) > 10) continue;
                            for (int z = 0; z < 16; z++) {
                                int dz = (baseZ + z) - blockZ;
                                if (Math.abs(dz) > 10) continue;
                                var state = sec.getBlockState(x, y, z);
                                if (state.is(Blocks.OBSIDIAN) || state.is(Blocks.CRYING_OBSIDIAN)) {
                                    int dSq = dx * dx + dz * dz;
                                    if (dSq < bestDistSq || (dSq == bestDistSq && worldY > bestY)) {
                                        bestDistSq = dSq;
                                        bestY = worldY;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return bestY;
    }

    public static List<StructureLocation> findStrongholds(long worldSeed, int totalStrongholds) {
        return StrongholdLocator.findAllPortalRooms(worldSeed, totalStrongholds);
    }

    private static List<StructureLocation> findStrongholdsInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        return StrongholdLocator.findPortalRoomsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ);
    }

    private static boolean usesExpandingRingSearch(StructureType type) {
        return switch (type) {
            case IRON_VEIN, COPPER_VEIN, DUNGEON, GOLDEN_APPLE, AMETHYST_GEODE,
                 FOSSIL, DESERT_WELL, LAVA_POOL, RAVINE, CAVE, END_GATEWAY,
                 BURIED_TREASURE, NETHER_FOSSIL -> true;
            default -> false;
        };
    }

    public static StructureLocation findNearest(long worldSeed, StructureType type, int originX, int originZ, int maxSearchRadiusBlocks) {
        if (type == StructureType.STRONGHOLD) {
            return StrongholdLocator.findNearestPortalRoom(worldSeed, originX, originZ);
        }
        if (type == StructureType.SLIME_CHUNK) {
            return SlimeChunkCalculator.findNearestSlimeChunk(worldSeed, originX, originZ, maxSearchRadiusBlocks);
        }

        int originChunkX = originX >> 4;
        int originChunkZ = originZ >> 4;
        int radiusChunks = maxSearchRadiusBlocks >> 4;

        if (usesExpandingRingSearch(type)) {
            int startRing = (type == StructureType.DESERT_WELL || type == StructureType.GOLDEN_APPLE || type == StructureType.END_GATEWAY) ? 16 : 4;
            List<StructureType> singleFilter = Collections.singletonList(type);
            for (int ring = startRing; ring <= Math.max(startRing, radiusChunks); ring = (ring >= radiusChunks) ? Integer.MAX_VALUE : Math.min(radiusChunks, ring * 2)) {
                int r = Math.min(ring, radiusChunks);
                List<StructureLocation> ringCands;
                if (type == StructureType.DUNGEON) {
                    ringCands = DungeonLocator.findDungeonsInRegion(
                            worldSeed, originChunkX - r, originChunkZ - r, originChunkX + r, originChunkZ + r
                    );
                } else if (type == StructureType.IRON_VEIN || type == StructureType.COPPER_VEIN) {
                    boolean wantIron = (type == StructureType.IRON_VEIN);
                    ringCands = OreVeinLocator.findOreVeinsInRegion(
                            worldSeed, originChunkX - r, originChunkZ - r, originChunkX + r, originChunkZ + r,
                            wantIron, !wantIron
                    );
                } else {
                    ringCands = findStructuresInRegion(
                            worldSeed, type.getDimension(),
                            originChunkX - r, originChunkZ - r, originChunkX + r, originChunkZ + r,
                            singleFilter
                    );
                }
                StructureLocation best = null;
                double bestDistSq = Double.MAX_VALUE;
                for (StructureLocation loc : ringCands) {
                    double dx = loc.blockX() - originX;
                    double dz = loc.blockZ() - originZ;
                    double dSq = dx * dx + dz * dz;
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = loc;
                    }
                }
                double guaranteedRadius = Math.max(0.0, (r - 1) * 16.0);
                if (best != null && (bestDistSq <= guaranteedRadius * guaranteedRadius || r >= radiusChunks)) {
                    return bestDistSq <= (double) maxSearchRadiusBlocks * maxSearchRadiusBlocks ? best : null;
                }
                if (ring >= radiusChunks) {
                    break;
                }
            }
            return null;
        }

        List<StructureLocation> candidates = findStructuresInRegion(
                worldSeed,
                type.getDimension(),
                originChunkX - radiusChunks,
                originChunkZ - radiusChunks,
                originChunkX + radiusChunks,
                originChunkZ + radiusChunks,
                Collections.singletonList(type)
        );

        StructureLocation best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (StructureLocation loc : candidates) {
            double dx = loc.blockX() - originX;
            double dz = loc.blockZ() - originZ;
            double dSq = dx * dx + dz * dz;
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = loc;
            }
        }

        return best;
    }

    public static List<StructureLocation> findOreVeinsInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            boolean includeIron,
            boolean includeCopper
    ) {
        return OreVeinLocator.findOreVeinsInRegion(
                worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, includeIron, includeCopper
        );
    }

    public static List<StructureLocation> findDungeonsInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ
    ) {
        return DungeonLocator.findDungeonsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ);
    }

    private static long cachedChestKey = Long.MIN_VALUE;
    private static int cachedChestPreferY = Integer.MIN_VALUE;
    private static BlockPos cachedChestPos = null;
    private static long cachedChestTimeMs = 0L;

    /**
     * Scans the loaded chunk column at {@code (targetX, targetZ)} for the physical Buried Treasure chest
     * block, using a 500ms cache so HUD rendering stays allocation-free.
     */
    public static BlockPos findBuriedTreasureChestPosInLoadedChunk(Level level, int targetX, int targetZ) {
        return findColumnChestPos(level, targetX, Integer.MIN_VALUE, targetZ, -1);
    }

    /**
     * Resolves the physical chest block in a loaded chunk for chest-targeted structures
     * ({@code BURIED_TREASURE} and {@code GOLDEN_APPLE}), using a 500ms cache.
     */
    public static BlockPos findChestPosInLoadedChunk(
            Level level, StructureType type, int targetX, int targetY, int targetZ
    ) {
        if (type == StructureType.BURIED_TREASURE) {
            return findColumnChestPos(level, targetX, Integer.MIN_VALUE, targetZ, -1);
        }
        return findColumnChestPos(level, targetX, targetY, targetZ, 16);
    }

    private static BlockPos findColumnChestPos(Level level, int targetX, int preferY, int targetZ, int maxDeltaY) {
        if (level == null) return null;
        long key = ((long) targetX & 0xFFFFFFFFL) ^ (((long) targetZ & 0xFFFFFFFFL) << 32);
        long now = System.currentTimeMillis();
        if (key == cachedChestKey && preferY == cachedChestPreferY && (now - cachedChestTimeMs) < 500L) {
            return cachedChestPos;
        }

        int chunkX = targetX >> 4;
        int chunkZ = targetZ >> 4;
        BlockPos found = null;
        if (level.getChunkSource().hasChunk(chunkX, chunkZ)) {
            LevelChunk chunk = level.getChunk(chunkX, chunkZ);
            if (chunk != null) {
                if (maxDeltaY >= 0) {
                    var exactState = chunk.getBlockState(new BlockPos(targetX, preferY, targetZ));
                    if (exactState.is(Blocks.CHEST) || exactState.is(Blocks.TRAPPED_CHEST)) {
                        found = new BlockPos(targetX, preferY, targetZ);
                    }
                }
                if (found == null) {
                    int localX = targetX & 15;
                    int localZ = targetZ & 15;
                    int bestDiff = Integer.MAX_VALUE;
                    var sections = chunk.getSections();
                    outer:
                    for (int sIdx = sections.length - 1; sIdx >= 0; sIdx--) {
                        var sec = sections[sIdx];
                        if (sec == null || sec.hasOnlyAir()) continue;
                        int secMinY = chunk.getSectionYFromSectionIndex(sIdx) << 4;
                        if (maxDeltaY >= 0 && (secMinY + 15 < preferY - maxDeltaY || secMinY > preferY + maxDeltaY)) {
                            continue;
                        }
                        for (int y = 15; y >= 0; y--) {
                            int wy = secMinY + y;
                            if (maxDeltaY >= 0 && Math.abs(wy - preferY) > maxDeltaY) continue;
                            var state = sec.getBlockState(localX, y, localZ);
                            if (state.is(Blocks.CHEST) || state.is(Blocks.TRAPPED_CHEST)) {
                                if (maxDeltaY < 0) {
                                    found = new BlockPos(targetX, wy, targetZ);
                                    break outer;
                                }
                                int diff = Math.abs(wy - preferY);
                                if (diff < bestDiff) {
                                    bestDiff = diff;
                                    found = new BlockPos(targetX, wy, targetZ);
                                }
                            }
                        }
                    }
                }
            }
        }

        cachedChestKey = key;
        cachedChestPreferY = preferY;
        cachedChestPos = found;
        cachedChestTimeMs = now;
        return found;
    }

    private static long cachedWitchHutKey = Long.MIN_VALUE;
    private static double[] cachedWitchHutRoof = null;
    private static long cachedWitchHutTimeMs = 0L;

    /**
     * Scans the loaded Witch Hut chunk footprint {@code [chunkMinX..chunkMinX+8]} x
     * {@code [chunkMinZ..chunkMinZ+8]} for the elevated 5x6 spruce-plank roof layer,
     * returning {@code [centerX, roofTopY, centerZ]} directly above the hut roof, or {@code null}.
     */
    public static double[] findWitchHutRoofCenterInLoadedChunk(Level level, int targetX, int targetZ) {
        if (level == null) return null;
        int chunkX = targetX >> 4;
        int chunkZ = targetZ >> 4;
        long key = ((long) chunkX & 0xFFFFFFFFL) ^ (((long) chunkZ & 0xFFFFFFFFL) << 32);
        long now = System.currentTimeMillis();
        if (key == cachedWitchHutKey && (now - cachedWitchHutTimeMs) < 500L) {
            return cachedWitchHutRoof;
        }

        double[] result = null;
        if (level.getChunkSource().hasChunk(chunkX, chunkZ)) {
            LevelChunk chunk = level.getChunk(chunkX, chunkZ);
            if (chunk != null) {
                var sections = chunk.getSections();
                int chunkMinX = chunkX << 4;
                int chunkMinZ = chunkZ << 4;
                outer:
                for (int sIdx = sections.length - 1; sIdx >= 0; sIdx--) {
                    var sec = sections[sIdx];
                    if (sec == null || sec.hasOnlyAir()) continue;
                    int secMinY = chunk.getSectionYFromSectionIndex(sIdx) << 4;
                    for (int ly = 15; ly >= 0; ly--) {
                        int count = 0;
                        int minPlankX = Integer.MAX_VALUE;
                        int maxPlankX = Integer.MIN_VALUE;
                        int minPlankZ = Integer.MAX_VALUE;
                        int maxPlankZ = Integer.MIN_VALUE;
                        for (int lx = 0; lx <= 8; lx++) {
                            for (int lz = 0; lz <= 8; lz++) {
                                if (sec.getBlockState(lx, ly, lz).is(Blocks.SPRUCE_PLANKS)) {
                                    count++;
                                    int wx = chunkMinX + lx;
                                    int wz = chunkMinZ + lz;
                                    if (wx < minPlankX) minPlankX = wx;
                                    if (wx > maxPlankX) maxPlankX = wx;
                                    if (wz < minPlankZ) minPlankZ = wz;
                                    if (wz > maxPlankZ) maxPlankZ = wz;
                                }
                            }
                        }
                        if (count >= 20) {
                            result = new double[]{
                                    (minPlankX + maxPlankX + 1) / 2.0,
                                    (secMinY + ly) + 1.0,
                                    (minPlankZ + maxPlankZ + 1) / 2.0
                            };
                            break outer;
                        }
                    }
                }
            }
        }

        cachedWitchHutKey = key;
        cachedWitchHutRoof = result;
        cachedWitchHutTimeMs = now;
        return result;
    }

    private static long cachedIglooKey = Long.MIN_VALUE;
    private static int cachedIglooY = Integer.MIN_VALUE;
    private static long cachedIglooTimeMs = 0L;

    /**
     * Scans the loaded column at the predicted Igloo dome center {@code (targetX, targetZ)} for
     * the physical 3x3 snow-block roof cap above hollow interior air, returning standing {@code roofY + 1}.
     */
    public static int findIglooRoofYInLoadedChunk(Level level, int targetX, int targetZ) {
        if (level == null) return Integer.MIN_VALUE;
        long key = ((long) targetX & 0xFFFFFFFFL) ^ (((long) targetZ & 0xFFFFFFFFL) << 32);
        long now = System.currentTimeMillis();
        if (key == cachedIglooKey && (now - cachedIglooTimeMs) < 500L) {
            return cachedIglooY;
        }

        int result = Integer.MIN_VALUE;
        int chunkX = targetX >> 4;
        int chunkZ = targetZ >> 4;
        if (level.getChunkSource().hasChunk(chunkX, chunkZ)) {
            int ground = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, targetX, targetZ);
            int maxScanY = (ground > level.getMinY())
                    ? Math.min(level.getMaxY() - 2, ground + 2)
                    : Math.min(level.getMaxY() - 2, 200);
            int minScanY = (ground > level.getMinY())
                    ? Math.max(level.getMinY() + 3, ground - 48)
                    : level.getMinY() + 3;
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int y = maxScanY; y >= minScanY; y--) {
                if (!level.getBlockState(mpos.set(targetX, y, targetZ)).is(Blocks.SNOW_BLOCK)) continue;
                if (!level.getBlockState(mpos.set(targetX, y - 1, targetZ)).isAir()
                        || !level.getBlockState(mpos.set(targetX, y - 2, targetZ)).isAir()) {
                    continue;
                }
                int capBlocks = 0;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (level.getBlockState(mpos.set(targetX + dx, y, targetZ + dz)).is(Blocks.SNOW_BLOCK)) {
                            capBlocks++;
                        }
                    }
                }
                if (capBlocks >= 8) {
                    int standY = y + 1;
                    // Step above any extra snow block / powder snow placed atop the cap in snowy_slopes.
                    int topLimit = Math.min(level.getMaxY() - 1, standY + 4);
                    while (standY < topLimit && (level.getBlockState(mpos.set(targetX, standY, targetZ)).is(Blocks.SNOW_BLOCK)
                            || level.getBlockState(mpos).is(Blocks.POWDER_SNOW))) {
                        standY++;
                    }
                    result = standY;
                    break;
                }
            }
        }

        cachedIglooKey = key;
        cachedIglooY = result;
        cachedIglooTimeMs = now;
        return result;
    }

    public static int findSpawnerYInLoadedChunk(Level level, int targetX, int targetZ) {
        int chunkX = targetX >> 4;
        int chunkZ = targetZ >> 4;
        LevelChunk chunk = level.getChunk(chunkX, chunkZ);
        if (chunk == null) return Integer.MIN_VALUE;

        int minSearchY = level.getMinY();
        int maxSearchY = level.getMaxY();

        for (int y = minSearchY; y <= maxSearchY; y++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int x = targetX + dx;
                    int z = targetZ + dz;
                    if ((x >> 4) == chunkX && (z >> 4) == chunkZ) {
                        if (chunk.getBlockState(new BlockPos(x, y, z)).is(Blocks.SPAWNER)) {
                            return y;
                        }
                    }
                }
            }
        }
        return Integer.MIN_VALUE;
    }
}
