package net.seedbase.core;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.Arrays;
import java.util.EnumMap;

public final class BiomeMapProvider {
    private static final BiomeMapProvider INSTANCE = new BiomeMapProvider();

    private record DimensionState(
            NoiseBiomeResolver resolver,
            BiomeSource biomeSource,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            DensityFunction finalDensityFn
    ) {}

    private HolderLookup.Provider cachedLookup = null;
    private long cachedSeed = Long.MIN_VALUE;
    private StructureType.Dimension cachedDimension = null;
    private final EnumMap<StructureType.Dimension, DimensionState> dimensionStates =
            new EnumMap<>(StructureType.Dimension.class);
    private volatile NoiseBiomeResolver activeResolver = null;
    private volatile BiomeSource activeBiomeSource = null;
    private volatile NoiseBasedChunkGenerator activeGenerator = null;
    private volatile RandomState activeRandomState = null;
    private volatile DensityFunction overworldOffsetFn = null;
    private volatile DensityFunction overworldCheeseFn = null;
    private volatile DensityFunction activeFinalDensityFn = null;
    private volatile boolean initialized = false;

    private record BiomeIdEntry(long key, String id) {}

    private static final int CACHE_SIZE = 65536;
    private static final int CACHE_MASK = CACHE_SIZE - 1;
    private final long[] colorCacheKeys = new long[CACHE_SIZE];
    private final int[] colorCacheValues = new int[CACHE_SIZE];
    private final BiomeIdEntry[] idCache = new BiomeIdEntry[CACHE_SIZE];

    private BiomeMapProvider() {
        Arrays.fill(colorCacheKeys, Long.MIN_VALUE);
    }

    public static BiomeMapProvider getInstance() {
        return INSTANCE;
    }

    public synchronized void invalidate() {
        cachedSeed = Long.MIN_VALUE;
        cachedDimension = null;
        dimensionStates.clear();
        activeResolver = null;
        activeBiomeSource = null;
        activeGenerator = null;
        activeRandomState = null;
        overworldOffsetFn = null;
        overworldCheeseFn = null;
        activeFinalDensityFn = null;
        Arrays.fill(colorCacheKeys, Long.MIN_VALUE);
        Arrays.fill(colorCacheValues, 0);
        Arrays.fill(idCache, null);
        initialized = false;
        clearHotStructureCaches();
    }

    static void clearHotStructureCaches() {
        StructureDiskCache.getInstance().clearHotMemoryCache();
        ExactStructureHelper.clearAllCaches();
        OreVeinLocator.clearCache();
        DungeonLocator.clearCache();
        MineshaftLocator.clearCache();
        RuinedPortalLocator.clearCache();
        UndergroundStructureOverlay.clearCache();
    }

    public synchronized HolderLookup.Provider getRegistryLookup() {
        if (cachedLookup == null) {
            try {
                cachedLookup = VanillaRegistries.createWorldLookup();
            } catch (Throwable e) {
                Minecraft client = Minecraft.getInstance();
                if (client != null && client.level != null) {
                    cachedLookup = client.level.registryAccess();
                }
            }
        }
        return cachedLookup;
    }

