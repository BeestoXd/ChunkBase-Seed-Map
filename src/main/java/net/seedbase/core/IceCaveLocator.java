package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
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
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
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
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.chunk.status.ChunkStatus;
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
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Exact vanilla 26.4 locators for the underground {@code minecraft:ice_caves} biome and the
 * {@code minecraft:ice_crevasse} feature.
 *
 * <p>Both run vanilla code instead of re-deriving it: chunks are built with the real
 * {@link NoiseBasedChunkGenerator} biome and terrain passes (noise, carvers, aquifers and material
 * rules, so packed ice and calcite bands are exact), and the crevasse is found by replaying
 * {@code ChunkGenerator#applyBiomeDecoration} for the chunk up to and including
 * {@code ice_crevasse}, with the same decoration seeds and feature order, on a level view backed by
 * those chunks. The neighbours of the decorated chunk are taken undecorated, which is what vanilla
 * sees for every neighbour that has not been decorated yet.
 */
final class IceCaveLocator {
    /** Ice Caves pins are emitted per cell of CELL_CHUNKS x CELL_CHUNKS chunks. */
    static final int CELL_CHUNKS = 4;
    /**
     * Upper bound for the temperature noise where ice caves can win the climate lookup. Over a million
     * quart columns on two seeds the warmest ice caves column sat at -0.30; -0.15 keeps a wide margin.
     * Points are sampled every 16 blocks, far finer than the temperature noise varies.
     */
    static final double ICE_CAVES_MAX_TEMPERATURE = -0.15;
    private static final int MIN_Y = -64;
    private static final int HEIGHT = 384;
    private static final int SECTIONS = HEIGHT / 16;
    private static final int MAX_BIOME_CHUNKS = 1024;
    private static final int MAX_TERRAIN_CHUNKS = 160;

    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> CELL_CACHE =
            ExactStructureHelper.createLruMap(1024);
    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> CREVASSE_CACHE =
            ExactStructureHelper.createLruMap(4096);

    private static final Object SIM_LOCK = new Object();
    private static volatile Sim cachedSim;

    private IceCaveLocator() {}

    // ------------------------------------------------------------------------------------------
    // Public entry points
    // ------------------------------------------------------------------------------------------

    static List<StructureCalculator.StructureLocation> findIceCavesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, BooleanSupplier cancelled
    ) {
        List<StructureCalculator.StructureLocation> out = new ArrayList<>();
        int minCell = Math.floorDiv(minChunkX, CELL_CHUNKS);
        int maxCell = Math.floorDiv(maxChunkX, CELL_CHUNKS);
        int minCellZ = Math.floorDiv(minChunkZ, CELL_CHUNKS);
        int maxCellZ = Math.floorDiv(maxChunkZ, CELL_CHUNKS);
        Sim sim = null;
        for (int gx = minCell; gx <= maxCell; gx++) {
            for (int gz = minCellZ; gz <= maxCellZ; gz++) {
                if (cancelled != null && cancelled.getAsBoolean()) return out;
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, gx, gz);
                List<StructureCalculator.StructureLocation> cached = CELL_CACHE.get(key);
                if (cached == null) {
                    if (sim == null) {
                        sim = getSim(worldSeed);
                        if (sim == null) return out;
                    }
                    cached = locateIceCavesCell(sim, gx, gz);
                    CELL_CACHE.put(key, cached);
                }
                for (StructureCalculator.StructureLocation loc : cached) {
                    if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                            && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                        out.add(loc);
                    }
                }
            }
        }
        return out;
    }

    static List<StructureCalculator.StructureLocation> findCrevassesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, BooleanSupplier cancelled
    ) {
        List<StructureCalculator.StructureLocation> out = new ArrayList<>();
        Sim sim = null;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (cancelled != null && cancelled.getAsBoolean()) return out;
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                List<StructureCalculator.StructureLocation> cached = CREVASSE_CACHE.get(key);
                if (cached == null) {
                    if (sim == null) {
                        sim = getSim(worldSeed);
                        if (sim == null) return out;
                    }
                    cached = sim.locateCrevasses(cx, cz);
                    CREVASSE_CACHE.put(key, cached);
                }
                out.addAll(cached);
            }
        }
        return out;
    }

    static void clearCache() {
        synchronized (SIM_LOCK) {
            cachedSim = null;
        }
        CELL_CACHE.clear();
        CREVASSE_CACHE.clear();
    }

    // ------------------------------------------------------------------------------------------
    // Ice Caves biome
    // ------------------------------------------------------------------------------------------

    /** Quart columns of a cell ordered from the cell centre outwards. */
    private static final int[][] CELL_ORDER = buildCellOrder();
    /** Stop looking for open cave air once this many ice caves columns have been checked. */
    private static final int MAX_ICE_COLUMNS_FOR_OPEN_AIR = 48;

    private static int[][] buildCellOrder() {
        int span = CELL_CHUNKS * 4;
        double centre = (span - 1) / 2.0;
        List<int[]> order = new ArrayList<>(span * span);
        for (int dx = 0; dx < span; dx++) {
            for (int dz = 0; dz < span; dz++) {
                order.add(new int[]{dx, dz});
            }
        }
        order.sort((a, b) -> Double.compare(
                (a[0] - centre) * (a[0] - centre) + (a[1] - centre) * (a[1] - centre),
                (b[0] - centre) * (b[0] - centre) + (b[1] - centre) * (b[1] - centre)));
        return order.toArray(new int[0][]);
    }

    /**
     * One pin per cell that contains ice caves. Quart columns are visited from the cell centre
     * outwards; in each one the quarts whose noise biome is ice_caves are refined to a block whose
     * stored biome (the seeded fuzzy zoom of the noise biomes, which is what the game saves and F3
     * shows) is ice_caves. A block in open cave air, nearest to Y 0, wins; if none of the first
     * columns has open air, the first ice caves block found is used.
     */
    private static List<StructureCalculator.StructureLocation> locateIceCavesCell(Sim sim, int cellX, int cellZ) {
        if (!sim.cellMayHaveIceCaves(cellX, cellZ)) {
            return List.of();
        }
        int baseQx = cellX * CELL_CHUNKS * 4;
        int baseQz = cellZ * CELL_CHUNKS * 4;
        int minQy = QuartPos.fromBlock(MIN_Y) + 1;
        int maxQy = QuartPos.fromBlock(256) - 1;
        int[] iceQys = new int[maxQy - minQy + 1];
        Map<Long, net.minecraft.world.level.levelgen.NoiseColumn> columns = new HashMap<>();

        BlockPos fallback = null;
        BlockPos open = null;
        int iceColumns = 0;
        for (int[] d : CELL_ORDER) {
            int qx = baseQx + d[0];
            int qz = baseQz + d[1];
            int n = 0;
            for (int qy = minQy; qy <= maxQy; qy++) {
                if (sim.resolver.getNoiseBiome(qx, qy, qz).is(Biomes.ICE_CAVES)) {
                    iceQys[n++] = qy;
                }
            }
            if (n == 0) {
                continue;
            }
            iceColumns++;
            Integer[] byDepth = new Integer[n];
            for (int i = 0; i < n; i++) byDepth[i] = iceQys[i];
            Arrays.sort(byDepth, (a, b) -> Integer.compare(Math.abs(QuartPos.toBlock(a) + 2), Math.abs(QuartPos.toBlock(b) + 2)));
            for (int qy : byDepth) {
                BlockPos exact = sim.refineToIceCavesBlock(qx, qy, qz);
                if (exact == null) continue;
                if (fallback == null) fallback = exact;
                var column = columns.computeIfAbsent(ChunkPos.pack(exact.getX(), exact.getZ()),
                        k -> sim.generator.getBaseColumn(exact.getX(), exact.getZ(), sim.heightAcc, sim.rs));
                if (!column.isSolid(exact.getY())) {
                    open = exact;
                    break;
                }
            }
            if (open != null || (fallback != null && iceColumns >= MAX_ICE_COLUMNS_FOR_OPEN_AIR)) {
                break;
            }
        }
        BlockPos pin = open != null ? open : fallback;
        if (pin == null) {
            return List.of();
        }
        return List.of(new StructureCalculator.StructureLocation(
                StructureType.ICE_CAVES, pin.getX(), pin.getY(), pin.getZ(),
                SectionPos.blockToSectionCoord(pin.getX()), SectionPos.blockToSectionCoord(pin.getZ())
        ));
    }

    // ------------------------------------------------------------------------------------------
    // Simulation engine
    // ------------------------------------------------------------------------------------------

    static Sim getSim(long worldSeed) {
        Sim sim = cachedSim;
        if (sim != null && sim.seed == worldSeed) {
            return sim;
        }
        synchronized (SIM_LOCK) {
            sim = cachedSim;
            if (sim == null || sim.seed != worldSeed) {
                try {
                    sim = new Sim(worldSeed);
                } catch (Throwable t) {
                    t.printStackTrace();
                    return null;
                }
                cachedSim = sim;
            }
            return sim;
        }
    }

    static final class Sim {
        final long seed;
        final RegistryAccess ra;
        final NoiseBasedChunkGenerator generator;
        final RandomState rs;
        final NoiseBiomeResolver resolver;
        final Climate.Sampler climate;
        final BiomeManager biomeManager;
        final LevelHeightAccessor heightAcc = LevelHeightAccessor.create(MIN_Y, HEIGHT);
        final PalettedContainerFactory factory;
        final StructureManager noStructures;
        final List<FeatureSorter.StepFeatureData> steps;
        final PlacedFeature crevasse;
        final int crevasseStep;
        final int crevasseIndex;
        private final Map<Long, ProtoChunk> biomeChunks = ExactStructureHelper.createLruMap(MAX_BIOME_CHUNKS);
        private final Map<Long, ProtoChunk> terrainChunks = ExactStructureHelper.createLruMap(MAX_TERRAIN_CHUNKS);

        Sim(long seed) {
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
            this.crevasse = ra.lookupOrThrow(Registries.PLACED_FEATURE)
                    .getOrThrow(ResourceKey.create(Registries.PLACED_FEATURE, Identifier.withDefaultNamespace("ice_crevasse")))
                    .value();
            this.crevasseStep = GenerationStep.Decoration.UNDERGROUND_DECORATION.ordinal();
            this.crevasseIndex = steps.get(crevasseStep).indexMapping().applyAsInt(crevasse);
            if (crevasseIndex < 0) {
                throw new IllegalStateException("ice_crevasse is not in the overworld feature list");
            }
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
            return UndergroundStructureOverlay.findIceCaveStarts(cctx, bctx, cx, cz);
        }

        BlockPos refineToIceCavesBlock(int qx, int qy, int qz) {
            int cx = QuartPos.toBlock(qx);
            int cy = QuartPos.toBlock(qy);
            int cz = QuartPos.toBlock(qz);
            BlockPos best = null;
            int bestDist = Integer.MAX_VALUE;
            for (int dx = 0; dx < 4; dx++) {
                for (int dy = 0; dy < 4; dy++) {
                    for (int dz = 0; dz < 4; dz++) {
                        int dist = Math.abs(dx * 2 - 3) + Math.abs(dy * 2 - 3) + Math.abs(dz * 2 - 3);
                        if (dist >= bestDist) continue;
                        if (biomeManager.getBiome(new BlockPos(cx + dx, cy + dy, cz + dz)).is(Biomes.ICE_CAVES)) {
                            best = new BlockPos(cx + dx, cy + dy, cz + dz);
                            bestDist = dist;
                        }
                    }
                }
            }
            return best;
        }

        // ---------------------------- chunk building ----------------------------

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

        private ProtoChunk newChunk(int cx, int cz, LevelChunkSection[] sections) {
            return new ProtoChunk(
                    new ChunkPos(cx, cz), UpgradeData.EMPTY, sections,
                    new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), heightAcc, factory, null
            ) {
                @Override
                public void markPosForPostProcessing(BlockPos pos) {}
            };
        }

        private static LevelChunkSection[] copySections(ChunkAccess src) {
            LevelChunkSection[] in = src.getSections();
            LevelChunkSection[] out = new LevelChunkSection[in.length];
            for (int i = 0; i < in.length; i++) {
                out[i] = in[i].copy();
            }
            return out;
        }

        private final Map<Long, Boolean> cellGate = ExactStructureHelper.createLruMap(16384);

        /**
         * Cheap 2D pre-check on the temperature noise: ice caves only win the climate lookup where the
         * temperature is low, so a cell (plus one quart of margin for the fuzzy zoom) whose coldest
         * sampled point is still above {@link #ICE_CAVES_MAX_TEMPERATURE} cannot hold ice caves.
         */
        boolean cellMayHaveIceCaves(int cellX, int cellZ) {
            long key = ChunkPos.pack(cellX, cellZ);
            Boolean cached = cellGate.get(key);
            if (cached != null) return cached;
            int baseQx = cellX * CELL_CHUNKS * 4;
            int baseQz = cellZ * CELL_CHUNKS * 4;
            int span = CELL_CHUNKS * 4;
            boolean maybe = false;
            outer:
            for (int dx = -2; dx <= span + 2; dx += 4) {
                for (int dz = -2; dz <= span + 2; dz += 4) {
                    double t = climate.sample(baseQx + dx, 0, baseQz + dz).temperature() / 10000.0;
                    if (t <= ICE_CAVES_MAX_TEMPERATURE) {
                        maybe = true;
                        break outer;
                    }
                }
            }
            cellGate.put(key, maybe);
            return maybe;
        }

        boolean chunkHasIceCaves(int cx, int cz) {
            if (!cellMayHaveIceCaves(Math.floorDiv(cx, CELL_CHUNKS), Math.floorDiv(cz, CELL_CHUNKS))) {
                return false;
            }
            Set<Holder<Biome>> biomes = biomeChunk(cx, cz).collectBiomesInPalette(new HashSet<>());
            for (Holder<Biome> b : biomes) {
                if (b.is(Biomes.ICE_CAVES)) return true;
            }
            return false;
        }

        // ---------------------------- decoration replay ----------------------------

        /** Test hook: the block states of chunk (cx, cz) right after its crevasse feature ran. */
        java.util.function.Function<BlockPos, BlockState> debugDecorated(int cx, int cz) {
            Region region = new Region(this, cx, cz);
            region.decorate(cx, cz, new ArrayList<>(), true);
            return p -> region.read(p.getX(), p.getY(), p.getZ());
        }

        List<StructureCalculator.StructureLocation> locateCrevasses(int cx, int cz) {
            if (!chunkHasIceCaves(cx, cz)) {
                return List.of();
            }
            // Vanilla decorates a chunk after any subset of its neighbours, in an order the seed does not
            // fix. Keep only crevasses that form both when no neighbour and when every neighbour has
            // been decorated first, so a pin does not depend on that order.
            List<BlockPos> origins = new ArrayList<>();
            new Region(this, cx, cz).decorate(cx, cz, origins, true);
            if (origins.isEmpty()) {
                return List.of();
            }
            Region afterNeighbours = new Region(this, cx, cz);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if ((dx != 0 || dz != 0) && chunkHasIceCaves(cx + dx, cz + dz)) {
                        afterNeighbours.decorate(cx + dx, cz + dz, null, false);
                    }
                }
            }
            List<BlockPos> late = new ArrayList<>();
            afterNeighbours.decorate(cx, cz, late, true);
            origins.retainAll(late);
            if (origins.isEmpty()) {
                return List.of();
            }
            List<StructureCalculator.StructureLocation> out = new ArrayList<>(origins.size());
            for (BlockPos p : origins) {
                out.add(new StructureCalculator.StructureLocation(
                        StructureType.ICE_CREVASSE, p.getX(), p.getY(), p.getZ(), cx, cz
                ));
            }
            return out;
        }
    }

    /** A 3x3 chunk view around one chunk that vanilla features can read and write. */
    private static final class Region {
        private final Sim sim;
        private final int centerX;
        private final int centerZ;
        private final Map<Long, ProtoChunk> chunks = new HashMap<>();
        private final WorldGenLevel level;
        private int decX;
        private int decZ;

        Region(Sim sim, int centerX, int centerZ) {
            this.sim = sim;
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.decX = centerX;
            this.decZ = centerZ;
            this.level = createLevel();
        }

        ProtoChunk chunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            ProtoChunk c = chunks.get(key);
            if (c == null) {
                ProtoChunk base = sim.terrainChunk(cx, cz);
                c = sim.newChunk(cx, cz, Sim.copySections(base));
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

        private BlockState read(int x, int y, int z) {
            if (y < MIN_Y || y >= MIN_Y + HEIGHT) {
                return Blocks.VOID_AIR.defaultBlockState();
            }
            return chunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)).getBlockState(new BlockPos(x, y, z));
        }

        /**
         * Replays ChunkGenerator#applyBiomeDecoration for one chunk, through ice_crevasse when
         * {@code stopAfterCrevasse}, otherwise through the end of the crevasse's step.
         */
        void decorate(int chunkX, int chunkZ, List<BlockPos> crevasses, boolean stopAfterCrevasse) {
            this.decX = chunkX;
            this.decZ = chunkZ;
            ChunkPos centerPos = new ChunkPos(chunkX, chunkZ);
            BlockPos origin = new BlockPos(centerPos.getMinBlockX(), MIN_Y, centerPos.getMinBlockZ());
            WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
            long decorationSeed = random.setDecorationSeed(sim.seed, origin.getX(), origin.getZ());

            Set<Holder<Biome>> possibleBiomes = new HashSet<>();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    sim.biomeChunk(chunkX + dx, chunkZ + dz).collectBiomesInPalette(possibleBiomes);
                }
            }
            UndergroundStructureOverlay.TileStarts starts = sim.structureStarts(chunkX, chunkZ);
            for (int stepIndex = 0; stepIndex <= sim.crevasseStep; stepIndex++) {
                try {
                    UndergroundStructureOverlay.placeStartsForStep(starts, level, sim.generator, decorationSeed, stepIndex, chunkX, chunkZ);
                } catch (RuntimeException e) {
                    // Same as for features below: a piece that needs a live server is skipped.
                }
                FeatureSorter.StepFeatureData stepData = sim.steps.get(stepIndex);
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
                    if (stepIndex == sim.crevasseStep && globalIndex > sim.crevasseIndex && stopAfterCrevasse) {
                        return;
                    }
                    PlacedFeature feature = stepData.features().get(globalIndex);
                    random.setFeatureSeed(decorationSeed, globalIndex, stepIndex);
                    boolean isCrevasse = stepIndex == sim.crevasseStep && globalIndex == sim.crevasseIndex;
                    try {
                        place(feature, random, origin, isCrevasse ? crevasses : null);
                    } catch (RuntimeException e) {
                        // A feature that needs a live server (block entity loot, entities) cannot run on
                        // this view. Skip it; it never shapes the floors a crevasse is carved into.
                    }
                }
            }
        }

        /** Same traversal as vanilla FeaturePlacer#placeWithBiomeCheck, recording crevasse origins. */
        private void place(PlacedFeature placed, RandomSource random, BlockPos origin, List<BlockPos> record) {
            PlacementContext context = new PlacementContext(level, sim.generator, Optional.of(placed));
            Feature feature = placed.feature().value();
            List<PlacementModifier> placement = placed.placement();
            if (placement.isEmpty()) {
                boolean ok = feature.place(level, sim.generator, random, origin);
                if (ok && record != null) record.add(origin);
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
                        boolean ok = feature.place(level, sim.generator, random, p);
                        if (ok && record != null) record.add(p.immutable());
                    }
                }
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
                            BlockState st = (BlockState) args[1];
                            if (!writable(p.getX(), p.getZ()) || p.getY() < MIN_Y || p.getY() >= MIN_Y + HEIGHT) return false;
                            chunk(SectionPos.blockToSectionCoord(p.getX()), SectionPos.blockToSectionCoord(p.getZ()))
                                    .setBlockState(p, st, 0);
                            return true;
                        }
                        case "removeBlock":
                        case "destroyBlock": {
                            BlockPos p = (BlockPos) args[0];
                            if (!writable(p.getX(), p.getZ())) return false;
                            BlockState air = read(p.getX(), p.getY(), p.getZ()).getFluidState().createLegacyBlock();
                            chunk(SectionPos.blockToSectionCoord(p.getX()), SectionPos.blockToSectionCoord(p.getZ()))
                                    .setBlockState(p, air, 0);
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
                        case "hasChunk":
                        case "hasChunkAt":
                        case "hasChunksAt":
                            return true;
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
                            return sim.generator.getSeaLevel();
                        case "getSeed":
                            return sim.seed;
                        case "getRandom":
                            return levelRandom;
                        case "getBiomeManager":
                            return sim.biomeManager;
                        case "getUncachedBiome":
                        case "getUncachedNoiseBiome":
                        case "getNoiseBiome": {
                            int x = (int) args[0], y = (int) args[1], z = (int) args[2];
                            if (method.getName().equals("getUncachedBiome")) {
                                return sim.biomeManager.getBiome(new BlockPos(x, y, z));
                            }
                            return sim.resolver.getNoiseBiome(x, y, z);
                        }
                        case "registryAccess":
                            return sim.ra;
                        case "enabledFeatures":
                            return FeatureFlags.VANILLA_SET;
                        case "isClientSide":
                            return false;
                        case "getBlockEntity":
                            return null;
                        case "lookup": {
                            @SuppressWarnings({"rawtypes", "unchecked"}) ResourceKey key = (ResourceKey) args[0];
                            return lookup(sim.ra, key);
                        }
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "SeedBaseIceCaveRegion[" + centerX + "," + centerZ + "]";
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
