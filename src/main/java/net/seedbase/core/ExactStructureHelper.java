package net.seedbase.core;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.SharedConstants;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Shared exact vanilla 26.4 generation context, column/3D biome validation,
 * heightmap corner checks, and bounded LRU caches for surface/ocean structure locators.
 */
final class ExactStructureHelper {
    private ExactStructureHelper() {}

    record ChunkSeedKey(long seed, int chunkX, int chunkZ) {}

    record BiomeContext(
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            LevelHeightAccessor heightAcc,
            Climate.Sampler climate,
            NoiseBiomeResolver biomeResolver
    ) {}

    private static final List<Map<?, ?>> REGISTERED_CACHES = Collections.synchronizedList(new ArrayList<>());

    static <K, V> Map<K, V> createLruMap(int maxEntries) {
        int initialCap = Math.min(256, Math.max(16, maxEntries));
        Map<K, V> map = Collections.synchronizedMap(new LinkedHashMap<>(initialCap, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        });
        REGISTERED_CACHES.add(map);
        return map;
    }

    static <V> Map<ChunkSeedKey, Optional<V>> createLruCache(int maxEntries) {
        return createLruMap(maxEntries);
    }

    static void clearAllCaches() {
        cachedEndSeed = Long.MIN_VALUE;
        cachedEndContext = null;
        synchronized (REGISTERED_CACHES) {
            for (int i = 0; i < REGISTERED_CACHES.size(); i++) {
                REGISTERED_CACHES.get(i).clear();
            }
        }
    }

    private static volatile BiomeContext cachedContext = null;
    private static volatile long cachedEndSeed = Long.MIN_VALUE;
    private static volatile BiomeContext cachedEndContext = null;