    public synchronized boolean ensureReady(long seed, StructureType.Dimension dimension) {
        if (seed == 0L) {
            invalidate();
            return false;
        }

        if (initialized && cachedSeed == seed && cachedDimension == dimension && activeResolver != null) {
            return true;
        }

        if (this.cachedSeed != seed) {
            if (this.cachedSeed != Long.MIN_VALUE) {
                clearHotStructureCaches();
            }
            this.dimensionStates.clear();
        }

        DimensionState cachedState = this.dimensionStates.get(dimension);
        if (cachedState != null) {
            this.activeResolver = cachedState.resolver();
            this.activeBiomeSource = cachedState.biomeSource();
            this.activeGenerator = cachedState.generator();
            this.activeRandomState = cachedState.randomState();
            this.activeFinalDensityFn = cachedState.finalDensityFn();
            this.cachedSeed = seed;
            this.cachedDimension = dimension;
            Arrays.fill(colorCacheKeys, Long.MIN_VALUE);
            Arrays.fill(colorCacheValues, 0);
            Arrays.fill(idCache, null);
            this.initialized = true;
            return true;
        }

        HolderLookup.Provider lookup = getRegistryLookup();
        if (lookup == null) {
            return false;
        }

        try {
            HolderGetter<NormalNoise> noiseGetter = lookup.lookupOrThrow(Registries.NOISE);
            HolderGetter<Biome> biomeGetter = lookup.lookupOrThrow(Registries.BIOME);

            if (dimension == StructureType.Dimension.OVERWORLD) {
                var noiseSettingsHolder = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
                NoiseGeneratorSettings noiseSettings = noiseSettingsHolder.value();
                Holder<MultiNoiseBiomeSourceParameterList> paramList = lookup
                        .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
                MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(paramList);
                NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, noiseSettingsHolder);
                LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
                RandomState randomState = RandomState.createForGenerator(noiseGetter, seed, generator, heightAcc);
                Climate.Sampler sampler = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);

                this.activeResolver = source.createResolver(sampler);
                this.activeBiomeSource = source;
                this.activeGenerator = generator;
                this.activeRandomState = randomState;
                this.activeFinalDensityFn = noiseSettings.noiseRouter().finalDensity();

            } else if (dimension == StructureType.Dimension.NETHER) {
                var noiseSettingsHolder = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.NETHER);
                NoiseGeneratorSettings noiseSettings = noiseSettingsHolder.value();
                Holder<MultiNoiseBiomeSourceParameterList> paramList = lookup
                        .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                        .getOrThrow(MultiNoiseBiomeSourceParameterLists.NETHER);
                MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(paramList);
                NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, noiseSettingsHolder);
                LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
                RandomState randomState = RandomState.createForGenerator(noiseGetter, seed, generator, heightAcc);
                Climate.Sampler sampler = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);

                this.activeResolver = source.createResolver(sampler);
                this.activeBiomeSource = source;
                this.activeGenerator = generator;
                this.activeRandomState = randomState;
                this.activeFinalDensityFn = noiseSettings.noiseRouter().finalDensity();

            } else if (dimension == StructureType.Dimension.END) {
                TheEndBiomeSource source = TheEndBiomeSource.create(biomeGetter);
                var noiseSettingsHolder = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.END);
                NoiseGeneratorSettings noiseSettings = noiseSettingsHolder.value();
                NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, noiseSettingsHolder);
                LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
                RandomState randomState = RandomState.createForGenerator(noiseGetter, seed, generator, heightAcc);
                Climate.Sampler sampler = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
                this.activeResolver = source.createResolver(sampler);
                this.activeBiomeSource = source;
                this.activeGenerator = generator;
                this.activeRandomState = randomState;
                this.activeFinalDensityFn = noiseSettings.noiseRouter().finalDensity();
            }

            if (dimension == StructureType.Dimension.OVERWORLD && (overworldOffsetFn == null || overworldCheeseFn == null)) {
                var dfLookup = lookup.lookupOrThrow(Registries.DENSITY_FUNCTION);
                this.overworldOffsetFn = dfLookup.getOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, Identifier.withDefaultNamespace("overworld/offset"))).value();
                this.overworldCheeseFn = dfLookup.getOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, Identifier.withDefaultNamespace("overworld/sloped_cheese"))).value();
            }

            if (this.activeResolver != null) {
                this.dimensionStates.put(dimension, new DimensionState(
                        this.activeResolver,
                        this.activeBiomeSource,
                        this.activeGenerator,
                        this.activeRandomState,
                        this.activeFinalDensityFn
                ));
            }
            this.cachedSeed = seed;
            this.cachedDimension = dimension;
            Arrays.fill(colorCacheKeys, Long.MIN_VALUE);
            Arrays.fill(colorCacheValues, 0);
            Arrays.fill(idCache, null);
            this.initialized = (this.activeResolver != null);
            return initialized;
        } catch (Throwable e) {
            e.printStackTrace();
            this.initialized = false;
            return false;
        }
    }

    public NoiseBiomeResolver getActiveResolver() {
        return activeResolver;
    }

    public int getBiomeColor(int blockX, int blockZ) {
        NoiseBiomeResolver resolver = this.activeResolver;
        if (!initialized || resolver == null) {
            return 0xFF141920;
        }

        int quartX = blockX >> 2;
        int quartZ = blockZ >> 2;
        long key = (((long) quartX) << 32) | (quartZ & 0xFFFFFFFFL);
        int hash = (int) ((key ^ (key >>> 16) ^ (key >>> 32)) & CACHE_MASK);

        if (colorCacheKeys[hash] == key && colorCacheValues[hash] != 0) {
            return colorCacheValues[hash];
        }

        try {
            // Overworld: sample at quartY = 64 (Block Y = 256) for accurate 2D surface biomes (avoids underground 3D caves)
            // Nether: quartY = 16 (Block Y = 64), End: quartY = 16 (Block Y = 64)
            int quartY = (cachedDimension == StructureType.Dimension.OVERWORLD) ? 64 : 16;
            Holder<Biome> biomeHolder = resolver.getNoiseBiome(quartX, quartY, quartZ);
            String path = biomeHolder.unwrapKey().map(k -> k.identifier().getPath()).orElse("plains");
            int color = BiomeColorHelper.getColorForBiome(path);
            colorCacheKeys[hash] = key;
            colorCacheValues[hash] = color;
            return color;
        } catch (Exception e) {
            return 0xFF141920;
        }
    }

    public String getBiomeIdentifier(int blockX, int blockZ) {
        NoiseBiomeResolver resolver = this.activeResolver;
        if (!initialized || resolver == null) {
            return null;
        }

        int quartX = blockX >> 2;
        int quartZ = blockZ >> 2;
        long key = (((long) quartX) << 32) | (quartZ & 0xFFFFFFFFL);
        int hash = (int) ((key ^ (key >>> 16) ^ (key >>> 32)) & CACHE_MASK);

        BiomeIdEntry entry = idCache[hash];
        if (entry != null && entry.key() == key) {
            return entry.id();
        }

        try {
            int quartY = (cachedDimension == StructureType.Dimension.OVERWORLD) ? 64 : 16;
            Holder<Biome> biomeHolder = resolver.getNoiseBiome(quartX, quartY, quartZ);
            String path = biomeHolder.unwrapKey().map(k -> k.identifier().getPath()).orElse("plains");
            idCache[hash] = new BiomeIdEntry(key, path);
            return path;
        } catch (Exception e) {
            return null;
        }
    }

    public String getCaveBiomeIdentifier(int blockX, int quartY, int blockZ) {
        NoiseBiomeResolver resolver = this.activeResolver;
        if (!initialized || resolver == null) {
            return null;
        }

        try {
            int quartX = blockX >> 2;
            int quartZ = blockZ >> 2;
            Holder<Biome> biomeHolder = resolver.getNoiseBiome(quartX, quartY, quartZ);
            return biomeHolder.unwrapKey().map(k -> k.identifier().getPath()).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private record SurfaceBiomeEntry(long seed, StructureType.Dimension dim, int x, int z, String id) {}

    private volatile SurfaceBiomeEntry lastSurfaceBiome = null;

    /**
     * Per-block biome as the game stores and reports it: {@code BiomeManager#getBiome} (seeded fuzzy zoom of
     * the noise biomes) near the surface. The surface comes from the 2D preliminary surface function, clamped
     * to sea level for oceans, which keeps the call cheap enough for the render thread (about 0.1 ms; a full
     * {@code getFirstFreeHeight} column costs about 2 ms). Meant for single positions such as the cursor
     * readout, not for whole map tiles.
     */
    public String getExactSurfaceBiomeIdentifier(int blockX, int blockZ) {
        NoiseBiomeResolver resolver = this.activeResolver;
        NoiseBasedChunkGenerator gen = this.activeGenerator;
        RandomState rs = this.activeRandomState;
        StructureType.Dimension dim = this.cachedDimension;
        long seed = this.cachedSeed;
        if (!initialized || resolver == null) {
            return null;
        }
        SurfaceBiomeEntry last = lastSurfaceBiome;
        if (last != null && last.seed() == seed && last.dim() == dim && last.x() == blockX && last.z() == blockZ) {
            return last.id();
        }
        try {
            int y = (dim == StructureType.Dimension.OVERWORLD) ? 256 : 64;
            if (dim == StructureType.Dimension.OVERWORLD && gen != null && rs != null) {
                float prelim = rs.getSampler(rs.materialSystem().preliminarySurfaceFunction())
                        .sampleValue(SamplerContext.EMPTY_UNCACHED, blockX, 0, blockZ);
                y = Math.max(net.minecraft.util.Mth.floor(prelim), gen.getSeaLevel());
            }
            net.minecraft.world.level.biome.BiomeManager mgr = new net.minecraft.world.level.biome.BiomeManager(
                    resolver::getNoiseBiome, net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed)
            );
            String id = mgr.getBiome(new net.minecraft.core.BlockPos(blockX, y, blockZ))
                    .unwrapKey().map(k -> k.identifier().getPath()).orElse(null);
            lastSurfaceBiome = new SurfaceBiomeEntry(seed, dim, blockX, blockZ, id);
            return id;
        } catch (Exception e) {
            return getBiomeIdentifier(blockX, blockZ);
        }
    }

    public String getExactSurfaceBiomeName(int blockX, int blockZ) {
        return formatBiomeName(getExactSurfaceBiomeIdentifier(blockX, blockZ));
    }

    private final java.util.concurrent.ConcurrentHashMap<String, String> formattedBiomeNames = new java.util.concurrent.ConcurrentHashMap<>();

    public String getBiomeName(int blockX, int blockZ) {
        return formatBiomeName(getBiomeIdentifier(blockX, blockZ));
    }

    public String formatBiomeName(String path) {
        if (path == null) {
            return null;
        }
        return formattedBiomeNames.computeIfAbsent(path, id -> {
            String[] words = id.replace('_', ' ').split(" ");
            StringBuilder sb = new StringBuilder();
            for (String w : words) {
                if (!w.isEmpty()) {
                    sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(" ");
                }
            }
            return sb.toString().trim();
        });
    }

    public int getHeight(int blockX, int blockZ) {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.level != null) {
            int cx = blockX >> 4;
            int cz = blockZ >> 4;
            if (client.level.getChunkSource().hasChunk(cx, cz)) {
                int ground = client.level.getHeight(Heightmap.Types.WORLD_SURFACE, blockX, blockZ);
                if (ground > client.level.getMinY()) {
                    return ground;
                }
            }
        }

        NoiseBasedChunkGenerator generator = this.activeGenerator;
        RandomState randomState = this.activeRandomState;
        if (generator != null && randomState != null) {
            try {
                int minY = (cachedDimension == StructureType.Dimension.OVERWORLD) ? -64 : 0;
                int height = (cachedDimension == StructureType.Dimension.OVERWORLD) ? 384 : 128;
                return generator.getFirstFreeHeight(
                        blockX,
                        blockZ,
                        Heightmap.Types.WORLD_SURFACE_WG,
                        LevelHeightAccessor.create(minY, height),
                        randomState
                );
            } catch (Throwable ignored) {}
        }

        return 64;
    }

    public int getProceduralSurfaceHeight(int blockX, int blockZ) {
        NoiseBasedChunkGenerator generator = this.activeGenerator;
        RandomState randomState = this.activeRandomState;
        if (generator != null && randomState != null) {
            try {
                int minY = (cachedDimension == StructureType.Dimension.OVERWORLD) ? -64 : 0;
                int height = (cachedDimension == StructureType.Dimension.OVERWORLD) ? 384 : 128;
                return generator.getFirstFreeHeight(
                        blockX,
                        blockZ,
                        Heightmap.Types.WORLD_SURFACE_WG,
                        LevelHeightAccessor.create(minY, height),
                        randomState
                );
            } catch (Throwable ignored) {}
        }
        return 64;
    }

    public int getProceduralOceanFloorHeight(int blockX, int blockZ) {
        NoiseBasedChunkGenerator generator = this.activeGenerator;
        RandomState randomState = this.activeRandomState;
        if (generator != null && randomState != null) {
            try {
                int minY = (cachedDimension == StructureType.Dimension.OVERWORLD) ? -64 : 0;
                int height = (cachedDimension == StructureType.Dimension.OVERWORLD) ? 384 : 128;
                var heightAcc = LevelHeightAccessor.create(minY, height);
                return generator.getFirstFreeHeight(blockX, blockZ, Heightmap.Types.OCEAN_FLOOR_WG, heightAcc, randomState);
            } catch (Throwable ignored) {}
        }
        return 40;
    }

    public int getOceanFloorHeight(int blockX, int blockZ) {
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.level != null) {
            int cx = blockX >> 4;
            int cz = blockZ >> 4;
            if (client.level.getChunkSource().hasChunk(cx, cz)) {
                int floor = client.level.getHeight(Heightmap.Types.OCEAN_FLOOR, blockX, blockZ);
                if (floor > client.level.getMinY()) {
                    return floor;
                }
            }
        }

        return getProceduralOceanFloorHeight(blockX, blockZ);
    }

    /** The chunk Minecraft puts the world spawn in, or null while no world is loaded. */
    public synchronized net.minecraft.world.level.ChunkPos getSpawnChunk() {
        return activeGenerator == null || activeRandomState == null ? null : activeGenerator.getOrigin(activeRandomState);
    }

    public synchronized NoiseBasedChunkGenerator getActiveGenerator() {
        return activeGenerator;
    }

    public synchronized RandomState getRandomState() {
        return activeRandomState;
    }

    public synchronized BiomeSource getActiveBiomeSource() {
        return activeBiomeSource;
    }

    public synchronized long getActiveSeed() {
        return cachedSeed;
    }

    public synchronized StructureType.Dimension getActiveDimension() {
        return cachedDimension;
    }

    public DensityFunction getOverworldOffsetFn() {
        return overworldOffsetFn;
    }

    public DensityFunction getOverworldCheeseFn() {
        return overworldCheeseFn;
    }

    public DensityFunction getActiveFinalDensityFn() {
        return activeFinalDensityFn;
    }
}
