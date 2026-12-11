package net.seedbase.core;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarverOutput;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared Overworld post-carve terrain, Aquifer, Geode SDF, and feature/structure step-index
 * utilities for {@link DungeonLocator} and {@link WorldFeatureLocator}.
 */
final class CarvedTerrainHelper {
    static final LevelHeightAccessor OVERWORLD_HEIGHT = LevelHeightAccessor.create(-64, 384);
    static final int CARVE_Y_MIN = -63;
    static final int CARVE_Y_HEIGHT = 376; // [-63..312], matching vanilla CarverOutput bounds
    static final int GEODE_UNCHANGED = 0;
    static final int GEODE_SOLID = 1;
    static final int GEODE_AIR = 2;

    private static final double GEODE_WALL_MAX = 6.0;
    private static final double GEODE_FILLING = 1.7;
    private static final double GEODE_INNER = 2.2;
    private static final double GEODE_MIDDLE = 3.2;
    private static final double GEODE_OUTER = 4.2;
    private static final double GEODE_CRACK_BASE = 2.0;
    private static final double GEODE_CRACK_CHANCE = 0.95;
    private static final double GEODE_NOISE_MULT = 0.05;
    private static final NormalNoise GEODE_NOISE_PARAMS = NormalNoise.createParity(-4, 1.0);

    private static final Object CTX_LOCK = new Object();
    private static long cachedCtxSeed = Long.MIN_VALUE;
    private static RandomState cachedCtxRs = null;
    private static CarvedContext cachedCtx = null;

    private CarvedTerrainHelper() {}

    static final class CarvedContext {
        final long seed;
        final RandomState rs;
        final NoiseBasedChunkGenerator generator;
        final HolderLookup.Provider lookup;
        final NoiseGeneratorSettings ngs;
        final DensityFunction finalDensity;
        final VerticalAnchor.Context wgc;
        final WorldCarver[] carvers;
        final Noise geodeNoise;
        final int idxLavaUnderground;
        final int idxLavaSurface;
        final int idxAmethystGeode;
        final int idxFossilUpper;
        final int idxFossilLower;
        final int idxMonsterRoom;
        final int idxMonsterRoomDeep;
        final int idxDesertWell;
        final int idxMineshaftStep3;
        final int idxMineshaftMesaStep3;
        final StructureSet mineshaftSet;

        private CarvedContext(long seed, RandomState rs, NoiseBasedChunkGenerator generator, HolderLookup.Provider lookup) {
            this.seed = seed;
            this.rs = rs;
            this.generator = generator;
            this.lookup = lookup;
            this.ngs = generator.generatorSettings().value();
            this.finalDensity = this.ngs.noiseRouter().finalDensity();
            this.wgc = VerticalAnchor.Context.from(generator, OVERWORLD_HEIGHT);
            this.carvers = resolveCarvers(lookup);
            this.geodeNoise = GEODE_NOISE_PARAMS.create(new WorldgenRandom(new LegacyRandomSource(seed)));

            int[] stepIdx = resolveFeatureIndices(generator, lookup);
            this.idxLavaUnderground = stepIdx[0];
            this.idxLavaSurface = stepIdx[1];
            this.idxAmethystGeode = stepIdx[2];
            this.idxFossilUpper = stepIdx[3];
            this.idxFossilLower = stepIdx[4];
            this.idxMonsterRoom = stepIdx[5];
            this.idxMonsterRoomDeep = stepIdx[6];
            this.idxDesertWell = stepIdx[7];

            var structLookup = lookup.lookupOrThrow(Registries.STRUCTURE);
            Structure msNormal = structLookup.getOrThrow(BuiltinStructures.MINESHAFT).value();
            Structure msMesa = structLookup.getOrThrow(BuiltinStructures.MINESHAFT_MESA).value();
            this.idxMineshaftStep3 = resolveMineshaftStep3Index(structLookup, msNormal, 1);
            this.idxMineshaftMesaStep3 = resolveMineshaftStep3Index(structLookup, msMesa, 2);
            this.mineshaftSet = lookup.lookupOrThrow(Registries.STRUCTURE_SET)
                    .get(BuiltinStructureSets.MINESHAFTS)
                    .map(Holder::value)
                    .orElse(null);
        }