    static BiomeContext createBiomeContext() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator = provider.getActiveGenerator();
        RandomState randomState = provider.getRandomState();
        if (generator == null || randomState == null) {
            return null;
        }
        BiomeContext existing = cachedContext;
        if (existing != null && existing.generator() == generator && existing.randomState() == randomState) {
            return existing;
        }
        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
        Climate.Sampler climate = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        NoiseBiomeResolver biomeResolver = generator.getBiomeSource().createResolver(climate);
        BiomeContext created = new BiomeContext(generator, randomState, heightAcc, climate, biomeResolver);
        cachedContext = created;
        return created;
    }

    static BiomeContext getOrCreateEndContext(long worldSeed) {
        if (worldSeed == 0L) {
            return null;
        }
        BiomeContext existing = cachedEndContext;
        if (existing != null && cachedEndSeed == worldSeed) {
            return existing;
        }
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) {
            return null;
        }
        try {
            HolderGetter<NormalNoise> noiseGetter = lookup.lookupOrThrow(Registries.NOISE);
            HolderGetter<Biome> biomeGetter = lookup.lookupOrThrow(Registries.BIOME);
            TheEndBiomeSource source = TheEndBiomeSource.create(biomeGetter);
            var noiseSettingsHolder = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.END);
            NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, noiseSettingsHolder);
            LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
            RandomState randomState = RandomState.createForGenerator(noiseGetter, worldSeed, generator, heightAcc);
            Climate.Sampler climate = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
            NoiseBiomeResolver biomeResolver = source.createResolver(climate);
            BiomeContext created = new BiomeContext(generator, randomState, heightAcc, climate, biomeResolver);
            cachedEndContext = created;
            cachedEndSeed = worldSeed;
            return created;
        } catch (Exception e) {
            return null;
        }
    }

    static String biomeId(Holder<Biome> holder) {
        return holder.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
    }

    /**
     * Replicates {@code Structure.GenerationContext.couldValidBiomeExistInTerrainColumn(blockX, blockZ)}.
     */
    static boolean couldBiomeExistInColumn(
            BiomeContext ctx, int blockX, int blockZ, Predicate<String> validBiome
    ) {
        int qx = QuartPos.fromBlock(blockX);
        int qz = QuartPos.fromBlock(blockZ);
        int minQy = QuartPos.fromBlock(ctx.heightAcc().getMinY() - 1);
        int maxQy = QuartPos.fromBlock(ctx.heightAcc().getMaxY());
        NoiseBiomeResolver columnResolver = ctx.generator().getBiomeSource().createResolverForChunk(
                ctx.climate(), qx, minQy, qz, 1, maxQy - minQy + 1, 1
        );
        for (int qy = minQy; qy <= maxQy; qy++) {
            if (validBiome.test(biomeId(columnResolver.getNoiseBiome(qx, qy, qz)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Replicates {@code Structure.GenerationContext.isValidBiome(GenerationStub)}.
     */
    static boolean isValidBiomeAt(
            BiomeContext ctx, int blockX, int blockY, int blockZ, Predicate<String> validBiome
    ) {
        Holder<Biome> holder = ctx.biomeResolver().getNoiseBiome(
                QuartPos.fromBlock(blockX),
                QuartPos.fromBlock(blockY),
                QuartPos.fromBlock(blockZ)
        );
        return validBiome.test(biomeId(holder));
    }

    /**
     * Replicates {@code Structure.getLowestY(ctx, minX, minZ, dx, dz)} across the four corners.
     */
    static int getLowestOccupiedY(
            BiomeContext ctx, int minX, int minZ, int dx, int dz, Heightmap.Types heightmapType
    ) {
        NoiseBasedChunkGenerator gen = ctx.generator();
        LevelHeightAccessor heightAcc = ctx.heightAcc();
        RandomState rs = ctx.randomState();
        int y00 = gen.getFirstOccupiedHeight(minX, minZ, heightmapType, heightAcc, rs);
        int y01 = gen.getFirstOccupiedHeight(minX, minZ + dz, heightmapType, heightAcc, rs);
        int y10 = gen.getFirstOccupiedHeight(minX + dx, minZ, heightmapType, heightAcc, rs);
        int y11 = gen.getFirstOccupiedHeight(minX + dx, minZ + dz, heightmapType, heightAcc, rs);
        return Math.min(Math.min(y00, y01), Math.min(y10, y11));
    }

    /**
     * Computes {@code OCEAN_FLOOR_WG} top occupied block Y without relying on datapack-bound
     * {@code #minecraft:blocks_motion_in_heightmap} block tags (which are unbound on clients outside
     * an integrated server). Base noise columns only contain solid rock vs. air/water/lava.
     */
    static int getOceanFloorOccupiedY(BiomeContext ctx, int blockX, int blockZ) {
        return ctx.generator().getFirstOccupiedHeight(
                blockX, blockZ, Heightmap.Types.OCEAN_FLOOR_WG, ctx.heightAcc(), ctx.randomState()
        );
    }

    /**
     * Base-terrain heights for every column of a block rectangle, sampled as one noise volume.
     * Vanilla {@code NoiseBasedChunkGenerator.getBaseColumn} samples a 1-wide volume per column; density
     * and aquifer results are position-deterministic, so one wide volume yields the same columns while
     * sharing the noise cells between neighbours instead of resampling them for every column.
     */
    static final class TerrainPatch {
        private final int minX;
        private final int minZ;
        private final int sizeZ;
        private final int[] topSolidY;
        private final int[] topBlockY;

        private TerrainPatch(int minX, int minZ, int sizeZ, int[] topSolidY, int[] topBlockY) {
            this.minX = minX;
            this.minZ = minZ;
            this.sizeZ = sizeZ;
            this.topSolidY = topSolidY;
            this.topBlockY = topBlockY;
        }

        /** Same as {@code getFirstOccupiedHeight(x, z, OCEAN_FLOOR_WG, ...)}. */
        int oceanFloorOccupiedY(int blockX, int blockZ) {
            return topSolidY[index(blockX, blockZ)];
        }

        /** Same as {@code getFirstOccupiedHeight(x, z, WORLD_SURFACE_WG, ...)}. */
        int surfaceOccupiedY(int blockX, int blockZ) {
            return topBlockY[index(blockX, blockZ)];
        }

        private int index(int blockX, int blockZ) {
            return (blockX - minX) * sizeZ + (blockZ - minZ);
        }
    }

    static TerrainPatch sampleTerrainPatch(BiomeContext ctx, int minX, int minZ, int maxX, int maxZ) {
        int sizeX = maxX - minX + 1;
        int sizeZ = maxZ - minZ + 1;
        int[] topSolid = new int[sizeX * sizeZ];
        int[] topBlock = new int[sizeX * sizeZ];
        NoiseBasedChunkGenerator gen = ctx.generator();
        NoiseGeneratorSettings settings = gen.generatorSettings().value();
        NoiseSettings noiseSettings = settings.noiseSettings().clampToHeightAccessor(ctx.heightAcc());
        if (noiseSettings.height() <= 0) {
            int empty = noiseSettings.minY() - 1;
            java.util.Arrays.fill(topSolid, empty);
            java.util.Arrays.fill(topBlock, empty);
            return new TerrainPatch(minX, minZ, sizeZ, topSolid, topBlock);
        }
        DensityVolume volume = new DensityVolume(sizeX, noiseSettings.height(), sizeZ, minX, noiseSettings.minY(), minZ);
        try (NoiseChunk noiseChunk = new NoiseChunk(
                ctx.randomState(), volume, ContextMap.EMPTY, settings.noiseRouter().finalDensity(),
                settings.aquifers().orElse(null), globalFluidPicker(settings)
        )) {
            for (int x = 0; x < sizeX; x++) {
                for (int z = 0; z < sizeZ; z++) {
                    NoiseColumn column = noiseChunk.prepareColumn(x, z);
                    topSolid[x * sizeZ + z] = column.findTopSolidBlockY();
                    topBlock[x * sizeZ + z] = column.topBlockY();
                }
            }
        }
        return new TerrainPatch(minX, minZ, sizeZ, topSolid, topBlock);
    }

    /** Mirrors the private {@code NoiseBasedChunkGenerator.createFluidPicker}. */
    private static Aquifer.FluidPicker globalFluidPicker(NoiseGeneratorSettings settings) {
        Aquifer.FluidStatus lavaStatus = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        int seaLevel = settings.seaLevel();
        Aquifer.FluidStatus seaStatus = new Aquifer.FluidStatus(seaLevel, settings.defaultFluid());
        Aquifer.FluidStatus emptyStatus = new Aquifer.FluidStatus(DimensionType.MIN_Y * 2, Blocks.AIR.defaultBlockState());
        return (x, y, z) -> {
            if (SharedConstants.DEBUG_DISABLE_FLUID_GENERATION) {
                return emptyStatus;
            }
            return y < Math.min(-54, seaLevel) ? lavaStatus : seaStatus;
        };
    }

    /**
     * Evaluates a surface chunk-center structure matching vanilla {@code Structure.onTopOfChunkCenter}
     * and optional {@code SinglePieceStructure} four-corner {@code lowestY >= seaLevel} gate.
     */
    static Optional<StructureCalculator.StructureLocation> locateSurfaceChunkCenter(
            StructureType type,
            int chunkX,
            int chunkZ,
            int cornerWidth,
            int cornerDepth,
            Predicate<String> validBiome
    ) {
        BiomeContext ctx = createBiomeContext();
        if (ctx == null) {
            return Optional.empty();
        }

        int centerX = (chunkX << 4) + 8;
        int centerZ = (chunkZ << 4) + 8;
        if (!couldBiomeExistInColumn(ctx, centerX, centerZ, validBiome)) {
            return Optional.empty();
        }

        if (cornerWidth > 0 && cornerDepth > 0) {
            int minX = chunkX << 4;
            int minZ = chunkZ << 4;
            int lowestY = getLowestOccupiedY(ctx, minX, minZ, cornerWidth, cornerDepth, Heightmap.Types.WORLD_SURFACE_WG);
            if (lowestY < ctx.generator().getSeaLevel()) {
                return Optional.empty();
            }
        }

        int surfaceY = ctx.generator().getFirstOccupiedHeight(
                centerX, centerZ, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState()
        );
        if (!isValidBiomeAt(ctx, centerX, surfaceY, centerZ, validBiome)) {
            return Optional.empty();
        }

        return Optional.of(new StructureCalculator.StructureLocation(type, centerX, surfaceY, centerZ, chunkX, chunkZ));
    }
}
