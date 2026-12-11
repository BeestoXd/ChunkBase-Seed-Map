package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.VeryBiasedToBottomInt;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.CarverOutput;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.CanyonWorldCarver;
import net.minecraft.world.level.levelgen.carver.CaveWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.4 carver locator for Ravines ({@code minecraft:canyon})
 * and Caves ({@code minecraft:cave} and {@code minecraft:cave_extra_underground}).
 * Note: all 56 Overworld biomes share carver indices {@code 0=cave}, {@code 1=cave_extra_underground},
 * and {@code 2=canyon}.
 *
 * <p>Filters out phantom sky-only carver rolls whose entire tunnel stays above solid ground
 * (i.e. {@code OCEAN_FLOOR_WG}) and snaps above-ground tunnel entries to their first carved
 * underground rock voxel so waypoints never float in empty sky.
 */
final class CarverLocator {
    private static final IntProvider CAVE_COUNT = VeryBiasedToBottomInt.of(0, 14);
    private static final int CERTAIN_UNDERGROUND_Y = 10;

    private static volatile HolderLookup.Provider cachedLookup = null;
    private static volatile WorldCarver[] cachedCarvers = null;

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> CAVE_CACHE =
            ExactStructureHelper.createLruCache(1536);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> RAVINE_CACHE =
            ExactStructureHelper.createLruCache(1024);

    private CarverLocator() {}

    static List<StructureCalculator.StructureLocation> findRavinesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        WorldCarver[] carvers = getCarvers();
        WorldCarver canyon = (carvers.length > 2) ? carvers[2] : null;
        ExactStructureHelper.BiomeContext biomeCtx = ExactStructureHelper.createBiomeContext();
        VerticalAnchor.Context wgc = (biomeCtx != null)
                ? VerticalAnchor.Context.from(biomeCtx.generator(), biomeCtx.heightAcc())
                : null;
        Map<Long, Integer> ofCache = (biomeCtx != null) ? new HashMap<>() : null;
        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                Optional<StructureCalculator.StructureLocation> cached = RAVINE_CACHE.get(key);
                if (cached != null) {
                    cached.ifPresent(results::add);
                    continue;
                }