        DensitySampler acquireFinalDensitySampler() {
            synchronized (rs) {
                return rs.getSampler(finalDensity);
            }
        }

        DensityBufferPool acquireBufferPool() {
            synchronized (rs) {
                return rs.acquireDensityBufferPool();
            }
        }

        void releaseBufferPool(DensityBufferPool pool) {
            synchronized (rs) {
                rs.releaseDensityBufferPool(pool);
            }
        }
    }

    static CarvedContext getOrCreateContext(
            long seed, RandomState rs, NoiseBasedChunkGenerator generator, HolderLookup.Provider lookup
    ) {
        synchronized (CTX_LOCK) {
            if (cachedCtx == null || cachedCtxSeed != seed || cachedCtxRs != rs || cachedCtx.generator != generator) {
                cachedCtxSeed = seed;
                cachedCtxRs = rs;
                cachedCtx = new CarvedContext(seed, rs, generator, lookup);
            }
            return cachedCtx;
        }
    }

    /**
     * Carves all Overworld Cave, Extra Underground Cave, and Canyon volumes intersecting
     * the chunk rectangle {@code [minChunkX..maxChunkX, minChunkZ..maxChunkZ]}.
     */
    static long[] carveRegionMask(CarvedContext ctx, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ) {
        int gridW = (maxChunkX - minChunkX + 1) * 16;
        int originX = minChunkX << 4;
        int originZ = minChunkZ << 4;
        long[] carveBits = new long[(gridW * gridW * CARVE_Y_HEIGHT + 63) >>> 6];
        if (ctx.carvers.length == 0) {
            return carveBits;
        }

        WorldgenRandom carverRand = new WorldgenRandom(new LegacyRandomSource(0L));
        for (int ncx = minChunkX - 8; ncx <= maxChunkX + 8; ncx++) {
            for (int ncz = minChunkZ - 8; ncz <= maxChunkZ + 8; ncz++) {
                ChunkPos start = new ChunkPos(ncx, ncz);
                for (int ci = 0; ci < ctx.carvers.length; ci++) {
                    carverRand.setLargeFeatureSeed(ctx.seed + ci, ncx, ncz);
                    if (!ctx.carvers[ci].isStartChunk(carverRand)) {
                        continue;
                    }
                    int tMinX = Math.max(minChunkX, ncx - 8);
                    int tMaxX = Math.min(maxChunkX, ncx + 8);
                    int tMinZ = Math.max(minChunkZ, ncz - 8);
                    int tMaxZ = Math.min(maxChunkZ, ncz + 8);

                    for (int tcx = tMinX; tcx <= tMaxX; tcx++) {
                        final int baseWX = tcx << 4;
                        for (int tcz = tMinZ; tcz <= tMaxZ; tcz++) {
                            final int baseWZ = tcz << 4;
                            CarverOutput out = new CarverOutput() {
                                @Override
                                public void carve(int x, int y, int z) {
                                    int ly = y - CARVE_Y_MIN;
                                    if (ly < 0 || ly >= CARVE_Y_HEIGHT) return;
                                    int wx = baseWX + (x & 15);
                                    int wz = baseWZ + (z & 15);
                                    int lx = wx - originX;
                                    int lz = wz - originZ;
                                    if (lx < 0 || lx >= gridW || lz < 0 || lz >= gridW) return;
                                    int idx = (ly * gridW + lz) * gridW + lx;
                                    carveBits[idx >>> 6] |= (1L << (idx & 63));
                                }

                                @Override
                                public int minY() {
                                    return -63;
                                }

                                @Override
                                public int maxY() {
                                    return 312;
                                }
                            };
                            carverRand.setLargeFeatureSeed(ctx.seed + ci, ncx, ncz);
                            if (ctx.carvers[ci].isStartChunk(carverRand)) {
                                ctx.carvers[ci].carve(ctx.wgc, carverRand, new ChunkPos(tcx, tcz), start, out);
                            }
                        }
                    }
                }
            }
        }
        return carveBits;
    }

