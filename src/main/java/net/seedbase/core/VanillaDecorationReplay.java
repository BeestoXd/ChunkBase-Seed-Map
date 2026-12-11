package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.ticks.ProtoChunkTicks;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Replays vanilla 26.4 Overworld worldgen for single chunks, so locators can read the outcome of
 * features whose result depends on the blocks around them.
 *
 * <p>Chunks are built with the real {@link NoiseBasedChunkGenerator} biome and terrain passes (noise,
 * carvers, aquifers, material rules) into {@link ProtoChunk}s. {@link Region#decorate} then runs
 * {@code ChunkGenerator#applyBiomeDecoration} for one chunk: structure pieces and placed features in
 * vanilla step and index order with the same decoration seeds, on a {@link WorldGenLevel} view backed by
 * copies of those chunks, block entities included (spawner mobs and chest loot seeds draw from the
 * same random stream as the feature).
 */
final class VanillaDecorationReplay {
    static final int MIN_Y = -64;
    static final int HEIGHT = 384;
    private static final int MAX_BIOME_CHUNKS = 1024;
    private static final int MAX_TERRAIN_CHUNKS = 160;

    private static final Object LOCK = new Object();
    private static volatile Engine cached;

    private VanillaDecorationReplay() {}

    static Engine engine(long seed) {
        Engine e = cached;
        if (e != null && e.seed == seed) {
            return e;
        }
        synchronized (LOCK) {
            e = cached;
            if (e == null || e.seed != seed) {
                try {
                    e = new Engine(seed);
                } catch (Throwable t) {
                    t.printStackTrace();
                    return null;
                }
                cached = e;
            }
            return e;
        }
    }

    static void clearCache() {
        synchronized (LOCK) {
            cached = null;
        }
    }

    /** Receives every successful placement of the features the caller asked about. */
    interface Recorder {
        void placed(int step, int globalIndex, BlockPos pos);
    }

    static final class Engine {
        final long seed;
        final RegistryAccess ra;
        final NoiseBasedChunkGenerator generator;
        final RandomState rs;
        final Climate.Sampler climate;
        final NoiseBiomeResolver resolver;
        final BiomeManager biomeManager;
        final LevelHeightAccessor heightAcc = LevelHeightAccessor.create(MIN_Y, HEIGHT);
        final PalettedContainerFactory factory;
        final StructureManager noStructures;
        final List<FeatureSorter.StepFeatureData> steps;
        private final Map<Long, ProtoChunk> biomeChunks = ExactStructureHelper.createLruMap(MAX_BIOME_CHUNKS);
        private final Map<Long, ProtoChunk> terrainChunks = ExactStructureHelper.createLruMap(MAX_TERRAIN_CHUNKS);

        private Engine(long seed) {
            this.seed = seed;
            this.ra = UndergroundStructureOverlay.engineRegistryAccess();
            var noiseSettings = ra.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
            Holder<MultiNoiseBiomeSourceParameterList> params = ra.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                    .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
            MultiNoiseBiomeSource source = MultiNoiseBiomeSource.createFromPreset(params);
            this.generator = new NoiseBasedChunkGenerator(source, noiseSettings);
            this.rs = RandomState.createForGenerator(ra.lookupOrThrow(Registries.NOISE), seed, generator, heightAcc);
            this.climate = rs.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
            this.resolver = source.createResolver(climate);
            this.biomeManager = new BiomeManager(resolver::getNoiseBiome, BiomeManager.obfuscateSeed(seed));
            this.factory = PalettedContainerFactory.create(ra);
            this.noStructures = new StructureManager(null, null, null) {
                @Override
                public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Predicate<Structure> matcher) {
                    return List.of();
                }

                @Override
                public boolean shouldGenerateStructures() {
                    return false;
                }
            };
            this.steps = FeatureSorter.buildFeaturesPerStep(
                    List.copyOf(source.possibleBiomes()), b -> b.value().getGenerationSettings().features(), true
            );
        }

        /** Global index of a placed feature within its step, as ChunkGenerator#applyBiomeDecoration numbers it. */
        int featureIndex(int step, String placedFeatureId) {
            PlacedFeature pf = ra.lookupOrThrow(Registries.PLACED_FEATURE)
                    .getOrThrow(ResourceKey.create(Registries.PLACED_FEATURE, Identifier.withDefaultNamespace(placedFeatureId)))
                    .value();
            int idx = steps.get(step).indexMapping().applyAsInt(pf);
            if (idx < 0) {
                throw new IllegalStateException(placedFeatureId + " is not in overworld step " + step);
            }
            return idx;
        }

        /** Structure starts come from the shared overlay engine; its start cache is keyed by seed only. */
        UndergroundStructureOverlay.TileStarts structureStarts(int cx, int cz) {
            BiomeMapProvider provider = BiomeMapProvider.getInstance();
            net.minecraft.core.HolderLookup.Provider lookup;
            RandomState providerRs;
            NoiseBasedChunkGenerator providerGen;
            synchronized (provider) {
                if (!provider.ensureReady(seed, StructureType.Dimension.OVERWORLD)) {
                    return UndergroundStructureOverlay.TileStarts.EMPTY;
                }
                lookup = provider.getRegistryLookup();
                providerRs = provider.getRandomState();
                providerGen = provider.getActiveGenerator();
            }
            if (lookup == null || providerRs == null || providerGen == null) {
                return UndergroundStructureOverlay.TileStarts.EMPTY;
            }
            CarvedTerrainHelper.CarvedContext cctx = CarvedTerrainHelper.getOrCreateContext(seed, providerRs, providerGen, lookup);
            ExactStructureHelper.BiomeContext bctx = new ExactStructureHelper.BiomeContext(generator, rs, heightAcc, climate, resolver);
            return UndergroundStructureOverlay.findReplayStarts(cctx, bctx, cx, cz);
        }

        ProtoChunk biomeChunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            ProtoChunk terrain = terrainChunks.get(key);
            if (terrain != null) return terrain;
            ProtoChunk chunk = biomeChunks.get(key);
            if (chunk != null) return chunk;
            chunk = newChunk(cx, cz, null);
            chunk.fillBiomes(new CachedChunkBiomeResolver(chunk, resolver, BiomeManager.obfuscateSeed(seed)));
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            biomeChunks.put(key, chunk);
            return chunk;
        }

        ProtoChunk terrainChunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            ProtoChunk chunk = terrainChunks.get(key);
            if (chunk != null) return chunk;
            ProtoChunk biomes = biomeChunk(cx, cz);
            chunk = newChunk(cx, cz, copySections(biomes));
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            Set<Holder<Biome>> possible = chunk.collectBiomesInPalette(new HashSet<>());
            chunk = (ProtoChunk) generator.buildTerrain(chunk, Blender.empty(), rs, noStructures, null, possible).join();
            chunk.setPersistedStatus(ChunkStatus.TERRAIN);
            Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
            terrainChunks.put(key, chunk);
            biomeChunks.remove(key);
            return chunk;
        }

        /** True if the stored (per-block) biomes of the chunk include {@code biome}. */
        boolean chunkHasBiome(int cx, int cz, ResourceKey<Biome> biome) {
            for (Holder<Biome> b : biomeChunk(cx, cz).collectBiomesInPalette(new HashSet<>())) {
                if (b.is(biome)) return true;
            }
            return false;
        }

        ProtoChunk newChunk(int cx, int cz, LevelChunkSection[] sections) {
            return new ProtoChunk(
                    new ChunkPos(cx, cz), UpgradeData.EMPTY, sections,
                    new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), heightAcc, factory, null
            ) {
                @Override
                public void markPosForPostProcessing(BlockPos pos) {}
            };
        }

        static LevelChunkSection[] copySections(ChunkAccess src) {
            LevelChunkSection[] in = src.getSections();
            LevelChunkSection[] out = new LevelChunkSection[in.length];
            for (int i = 0; i < in.length; i++) {
                out[i] = in[i].copy();
            }
            return out;
        }

        Region newRegion() {
            return new Region(this);
        }
    }

    /**
     * Copies of terrain chunks that vanilla features read and write. Several chunks can be decorated in
     * turn on the same region, which is how a "neighbour decorated first" order is modelled.
     */
    static final class Region {
        private final Engine engine;
        private final Map<Long, ProtoChunk> chunks = new HashMap<>();
        private final WorldGenLevel level;
        private int decX;
        private int decZ;

        private Region(Engine engine) {
            this.engine = engine;
            this.level = createLevel();
        }

        ProtoChunk chunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            ProtoChunk c = chunks.get(key);
            if (c == null) {
                ProtoChunk base = engine.terrainChunk(cx, cz);
                c = engine.newChunk(cx, cz, Engine.copySections(base));
                c.setPersistedStatus(ChunkStatus.TERRAIN);
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    c.setHeightmap(type, base.getOrCreateHeightmapUnprimed(type).getRawData().clone());
                }
                chunks.put(key, c);
            }
            return c;
        }

        private boolean writable(int x, int z) {
            int cx = SectionPos.blockToSectionCoord(x);
            int cz = SectionPos.blockToSectionCoord(z);
            return Math.abs(cx - decX) <= 1 && Math.abs(cz - decZ) <= 1;
        }

        BlockState read(int x, int y, int z) {
            if (y < MIN_Y || y >= MIN_Y + HEIGHT) {
                return Blocks.VOID_AIR.defaultBlockState();
            }
            return chunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)).getBlockState(new BlockPos(x, y, z));
        }

        BlockEntity blockEntity(BlockPos pos) {
            return chunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ())).getBlockEntity(pos);
        }

        /**
         * Replays ChunkGenerator#applyBiomeDecoration for one chunk, from the first step through step
         * {@code lastStep}, stopping after feature {@code lastIndex} of that step ({@code -1} runs the whole
         * step). Successful placements of the features in {@code recordIndices} (global indices within
         * {@code lastStep}) go to {@code recorder}.
         */
        void decorate(int chunkX, int chunkZ, int lastStep, int lastIndex, Set<Integer> recordIndices, Recorder recorder) {
            decorate(chunkX, chunkZ, lastStep, lastIndex, lastStep, recordIndices, recorder);
        }

        /** As above, recording placements of {@code recordIndices} in step {@code recordStep}. */
        void decorate(int chunkX, int chunkZ, int lastStep, int lastIndex, int recordStep, Set<Integer> recordIndices, Recorder recorder) {
            this.decX = chunkX;
            this.decZ = chunkZ;
            ChunkPos centerPos = new ChunkPos(chunkX, chunkZ);
            BlockPos origin = new BlockPos(centerPos.getMinBlockX(), MIN_Y, centerPos.getMinBlockZ());
            WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
            long decorationSeed = random.setDecorationSeed(engine.seed, origin.getX(), origin.getZ());

            Set<Holder<Biome>> possibleBiomes = new HashSet<>();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    engine.biomeChunk(chunkX + dx, chunkZ + dz).collectBiomesInPalette(possibleBiomes);
                }
            }
            UndergroundStructureOverlay.TileStarts starts = engine.structureStarts(chunkX, chunkZ);
            for (int stepIndex = 0; stepIndex <= lastStep && stepIndex < engine.steps.size(); stepIndex++) {
                try {
                    UndergroundStructureOverlay.placeStartsForStep(starts, level, engine.generator, decorationSeed, stepIndex, chunkX, chunkZ);
                } catch (RuntimeException e) {
                    // A piece that needs a live server is skipped, like features below.
                }
                FeatureSorter.StepFeatureData stepData = engine.steps.get(stepIndex);
                Set<Integer> indices = new HashSet<>();
                for (Holder<Biome> biome : possibleBiomes) {
                    var perStep = biome.value().getGenerationSettings().features();
                    if (stepIndex < perStep.size()) {
                        perStep.get(stepIndex).stream().map(Holder::value)
                                .forEach(f -> indices.add(stepData.indexMapping().applyAsInt(f)));
                    }
                }
                int[] order = indices.stream().mapToInt(Integer::intValue).toArray();
                Arrays.sort(order);
                for (int globalIndex : order) {
                    if (globalIndex < 0) continue;
                    if (stepIndex == lastStep && lastIndex >= 0 && globalIndex > lastIndex) {
                        return;
                    }
                    PlacedFeature feature = stepData.features().get(globalIndex);
                    random.setFeatureSeed(decorationSeed, globalIndex, stepIndex);
                    boolean record = recorder != null && stepIndex == recordStep && recordIndices.contains(globalIndex);
                    try {
                        place(feature, random, origin, record ? recorder : null, stepIndex, globalIndex);
                    } catch (RuntimeException e) {
                        // A feature that needs a live server (entities, ticking) cannot run on this view.
                    }
                }
            }
        }

        /** Same traversal as vanilla FeaturePlacer#placeWithBiomeCheck. */
        private void place(PlacedFeature placed, RandomSource random, BlockPos origin, Recorder recorder, int step, int index) {
            PlacementContext context = new PlacementContext(level, engine.generator, Optional.of(placed));
            Feature feature = placed.feature().value();
            List<PlacementModifier> placement = placed.placement();
            if (placement.isEmpty()) {
                if (feature.place(level, engine.generator, random, origin) && recorder != null) {
                    recorder.placed(step, index, origin);
                }
                return;
            }
            List<BlockPos> positions = new ArrayList<>();
            List<Integer> modifierIndices = new ArrayList<>();
            List<BlockPos> modified = new ArrayList<>();
            positions.add(origin);
            modifierIndices.add(0);
            while (!positions.isEmpty()) {
                BlockPos pos = positions.removeLast();
                int modifierIndex = modifierIndices.removeLast();
                modified.clear();
                placement.get(modifierIndex).modify(context, random, pos, modified::add);
                int next = modifierIndex + 1;
                if (next < placement.size()) {
                    for (int i = modified.size() - 1; i >= 0; i--) {
                        positions.add(modified.get(i));
                        modifierIndices.add(next);
                    }
                } else {
                    for (BlockPos p : new ArrayList<>(modified)) {
                        if (feature.place(level, engine.generator, random, p) && recorder != null) {
                            recorder.placed(step, index, p.immutable());
                        }
                    }
                }
            }
        }

        private void setBlock(BlockPos p, BlockState st) {
            ProtoChunk c = chunk(SectionPos.blockToSectionCoord(p.getX()), SectionPos.blockToSectionCoord(p.getZ()));
            BlockPos pos = p.immutable();
            c.setBlockState(pos, st, 0);
            if (st.hasBlockEntity() && st.getBlock() instanceof EntityBlock entityBlock) {
                BlockEntity be = entityBlock.newBlockEntity(pos, st);
                if (be != null) {
                    c.setBlockEntity(be);
                } else {
                    c.removeBlockEntity(pos);
                }
            } else {
                c.removeBlockEntity(pos);
            }
        }

        private WorldGenLevel createLevel() {
            RandomSource levelRandom = RandomSource.create(0L);
            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    switch (method.getName()) {
                        case "getBlockState": {
                            BlockPos p = (BlockPos) args[0];
                            return read(p.getX(), p.getY(), p.getZ());
                        }
                        case "getFluidState": {
                            BlockPos p = (BlockPos) args[0];
                            return read(p.getX(), p.getY(), p.getZ()).getFluidState();
                        }
                        case "isStateAtPosition": {
                            BlockPos p = (BlockPos) args[0];
                            @SuppressWarnings("unchecked") Predicate<BlockState> pred = (Predicate<BlockState>) args[1];
                            return pred.test(read(p.getX(), p.getY(), p.getZ()));
                        }
                        case "isFluidAtPosition": {
                            BlockPos p = (BlockPos) args[0];
                            @SuppressWarnings("unchecked") Predicate<FluidState> pred = (Predicate<FluidState>) args[1];
                            return pred.test(read(p.getX(), p.getY(), p.getZ()).getFluidState());
                        }
                        case "setBlock": {
                            BlockPos p = (BlockPos) args[0];
                            if (!writable(p.getX(), p.getZ()) || p.getY() < MIN_Y || p.getY() >= MIN_Y + HEIGHT) return false;
                            setBlock(p, (BlockState) args[1]);
                            return true;
                        }
                        case "removeBlock":
                        case "destroyBlock": {
                            BlockPos p = (BlockPos) args[0];
                            if (!writable(p.getX(), p.getZ())) return false;
                            setBlock(p, read(p.getX(), p.getY(), p.getZ()).getFluidState().createLegacyBlock());
                            return true;
                        }
                        case "ensureCanWrite": {
                            BlockPos p = (BlockPos) args[0];
                            return writable(p.getX(), p.getZ());
                        }
                        case "getChunk": {
                            if (args[0] instanceof BlockPos p) {
                                return chunk(SectionPos.blockToSectionCoord(p.getX()), SectionPos.blockToSectionCoord(p.getZ()));
                            }
                            return chunk((int) args[0], (int) args[1]);
                        }
                        case "getBlockEntity": {
                            BlockPos p = (BlockPos) args[0];
                            return blockEntity(p);
                        }
                        case "hasChunk":
                        case "hasChunkAt":
                        case "hasChunksAt":
                            return true;
                        case "scheduleTick":
                            // Ticks only run after generation; they never change blocks during decoration.
                            return null;
                        case "getHeight": {
                            if (args == null || args.length == 0) return HEIGHT;
                            Heightmap.Types type = (Heightmap.Types) args[0];
                            int x = (int) args[1];
                            int z = (int) args[2];
                            return chunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z))
                                    .getHeight(type, x & 15, z & 15) + 1;
                        }
                        case "getMinY":
                            return MIN_Y;
                        case "getSeaLevel":
                            return engine.generator.getSeaLevel();
                        case "getSeed":
                            return engine.seed;
                        case "getRandom":
                            return levelRandom;
                        case "getBiomeManager":
                            return engine.biomeManager;
                        case "getUncachedBiome": {
                            return engine.biomeManager.getBiome(new BlockPos((int) args[0], (int) args[1], (int) args[2]));
                        }
                        case "getUncachedNoiseBiome":
                        case "getNoiseBiome":
                            return engine.resolver.getNoiseBiome((int) args[0], (int) args[1], (int) args[2]);
                        case "registryAccess":
                            return engine.ra;
                        case "enabledFeatures":
                            return FeatureFlags.VANILLA_SET;
                        case "isClientSide":
                            return false;
                        case "lookup": {
                            @SuppressWarnings({"rawtypes", "unchecked"}) ResourceKey key = (ResourceKey) args[0];
                            return lookup(engine.ra, key);
                        }
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "SeedBaseReplayRegion[" + decX + "," + decZ + "]";
                        default:
                            if (method.isDefault()) {
                                return InvocationHandler.invokeDefault(proxy, method, args);
                            }
                            Class<?> rt = method.getReturnType();
                            if (rt == boolean.class) return false;
                            if (rt == int.class) return 0;
                            if (rt == long.class) return 0L;
                            if (rt == float.class) return 0f;
                            if (rt == double.class) return 0d;
                            if (rt == Optional.class) return Optional.empty();
                            if (rt == List.class) return List.of();
                            return null;
                    }
                }
            };
            return (WorldGenLevel) Proxy.newProxyInstance(
                    WorldGenLevel.class.getClassLoader(), new Class<?>[]{WorldGenLevel.class}, handler
            );
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private static Object lookup(RegistryAccess ra, ResourceKey key) {
            return ra.lookup(key);
        }
    }
}