                Optional<StructureCalculator.StructureLocation> computed = computeRavine(
                        worldSeed, cx, cz, canyon, biomeCtx, wgc, ofCache, rand
                );
                if (biomeCtx != null && canyon instanceof CanyonWorldCarver) {
                    RAVINE_CACHE.put(key, computed);
                }
                computed.ifPresent(results::add);
            }
        }
        return results;
    }

    private static Optional<StructureCalculator.StructureLocation> computeRavine(
            long worldSeed,
            int cx,
            int cz,
            WorldCarver canyon,
            ExactStructureHelper.BiomeContext biomeCtx,
            VerticalAnchor.Context wgc,
            Map<Long, Integer> ofCache,
            WorldgenRandom rand
    ) {
        rand.setLargeFeatureSeed(worldSeed + 2L, cx, cz);
        boolean isStart = (canyon != null) ? canyon.isStartChunk(rand) : (rand.nextFloat() < 0.01f);
        if (!isStart) {
            return Optional.empty();
        }

        int wx = (cx << 4) + rand.nextInt(16);
        int wy = Mth.randomBetweenInclusive(rand, 10, 67);
        int wz = (cz << 4) + rand.nextInt(16);

        if (biomeCtx == null || !(canyon instanceof CanyonWorldCarver cwc)) {
            return Optional.of(new StructureCalculator.StructureLocation(
                    StructureType.RAVINE, wx, wy, wz, cx, cz
            ));
        }

        BlockPos rockHit = findRavineCarvedCenter(worldSeed, cwc, wgc, biomeCtx, ofCache, cx, cz);
        if (rockHit == null) {
            return Optional.empty();
        }
        rockHit = snapToOpenCarvedVoxel(worldSeed, biomeCtx, rockHit);
        return Optional.of(new StructureCalculator.StructureLocation(
                StructureType.RAVINE, rockHit.getX(), rockHit.getY(), rockHit.getZ(), cx, cz
        ));
    }

    /**
     * Walks the canyon spline once (~100 steps) to find the ravine's middle chunks first, then
     * runs {@code CanyonWorldCarver#carve} on the first chunk intersecting solid underground terrain
     * and returns an interior carved voxel near the chasm centroid so pins land inside the ravine
     * rather than in stone behind the start point.
     */
    private static BlockPos findRavineCarvedCenter(
            long worldSeed,
            CanyonWorldCarver canyon,
            VerticalAnchor.Context wgc,
            ExactStructureHelper.BiomeContext biomeCtx,
            Map<Long, Integer> ofCache,
            int cx,
            int cz
    ) {
        WorldgenRandom cr = new WorldgenRandom(new LegacyRandomSource(0L));
        cr.setLargeFeatureSeed(worldSeed + 2L, cx, cz);
        cr.nextFloat();

        double x = (cx << 4) + cr.nextInt(16);
        double y = canyon.y().sample(cr, wgc);
        double z = (cz << 4) + cr.nextInt(16);
        float yRot = cr.nextFloat() * ((float) Math.PI * 2.0f);
        float xRot = canyon.verticalRotation().sample(cr);
        canyon.shape().yScale().sample(cr);
        canyon.shape().thickness().sample(cr);
        int maxDist = (canyon.getRange() * 2 - 1) * 16;
        int dist = (int) (maxDist * canyon.shape().distanceFactor().sample(cr));
        RandomSource tr = RandomSource.createThreadLocalInstance(cr.nextLong());

        int depth = wgc.height();
        int widthSmoothness = canyon.shape().widthSmoothness();
        for (int yi = 0; yi < depth; yi++) {
            if (yi == 0 || tr.nextInt(widthSmoothness) == 0) {
                tr.nextFloat();
                tr.nextFloat();
            }
        }

        int minYBound = biomeCtx.heightAcc().getMinY() + 1;
        List<BlockPos> spineSteps = new ArrayList<>(Math.max(16, dist));
        float dyRot = 0.0f;
        float dxRot = 0.0f;
        for (int step = 0; step < dist; step++) {
            canyon.shape().horizontalRadiusFactor().sample(tr);
            tr.nextFloat();
            float cosX = Mth.cos(xRot);
            x += Mth.cos(yRot) * cosX;
            y += Mth.sin(xRot);
            z += Mth.sin(yRot) * cosX;
            xRot = xRot * 0.7f + dxRot * 0.05f;
            yRot += dyRot * 0.05f;
            dxRot *= 0.8f;
            dyRot *= 0.5f;
            dxRot += (tr.nextFloat() - tr.nextFloat()) * tr.nextFloat() * 2.0f;
            dyRot += (tr.nextFloat() - tr.nextFloat()) * tr.nextFloat() * 4.0f;
            if (tr.nextInt(4) == 0) continue;

            int ix = Mth.floor(x);
            int iy = Mth.floor(y);
            int iz = Mth.floor(z);
            if (iy < minYBound || iy >= 312) continue;
            spineSteps.add(new BlockPos(ix, iy, iz));
        }

        if (!spineSteps.isEmpty()) {
            int n = spineSteps.size();
            int mid = n / 2;
            Set<Long> seenChunks = new HashSet<>();
            BlockPos surfaceFallback = null;
            for (int delta = 0; delta <= n; delta++) {
                int idx = (delta == 0) ? mid : ((delta % 2 == 1) ? mid - (delta + 1) / 2 : mid + delta / 2);
                if (idx < 0 || idx >= n) continue;
                BlockPos s = spineSteps.get(idx);
                int tcx = s.getX() >> 4;
                int tcz = s.getZ() >> 4;
                long chunkKey = ((long) tcx << 32) | (tcz & 0xFFFFFFFFL);
                if (!seenChunks.add(chunkKey)) continue;

                RavineCandidate cand = pickCarvedInteriorInChunk(worldSeed, canyon, wgc, biomeCtx, ofCache, cx, cz, tcx, tcz);
                if (cand != null) {
                    if (cand.hasSolidRoof()) {
                        return cand.pos();
                    }
                    if (surfaceFallback == null) {
                        surfaceFallback = cand.pos();
                    }
                }
            }
            if (surfaceFallback != null) {
                return surfaceFallback;
            }
        }

        return findFirstRavineRockCarveFallback(worldSeed, canyon, wgc, biomeCtx, ofCache, cx, cz);
    }

    private record RavineCandidate(BlockPos pos, boolean hasSolidRoof) {}

    private static RavineCandidate pickCarvedInteriorInChunk(
            long worldSeed,
            CanyonWorldCarver canyon,
            VerticalAnchor.Context wgc,
            ExactStructureHelper.BiomeContext biomeCtx,
            Map<Long, Integer> ofCache,
            int startCx,
            int startCz,
            int tcx,
            int tcz
    ) {
        int minY = biomeCtx.heightAcc().getMinY() + 1;
        int maxY = 312;
        int ySpan = maxY - minY + 1;
        int baseWX = tcx << 4;
        int baseWZ = tcz << 4;

        int[] lazyOf = new int[256];
        Arrays.fill(lazyOf, Integer.MIN_VALUE);
        BitSet carvedBits = new BitSet(ySpan << 8);
        int[] cap = {256};
        int[][] packedRef = {new int[cap[0]]};
        int[] count = {0};
        long[] sums = new long[3];

        WorldgenRandom carveRand = new WorldgenRandom(new LegacyRandomSource(0L));
        carveRand.setLargeFeatureSeed(worldSeed + 2L, startCx, startCz);
        carveRand.nextFloat();

        canyon.carve(wgc, carveRand, new ChunkPos(tcx, tcz), new ChunkPos(startCx, startCz), new CarverOutput() {
            @Override
            public void carve(int lx, int ly, int lz) {
                if (ly < minY || ly > maxY) return;
                int x = lx & 15;
                int z = lz & 15;
                int colIdx = (z << 4) | x;
                int colOf = lazyOf[colIdx];
                if (colOf == Integer.MIN_VALUE) {
                    int wx = baseWX + x;
                    int wz = baseWZ + z;
                    if (ly > CERTAIN_UNDERGROUND_Y) {
                        int coarse = getOceanFloorCoarse8(biomeCtx, ofCache, wx, wz);
                        if (ly > coarse + 6) {
                            return;
                        }
                    }
                    colOf = getOceanFloorExact(biomeCtx, wx, wz);
                    lazyOf[colIdx] = colOf;
                }
                if (ly > CERTAIN_UNDERGROUND_Y && ly > colOf - 2) {
                    return;
                }

                int code = ((ly - minY) << 8) | colIdx;
                if (carvedBits.get(code)) return;
                carvedBits.set(code);
                if (count[0] == packedRef[0].length) {
                    packedRef[0] = Arrays.copyOf(packedRef[0], packedRef[0].length * 2);
                }
                packedRef[0][count[0]++] = code;
                sums[0] += x;
                sums[1] += ly;
                sums[2] += z;
            }

            @Override
            public int minY() {
                return minY;
            }

            @Override
            public int maxY() {
                return maxY;
            }
        });

        int n = count[0];
        if (n == 0) return null;

        double avgX = (double) sums[0] / n;
        double avgY = (double) sums[1] / n;
        double avgZ = (double) sums[2] / n;
        int[] packed = packedRef[0];

        // 4 tiers prioritizing deep interior voxels well below surface/ocean-floor:
        // 0: 6-neighbor interior & >=5 blocks below oceanFloor
        // 1: 4+ neighbor interior & >=3 blocks below oceanFloor
        // 2: 6-neighbor interior
        // 3: any carved voxel
        int[] bestCode = {-1, -1, -1, -1};
        double[] bestDist = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        for (int i = 0; i < n; i++) {
            int code = packed[i];
            int yOff = code >>> 8;
            int colIdx = code & 255;
            int z = colIdx >>> 4;
            int x = colIdx & 15;
            int ly = yOff + minY;
            int colOf = lazyOf[colIdx];

            int nbrs = countCarvedNeighbors(carvedBits, code, x, z, yOff, ySpan);
            int tier;
            if (nbrs == 6 && (ly <= CERTAIN_UNDERGROUND_Y || ly <= colOf - 5)) {
                tier = 0;
            } else if (nbrs >= 4 && (ly <= CERTAIN_UNDERGROUND_Y || ly <= colOf - 3)) {
                tier = 1;
            } else if (nbrs == 6) {
                tier = 2;
            } else {
                tier = 3;
            }

            double d2 = distSq(x - avgX, ly - avgY, z - avgZ);
            if (d2 < bestDist[tier]) {
                bestDist[tier] = d2;
                bestCode[tier] = code;
            }
        }

        var gen = biomeCtx.generator();
        var ha = biomeCtx.heightAcc();
        var rs = biomeCtx.randomState();
        int fallbackCode = -1;
        for (int tier = 0; tier < 4; tier++) {
            int code = bestCode[tier];
            if (code < 0) continue;
            if (fallbackCode < 0) fallbackCode = code;
            int wx = baseWX + (code & 15);
            int wy = (code >>> 8) + minY;
            int wz = baseWZ + ((code >>> 4) & 15);
            if (isSolidCarveableColumnWithRoof(gen, ha, rs, wx, wy, wz)) {
                return new RavineCandidate(new BlockPos(wx, wy, wz), true);
            }
        }

        // Fast fallback scan when the nearest center sits directly beneath an aquifer/surface water pocket:
        // sample across the interior voxels to find the closest one with solid pre-carve rock and 4-block solid roof.
        int bestSolidCode = -1;
        double bestSolidD2 = Double.MAX_VALUE;
        int stride = Math.max(1, n / 48);
        for (int i = 0; i < n; i += stride) {
            int code = packed[i];
            int yOff = code >>> 8;
            int colIdx = code & 255;
            int z = colIdx >>> 4;
            int x = colIdx & 15;
            int ly = yOff + minY;
            if (countCarvedNeighbors(carvedBits, code, x, z, yOff, ySpan) < 4) continue;
            double d2 = distSq(x - avgX, ly - avgY, z - avgZ);
            if (d2 >= bestSolidD2) continue;
            int wx = baseWX + x;
            int wz = baseWZ + z;
            if (isSolidCarveableColumnWithRoof(gen, ha, rs, wx, ly, wz)) {
                bestSolidD2 = d2;
                bestSolidCode = code;
            }
        }
        if (bestSolidCode >= 0) {
            return new RavineCandidate(new BlockPos(
                    baseWX + (bestSolidCode & 15),
                    (bestSolidCode >>> 8) + minY,
                    baseWZ + ((bestSolidCode >>> 4) & 15)
            ), true);
        }

        if (fallbackCode >= 0) {
            return new RavineCandidate(new BlockPos(
                    baseWX + (fallbackCode & 15),
                    (fallbackCode >>> 8) + minY,
                    baseWZ + ((fallbackCode >>> 4) & 15)
            ), false);
        }
        return null;
    }

    private static final int SNAP_RADIUS = 4;

    /**
     * Vanilla carvers only open a voxel when the chunk aquifer allows it
     * ({@code Aquifer#computeSubstance(ctx, 0.0)} non-null); barrier voxels stay as rock.
     * A pin on such a barrier is moved to the nearest voxel that is carved and open after carving.
     */
    private static BlockPos snapToOpenCarvedVoxel(long worldSeed, ExactStructureHelper.BiomeContext biomeCtx, BlockPos pin) {
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (biomeCtx == null || lookup == null) {
            return pin;
        }
        CarvedTerrainHelper.CarvedContext cctx = CarvedTerrainHelper.getOrCreateContext(
                worldSeed, biomeCtx.randomState(), biomeCtx.generator(), lookup
        );
        try (CarvedTerrainHelper.ChunkAquiferCache aq = new CarvedTerrainHelper.ChunkAquiferCache(cctx.rs, cctx.ngs)) {
            if (aq.isCarvedNonSolidOrAir(pin.getX(), pin.getY(), pin.getZ())) {
                return pin;
            }
            CarvedTerrainHelper.ChunkCarveCache carve = new CarvedTerrainHelper.ChunkCarveCache(cctx);
            BlockPos best = null;
            int bestD2 = Integer.MAX_VALUE;
            int minY = biomeCtx.heightAcc().getMinY() + 1;
            for (int dx = -SNAP_RADIUS; dx <= SNAP_RADIUS; dx++) {
                for (int dy = -SNAP_RADIUS; dy <= SNAP_RADIUS; dy++) {
                    for (int dz = -SNAP_RADIUS; dz <= SNAP_RADIUS; dz++) {
                        int d2 = dx * dx + dy * dy + dz * dz;
                        if (d2 >= bestD2) continue;
                        int x = pin.getX() + dx, y = pin.getY() + dy, z = pin.getZ() + dz;
                        if (y < minY) continue;
                        if (carve.isCarved(x, y, z) && aq.isCarvedNonSolidOrAir(x, y, z)) {
                            best = new BlockPos(x, y, z);
                            bestD2 = d2;
                        }
                    }
                }
            }
            return best != null ? best : pin;
        }
    }

    private static int countCarvedNeighbors(BitSet carvedBits, int code, int x, int z, int yOff, int ySpan) {
        int nbrs = 0;
        if (x > 0 && carvedBits.get(code - 1)) nbrs++;
        if (x < 15 && carvedBits.get(code + 1)) nbrs++;
        if (z > 0 && carvedBits.get(code - 16)) nbrs++;
        if (z < 15 && carvedBits.get(code + 16)) nbrs++;
        if (yOff > 0 && carvedBits.get(code - 256)) nbrs++;
        if (yOff + 1 < ySpan && carvedBits.get(code + 256)) nbrs++;
        return nbrs;
    }

    private static double distSq(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz;
    }

    private static boolean isSolidCarveableColumnWithRoof(
            NoiseBasedChunkGenerator gen, LevelHeightAccessor ha, RandomState rs, int wx, int wy, int wz
    ) {
        var col = gen.getBaseColumn(wx, wz, ha, rs);
        int maxCheck = Math.min(ha.getMaxY(), wy + 4);
        for (int y = wy; y <= maxCheck; y++) {
            if (!col.isSolid(y)) {
                return false;
            }
        }
        return true;
    }

    private static BlockPos findFirstRavineRockCarveFallback(
            long worldSeed,
            WorldCarver canyon,
            VerticalAnchor.Context wgc,
            ExactStructureHelper.BiomeContext biomeCtx,
            Map<Long, Integer> ofCache,
            int cx,
            int cz
    ) {
        final BlockPos[] hit = {null};
        ChunkPos startChunk = new ChunkPos(cx, cz);
        WorldgenRandom carveRand = new WorldgenRandom(new LegacyRandomSource(0L));

        for (int dist = 0; dist <= 4 && hit[0] == null; dist++) {
            for (int dx = -dist; dx <= dist && hit[0] == null; dx++) {
                for (int dz = -dist; dz <= dist && hit[0] == null; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != dist) continue;
                    int tcx = cx + dx;
                    int tcz = cz + dz;
                    final int baseWX = tcx << 4;
                    final int baseWZ = tcz << 4;
                    carveRand.setLargeFeatureSeed(worldSeed + 2L, cx, cz);
                    carveRand.nextFloat();

                    canyon.carve(wgc, carveRand, new ChunkPos(tcx, tcz), startChunk, new CarverOutput() {
                        @Override
                        public void carve(int x, int y, int z) {
                            if (hit[0] != null) return;
                            int wx = baseWX + (x & 15);
                            int wz = baseWZ + (z & 15);
                            int approxOf = getOceanFloorCoarse8(biomeCtx, ofCache, wx, wz);
                            if (y <= approxOf + 6 && y <= getOceanFloorExact(biomeCtx, wx, wz) - 2) {
                                hit[0] = new BlockPos(wx, y, wz);
                            }
                        }

                        @Override
                        public int minY() {
                            return biomeCtx.heightAcc().getMinY() + 1;
                        }

                        @Override
                        public int maxY() {
                            return 312;
                        }
                    });
                }
            }
        }
        return hit[0];
    }

    static List<StructureCalculator.StructureLocation> findCavesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        WorldCarver[] carvers = getCarvers();
        WorldCarver cave = (carvers.length > 0) ? carvers[0] : null;
        WorldCarver caveDeep = (carvers.length > 1) ? carvers[1] : null;

        ExactStructureHelper.BiomeContext biomeCtx = ExactStructureHelper.createBiomeContext();
        boolean canValidateTerrain = biomeCtx != null
                && cave instanceof CaveWorldCarver
                && caveDeep instanceof CaveWorldCarver;

        VerticalAnchor.Context wgc = canValidateTerrain
                ? VerticalAnchor.Context.from(biomeCtx.generator(), biomeCtx.heightAcc())
                : null;
        DensitySampler surfSampler = canValidateTerrain ? acquireSurfaceSampler(biomeCtx) : null;
        Map<Long, Integer> cslCache = canValidateTerrain ? new HashMap<>(4096) : null;
        Map<Long, Integer> ofCache = canValidateTerrain ? new HashMap<>(2048) : null;
        CaveCandidateCollector collector = canValidateTerrain ? new CaveCandidateCollector() : null;
        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                Optional<StructureCalculator.StructureLocation> cached = CAVE_CACHE.get(key);
                if (cached != null) {
                    cached.ifPresent(results::add);
                    continue;
                }

                Optional<StructureCalculator.StructureLocation> computed;
                if (canValidateTerrain) {
                    collector.reset(cx, cz);
                    collectCaveCandidates(
                            worldSeed, cx, cz, 0, (CaveWorldCarver) cave,
                            wgc, biomeCtx, surfSampler, cslCache, ofCache, rand, collector
                    );
                    collectCaveCandidates(
                            worldSeed, cx, cz, 1, (CaveWorldCarver) caveDeep,
                            wgc, biomeCtx, surfSampler, cslCache, ofCache, rand, collector
                    );
                    BlockPos hit = collector.resolveBest(biomeCtx, ofCache);
                    if (hit == null && collector.hadAnyStart) {
                        hit = evalCaveFallback(
                                worldSeed, cx, cz, 0, (CaveWorldCarver) cave,
                                wgc, biomeCtx, surfSampler, cslCache, ofCache, rand
                        );
                        if (hit == null) {
                            hit = evalCaveFallback(
                                    worldSeed, cx, cz, 1, (CaveWorldCarver) caveDeep,
                                    wgc, biomeCtx, surfSampler, cslCache, ofCache, rand
                            );
                        }
                    }
                    if (hit != null) {
                        hit = snapToOpenCarvedVoxel(worldSeed, biomeCtx, hit);
                    }
                    computed = (hit != null)
                            ? Optional.of(new StructureCalculator.StructureLocation(
                                    StructureType.CAVE, hit.getX(), hit.getY(), hit.getZ(), cx, cz))
                            : Optional.empty();
                    CAVE_CACHE.put(key, computed);
                } else {
                    StructureCalculator.StructureLocation found = checkCaveIndexFallback(
                            worldSeed, cx, cz, 0, cave, 0.15f, 180, rand
                    );
                    if (found == null) {
                        found = checkCaveIndexFallback(worldSeed, cx, cz, 1, caveDeep, 0.07f, 47, rand);
                    }
                    computed = Optional.ofNullable(found);
                }
                computed.ifPresent(results::add);
            }
        }
        return results;
    }

    private static DensitySampler acquireSurfaceSampler(ExactStructureHelper.BiomeContext biomeCtx) {
        RandomState rs = biomeCtx.randomState();
        var surfFunc = biomeCtx.generator().generatorSettings().value().noiseRouter().chunkSurfaceLevel();
        synchronized (rs) {
            return rs.getSampler(surfFunc);
        }
    }

    private static StructureCalculator.StructureLocation checkCaveIndexFallback(
            long worldSeed, int cx, int cz, int ci, WorldCarver carver, float fallbackProb, int maxY, WorldgenRandom rand
    ) {
        rand.setLargeFeatureSeed(worldSeed + ci, cx, cz);
        boolean isStart = (carver != null) ? carver.isStartChunk(rand) : (rand.nextFloat() < fallbackProb);
        if (!isStart) return null;

        int count = CAVE_COUNT.sample(rand);
        if (count <= 0) return null;

        int wx = (cx << 4) + rand.nextInt(16);
        int wy = Mth.randomBetweenInclusive(rand, -56, maxY);
        int wz = (cz << 4) + rand.nextInt(16);
        return new StructureCalculator.StructureLocation(
                StructureType.CAVE, wx, wy, wz, cx, cz
        );
    }

    private static final class CaveCandidateCollector {
        private static final int CAP = 8;
        private final double[] ex = new double[CAP];
        private final double[] ey = new double[CAP];
        private final double[] ez = new double[CAP];
        private final double[] rH = new double[CAP];
        private final double[] rV = new double[CAP];
        private final double[] floor = new double[CAP];
        private final double[] score = new double[CAP];
        private final int[] order = new int[CAP];
        private int size;
        private int startCx;
        private int startCz;
        boolean hadAnyStart;

        void reset(int cx, int cz) {
            this.size = 0;
            this.startCx = cx;
            this.startCz = cz;
            this.hadAnyStart = false;
        }

        private void setSlot(int idx, double x, double y, double z, double rh, double rv, double fl, double sc) {
            ex[idx] = x;
            ey[idx] = y;
            ez[idx] = z;
            rH[idx] = rh;
            rV[idx] = rv;
            floor[idx] = fl;
            score[idx] = sc;
        }

        void offer(
                ExactStructureHelper.BiomeContext biomeCtx,
                DensitySampler surfSampler,
                Map<Long, Integer> cslCache,
                Map<Long, Integer> ofCache,
                double cx,
                double cy,
                double cz,
                double rh,
                double rv,
                double floorLvl,
                boolean isRoom
        ) {
            if (rh <= 0.0 || rv <= 0.0) return;
            int minWorldY = biomeCtx.heightAcc().getMinY() + 1;
            double topY = Math.min(312.0, cy + rv + 0.5);
            double botY = Math.max(minWorldY, cy + Math.max(-1.0, floorLvl) * rv + 0.5);
            if (topY <= botY) return;

            int ix = Mth.floor(cx);
            int iz = Mth.floor(cz);
            if (botY > CERTAIN_UNDERGROUND_Y) {
                int csl = getCslCoarse8(surfSampler, cslCache, ix, iz);
                if (botY > csl + 40) return;
                topY = Math.min(topY, csl + 24);
                if (topY <= botY) return;
            }

            // Favor chambers with >=2 blocks of air clearance above the y=-55 lava flood level.
            double airH = Math.max(0.0, topY - Math.max(botY, -54.5));
            double totalH = topY - botY;
            double effH = (airH >= 1.8) ? airH : (totalH * 0.15);
            double s = (rh * rh) * Math.min(effH, 8.0);
            if (isRoom && airH >= 2.0) {
                s *= 1.35;
            }

            int chunkCheb = Math.max(Math.abs((ix >> 4) - startCx), Math.abs((iz >> 4) - startCz));
            if (chunkCheb <= 2) {
                s /= (1.0 + 0.08 * chunkCheb * chunkCheb);
            } else {
                s = (s * 0.15) / (1.0 + 0.15 * chunkCheb);
            }

            for (int i = 0; i < size; i++) {
                if (distSq(cx - ex[i], cy - ey[i], cz - ez[i]) < 36.0) {
                    if (s > score[i]) {
                        setSlot(i, cx, cy, cz, rh, rv, floorLvl, s);
                    }
                    return;
                }
            }

            if (size < CAP) {
                setSlot(size++, cx, cy, cz, rh, rv, floorLvl, s);
                return;
            }

            int worst = 0;
            for (int i = 1; i < CAP; i++) {
                if (score[i] < score[worst]) {
                    worst = i;
                }
            }
            if (s > score[worst]) {
                setSlot(worst, cx, cy, cz, rh, rv, floorLvl, s);
            }
        }

        BlockPos resolveBest(ExactStructureHelper.BiomeContext biomeCtx, Map<Long, Integer> ofCache) {
            if (size == 0) return null;
            for (int i = 0; i < size; i++) {
                order[i] = i;
            }
            for (int i = 1; i < size; i++) {
                int cur = order[i];
                double curScore = score[cur];
                int j = i - 1;
                while (j >= 0 && score[order[j]] < curScore) {
                    order[j + 1] = order[j];
                    j--;
                }
                order[j + 1] = cur;
            }

            for (int i = 0; i < size; i++) {
                int idx = order[i];
                BlockPos hit = resolveCaveEllipsoidCenter(
                        biomeCtx, ofCache, ex[idx], ey[idx], ez[idx], rH[idx], rV[idx], floor[idx], true
                );
                if (hit != null) return hit;
            }
            for (int i = 0; i < size; i++) {
                int idx = order[i];
                BlockPos hit = resolveCaveEllipsoidCenter(
                        biomeCtx, ofCache, ex[idx], ey[idx], ez[idx], rH[idx], rV[idx], floor[idx], false
                );
                if (hit != null) return hit;
            }
            return null;
        }
    }

    private static void collectCaveCandidates(
            long worldSeed,
            int cx,
            int cz,
            int ci,
            CaveWorldCarver carver,
            VerticalAnchor.Context wgc,
            ExactStructureHelper.BiomeContext biomeCtx,
            DensitySampler surfSampler,
            Map<Long, Integer> cslCache,
            Map<Long, Integer> ofCache,
            WorldgenRandom rand,
            CaveCandidateCollector collector
    ) {
        rand.setLargeFeatureSeed(worldSeed + ci, cx, cz);
        if (!carver.isStartChunk(rand)) {
            return;
        }
        int branches = carver.count().sample(rand);
        if (branches <= 0) {
            return;
        }
        collector.hadAnyStart = true;

        int distSpan = (carver.getRange() * 2 - 1) * 16;
        for (int b = 0; b < branches; b++) {
            double x = (cx << 4) + rand.nextInt(16);
            double y = carver.y().sample(rand, wgc);
            double z = (cz << 4) + rand.nextInt(16);
            double hMul = carver.horizontalRadiusMultiplier().sample(rand);
            double vMul = carver.verticalRadiusMultiplier().sample(rand);
            double svMul = carver.startVerticalRadiusMultiplier().sample(rand);
            double floorLvl = carver.floorLevel().sample(rand);

            int tunnels = 1;
            if (rand.nextInt(4) == 0) {
                double roomVert = carver.roomVerticalRadiusMultiplier().sample(rand);
                float roomSize = 1.0f + rand.nextFloat() * 6.0f;
                double roomRadH = 1.5 + Mth.sin(Math.PI / 2.0) * roomSize;
                double roomRadV = roomRadH * roomVert;
                collector.offer(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        x + 1.0, y, z, roomRadH, roomRadV, floorLvl, true
                );
                tunnels += rand.nextInt(4);
            }

            for (int t = 0; t < tunnels; t++) {
                float yRot = rand.nextFloat() * ((float) Math.PI * 2.0f);
                float xRot = (rand.nextFloat() - 0.5f) / 4.0f;
                float thickness = carver.thickness().sample(rand);
                if (carver.weirdThicknessBias() && rand.nextInt(10) == 0) {
                    thickness *= rand.nextFloat() * rand.nextFloat() * 3.0f + 1.0f;
                }
                int len = distSpan - rand.nextInt(distSpan / 4);
                long tunnelSeed = rand.nextLong();
                collectTunnelCandidates(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        tunnelSeed, x, y, z, hMul, vMul, thickness, yRot, xRot, 0, len, svMul, floorLvl, collector
                );
            }
        }
    }

    private static void collectTunnelCandidates(
            ExactStructureHelper.BiomeContext biomeCtx,
            DensitySampler surfSampler,
            Map<Long, Integer> cslCache,
            Map<Long, Integer> ofCache,
            long tunnelSeed,
            double x,
            double y,
            double z,
            double hMul,
            double vMul,
            float thickness,
            float yRot,
            float xRot,
            int startStep,
            int len,
            double vMult,
            double floorLvl,
            CaveCandidateCollector collector
    ) {
        RandomSource rand = RandomSource.createThreadLocalInstance(tunnelSeed);
        int branchStep = rand.nextInt(len / 2) + len / 4;
        boolean steep = rand.nextInt(6) == 0;
        float dyRot = 0.0f;
        float dxRot = 0.0f;

        for (int step = startStep; step < len; step++) {
            double rBase = 1.5 + Mth.sin((float) Math.PI * (float) step / (float) len) * thickness;
            double rV = rBase * vMult;
            float cosX = Mth.cos(xRot);
            x += Mth.cos(yRot) * cosX;
            y += Mth.sin(xRot);
            z += Mth.sin(yRot) * cosX;
            xRot *= steep ? 0.92f : 0.7f;
            xRot += dxRot * 0.1f;
            yRot += dyRot * 0.1f;
            dxRot *= 0.9f;
            dyRot *= 0.75f;
            dxRot += (rand.nextFloat() - rand.nextFloat()) * rand.nextFloat() * 2.0f;
            dyRot += (rand.nextFloat() - rand.nextFloat()) * rand.nextFloat() * 4.0f;

            if (step == branchStep && thickness > 1.0f) {
                collectTunnelCandidates(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        rand.nextLong(), x, y, z, hMul, vMul,
                        rand.nextFloat() * 0.5f + 0.5f, yRot - ((float) Math.PI / 2.0f), xRot / 3.0f,
                        step, len, 1.0, floorLvl, collector
                );
                collectTunnelCandidates(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        rand.nextLong(), x, y, z, hMul, vMul,
                        rand.nextFloat() * 0.5f + 0.5f, yRot + ((float) Math.PI / 2.0f), xRot / 3.0f,
                        step, len, 1.0, floorLvl, collector
                );
                return;
            }

            if (rand.nextInt(4) != 0) {
                collector.offer(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        x, y, z, rBase * hMul, rV * vMul, floorLvl, false
                );
            }
        }
    }

    private static BlockPos evalCaveFallback(
            long worldSeed,
            int cx,
            int cz,
            int ci,
            CaveWorldCarver carver,
            VerticalAnchor.Context wgc,
            ExactStructureHelper.BiomeContext biomeCtx,
            DensitySampler surfSampler,
            Map<Long, Integer> cslCache,
            Map<Long, Integer> ofCache,
            WorldgenRandom rand
    ) {
        rand.setLargeFeatureSeed(worldSeed + ci, cx, cz);
        if (!carver.isStartChunk(rand)) {
            return null;
        }
        int branches = carver.count().sample(rand);
        if (branches <= 0) {
            return null;
        }

        int distSpan = (carver.getRange() * 2 - 1) * 16;
        for (int b = 0; b < branches; b++) {
            double x = (cx << 4) + rand.nextInt(16);
            double y = carver.y().sample(rand, wgc);
            double z = (cz << 4) + rand.nextInt(16);
            double hMul = carver.horizontalRadiusMultiplier().sample(rand);
            double vMul = carver.verticalRadiusMultiplier().sample(rand);
            double svMul = carver.startVerticalRadiusMultiplier().sample(rand);
            double floorLvl = carver.floorLevel().sample(rand);

            int tunnels = 1;
            if (rand.nextInt(4) == 0) {
                double roomVert = carver.roomVerticalRadiusMultiplier().sample(rand);
                float roomSize = 1.0f + rand.nextFloat() * 6.0f;
                double roomRadH = 1.5 + Mth.sin(Math.PI / 2.0) * roomSize;
                double roomRadV = roomRadH * roomVert;
                BlockPos hit = checkCaveEllipsoidFallback(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        x + 1.0, y, z, roomRadH, roomRadV, floorLvl
                );
                if (hit != null) {
                    return hit;
                }
                tunnels += rand.nextInt(4);
            }

            for (int t = 0; t < tunnels; t++) {
                float yRot = rand.nextFloat() * ((float) Math.PI * 2.0f);
                float xRot = (rand.nextFloat() - 0.5f) / 4.0f;
                float thickness = carver.thickness().sample(rand);
                if (carver.weirdThicknessBias() && rand.nextInt(10) == 0) {
                    thickness *= rand.nextFloat() * rand.nextFloat() * 3.0f + 1.0f;
                }
                int len = distSpan - rand.nextInt(distSpan / 4);
                long tunnelSeed = rand.nextLong();
                BlockPos hit = walkTunnelFallback(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        tunnelSeed, x, y, z, hMul, vMul, thickness, yRot, xRot, 0, len, svMul, floorLvl
                );
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static BlockPos walkTunnelFallback(
            ExactStructureHelper.BiomeContext biomeCtx,
            DensitySampler surfSampler,
            Map<Long, Integer> cslCache,
            Map<Long, Integer> ofCache,
            long tunnelSeed,
            double x,
            double y,
            double z,
            double hMul,
            double vMul,
            float thickness,
            float yRot,
            float xRot,
            int startStep,
            int len,
            double vMult,
            double floorLvl
    ) {
        RandomSource rand = RandomSource.createThreadLocalInstance(tunnelSeed);
        int branchStep = rand.nextInt(len / 2) + len / 4;
        boolean steep = rand.nextInt(6) == 0;
        float dyRot = 0.0f;
        float dxRot = 0.0f;

        for (int step = startStep; step < len; step++) {
            double rBase = 1.5 + Mth.sin((float) Math.PI * (float) step / (float) len) * thickness;
            double rV = rBase * vMult;
            float cosX = Mth.cos(xRot);
            x += Mth.cos(yRot) * cosX;
            y += Mth.sin(xRot);
            z += Mth.sin(yRot) * cosX;
            xRot *= steep ? 0.92f : 0.7f;
            xRot += dxRot * 0.1f;
            yRot += dyRot * 0.1f;
            dxRot *= 0.9f;
            dyRot *= 0.75f;
            dxRot += (rand.nextFloat() - rand.nextFloat()) * rand.nextFloat() * 2.0f;
            dyRot += (rand.nextFloat() - rand.nextFloat()) * rand.nextFloat() * 4.0f;

            if (step == branchStep && thickness > 1.0f) {
                BlockPos left = walkTunnelFallback(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        rand.nextLong(), x, y, z, hMul, vMul,
                        rand.nextFloat() * 0.5f + 0.5f, yRot - ((float) Math.PI / 2.0f), xRot / 3.0f,
                        step, len, 1.0, floorLvl
                );
                if (left != null) {
                    return left;
                }
                return walkTunnelFallback(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        rand.nextLong(), x, y, z, hMul, vMul,
                        rand.nextFloat() * 0.5f + 0.5f, yRot + ((float) Math.PI / 2.0f), xRot / 3.0f,
                        step, len, 1.0, floorLvl
                );
            }

            if (rand.nextInt(4) != 0) {
                BlockPos hit = checkCaveEllipsoidFallback(
                        biomeCtx, surfSampler, cslCache, ofCache,
                        x, y, z, rBase * hMul, rV * vMul, floorLvl
                );
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static BlockPos checkCaveEllipsoidFallback(
            ExactStructureHelper.BiomeContext biomeCtx,
            DensitySampler surfSampler,
            Map<Long, Integer> cslCache,
            Map<Long, Integer> ofCache,
            double cx,
            double cy,
            double cz,
            double rH,
            double rV,
            double floorLvl
    ) {
        if (rH <= 0.0 || rV <= 0.0) return null;
        int minY = Math.max(biomeCtx.heightAcc().getMinY() + 1, Mth.floor(cy - rV) - 1);
        int maxY = Math.min(312, Mth.floor(cy + rV) + 1);
        if (minY > maxY) return null;

        int ix = Mth.floor(cx);
        int iz = Mth.floor(cz);
        if (minY > CERTAIN_UNDERGROUND_Y && minY > getCslCoarse8(surfSampler, cslCache, ix, iz) + 40) {
            return null;
        }
        if (minY > CERTAIN_UNDERGROUND_Y && minY > getOceanFloorCoarse8(biomeCtx, ofCache, ix, iz) + 8) {
            return null;
        }
        return resolveCaveEllipsoidCenter(biomeCtx, ofCache, cx, cy, cz, rH, rV, floorLvl, false);
    }

    private static BlockPos resolveCaveEllipsoidCenter(
            ExactStructureHelper.BiomeContext biomeCtx,
            Map<Long, Integer> ofCache,
            double cx,
            double cy,
            double cz,
            double rH,
            double rV,
            double floorLvl,
            boolean strictInterior
    ) {
        if (rH <= 0.0 || rV <= 0.0) return null;
        int minLoopY = Math.max(biomeCtx.heightAcc().getMinY() + 1, Mth.floor(cy - rV) - 1);
        int minY = minLoopY + 1;
        int maxY = Math.min(312, Mth.floor(cy + rV) + 1);
        if (strictInterior) {
            minY = Math.max(minY, -54);
        }
        if (minY > maxY) return null;

        int centerX = Mth.floor(cx);
        int centerZ = Mth.floor(cz);
        if (minY > CERTAIN_UNDERGROUND_Y && minY > getOceanFloorCoarse8(biomeCtx, ofCache, centerX, centerZ) + 8) {
            return null;
        }

        int minBlockX = Mth.floor(cx - rH) - 1;
        int maxBlockX = Mth.floor(cx + rH);
        int minBlockZ = Mth.floor(cz - rH) - 1;
        int maxBlockZ = Mth.floor(cz + rH);
        int maxRing = Mth.ceil(rH) + 1;
        double maxHoriz = strictInterior ? 0.65 : 1.0;
        int roofMargin = strictInterior ? 4 : 2;

        for (int ring = 0; ring <= maxRing; ring++) {
            for (int dxRing = -ring; dxRing <= ring; dxRing++) {
                int bx = centerX + dxRing;
                if (bx < minBlockX || bx > maxBlockX) continue;
                for (int dzRing = -ring; dzRing <= ring; dzRing++) {
                    if (Math.max(Math.abs(dxRing), Math.abs(dzRing)) != ring) continue;
                    int bz = centerZ + dzRing;
                    if (bz < minBlockZ || bz > maxBlockZ) continue;

                    double dx = ((double) bx + 0.5 - cx) / rH;
                    double dz = ((double) bz + 0.5 - cz) / rH;
                    double dHoriz = dx * dx + dz * dz;
                    if (dHoriz >= maxHoriz) continue;

                    if (minY > CERTAIN_UNDERGROUND_Y && minY > getOceanFloorCoarse8(biomeCtx, ofCache, bx, bz) + 6) {
                        continue;
                    }
                    int exactOf = getOceanFloorExact(biomeCtx, bx, bz);
                    int topScan = Math.min(maxY, exactOf - roofMargin);
                    if (topScan < minY) continue;

                    int carveBot = Integer.MAX_VALUE;
                    int carveTop = Integer.MIN_VALUE;
                    for (int by = minY; by <= topScan; by++) {
                        double dy = ((double) by - 0.5 - cy) / rV;
                        if (dy > floorLvl && dHoriz + dy * dy < 1.0) {
                            if (by < carveBot) carveBot = by;
                            carveTop = by;
                        }
                    }
                    if (carveTop < carveBot) continue;

                    int span = carveTop - carveBot + 1;
                    if (strictInterior && span < 2) continue;
                    int targetY = carveBot + ((span >= 4) ? 1 : 0);
                    return new BlockPos(bx, targetY, bz);
                }
            }
        }
        return null;
    }

    private static int getCslCoarse8(DensitySampler surfSampler, Map<Long, Integer> cache, int x, int z) {
        int qx = x & ~7;
        int qz = z & ~7;
        long key = ((long) qx << 32) | (qz & 0xFFFFFFFFL);
        Integer cached = cache.get(key);
        if (cached == null) {
            cached = (int) surfSampler.sampleValue(SamplerContext.EMPTY_UNCACHED, qx, 0, qz);
            cache.put(key, cached);
        }
        return cached;
    }

    private static int getOceanFloorCoarse8(
            ExactStructureHelper.BiomeContext biomeCtx, Map<Long, Integer> cache, int x, int z
    ) {
        int qx = x & ~7;
        int qz = z & ~7;
        long key = ((long) qx << 32) | (qz & 0xFFFFFFFFL);
        Integer cached = cache.get(key);
        if (cached == null) {
            cached = getOceanFloorExact(biomeCtx, qx, qz);
            cache.put(key, cached);
        }
        return cached;
    }

    /**
     * Fast tag-free {@code OCEAN_FLOOR_WG} occupied Y: skips {@code getBaseColumn} on land where
     * {@code WORLD_SURFACE_WG} already exceeds {@code seaLevel}.
     */
    private static int getOceanFloorExact(ExactStructureHelper.BiomeContext ctx, int blockX, int blockZ) {
        NoiseBasedChunkGenerator gen = ctx.generator();
        LevelHeightAccessor heightAcc = ctx.heightAcc();
        RandomState rs = ctx.randomState();
        return gen.getFirstOccupiedHeight(blockX, blockZ, Heightmap.Types.OCEAN_FLOOR_WG, heightAcc, rs);
    }

    private static WorldCarver[] getCarvers() {
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) {
            return new WorldCarver[0];
        }
        if (lookup == cachedLookup && cachedCarvers != null) {
            return cachedCarvers;
        }
        try {
            HolderGetter<WorldCarver> getter = lookup.lookupOrThrow(Registries.CARVER);
            WorldCarver[] arr = new WorldCarver[]{
                    getter.getOrThrow(Carvers.CAVE).value(),
                    getter.getOrThrow(Carvers.CAVE_EXTRA_UNDERGROUND).value(),
                    getter.getOrThrow(Carvers.CANYON).value()
            };
            cachedCarvers = arr;
            cachedLookup = lookup;
            return arr;
        } catch (Exception ignored) {
            return new WorldCarver[0];
        }
    }
}
