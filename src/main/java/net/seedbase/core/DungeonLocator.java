package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.seedbase.core.CarvedTerrainHelper.CarvedContext;
import net.seedbase.core.CarvedTerrainHelper.ChunkAquiferCache;
import net.seedbase.core.CarvedTerrainHelper.ChunkCarveCache;
import net.seedbase.core.CarvedTerrainHelper.GeodePlacement;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Accurate Minecraft 26.4 Dungeon (Monster Room) locator.
 * Evaluates Step-3 MonsterRoomFeature attempts against post-carve terrain, aquifers,
 * Step-2 Amethyst Geodes, and Step-3 Mineshaft corridor/room overlays.
 */
public final class DungeonLocator {
    private static final int TILE_CHUNKS = 4;
    private static final int GRID_W = (TILE_CHUNKS + 2) * 16;
    private static final int MAX_CACHED_TILES = 256;

    private static final Identifier ICON_SKELETON = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-skeleton-icon.png");
    private static final Identifier ICON_ZOMBIE = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-zombie-icon.png");
    private static final Identifier ICON_SPIDER = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/dungeon-spider-icon.png");

    private static final Object LOCK = new Object();
    private static long cachedSeed = Long.MIN_VALUE;
    private static RandomState cachedRandomState = null;

    record DungeonChest(int blockX, int blockY, int blockZ, int chunkX, int chunkZ, long lootSeed) {}

    private record TileScanResult(List<StructureLocation> dungeons, List<DungeonChest> chests) {}

