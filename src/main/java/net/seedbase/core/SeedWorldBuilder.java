package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.CachedChunkBiomeResolver;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.ticks.ProtoChunkTicks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Rebuilds the blocks of any chunk from the world seed alone, with the vanilla passes: biomes, terrain, structures
 * and features. It feeds the 3D map with chunks the client has never loaded.
 *
 * <p>Every chunk is decorated once on copies of its undecorated neighbours, and what it placed is kept as a list of
 * changes. A finished chunk is its terrain plus the changes of the nine chunks around it, so chunks can be built in
 * any order and from any number of threads. Features that depend on a neighbour's features can differ slightly from a
 * played world, where that outcome depends on the order chunks were visited in.
 */
public final class SeedWorldBuilder {
    /** Structures reach at most this many chunks from the chunk they start in. */
    private static final int STRUCTURE_RADIUS = 8;

    /** The blocks and biomes of one finished chunk. Read-only, so any thread may use it. */
    public record Column(int chunkX, int chunkZ, int minY, LevelChunkSection[] sections) {
        public int maxY() {
            return minY + sections.length * 16 - 1;
        }

        /** @param x local x, @param z local z; both 0 to 15 */
        public BlockState block(int x, int y, int z) {
            return sections[(y - minY) >> 4].getBlockState(x, y & 15, z);
        }

        public Holder<Biome> biome(int x, int y, int z) {
            return sections[(y - minY) >> 4].getBiome(x, y & 15, z);
        }
    }

    private static final Object CREATING = new Object();
    private static volatile SeedWorldBuilder current;

    private final long seed;
    private final StructureType.Dimension dimension;
    private final ResourceKey<Level> levelKey;
    private final RegistryAccess registries;
    private final StructureTemplateManager templates;
    private final NoiseBasedChunkGenerator generator;
    private final RandomState randomState;
    private final NoiseBiomeResolver biomes;
    private final BiomeManager biomeManager;
    private final LevelHeightAccessor heights;
    private final PalettedContainerFactory containers;
    private final ChunkGeneratorStructureState structureState;
    private final List<FeatureSorter.StepFeatureData> featureSteps;
    private final List<List<Structure>> structureSteps = new ArrayList<>();

    private final Memo<List<StructureStart>> starts = new Memo<>(4096);
    private final Memo<List<StructureStart>> startsNearby = new Memo<>(2048);
    private final Memo<ProtoChunk> biomeChunks = new Memo<>(256);
    private final Memo<ProtoChunk> terrain = new Memo<>(384);
    private final Memo<Map<Long, Placed>> decorations = new Memo<>(900);
    private final Memo<Column> columns = new Memo<>(700);

    /** The builder for a world. The first call for a seed takes a second or two, so keep it off the render thread. */
    public static SeedWorldBuilder of(long seed, StructureType.Dimension dimension) {
        SeedWorldBuilder builder = current;
        if (builder != null && builder.isFor(seed, dimension)) return builder;
        synchronized (CREATING) {
            builder = current;
            if (builder == null || !builder.isFor(seed, dimension)) {
                builder = new SeedWorldBuilder(seed, dimension);
                current = builder;
            }
            return builder;
        }
    }

    private boolean isFor(long wantedSeed, StructureType.Dimension wantedDimension) {
        return seed == wantedSeed && dimension == wantedDimension;
    }

    /** Frees every chunk that was built. Never waits for a builder that is being created. */
    public static void release() {
        current = null;
    }