    static boolean isCarved(long[] bits, int originX, int originZ, int gridW, int wx, int wy, int wz) {
        int ly = wy - CARVE_Y_MIN;
        if (ly < 0 || ly >= CARVE_Y_HEIGHT) return false;
        int lx = wx - originX;
        int lz = wz - originZ;
        if (lx < 0 || lx >= gridW || lz < 0 || lz >= gridW) return false;
        int idx = (ly * gridW + lz) * gridW + lx;
        return (bits[idx >>> 6] & (1L << (idx & 63))) != 0L;
    }

    static boolean isPostCarveSolid(
            float density,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int originX,
            int originZ,
            int gridW,
            int wx,
            int wy,
            int wz
    ) {
        if (isCarved(carveBits, originX, originZ, gridW, wx, wy, wz)) {
            BlockState c = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, 0.0);
            if (c != null) {
                return c.isSolid();
            }
        }
        if (density > 0.0f) {
            return true;
        }
        BlockState sub = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, density);
        return sub == null || sub.isSolid();
    }

    static boolean isPostCarveAir(
            float density,
            ChunkAquiferCache aqCache,
            long[] carveBits,
            int originX,
            int originZ,
            int gridW,
            int wx,
            int wy,
            int wz
    ) {
        if (wy <= -55) {
            return false;
        }
        if (density <= 0.0f) {
            BlockState pre = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, density);
            if (pre != null && pre.isAir()) {
                return true;
            }
        }
        if (isCarved(carveBits, originX, originZ, gridW, wx, wy, wz)) {
            BlockState carved = aqCache.forBlock(wx, wz).computeSubstance(wx, wy, wz, 0.0);
            return carved != null && carved.isAir();
        }
        return false;
    }

    /** Per-chunk carver bitmask cache for sparse feature locators. */
    static final class ChunkCarveCache {
        private static final int MAX_CHUNKS = 256;
        private final CarvedContext ctx;
        private final Map<Long, long[]> chunks = new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, long[]> eldest) {
                return size() > MAX_CHUNKS;
            }
        };

        ChunkCarveCache(CarvedContext ctx) {
            this.ctx = ctx;
        }

        boolean isCarved(int wx, int wy, int wz) {
            int ly = wy - CARVE_Y_MIN;
            if (ly < 0 || ly >= CARVE_Y_HEIGHT) {
                return false;
            }
            int cx = wx >> 4;
            int cz = wz >> 4;
            long key = packChunkKey(cx, cz);
            long[] bits = chunks.get(key);
            if (bits == null) {
                bits = carveRegionMask(ctx, cx, cz, cx, cz);
                chunks.put(key, bits);
            }
            int lx = wx & 15;
            int lz = wz & 15;
            int idx = (ly * 16 + lz) * 16 + lx;
            return (bits[idx >>> 6] & (1L << (idx & 63))) != 0L;
        }
    }

    /** Per-chunk {@link NoiseChunk} and {@link Aquifer} cache mirroring vanilla Overworld fluid picking. */
    static final class ChunkAquiferCache implements AutoCloseable {
        private static final int MAX_NOISE_CHUNKS = 32;
        private final RandomState rs;
        private final NoiseGeneratorSettings ngs;
        private final int minY;
        private final int heightY;
        private final Aquifer.FluidPicker picker;
        private final Map<Long, NoiseChunk> chunks = new LinkedHashMap<>(48, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, NoiseChunk> eldest) {
                if (size() <= MAX_NOISE_CHUNKS) {
                    return false;
                }
                synchronized (rs) {
                    eldest.getValue().close();
                }
                return true;
            }
        };

        ChunkAquiferCache(RandomState rs, NoiseGeneratorSettings ngs) {
            this.rs = rs;
            this.ngs = ngs;
            this.minY = ngs.noiseSettings().minY();
            this.heightY = ngs.noiseSettings().height();
            Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            int seaLevel = ngs.seaLevel();
            Aquifer.FluidStatus water = new Aquifer.FluidStatus(seaLevel, ngs.defaultFluid());
            Aquifer.FluidStatus empty = new Aquifer.FluidStatus(DimensionType.MIN_Y * 2, Blocks.AIR.defaultBlockState());
            this.picker = (x, y, z) -> {
                if (SharedConstants.DEBUG_DISABLE_FLUID_GENERATION) {
                    return empty;
                }
                return y < Math.min(-54, seaLevel) ? lava : water;
            };
        }

        Aquifer forBlock(int wx, int wz) {
            int cx = wx >> 4;
            int cz = wz >> 4;
            long key = packChunkKey(cx, cz);
            NoiseChunk nc = chunks.get(key);
            if (nc == null) {
                synchronized (rs) {
                    nc = new NoiseChunk(
                            rs,
                            new DensityVolume(16, heightY, 16, cx << 4, minY, cz << 4),
                            ContextMap.EMPTY,
                            ngs.noiseRouter().finalDensity(),
                            ngs.aquifers().orElse(null),
                            picker
                    );
                }
                chunks.put(key, nc);
            }
            return nc.aquifer();
        }

        boolean isCarvedNonSolidOrAir(int wx, int wy, int wz) {
            return forBlock(wx, wz).computeSubstance(wx, wy, wz, 0.0) != null;
        }

        BlockState samplePostCarveState(
                DensitySampler finalSampler, SamplerContext sctx, ChunkCarveCache carveCache, int wx, int wy, int wz
        ) {
            if (wy <= minY) {
                return Blocks.BEDROCK.defaultBlockState();
            }
            if (wy > minY + heightY - 1) {
                return Blocks.AIR.defaultBlockState();
            }
            boolean carved = carveCache != null && carveCache.isCarved(wx, wy, wz);
            if (carved) {
                BlockState c = forBlock(wx, wz).computeSubstance(wx, wy, wz, 0.0);
                if (c != null) {
                    return c;
                }
            }
            float density = finalSampler.sampleValue(sctx, wx, wy, wz);
            if (density > 0.0f) {
                return Blocks.STONE.defaultBlockState();
            }
            BlockState sub = forBlock(wx, wz).computeSubstance(wx, wy, wz, density);
            return sub != null ? sub : Blocks.STONE.defaultBlockState();
        }

        @Override
        public void close() {
            synchronized (rs) {
                for (NoiseChunk nc : chunks.values()) {
                    nc.close();
                }
            }
            chunks.clear();
        }
    }

    @FunctionalInterface
    interface BlockStateLookup {
        BlockState getBlock(int wx, int wy, int wz);
    }

    /** Replicates vanilla {@code GeodeFeature.place} RNG sequence, invalid-block gate, and layer SDF. */
    record GeodePlacement(
            int originX,
            int originY,
            int originZ,
            int[] px,
            int[] py,
            int[] pz,
            int[] pOffset,
            int[] cx,
            int[] cy,
            int[] cz,
            boolean hasCrack,
            double fillingThresh,
            double innerThresh,
            double middleThresh,
            double outerThresh,
            double crackThresh
    ) {
        static GeodePlacement evaluate(
                CarvedContext ctx,
                WorldgenRandom rand,
                int wx,
                int wy,
                int wz,
                BlockStateLookup blocks
        ) {
            int distPoints = Mth.randomBetweenInclusive(rand, 3, 4);
            double wallInv = (double) distPoints / GEODE_WALL_MAX;
            double fillingT = 1.0 / Math.sqrt(GEODE_FILLING);
            double innerT = 1.0 / Math.sqrt(GEODE_INNER + wallInv);
            double middleT = 1.0 / Math.sqrt(GEODE_MIDDLE + wallInv);
            double outerT = 1.0 / Math.sqrt(GEODE_OUTER + wallInv);
            double crackT = 1.0 / Math.sqrt(
                    GEODE_CRACK_BASE + rand.nextDouble() / 2.0 + (distPoints > 3 ? wallInv : 0.0)
            );
            boolean generateCrack = rand.nextFloat() < GEODE_CRACK_CHANCE;

            int[] px = new int[distPoints];
            int[] py = new int[distPoints];
            int[] pz = new int[distPoints];
            int[] pOff = new int[distPoints];
            int invalidCount = 0;

            for (int i = 0; i < distPoints; i++) {
                int bx = wx + Mth.randomBetweenInclusive(rand, 4, 6);
                int by = wy + Mth.randomBetweenInclusive(rand, 4, 6);
                int bz = wz + Mth.randomBetweenInclusive(rand, 4, 6);
                if (by < ctx.ngs.noiseSettings().minY() || by > ctx.ngs.noiseSettings().minY() + ctx.ngs.noiseSettings().height() - 1) {
                    invalidCount++;
                } else if (isGeodeInvalidBlock(blocks.getBlock(bx, by, bz))) {
                    invalidCount++;
                }
                if (invalidCount > 1) {
                    return null;
                }
                px[i] = bx;
                py[i] = by;
                pz[i] = bz;
                pOff[i] = Mth.randomBetweenInclusive(rand, 1, 2);
            }

            int[] cxs = null;
            int[] cys = null;
            int[] czs = null;
            if (generateCrack) {
                int dir = rand.nextInt(4);
                int k = distPoints * 2 + 1;
                int dx = (dir == 0 || dir == 2) ? k : 0;
                int dz = (dir == 1 || dir == 2) ? k : 0;
                cxs = new int[]{wx + dx, wx + dx, wx + dx};
                cys = new int[]{wy + 7, wy + 5, wy + 1};
                czs = new int[]{wz + dz, wz + dz, wz + dz};
            }

            return new GeodePlacement(
                    wx, wy, wz, px, py, pz, pOff, cxs, cys, czs, generateCrack,
                    fillingT, innerT, middleT, outerT, crackT
            );
        }

        int centerX() {
            return meanCoord(px, originX);
        }

        int centerY() {
            return meanCoord(py, originY);
        }

        int centerZ() {
            return meanCoord(pz, originZ);
        }

        private static int meanCoord(int[] coords, int fallback) {
            if (coords == null || coords.length == 0) {
                return fallback;
            }
            int sum = 0;
            for (int v : coords) {
                sum += v;
            }
            return Math.round((float) sum / coords.length);
        }

        boolean overlapsBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            return maxX >= originX - 16 && minX <= originX + 16
                    && maxY >= originY - 16 && minY <= originY + 16
                    && maxZ >= originZ - 16 && minZ <= originZ + 16;
        }

        int classifyBlock(Noise noise, int bx, int by, int bz) {
            if (bx < originX - 16 || bx > originX + 16
                    || by < originY - 16 || by > originY + 16
                    || bz < originZ - 16 || bz > originZ + 16) {
                return GEODE_UNCHANGED;
            }
            double nv = (double) noise.get((double) bx, (double) by, (double) bz) * GEODE_NOISE_MULT;
            double d = 0.0;
            for (int i = 0; i < px.length; i++) {
                double dx = bx - px[i];
                double dy = by - py[i];
                double dz = bz - pz[i];
                d += Mth.invSqrt(dx * dx + dy * dy + dz * dz + pOffset[i]) + nv;
            }
            if (d < outerThresh) {
                return GEODE_UNCHANGED;
            }
            if (d >= fillingThresh) {
                return GEODE_AIR;
            }
            if (hasCrack) {
                double cd = 0.0;
                for (int i = 0; i < cx.length; i++) {
                    double dx = bx - cx[i];
                    double dy = by - cy[i];
                    double dz = bz - cz[i];
                    cd += Mth.invSqrt(dx * dx + dy * dy + dz * dz + 2.0) + nv;
                }
                if (cd >= crackThresh) {
                    return GEODE_AIR;
                }
            }
            return GEODE_SOLID;
        }
    }

    static boolean isGeodeInvalidBlock(BlockState st) {
        return st.isAir()
                || st.is(Blocks.BEDROCK)
                || st.is(Blocks.WATER)
                || st.is(Blocks.LAVA)
                || st.is(Blocks.ICE)
                || st.is(Blocks.PACKED_ICE)
                || st.is(Blocks.BLUE_ICE)
                || !st.getFluidState().isEmpty();
    }

    static long packChunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private static WorldCarver[] resolveCarvers(HolderLookup.Provider lookup) {
        if (lookup == null) {
            return new WorldCarver[0];
        }
        try {
            HolderGetter<WorldCarver> getter = lookup.lookupOrThrow(Registries.CARVER);
            return new WorldCarver[]{
                    getter.getOrThrow(Carvers.CAVE).value(),
                    getter.getOrThrow(Carvers.CAVE_EXTRA_UNDERGROUND).value(),
                    getter.getOrThrow(Carvers.CANYON).value()
            };
        } catch (Exception ignored) {
            return new WorldCarver[0];
        }
    }

    private static int[] resolveFeatureIndices(NoiseBasedChunkGenerator generator, HolderLookup.Provider lookup) {
        int[] indices = new int[]{0, 1, 0, 0, 1, 2, 3, 2};
        if (lookup == null) {
            return indices;
        }
        try {
            HolderGetter<PlacedFeature> pfGetter = lookup.lookupOrThrow(Registries.PLACED_FEATURE);
            List<Holder<Biome>> biomes = List.copyOf(generator.getBiomeSource().possibleBiomes());
            List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
                    biomes, b -> b.value().getGenerationSettings().features(), true
            );

            int stepLakes = GenerationStep.Decoration.LAKES.ordinal();
            if (stepLakes < steps.size()) {
                var map = steps.get(stepLakes).indexMapping();
                indices[0] = applyIndex(map, pfGetter, "lake_lava_underground", indices[0]);
                indices[1] = applyIndex(map, pfGetter, "lake_lava_surface", indices[1]);
            }
            int stepLocal = GenerationStep.Decoration.LOCAL_MODIFICATIONS.ordinal();
            if (stepLocal < steps.size()) {
                var map = steps.get(stepLocal).indexMapping();
                indices[2] = applyIndex(map, pfGetter, "amethyst_geode", indices[2]);
            }
            int stepUnderground = GenerationStep.Decoration.UNDERGROUND_STRUCTURES.ordinal();
            if (stepUnderground < steps.size()) {
                var map = steps.get(stepUnderground).indexMapping();
                indices[3] = applyIndex(map, pfGetter, "fossil_upper", indices[3]);
                indices[4] = applyIndex(map, pfGetter, "fossil_lower", indices[4]);
                indices[5] = applyIndex(map, pfGetter, "monster_room", indices[5]);
                indices[6] = applyIndex(map, pfGetter, "monster_room_deep", indices[6]);
            }
            int stepSurface = GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal();
            if (stepSurface < steps.size()) {
                var map = steps.get(stepSurface).indexMapping();
                indices[7] = applyIndex(map, pfGetter, "desert_well", indices[7]);
            }
        } catch (Exception ignored) {
        }
        return indices;
    }

    private static int applyIndex(
            java.util.function.ToIntFunction<PlacedFeature> map,
            HolderGetter<PlacedFeature> getter,
            String id,
            int fallback
    ) {
        PlacedFeature pf = getter.getOrThrow(ResourceKey.create(
                Registries.PLACED_FEATURE, Identifier.withDefaultNamespace(id)
        )).value();
        int idx = map.applyAsInt(pf);
        return idx >= 0 ? idx : fallback;
    }

    private static int resolveMineshaftStep3Index(
            HolderLookup.RegistryLookup<Structure> structLookup,
            Structure target,
            int fallback
    ) {
        try {
            List<Holder.Reference<Structure>> sorted = structLookup.listElements().sorted(
                    java.util.Comparator.comparing(ref -> ref.key().identifier())
            ).toList();
            int idx = 0;
            for (var ref : sorted) {
                if (ref.value().step() == GenerationStep.Decoration.UNDERGROUND_STRUCTURES) {
                    if (ref.value() == target) {
                        return idx;
                    }
                    idx++;
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }
}