    private static final Map<Long, TileScanResult> tileCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, TileScanResult> eldest) {
            return size() > MAX_CACHED_TILES;
        }
    };

    private DungeonLocator() {}

    static void clearCache() {
        synchronized (LOCK) {
            cachedSeed = Long.MIN_VALUE;
            tileCache.clear();
        }
    }

    public static List<StructureLocation> findDungeonsInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ
    ) {
        return findDungeonsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, () -> false);
    }

    /** Stops early when cancelled and returns only part of the dungeons then. Finished tiles stay in the cache. */
    static List<StructureLocation> findDungeonsInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, BooleanSupplier cancelled
    ) {
        List<StructureLocation> results = new ArrayList<>();
        collectRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, results, null, cancelled);
        return results;
    }

    static List<DungeonChest> findDungeonChestsInRegion(long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ) {
        return findDungeonChestsInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, () -> false);
    }

    static List<DungeonChest> findDungeonChestsInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            BooleanSupplier cancelled
    ) {
        List<DungeonChest> chests = new ArrayList<>();
        collectRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, null, chests, cancelled);
        return chests;
    }

    private static void collectRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureLocation> dungeonOut,
            List<DungeonChest> chestOut,
            BooleanSupplier cancelled
    ) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        RandomState rs;
        NoiseBasedChunkGenerator generator;
        HolderLookup.Provider lookup;
        ExactStructureHelper.BiomeContext bctx;
        synchronized (provider) {
            provider.ensureReady(worldSeed, StructureType.Dimension.OVERWORLD);
            rs = provider.getRandomState();
            generator = provider.getActiveGenerator();
            lookup = provider.getRegistryLookup();
            bctx = ExactStructureHelper.createBiomeContext();
        }
        if (rs == null || generator == null || bctx == null
                || !generator.generatorSettings().is(NoiseGeneratorSettings.OVERWORLD)) {
            return;
        }

        synchronized (LOCK) {
            if (cachedSeed != worldSeed || cachedRandomState != rs) {
                tileCache.clear();
                cachedSeed = worldSeed;
                cachedRandomState = rs;
            }
        }
        CarvedContext cctx = CarvedTerrainHelper.getOrCreateContext(worldSeed, rs, generator, lookup);

        int tMinX = Math.floorDiv(minChunkX, TILE_CHUNKS);
        int tMaxX = Math.floorDiv(maxChunkX, TILE_CHUNKS);
        int tMinZ = Math.floorDiv(minChunkZ, TILE_CHUNKS);
        int tMaxZ = Math.floorDiv(maxChunkZ, TILE_CHUNKS);

        List<long[]> missing = new ArrayList<>();
        for (int tx = tMinX; tx <= tMaxX; tx++) {
            for (int tz = tMinZ; tz <= tMaxZ; tz++) {
                long key = CarvedTerrainHelper.packChunkKey(tx, tz);
                TileScanResult cached;
                synchronized (LOCK) {
                    cached = tileCache.get(key);
                }
                if (cached != null) {
                    collectInBounds(cached, minChunkX, minChunkZ, maxChunkX, maxChunkZ, dungeonOut, chestOut);
                } else {
                    missing.add(new long[]{tx, tz, key});
                }
            }
        }

        if (!missing.isEmpty()) {
            List<Map.Entry<Long, TileScanResult>> computed = (missing.size() > 1)
                    ? missing.parallelStream()
                            .filter(t -> !cancelled.getAsBoolean())
                            .map(t -> Map.entry(t[2], scanTile((int) t[0], (int) t[1], cctx, bctx)))
                            .toList()
                    : List.of(Map.entry(missing.get(0)[2],
                            scanTile((int) missing.get(0)[0], (int) missing.get(0)[1], cctx, bctx)));

            synchronized (LOCK) {
                if (cachedSeed == worldSeed) {
                    for (var entry : computed) {
                        tileCache.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            }
            for (var entry : computed) {
                collectInBounds(entry.getValue(), minChunkX, minChunkZ, maxChunkX, maxChunkZ, dungeonOut, chestOut);
            }
        }
    }

    private static void collectInBounds(
            TileScanResult tile,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureLocation> dungeonOut,
            List<DungeonChest> chestOut
    ) {
        if (dungeonOut != null) {
            for (StructureLocation loc : tile.dungeons()) {
                if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                        && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                    dungeonOut.add(loc);
                }
            }
        }
        if (chestOut != null) {
            for (DungeonChest chest : tile.chests()) {
                if (chest.chunkX() >= minChunkX && chest.chunkX() <= maxChunkX
                        && chest.chunkZ() >= minChunkZ && chest.chunkZ() <= maxChunkZ) {
                    chestOut.add(chest);
                }
            }
        }
    }

    private static TileScanResult scanTile(
            int tx, int tz, CarvedContext cctx, ExactStructureHelper.BiomeContext bctx
    ) {
        int tileMinCX = tx * TILE_CHUNKS;
        int tileMinCZ = tz * TILE_CHUNKS;
        int tileOriginX = (tileMinCX - 1) << 4;
        int tileOriginZ = (tileMinCZ - 1) << 4;

        long[] carveBits = CarvedTerrainHelper.carveRegionMask(
                cctx, tileMinCX - 1, tileMinCZ - 1, tileMinCX + TILE_CHUNKS, tileMinCZ + TILE_CHUNKS
        );

        DensitySampler df = cctx.acquireFinalDensitySampler();
        DensityBufferPool pool = cctx.acquireBufferPool();
        SamplerContext sctx = SamplerContext.builder().useBufferArena(pool).enableCaches().build();

        List<StructureLocation> found = new ArrayList<>();
        List<DungeonChest> chests = new ArrayList<>();
        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));
        BiomeManager biomeMgr = new BiomeManager(bctx.biomeResolver(), BiomeManager.obfuscateSeed(cctx.seed));

        try (ChunkAquiferCache aqCache = new ChunkAquiferCache(cctx.rs, cctx.ngs)) {
            final ChunkCarveCache[] fallbackCarve = new ChunkCarveCache[1];
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks = (wx, wy, wz) -> {
                if (wy <= cctx.ngs.noiseSettings().minY()) {
                    return Blocks.BEDROCK.defaultBlockState();
                }
                boolean inTile = wx >= tileOriginX && wx < tileOriginX + GRID_W
                        && wz >= tileOriginZ && wz < tileOriginZ + GRID_W;
                boolean carved;
                if (inTile) {
                    carved = CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, wx, wy, wz);
                } else {
                    if (fallbackCarve[0] == null) {
                        fallbackCarve[0] = new ChunkCarveCache(cctx);
                    }
                    carved = fallbackCarve[0].isCarved(wx, wy, wz);
                }
                if (carved) {
                    BlockState c = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, 0.0);
                    return c != null ? c : Blocks.CAVE_AIR.defaultBlockState();
                }
                float density = df.sampleValue(sctx, wx, wy, wz);
                if (density > 0.0f) {
                    return Blocks.STONE.defaultBlockState();
                }
                BlockState sub = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, density);
                return sub != null ? sub : Blocks.STONE.defaultBlockState();
            };

            List<GeodePlacement> tileGeodes = collectTileGeodes(cctx, tileMinCX, tileMinCZ, preStep3Blocks);
            MineshaftOverlay.TileStarts msStarts = MineshaftOverlay.findIntersectingStarts(
                    cctx, tileMinCX, tileMinCZ, TILE_CHUNKS
            );
            UndergroundStructureOverlay.TileStarts ugStarts = UndergroundStructureOverlay.findIntersectingStarts(
                    cctx, bctx, tileMinCX, tileMinCZ, TILE_CHUNKS
            );
            UndergroundStructureOverlay.TileStarts postStarts = UndergroundStructureOverlay.findPostStep3Starts(
                    cctx, bctx, tileMinCX, tileMinCZ, TILE_CHUNKS
            );
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays = null;
            Map<Long, Map<Long, BlockState>> postStep3ChunkOverlays = null;

            int stepUnderground = GenerationStep.Decoration.UNDERGROUND_STRUCTURES.ordinal();
            for (int cx = tileMinCX; cx < tileMinCX + TILE_CHUNKS; cx++) {
                for (int cz = tileMinCZ; cz < tileMinCZ + TILE_CHUNKS; cz++) {
                    int originX = cx << 4;
                    int originZ = cz << 4;
                    long decSeed = rand.setDecorationSeed(cctx.seed, originX, originZ);

                    for (int pass = 0; pass < 2; pass++) {
                        int featIdx = (pass == 0) ? cctx.idxMonsterRoom : cctx.idxMonsterRoomDeep;
                        int attempts = (pass == 0) ? 10 : 4;
                        rand.setFeatureSeed(decSeed, featIdx, stepUnderground);

                        for (int i = 0; i < attempts; i++) {
                            int rx = originX + rand.nextInt(16);
                            int rz = originZ + rand.nextInt(16);
                            int ry = (pass == 0) ? rand.nextInt(320) : (-58 + rand.nextInt(58));
                            int rxHalf = rand.nextInt(2) + 2;
                            int rzHalf = rand.nextInt(2) + 2;

                            if (ry - 1 < -64) {
                                continue;
                            }
                            int w = rxHalf * 2 + 3;
                            int l = rzHalf * 2 + 3;
                            int x0 = rx - rxHalf - 1;
                            int z0 = rz - rzHalf - 1;

                            List<GeodePlacement> overlapGeodes = findOverlappingGeodes(
                                    tileGeodes, x0, ry - 2, z0, x0 + w - 1, ry + 4, z0 + l - 1
                            );
                            boolean hasMsOverlap = !msStarts.isEmpty()
                                    && msStarts.intersectsBox(x0, ry - 2, z0, x0 + w - 1, ry + 4, z0 + l - 1);
                            boolean hasUgOverlap = !ugStarts.isEmpty()
                                    && ugStarts.intersectsBox(x0, ry - 2, z0, x0 + w - 1, ry + 4, z0 + l - 1);

                            if (overlapGeodes.isEmpty() && !hasMsOverlap && !hasUgOverlap) {
                                if ((CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, rx, ry + 4, rz)
                                        && aqCache.isCarvedNonSolidOrAir(rx, ry + 4, rz))
                                        || (CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, rx, ry - 1, rz)
                                        && aqCache.isCarvedNonSolidOrAir(rx, ry - 1, rz))) {
                                    continue;
                                }
                                if ((CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, x0, ry - 1, z0)
                                        && aqCache.isCarvedNonSolidOrAir(x0, ry - 1, z0))
                                        || (CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, x0 + w - 1, ry - 1, z0)
                                        && aqCache.isCarvedNonSolidOrAir(x0 + w - 1, ry - 1, z0))
                                        || (CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, x0, ry - 1, z0 + l - 1)
                                        && aqCache.isCarvedNonSolidOrAir(x0, ry - 1, z0 + l - 1))
                                        || (CarvedTerrainHelper.isCarved(carveBits, tileOriginX, tileOriginZ, GRID_W, x0 + w - 1, ry - 1, z0 + l - 1)
                                        && aqCache.isCarvedNonSolidOrAir(x0 + w - 1, ry - 1, z0 + l - 1))) {
                                    continue;
                                }
                                // Quick 2-point solid precheck avoids 567-block DensityVolume sampling in sky/open caves.
                                if (!CarvedTerrainHelper.isPostCarveSolid(
                                        df.sampleValue(sctx, x0, ry - 1, z0),
                                        aqCache, carveBits, tileOriginX, tileOriginZ, GRID_W, x0, ry - 1, z0)
                                        || !CarvedTerrainHelper.isPostCarveSolid(
                                        df.sampleValue(sctx, x0, ry + 4, z0),
                                        aqCache, carveBits, tileOriginX, tileOriginZ, GRID_W, x0, ry + 4, z0)) {
                                    continue;
                                }
                            }

                            // Step 3 structures in (cx, cz) always execute before monster_room in the same chunk;
                            // neighbor chunks' ChunkStatus.FEATURES has no guaranteed ordering relative to (cx, cz).
                            Map<Long, BlockState> activeStep3Ov = null;
                            int clipMinX = Math.max(x0, originX), clipMaxX = Math.min(x0 + w - 1, originX + 15);
                            int clipMinZ = Math.max(z0, originZ), clipMaxZ = Math.min(z0 + l - 1, originZ + 15);
                            boolean chunkMs = hasMsOverlap && msStarts.intersectsBox(
                                    clipMinX, ry - 2, clipMinZ, clipMaxX, ry + 4, clipMaxZ
                            );
                            boolean chunkUg = hasUgOverlap && ugStarts.intersectsBox(
                                    clipMinX, ry - 2, clipMinZ, clipMaxX, ry + 4, clipMaxZ
                            );
                            if (chunkMs || chunkUg) {
                                if (step3ChunkOverlays == null) {
                                    step3ChunkOverlays = new HashMap<>();
                                }
                                activeStep3Ov = getOrBuildStep3ChunkOverlay(
                                        step3ChunkOverlays, msStarts, ugStarts,
                                        cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes, cx, cz
                                );
                                if (activeStep3Ov.isEmpty()) {
                                    activeStep3Ov = null;
                                }
                            }

                            // A room that reaches into a neighbouring chunk can meet that neighbour's mineshaft or
                            // trial chamber pieces, but only if the neighbour was decorated first, which vanilla
                            // does not fix. Check the room both ways and leave it out when the answers differ.
                            Map<Long, BlockState> withNeighbourOv = null;
                            if (hasMsOverlap || hasUgOverlap) {
                                for (int ncx = x0 >> 4; ncx <= (x0 + w - 1) >> 4; ncx++) {
                                    for (int ncz = z0 >> 4; ncz <= (z0 + l - 1) >> 4; ncz++) {
                                        if (ncx == cx && ncz == cz) continue;
                                        int nMinX = Math.max(x0, ncx << 4), nMaxX = Math.min(x0 + w - 1, (ncx << 4) + 15);
                                        int nMinZ = Math.max(z0, ncz << 4), nMaxZ = Math.min(z0 + l - 1, (ncz << 4) + 15);
                                        boolean touches = (hasMsOverlap && msStarts.intersectsBox(nMinX, ry - 2, nMinZ, nMaxX, ry + 4, nMaxZ))
                                                || (hasUgOverlap && ugStarts.intersectsBox(nMinX, ry - 2, nMinZ, nMaxX, ry + 4, nMaxZ));
                                        if (!touches) continue;
                                        if (step3ChunkOverlays == null) {
                                            step3ChunkOverlays = new HashMap<>();
                                        }
                                        Map<Long, BlockState> nOv = getOrBuildStep3ChunkOverlay(
                                                step3ChunkOverlays, msStarts, ugStarts,
                                                cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes, ncx, ncz
                                        );
                                        if (nOv.isEmpty()) continue;
                                        if (withNeighbourOv == null) {
                                            withNeighbourOv = activeStep3Ov == null ? new HashMap<>() : new HashMap<>(activeStep3Ov);
                                        }
                                        withNeighbourOv.putAll(nOv);
                                    }
                                }
                            }

                            DensityVolume vol = new DensityVolume(w, 7, l, x0, ry - 2, z0);
                            try (ScopedDensityBuffer buf = sctx.acquireBuffer(vol)) {
                                df.sampleVolume(sctx, buf, vol);
                                boolean ok = isValidRoom(buf, vol, w, l, x0, z0, ry, aqCache, carveBits,
                                        tileOriginX, tileOriginZ, cctx, overlapGeodes, activeStep3Ov);
                                boolean orderDependent = withNeighbourOv != null
                                        && ok != isValidRoom(buf, vol, w, l, x0, z0, ry, aqCache, carveBits,
                                        tileOriginX, tileOriginZ, cctx, overlapGeodes, withNeighbourOv);
                                if (!ok) {
                                    continue;
                                }

                                int chestStartIdx = chests.size();
                                int mob = advancePostPlaceRngAndGetMob(
                                        rand, rx, ry, rz, rxHalf, rzHalf, x0, z0,
                                        buf, vol, aqCache, carveBits, tileOriginX, tileOriginZ,
                                        cctx, overlapGeodes, activeStep3Ov, chests
                                );
                                if (!msStarts.isEmpty() || !ugStarts.isEmpty()) {
                                    step3ChunkOverlays = filterNeighborStep3OverwrittenChests(
                                            chests, chestStartIdx, cx, cz, step3ChunkOverlays,
                                            msStarts, ugStarts, cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes
                                    );
                                }
                                if (!postStarts.isEmpty()) {
                                    if (postStep3ChunkOverlays == null) {
                                        postStep3ChunkOverlays = new HashMap<>();
                                    }
                                    if (step3ChunkOverlays == null) {
                                        step3ChunkOverlays = new HashMap<>();
                                    }
                                    filterOverwrittenChests(
                                            chests, chestStartIdx, postStarts, postStep3ChunkOverlays,
                                            step3ChunkOverlays, msStarts, ugStarts,
                                            cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes
                                    );
                                    if (isOverwrittenByPostStep3(
                                            rx, ry, rz, true, postStarts, postStep3ChunkOverlays,
                                            step3ChunkOverlays, msStarts, ugStarts,
                                            cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes
                                    )) {
                                        continue;
                                    }
                                }
                                if (orderDependent) {
                                    chests.subList(chestStartIdx, chests.size()).clear();
                                    continue;
                                }
                                addCandidate(found, rx, ry, rz, cx, cz, mob);
                            }
                        }
                    }
                }
            }
        } finally {
            cctx.releaseBufferPool(pool);
        }
        if (!found.isEmpty()) {
            confirmWithVanillaReplay(cctx.seed, found, chests);
        }
        return new TileScanResult(List.copyOf(found), List.copyOf(chests));
    }

    /**
     * The scan above is a fast model of MonsterRoomFeature on post-carve terrain. It leaves out features that
     * run earlier in the chunk (sulfur pools and springs in sulfur_caves, for one) and can't see the room's
     * own mossy floor and chest rolls change when blocks differ. So every chunk with a dungeon is replayed
     * with vanilla code (VanillaDecorationReplay): once with its neighbours undecorated and once with all of
     * them decorated first. Only rooms, mobs and chests that come out the same both times are kept.
     */
    private static void confirmWithVanillaReplay(long seed, List<StructureLocation> found, List<DungeonChest> chests) {
        VanillaDecorationReplay.Engine engine = VanillaDecorationReplay.engine(seed);
        if (engine == null) return;
        java.util.Set<Long> chunks = new java.util.LinkedHashSet<>();
        for (StructureLocation l : found) {
            chunks.add(CarvedTerrainHelper.packChunkKey(l.chunkX(), l.chunkZ()));
        }
        for (long key : chunks) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            List<StructureLocation> mine = new ArrayList<>();
            for (StructureLocation l : found) {
                if (l.chunkX() == cx && l.chunkZ() == cz) mine.add(l);
            }
            if (mine.isEmpty()) continue;

            ReplayedRooms alone = replayRooms(engine, cx, cz, false);
            // Only rooms that come out both times are kept, so without one here the costly second replay is pointless.
            ReplayedRooms late = alone.mobs().isEmpty() ? alone : replayRooms(engine, cx, cz, true);
            found.removeAll(mine);
            for (StructureLocation l : mine) {
                chests.removeIf(c -> c.blockY() == l.blockY()
                        && Math.abs(c.blockX() - l.blockX()) <= 3 && Math.abs(c.blockZ() - l.blockZ()) <= 3);
            }
            for (var e : alone.mobs().entrySet()) {
                Integer lateMob = late.mobs().get(e.getKey());
                if (lateMob == null || !lateMob.equals(e.getValue())) continue;
                BlockPos p = e.getKey();
                addCandidate(found, p.getX(), p.getY(), p.getZ(), cx, cz, e.getValue());
            }
            for (ReplayedChest c : alone.chests()) {
                if (late.chests().contains(c) && alone.mobs().containsKey(c.spawner()) && late.mobs().containsKey(c.spawner())
                        && alone.mobs().get(c.spawner()).equals(late.mobs().get(c.spawner()))) {
                    chests.add(c.chest());
                }
            }
        }
    }

    private record ReplayedChest(BlockPos spawner, DungeonChest chest) {}

    private record ReplayedRooms(Map<BlockPos, Integer> mobs, List<ReplayedChest> chests) {}

    /**
     * Monster rooms vanilla places in chunk (cx, cz) that still hold their spawner once the later
     * structure steps (strongholds) have run, with the spawner mob and the chests' loot seeds.
     */
    private static ReplayedRooms replayRooms(VanillaDecorationReplay.Engine engine, int cx, int cz, boolean neighboursFirst) {
        int step = GenerationStep.Decoration.UNDERGROUND_STRUCTURES.ordinal();
        int lastStep = GenerationStep.Decoration.UNDERGROUND_DECORATION.ordinal();
        java.util.Set<Integer> rooms = java.util.Set.of(
                engine.featureIndex(step, "monster_room"), engine.featureIndex(step, "monster_room_deep"));
        VanillaDecorationReplay.Region region = engine.newRegion();
        if (neighboursFirst) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dz != 0) {
                        region.decorate(cx + dx, cz + dz, lastStep, -1, java.util.Set.of(), null);
                    }
                }
            }
        }
        List<BlockPos> origins = new ArrayList<>();
        region.decorate(cx, cz, lastStep, -1, step, rooms, (s, i, pos) -> origins.add(pos));
        Map<BlockPos, Integer> mobs = new java.util.LinkedHashMap<>();
        List<ReplayedChest> roomChests = new ArrayList<>();
        for (BlockPos origin : origins) {
            if (!region.read(origin.getX(), origin.getY(), origin.getZ()).is(Blocks.SPAWNER)) continue;
            if (!(region.blockEntity(origin) instanceof net.minecraft.world.level.block.entity.SpawnerBlockEntity spawner)) continue;
            String id = spawner.saveCustomOnly(engine.ra).getCompoundOrEmpty("SpawnData")
                    .getCompoundOrEmpty("entity").getStringOr("id", "");
            int mob = switch (id) {
                case "minecraft:skeleton" -> 0;
                case "minecraft:spider" -> 3;
                case "minecraft:zombie" -> 1;
                default -> -1;
            };
            if (mob < 0) continue;
            mobs.put(origin, mob);
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos c = origin.offset(dx, 0, dz);
                    if (region.blockEntity(c) instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity chest
                            && region.read(c.getX(), c.getY(), c.getZ()).is(Blocks.CHEST)) {
                        roomChests.add(new ReplayedChest(origin, new DungeonChest(
                                c.getX(), c.getY(), c.getZ(), c.getX() >> 4, c.getZ() >> 4, chest.getLootTableSeed())));
                    }
                }
            }
        }
        if (!neighboursFirst) {
            // A room can put its chest in the next chunk over. When that chunk is decorated after this
            // one, its own structures may overwrite the chest; keep only chests that survive that too.
            java.util.Set<Long> later = new java.util.LinkedHashSet<>();
            for (ReplayedChest c : roomChests) {
                int ccx = c.chest().blockX() >> 4, ccz = c.chest().blockZ() >> 4;
                if (ccx != cx || ccz != cz) later.add(CarvedTerrainHelper.packChunkKey(ccx, ccz));
            }
            for (long key : later) {
                region.decorate((int) (key >> 32), (int) key, lastStep, -1, java.util.Set.of(), null);
            }
            if (!later.isEmpty()) {
                roomChests.removeIf(c -> !region.read(c.chest().blockX(), c.chest().blockY(), c.chest().blockZ()).is(Blocks.CHEST));
            }
        }
        return new ReplayedRooms(mobs, roomChests);
    }

    private static List<GeodePlacement> collectTileGeodes(
            CarvedContext cctx,
            int tileMinCX,
            int tileMinCZ,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks
    ) {
        List<GeodePlacement> geodes = null;
        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));
        int stepLocalMod = GenerationStep.Decoration.LOCAL_MODIFICATIONS.ordinal();
        for (int gcx = tileMinCX - 1; gcx <= tileMinCX + TILE_CHUNKS; gcx++) {
            for (int gcz = tileMinCZ - 1; gcz <= tileMinCZ + TILE_CHUNKS; gcz++) {
                int ox = gcx << 4;
                int oz = gcz << 4;
                long decSeed = rand.setDecorationSeed(cctx.seed, ox, oz);
                rand.setFeatureSeed(decSeed, cctx.idxAmethystGeode, stepLocalMod);
                if (rand.nextFloat() >= 1.0f / 24.0f) {
                    continue;
                }
                int wx = ox + rand.nextInt(16);
                int wz = oz + rand.nextInt(16);
                int wy = Mth.randomBetweenInclusive(rand, -58, 30);
                GeodePlacement gp = GeodePlacement.evaluate(cctx, rand, wx, wy, wz, preStep3Blocks);
                if (gp != null) {
                    if (geodes == null) {
                        geodes = new ArrayList<>();
                    }
                    geodes.add(gp);
                }
            }
        }
        return geodes != null ? geodes : List.of();
    }

    private static List<GeodePlacement> findOverlappingGeodes(
            List<GeodePlacement> tileGeodes,
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ
    ) {
        if (tileGeodes.isEmpty()) {
            return List.of();
        }
        List<GeodePlacement> hits = null;
        for (GeodePlacement gp : tileGeodes) {
            if (gp.overlapsBox(minX, minY, minZ, maxX, maxY, maxZ)) {
                if (hits == null) {
                    hits = new ArrayList<>(2);
                }
                hits.add(gp);
            }
        }
        return hits != null ? hits : List.of();
    }

    private static CarvedTerrainHelper.BlockStateLookup withGeodes(
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            CarvedContext cctx,
            List<GeodePlacement> tileGeodes
    ) {
        if (tileGeodes.isEmpty()) {
            return baseBlocks;
        }
        return (gwx, gwy, gwz) -> {
            for (GeodePlacement gp : tileGeodes) {
                int g = gp.classifyBlock(cctx.geodeNoise, gwx, gwy, gwz);
                if (g == CarvedTerrainHelper.GEODE_AIR) return Blocks.CAVE_AIR.defaultBlockState();
                if (g == CarvedTerrainHelper.GEODE_SOLID) return Blocks.CALCITE.defaultBlockState();
            }
            return baseBlocks.getBlock(gwx, gwy, gwz);
        };
    }

    private static Map<Long, BlockState> getOrBuildStep3ChunkOverlay(
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays,
            MineshaftOverlay.TileStarts msStarts,
            UndergroundStructureOverlay.TileStarts ugStarts,
            CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks,
            List<GeodePlacement> tileGeodes,
            int chunkX,
            int chunkZ
    ) {
        long cKey = CarvedTerrainHelper.packChunkKey(chunkX, chunkZ);
        Map<Long, BlockState> existing = step3ChunkOverlays.get(cKey);
        if (existing != null) {
            return existing;
        }
        CarvedTerrainHelper.BlockStateLookup baseWithGeodes = withGeodes(preStep3Blocks, cctx, tileGeodes);
        Map<Long, BlockState> built = msStarts.isEmpty()
                ? new HashMap<>()
                : MineshaftOverlay.buildChunkOverrides(
                        msStarts, cctx, bctx, biomeMgr, baseWithGeodes, chunkX, chunkZ
                );
        if (!ugStarts.isEmpty()) {
            UndergroundStructureOverlay.applyChunkOverrides(
                    ugStarts, cctx, bctx, biomeMgr, baseWithGeodes, built, chunkX, chunkZ
            );
        }
        step3ChunkOverlays.put(cKey, built);
        return built;
    }

    private static Map<Long, BlockState> getOrBuildPostStep3ChunkOverlay(
            Map<Long, Map<Long, BlockState>> postStep3ChunkOverlays,
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays,
            MineshaftOverlay.TileStarts msStarts,
            UndergroundStructureOverlay.TileStarts ugStarts,
            UndergroundStructureOverlay.TileStarts postStarts,
            CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks,
            List<GeodePlacement> tileGeodes,
            int chunkX,
            int chunkZ
    ) {
        long cKey = CarvedTerrainHelper.packChunkKey(chunkX, chunkZ);
        Map<Long, BlockState> existing = postStep3ChunkOverlays.get(cKey);
        if (existing != null) {
            return existing;
        }
        Map<Long, BlockState> step3Ov = (msStarts.isEmpty() && ugStarts.isEmpty())
                ? Map.of()
                : getOrBuildStep3ChunkOverlay(
                        step3ChunkOverlays, msStarts, ugStarts,
                        cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes, chunkX, chunkZ
                );
        CarvedTerrainHelper.BlockStateLookup baseWithGeodes = withGeodes(preStep3Blocks, cctx, tileGeodes);
        CarvedTerrainHelper.BlockStateLookup postBase = step3Ov.isEmpty()
                ? baseWithGeodes
                : (wx, wy, wz) -> {
                    BlockState ov = step3Ov.get(MineshaftOverlay.packPos(wx, wy, wz));
                    return ov != null ? ov : baseWithGeodes.getBlock(wx, wy, wz);
                };
        Map<Long, BlockState> postOv = new HashMap<>();
        UndergroundStructureOverlay.applyChunkOverrides(
                postStarts, cctx, bctx, biomeMgr, postBase, postOv, chunkX, chunkZ
        );
        postStep3ChunkOverlays.put(cKey, postOv);
        return postOv;
    }

    private static boolean isOverwrittenByPostStep3(
            int wx, int wy, int wz,
            boolean preserveSpawner,
            UndergroundStructureOverlay.TileStarts postStarts,
            Map<Long, Map<Long, BlockState>> postStep3ChunkOverlays,
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays,
            MineshaftOverlay.TileStarts msStarts,
            UndergroundStructureOverlay.TileStarts ugStarts,
            CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks,
            List<GeodePlacement> tileGeodes
    ) {
        if (!postStarts.intersectsBox(wx, wy, wz, wx, wy, wz)) {
            return false;
        }
        Map<Long, BlockState> postOv = getOrBuildPostStep3ChunkOverlay(
                postStep3ChunkOverlays, step3ChunkOverlays, msStarts, ugStarts, postStarts,
                cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes, wx >> 4, wz >> 4
        );
        BlockState ov = postOv.get(MineshaftOverlay.packPos(wx, wy, wz));
        if (ov == null) {
            return false;
        }
        return !preserveSpawner || !ov.is(Blocks.SPAWNER);
    }

    private static Map<Long, Map<Long, BlockState>> filterNeighborStep3OverwrittenChests(
            List<DungeonChest> chests,
            int fromIndex,
            int spawnerChunkX,
            int spawnerChunkZ,
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays,
            MineshaftOverlay.TileStarts msStarts,
            UndergroundStructureOverlay.TileStarts ugStarts,
            CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks,
            List<GeodePlacement> tileGeodes
    ) {
        // A chest spilling into a neighbor chunk is overwritten if that neighbor's Step-3 structures run later
        // (and typically fails adj==1 if that neighbor ran earlier), so filter Step-3 overrides in that chunk.
        for (int i = chests.size() - 1; i >= fromIndex; i--) {
            DungeonChest c = chests.get(i);
            if (c.chunkX() == spawnerChunkX && c.chunkZ() == spawnerChunkZ) {
                continue;
            }
            int bx = c.blockX(), by = c.blockY(), bz = c.blockZ();
            if (!msStarts.intersectsBox(bx, by, bz, bx, by, bz)
                    && !ugStarts.intersectsBox(bx, by, bz, bx, by, bz)) {
                continue;
            }
            if (step3ChunkOverlays == null) {
                step3ChunkOverlays = new HashMap<>();
            }
            Map<Long, BlockState> neighborOv = getOrBuildStep3ChunkOverlay(
                    step3ChunkOverlays, msStarts, ugStarts,
                    cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes, c.chunkX(), c.chunkZ()
            );
            BlockState ov = neighborOv.get(MineshaftOverlay.packPos(bx, by, bz));
            if (ov != null && !ov.is(Blocks.CHEST)) {
                chests.remove(i);
            }
        }
        return step3ChunkOverlays;
    }

    private static void filterOverwrittenChests(
            List<DungeonChest> chests,
            int fromIndex,
            UndergroundStructureOverlay.TileStarts postStarts,
            Map<Long, Map<Long, BlockState>> postStep3ChunkOverlays,
            Map<Long, Map<Long, BlockState>> step3ChunkOverlays,
            MineshaftOverlay.TileStarts msStarts,
            UndergroundStructureOverlay.TileStarts ugStarts,
            CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup preStep3Blocks,
            List<GeodePlacement> tileGeodes
    ) {
        for (int i = chests.size() - 1; i >= fromIndex; i--) {
            DungeonChest c = chests.get(i);
            if (isOverwrittenByPostStep3(
                    c.blockX(), c.blockY(), c.blockZ(), false, postStarts, postStep3ChunkOverlays,
                    step3ChunkOverlays, msStarts, ugStarts, cctx, bctx, biomeMgr, preStep3Blocks, tileGeodes
            )) {
                chests.remove(i);
            }
        }
    }

    /**
     * MonsterRoomFeature's checks: solid floor and ceiling under the whole room, and between one and
     * five two-high openings in the wall ring.
     */
    private static boolean isValidRoom(
            ScopedDensityBuffer buf, DensityVolume vol, int w, int l, int x0, int z0, int ry,
            ChunkAquiferCache aqCache, long[] carveBits, int tileOriginX, int tileOriginZ,
            CarvedContext cctx, List<GeodePlacement> geodes, Map<Long, BlockState> step3Ov
    ) {
        int openings = 0;
        for (int lx = 0; lx < w; lx++) {
            for (int lz = 0; lz < l; lz++) {
                int wx = x0 + lx;
                int wz = z0 + lz;
                if (!isEffectiveSolid(buf.get(vol.indexUnchecked(lx, 1, lz)), aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry - 1, wz)
                        || !isEffectiveSolid(buf.get(vol.indexUnchecked(lx, 6, lz)), aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry + 4, wz)) {
                    return false;
                }
                if (lx == 0 || lx == w - 1 || lz == 0 || lz == l - 1) {
                    boolean a0 = isEffectiveAir(buf.get(vol.indexUnchecked(lx, 2, lz)), aqCache, carveBits,
                            tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry, wz);
                    if (a0) {
                        boolean a1 = isEffectiveAir(buf.get(vol.indexUnchecked(lx, 3, lz)), aqCache, carveBits,
                                tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry + 1, wz);
                        if (a1 && ++openings > 5) {
                            return false;
                        }
                    }
                }
            }
        }
        return openings >= 1;
    }

    private static boolean isEffectiveSolid(
            float density,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int tileOriginX,
            int tileOriginZ,
            CarvedContext cctx,
            List<GeodePlacement> geodes,
            Map<Long, BlockState> step3Ov,
            int wx, int wy, int wz
    ) {
        if (step3Ov != null) {
            BlockState ov = step3Ov.get(MineshaftOverlay.packPos(wx, wy, wz));
            if (ov != null) {
                return ov.isSolid();
            }
        }
        for (int i = 0; i < geodes.size(); i++) {
            int g = geodes.get(i).classifyBlock(cctx.geodeNoise, wx, wy, wz);
            if (g != CarvedTerrainHelper.GEODE_UNCHANGED) {
                return g == CarvedTerrainHelper.GEODE_SOLID;
            }
        }
        return CarvedTerrainHelper.isPostCarveSolid(
                density, aqCache, carveBits, tileOriginX, tileOriginZ, GRID_W, wx, wy, wz
        );
    }

    private static boolean isEffectiveAir(
            float density,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int tileOriginX,
            int tileOriginZ,
            CarvedContext cctx,
            List<GeodePlacement> geodes,
            Map<Long, BlockState> step3Ov,
            int wx, int wy, int wz
    ) {
        if (step3Ov != null) {
            BlockState ov = step3Ov.get(MineshaftOverlay.packPos(wx, wy, wz));
            if (ov != null) {
                return ov.isAir();
            }
        }
        for (int i = 0; i < geodes.size(); i++) {
            int g = geodes.get(i).classifyBlock(cctx.geodeNoise, wx, wy, wz);
            if (g != CarvedTerrainHelper.GEODE_UNCHANGED) {
                return g == CarvedTerrainHelper.GEODE_AIR;
            }
        }
        return CarvedTerrainHelper.isPostCarveAir(
                density, aqCache, carveBits, tileOriginX, tileOriginZ, GRID_W, wx, wy, wz
        );
    }

    private static int advancePostPlaceRngAndGetMob(
            WorldgenRandom rand,
            int rx, int ry, int rz,
            int rxHalf, int rzHalf,
            int x0, int z0,
            ScopedDensityBuffer buf,
            DensityVolume vol,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int tileOriginX,
            int tileOriginZ,
            CarvedContext cctx,
            List<GeodePlacement> geodes,
            Map<Long, BlockState> step3Ov,
            List<DungeonChest> chestOut
    ) {
        int xMin = -rxHalf - 1;
        int xMax = rxHalf + 1;
        int zMin = -rzHalf - 1;
        int zMax = rzHalf + 1;
        for (int dx = xMin; dx <= xMax; dx++) {
            for (int dz = zMin; dz <= zMax; dz++) {
                int wx = rx + dx;
                int wz = rz + dz;
                int lx = wx - x0;
                int lz = wz - z0;
                boolean solid = isEffectiveSolid(buf.get(vol.indexUnchecked(lx, 1, lz)), aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry - 1, wz);
                boolean belowSolid = isEffectiveSolid(buf.get(vol.indexUnchecked(lx, 0, lz)), aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, ry - 2, wz);
                if (solid && belowSolid) {
                    rand.nextInt(4);
                }
            }
        }
        int prevChestX = Integer.MIN_VALUE;
        int prevChestZ = Integer.MIN_VALUE;
        for (int c = 0; c < 2; c++) {
            for (int t = 0; t < 3; t++) {
                int cx = rx + rand.nextInt(rxHalf * 2 + 1) - rxHalf;
                int cz = rz + rand.nextInt(rzHalf * 2 + 1) - rzHalf;
                if (cx == prevChestX && cz == prevChestZ) {
                    continue;
                }
                int adj = 0;
                if (cx == rx - rxHalf && isWallBlockSolid(buf, vol, x0, z0, ry, aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, cx - 1, ry, cz)) adj++;
                if (cx == rx + rxHalf && isWallBlockSolid(buf, vol, x0, z0, ry, aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, cx + 1, ry, cz)) adj++;
                if (cz == rz - rzHalf && isWallBlockSolid(buf, vol, x0, z0, ry, aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, cx, ry, cz - 1)) adj++;
                if (cz == rz + rzHalf && isWallBlockSolid(buf, vol, x0, z0, ry, aqCache, carveBits,
                        tileOriginX, tileOriginZ, cctx, geodes, step3Ov, cx, ry, cz + 1)) adj++;
                // Placed chest blocks count as solid horizontal neighbors in MonsterRoomFeature
                if (prevChestX != Integer.MIN_VALUE
                        && Math.abs(cx - prevChestX) + Math.abs(cz - prevChestZ) == 1) {
                    adj++;
                }
                if (adj == 1) {
                    long lootSeed = rand.nextLong();
                    chestOut.add(new DungeonChest(cx, ry, cz, cx >> 4, cz >> 4, lootSeed));
                    prevChestX = cx;
                    prevChestZ = cz;
                    break;
                }
            }
        }
        return rand.nextInt(4);
    }

    private static boolean isWallBlockSolid(
            ScopedDensityBuffer buf,
            DensityVolume vol,
            int x0, int z0, int roomY,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int tileOriginX, int tileOriginZ,
            CarvedContext cctx,
            List<GeodePlacement> geodes,
            Map<Long, BlockState> step3Ov,
            int wx, int wy, int wz
    ) {
        int lx = wx - x0;
        int lz = wz - z0;
        int ly = wy - (roomY - 2);
        return isEffectiveSolid(buf.get(vol.indexUnchecked(lx, ly, lz)), aqCache, carveBits,
                tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, wy, wz)
                && isEffectiveSolid(buf.get(vol.indexUnchecked(lx, ly - 1, lz)), aqCache, carveBits,
                tileOriginX, tileOriginZ, cctx, geodes, step3Ov, wx, wy - 1, wz);
    }

    private static void addCandidate(List<StructureLocation> out, int rx, int ry, int rz, int cx, int cz, int mob) {
        String mobName;
        Identifier icon;
        if (mob == 0) {
            mobName = "Skeleton";
            icon = ICON_SKELETON;
        } else if (mob == 3) {
            mobName = "Spider";
            icon = ICON_SPIDER;
        } else {
            mobName = "Zombie";
            icon = ICON_ZOMBIE;
        }
        out.add(new StructureLocation(StructureType.DUNGEON, rx, ry, rz, cx, cz, "Dungeon (" + mobName + ")", icon));
    }
}