    private SeedWorldBuilder(long seed, StructureType.Dimension dimension) {
        this.seed = seed;
        this.dimension = dimension;
        this.registries = UndergroundStructureOverlay.engineRegistryAccess();
        this.templates = UndergroundStructureOverlay.engineTemplateManager();
        ResourceKey<NoiseGeneratorSettings> settings;
        BiomeSource source;
        var presets = registries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
        switch (dimension) {
            case NETHER -> {
                levelKey = Level.NETHER;
                settings = NoiseGeneratorSettings.NETHER;
                source = MultiNoiseBiomeSource.createFromPreset(presets.getOrThrow(MultiNoiseBiomeSourceParameterLists.NETHER));
                heights = LevelHeightAccessor.create(0, 256);
            }
            case END -> {
                levelKey = Level.END;
                settings = NoiseGeneratorSettings.END;
                source = TheEndBiomeSource.create(registries.lookupOrThrow(Registries.BIOME));
                heights = LevelHeightAccessor.create(0, 256);
            }
            default -> {
                levelKey = Level.OVERWORLD;
                settings = NoiseGeneratorSettings.OVERWORLD;
                source = MultiNoiseBiomeSource.createFromPreset(presets.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));
                heights = LevelHeightAccessor.create(-64, 384);
            }
        }
        this.generator = new NoiseBasedChunkGenerator(source, registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(settings));
        this.randomState = RandomState.createForGenerator(registries.lookupOrThrow(Registries.NOISE), seed, generator, heights);
        this.biomes = source.createResolver(randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED));
        this.biomeManager = new BiomeManager(biomes::getNoiseBiome, BiomeManager.obfuscateSeed(seed));
        this.containers = PalettedContainerFactory.create(registries);
        this.structureState = generator.createState(registries.lookupOrThrow(Registries.STRUCTURE_SET), randomState, seed);
        this.structureState.ensureStructuresGenerated();
        this.featureSteps = FeatureSorter.buildFeaturesPerStep(
                List.copyOf(source.possibleBiomes()), b -> b.value().getGenerationSettings().features(), true
        );
        registries.lookupOrThrow(Registries.STRUCTURE).listElements().forEach(holder -> {
            int step = holder.value().step().ordinal();
            while (structureSteps.size() <= step) structureSteps.add(new ArrayList<>());
            structureSteps.get(step).add(holder.value());
        });
    }

    public int minY() {
        return heights.getMinY();
    }

    /** The finished chunk. Computes it, and the neighbours it needs, on the calling thread. */
    public Column column(int cx, int cz) {
        return columns.get(ChunkPos.pack(cx, cz), () -> {
            LevelChunkSection[] sections = copySections(terrain(cx, cz));
            BitSet written = new BitSet(sections.length << 12);
            applyChanges(sections, decoration(cx, cz), cx, cz, written);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx != 0 || dz != 0) {
                        applyChanges(sections, decoration(cx + dx, cz + dz), cx, cz, written);
                    }
                }
            }
            return new Column(cx, cz, heights.getMinY(), sections);
        });
    }

    private void applyChanges(LevelChunkSection[] sections, Map<Long, Placed> from, int cx, int cz, BitSet written) {
        Placed placed = from.get(ChunkPos.pack(cx, cz));
        if (placed == null) return;
        for (int i = 0; i < placed.at.length; i++) {
            int at = placed.at[i];
            BlockState state = placed.states[i];
            LevelChunkSection section = sections[at >> 12];
            int x = at & 15;
            int y = at >> 8 & 15;
            int z = at >> 4 & 15;
            // Two chunks touched this block: a tree crown must not eat the trunk of the tree next door.
            if (written.get(at) && (state.isAir() || state.getBlock() instanceof LeavesBlock)
                    && !section.getBlockState(x, y, z).isAir()) {
                continue;
            }
            section.setBlockState(x, y, z, state, false);
        }
        for (int at : placed.at) written.set(at);
    }

    private List<StructureStart> starts(int cx, int cz) {
        return starts.get(ChunkPos.pack(cx, cz), () -> {
            ProtoChunk holder = newChunk(cx, cz, null);
            generator.createStructures(registries, structureState, new Structures(List.of()), holder, templates, levelKey).join();
            List<StructureStart> found = new ArrayList<>();
            for (StructureStart start : holder.getAllStarts().values()) {
                if (!start.getPieces().isEmpty()) found.add(start);
            }
            return List.copyOf(found);
        });
    }

    /** Every structure with a piece in or next to this chunk. */
    private List<StructureStart> startsNear(int cx, int cz) {
        return startsNearby.get(ChunkPos.pack(cx, cz), () -> {
            BoundingBox area = chunkBox(cx, cz).inflatedBy(16);
            List<StructureStart> near = new ArrayList<>();
            for (int dz = -STRUCTURE_RADIUS; dz <= STRUCTURE_RADIUS; dz++) {
                for (int dx = -STRUCTURE_RADIUS; dx <= STRUCTURE_RADIUS; dx++) {
                    for (StructureStart start : starts(cx + dx, cz + dz)) {
                        if (start.getBoundingBox().intersects(area)) near.add(start);
                    }
                }
            }
            return List.copyOf(near);
        });
    }

    private BoundingBox chunkBox(int cx, int cz) {
        int x = cx << 4;
        int z = cz << 4;
        return new BoundingBox(x, heights.getMinY(), z, x + 15, heights.getMaxY(), z + 15);
    }

    private ProtoChunk biomeChunk(int cx, int cz) {
        return biomeChunks.get(ChunkPos.pack(cx, cz), () -> {
            ProtoChunk chunk = newChunk(cx, cz, null);
            chunk.fillBiomes(new CachedChunkBiomeResolver(chunk, biomes, BiomeManager.obfuscateSeed(seed)));
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            return chunk;
        });
    }

    private ProtoChunk terrain(int cx, int cz) {
        return terrain.get(ChunkPos.pack(cx, cz), () -> {
            ProtoChunk chunk = newChunk(cx, cz, copySections(biomeChunk(cx, cz)));
            chunk.setPersistedStatus(ChunkStatus.BIOMES);
            Set<Holder<Biome>> present = chunk.collectBiomesInPalette(new HashSet<>());
            chunk = (ProtoChunk) generator.buildTerrain(
                    chunk, Blender.empty(), randomState, new Structures(startsNear(cx, cz)), null, present
            ).join();
            chunk.setPersistedStatus(ChunkStatus.TERRAIN);
            Heightmap.primeHeightmaps(chunk, EnumSet.allOf(Heightmap.Types.class));
            return chunk;
        });
    }

    private Map<Long, Placed> decoration(int cx, int cz) {
        return decorations.get(ChunkPos.pack(cx, cz), () -> new Decorator(cx, cz).run());
    }

    private ProtoChunk newChunk(int cx, int cz, LevelChunkSection[] sections) {
        return new ProtoChunk(
                new ChunkPos(cx, cz), UpgradeData.EMPTY, sections,
                new ProtoChunkTicks<>(), new ProtoChunkTicks<>(), heights, containers, null
        ) {
            @Override
            public void markPosForPostProcessing(BlockPos pos) {}
        };
    }

    private static LevelChunkSection[] copySections(ChunkAccess source) {
        LevelChunkSection[] in = source.getSections();
        LevelChunkSection[] out = new LevelChunkSection[in.length];
        for (int i = 0; i < in.length; i++) {
            out[i] = in[i].copy();
        }
        return out;
    }

    /** The blocks one chunk's decoration left in another chunk; positions pack section, y, z and x. */
    private record Placed(int[] at, BlockState[] states) {}

    /** Collects those blocks while decorating, keeping the last state of each. */
    private static final class Changes {
        final Map<Integer, BlockState> blocks = new LinkedHashMap<>();

        Placed pack() {
            int[] at = new int[blocks.size()];
            BlockState[] states = new BlockState[blocks.size()];
            int i = 0;
            for (Map.Entry<Integer, BlockState> change : blocks.entrySet()) {
                at[i] = change.getKey();
                states[i++] = change.getValue();
            }
            return new Placed(at, states);
        }
    }

    private static LevelChunkSection[] recordingSections(ChunkAccess source, Changes changes) {
        LevelChunkSection[] in = source.getSections();
        LevelChunkSection[] out = new LevelChunkSection[in.length];
        for (int i = 0; i < in.length; i++) {
            out[i] = new RecordingSection(in[i], i, changes);
        }
        return out;
    }

    /** Notes every block that changes. Ores write to sections directly, so watching the level alone would miss them. */
    private static final class RecordingSection extends LevelChunkSection {
        private final int index;
        private final Changes changes;

        RecordingSection(LevelChunkSection source, int index, Changes changes) {
            super(source.getStates().copy(), source.getBiomes());
            this.index = index;
            this.changes = changes;
        }

        @Override
        public BlockState setBlockState(int x, int y, int z, BlockState state, boolean lock) {
            changes.blocks.put(index << 12 | y << 8 | z << 4 | x, state);
            return super.setBlockState(x, y, z, state, lock);
        }
    }

    /** Answers structure questions from a fixed list, so terrain never waits on other chunks. */
    private final class Structures extends StructureManager {
        private final List<StructureStart> near;

        Structures(List<StructureStart> near) {
            super(null, new WorldOptions(seed, true, false), null);
            this.near = near;
        }

        @Override
        public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Predicate<Structure> matcher) {
            List<StructureStart> found = new ArrayList<>();
            BoundingBox box = chunkBox(sectionX, sectionZ);
            for (StructureStart start : near) {
                if (matcher.test(start.getStructure()) && start.getBoundingBox().intersects(box)) found.add(start);
            }
            return found;
        }

        @Override
        public List<StructureStart> startsForStructure(int sectionX, int sectionZ, Structure structure) {
            return startsForStructure(sectionX, sectionZ, s -> s == structure);
        }

        @Override
        public boolean shouldGenerateStructures() {
            return true;
        }

        @Override
        public RegistryAccess registryAccess() {
            return registries;
        }
    }

    /** Runs ChunkGenerator#applyBiomeDecoration for one chunk on private copies of the terrain around it. */
    private final class Decorator implements WorldgenLevelView.Backend {
        private final int centerX;
        private final int centerZ;
        private final Map<Long, ProtoChunk> chunks = new HashMap<>();
        private final Map<Long, Changes> changes = new HashMap<>();
        private final WorldGenLevel level = WorldgenLevelView.create(this);

        Decorator(int centerX, int centerZ) {
            this.centerX = centerX;
            this.centerZ = centerZ;
        }

        Map<Long, Placed> run() {
            BlockPos origin = new BlockPos(centerX << 4, heights.getMinY(), centerZ << 4);
            WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
            long decorationSeed = random.setDecorationSeed(seed, origin.getX(), origin.getZ());
            Set<Holder<Biome>> present = new HashSet<>();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    biomeChunk(centerX + dx, centerZ + dz).collectBiomesInPalette(present);
                }
            }
            List<StructureStart> near = startsNear(centerX, centerZ);
            Structures structures = new Structures(near);
            int steps = Math.max(featureSteps.size(), structureSteps.size());
            for (int step = 0; step < steps; step++) {
                if (step < structureSteps.size() && !near.isEmpty()) {
                    placeStructures(structures, random, decorationSeed, step);
                }
                if (step < featureSteps.size()) {
                    placeFeatures(present, random, decorationSeed, step, origin);
                }
            }
            Map<Long, Placed> placed = new HashMap<>();
            changes.forEach((chunk, blocks) -> {
                if (!blocks.blocks.isEmpty()) placed.put(chunk, blocks.pack());
            });
            return placed;
        }

        private void placeStructures(Structures structures, WorldgenRandom random, long decorationSeed, int step) {
            List<Structure> inStep = structureSteps.get(step);
            for (int index = 0; index < inStep.size(); index++) {
                List<StructureStart> here = structures.startsForStructure(centerX, centerZ, inStep.get(index));
                if (here.isEmpty()) continue;
                random.setFeatureSeed(decorationSeed, index, step);
                for (StructureStart start : here) {
                    // Some pieces settle on the ground the first time they are placed and remember it.
                    synchronized (start) {
                        placeStart(start, structures, random);
                    }
                }
            }
        }

        /** Same as StructureStart#placeInChunk, except that a piece asking for a live server does not stop the others. */
        private void placeStart(StructureStart start, Structures structures, WorldgenRandom random) {
            List<StructurePiece> pieces = start.getPieces();
            BoundingBox first = pieces.getFirst().getBoundingBox();
            BlockPos center = first.getCenter();
            BlockPos pivot = new BlockPos(center.getX(), first.minY(), center.getZ());
            BoundingBox box = chunkBox(centerX, centerZ);
            ChunkPos pos = new ChunkPos(centerX, centerZ);
            for (StructurePiece piece : pieces) {
                if (!piece.getBoundingBox().intersects(box)) continue;
                try {
                    piece.postProcess(level, structures, generator, random, box, pos, pivot);
                } catch (RuntimeException needsServer) {
                    // Pieces place their blocks first and their entities last, so the blocks are already there.
                }
            }
            try {
                start.getStructure().afterPlace(level, structures, generator, random, box, pos, new PiecesContainer(pieces));
            } catch (RuntimeException needsServer) {
                // Only fills in foundations and loot.
            }
        }

        private void placeFeatures(Set<Holder<Biome>> present, WorldgenRandom random, long decorationSeed, int step, BlockPos origin) {
            FeatureSorter.StepFeatureData data = featureSteps.get(step);
            Set<Integer> indices = new HashSet<>();
            for (Holder<Biome> biome : present) {
                var perStep = biome.value().getGenerationSettings().features();
                if (step < perStep.size()) {
                    perStep.get(step).stream().map(Holder::value).forEach(f -> indices.add(data.indexMapping().applyAsInt(f)));
                }
            }
            int[] order = indices.stream().mapToInt(Integer::intValue).toArray();
            Arrays.sort(order);
            for (int index : order) {
                if (index < 0) continue;
                random.setFeatureSeed(decorationSeed, index, step);
                try {
                    place(data.features().get(index), random, origin);
                } catch (RuntimeException needsServer) {
                    // Features that spawn entities or tick blocks cannot run here.
                }
            }
        }

        /** Same traversal as vanilla FeaturePlacer#placeWithBiomeCheck. */
        private void place(PlacedFeature placed, RandomSource random, BlockPos origin) {
            PlacementContext context = new PlacementContext(level, generator, Optional.of(placed));
            Feature feature = placed.feature().value();
            List<PlacementModifier> placement = placed.placement();
            if (placement.isEmpty()) {
                feature.place(level, generator, random, origin);
                return;
            }
            List<BlockPos> positions = new ArrayList<>(List.of(origin));
            List<Integer> modifierIndices = new ArrayList<>(List.of(0));
            List<BlockPos> modified = new ArrayList<>();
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
                    for (BlockPos p : List.copyOf(modified)) {
                        feature.place(level, generator, random, p);
                    }
                }
            }
        }

        @Override
        public ProtoChunk chunk(int cx, int cz) {
            long key = ChunkPos.pack(cx, cz);
            ProtoChunk chunk = chunks.get(key);
            if (chunk == null) {
                ProtoChunk base = terrain(cx, cz);
                chunk = newChunk(cx, cz, recordingSections(base, changes.computeIfAbsent(key, k -> new Changes())));
                chunk.setPersistedStatus(ChunkStatus.TERRAIN);
                for (Heightmap.Types type : Heightmap.Types.values()) {
                    chunk.setHeightmap(type, base.getOrCreateHeightmapUnprimed(type).getRawData().clone());
                }
                chunks.put(key, chunk);
            }
            return chunk;
        }

        @Override
        public boolean writable(int x, int z) {
            return Math.abs(SectionPos.blockToSectionCoord(x) - centerX) <= 1
                    && Math.abs(SectionPos.blockToSectionCoord(z) - centerZ) <= 1;
        }

        @Override
        public void setBlock(BlockPos at, BlockState state) {
            BlockPos pos = at.immutable();
            int cx = SectionPos.blockToSectionCoord(pos.getX());
            int cz = SectionPos.blockToSectionCoord(pos.getZ());
            ProtoChunk chunk = chunk(cx, cz);
            chunk.setBlockState(pos, state, 0);
            if (state.hasBlockEntity() && state.getBlock() instanceof EntityBlock entityBlock) {
                BlockEntity entity = entityBlock.newBlockEntity(pos, state);
                if (entity != null) {
                    chunk.setBlockEntity(entity);
                } else {
                    chunk.removeBlockEntity(pos);
                }
            } else {
                chunk.removeBlockEntity(pos);
            }
        }

        @Override
        public int minY() {
            return heights.getMinY();
        }

        @Override
        public int height() {
            return heights.getHeight();
        }

        @Override
        public int seaLevel() {
            return generator.getSeaLevel();
        }

        @Override
        public long seed() {
            return seed;
        }

        @Override
        public BiomeManager biomeManager() {
            return biomeManager;
        }

        @Override
        public NoiseBiomeResolver biomes() {
            return biomes;
        }

        @Override
        public RegistryAccess registries() {
            return registries;
        }
    }

    /**
     * Computes each value once however many threads ask for it, and forgets the least recently used ones. A value may
     * only depend on earlier passes, so two threads can never wait on each other.
     */
    private static final class Memo<V> {
        private final Map<Long, CompletableFuture<V>> values;

        Memo(int capacity) {
            this.values = new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, CompletableFuture<V>> eldest) {
                    return size() > capacity;
                }
            };
        }

        V get(long key, Supplier<V> compute) {
            CompletableFuture<V> mine = null;
            CompletableFuture<V> value;
            synchronized (values) {
                value = values.get(key);
                if (value == null) {
                    mine = new CompletableFuture<>();
                    value = mine;
                    values.put(key, mine);
                }
            }
            if (mine != null) {
                try {
                    mine.complete(compute.get());
                } catch (Throwable failure) {
                    synchronized (values) {
                        values.remove(key, mine);
                    }
                    mine.completeExceptionally(failure);
                }
            }
            try {
                return value.join();
            } catch (CompletionException wrapped) {
                throw new IllegalStateException("Could not build chunk " + ChunkPos.getX(key) + ", " + ChunkPos.getZ(key), wrapped.getCause());
            }
        }
    }
}
