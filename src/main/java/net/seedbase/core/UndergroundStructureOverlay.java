package net.seedbase.core;

import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackCompatibility;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.validation.DirectoryValidator;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Simulates vanilla underground/cross-step structures whose blocks alter dungeon generation
 * or overwrite placed dungeons: Step 3 pre-dungeon ({@code trail_ruins}, {@code trial_chambers})
 * and post-Step-3 ({@code stronghold}, {@code ancient_city}).
 */
final class UndergroundStructureOverlay {
    private static final int MAX_CACHED_STARTS = 512;

    private record StartKey(long seed, int kindOrdinal, int chunkX, int chunkZ) {}

    private record StructureSpec(
            ResourceKey<Structure> structureKey,
            ResourceKey<StructureSet> setKey,
            int searchRadiusChunks
    ) {}

    private record CompiledSpec(
            int kindOrdinal,
            Holder<Structure> holder,
            Structure structure,
            RandomSpreadStructurePlacement randomSpread,
            Set<ResourceKey<Biome>> validBiomes,
            int stepOrdinal,
            int featureIndexInStep,
            int searchRadiusChunks
    ) {}

    static final class StartEntry {
        final CompiledSpec spec;
        final ChunkPos startChunk;
        final StructureStart start;
        final BoundingBox totalBox;
        final BoundingBox[] pieceBoxes;

        private StartEntry(CompiledSpec spec, ChunkPos startChunk, StructureStart start) {
            this.spec = spec;
            this.startChunk = startChunk;
            this.start = start;
            this.totalBox = start.getBoundingBox();
            List<StructurePiece> pieces = start.getPieces();
            this.pieceBoxes = new BoundingBox[pieces.size()];
            for (int i = 0; i < pieces.size(); i++) {
                this.pieceBoxes[i] = pieces.get(i).getBoundingBox();
            }
        }

        boolean intersectsAnyPiece(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (maxX < totalBox.minX() || minX > totalBox.maxX()
                    || maxY < totalBox.minY() || minY > totalBox.maxY()
                    || maxZ < totalBox.minZ() || minZ > totalBox.maxZ()) {
                return false;
            }
            for (BoundingBox pb : pieceBoxes) {
                if (maxX >= pb.minX() && minX <= pb.maxX()
                        && maxY >= pb.minY() && minY <= pb.maxY()
                        && maxZ >= pb.minZ() && minZ <= pb.maxZ()) {
                    return true;
                }
            }
            return false;
        }
    }

    static final class TileStarts {
        static final TileStarts EMPTY = new TileStarts(Collections.emptyList());
        final List<StartEntry> entries;

        private TileStarts(List<StartEntry> entries) {
            this.entries = entries;
        }

        boolean isEmpty() {
            return entries.isEmpty();
        }

        boolean intersectsBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            for (StartEntry e : entries) {
                if (e.intersectsAnyPiece(minX, minY, minZ, maxX, maxY, maxZ)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final StructureSpec[] PRE_STEP3_SPECS = {
            new StructureSpec(BuiltinStructures.TRAIL_RUINS, BuiltinStructureSets.TRAIL_RUINS, 6),
            new StructureSpec(BuiltinStructures.TRIAL_CHAMBERS, BuiltinStructureSets.TRIAL_CHAMBERS, 9)
    };

    /**
     * Structures {@link VanillaDecorationReplay} places before underground features: the buried ones whose
     * pieces reach cave floors and dungeon rooms (UNDERGROUND_STRUCTURES and STRONGHOLDS steps).
     */
    private static final StructureSpec[] REPLAY_SPECS = {
            new StructureSpec(BuiltinStructures.TRAIL_RUINS, BuiltinStructureSets.TRAIL_RUINS, 6),
            new StructureSpec(BuiltinStructures.MINESHAFT, BuiltinStructureSets.MINESHAFTS, 8),
            new StructureSpec(BuiltinStructures.TRIAL_CHAMBERS, BuiltinStructureSets.TRIAL_CHAMBERS, 9),
            new StructureSpec(BuiltinStructures.STRONGHOLD, BuiltinStructureSets.STRONGHOLDS, 10),
            new StructureSpec(BuiltinStructures.ANCIENT_CITY, BuiltinStructureSets.ANCIENT_CITIES, 9)
    };

    private static final StructureSpec[] POST_STEP3_SPECS = {
            new StructureSpec(BuiltinStructures.STRONGHOLD, BuiltinStructureSets.STRONGHOLDS, 10),
            new StructureSpec(BuiltinStructures.ANCIENT_CITY, BuiltinStructureSets.ANCIENT_CITIES, 9)
    };

    private static final class Engine {
        @SuppressWarnings("unused")
        final CloseableResourceManager resourceManager;
        final RegistryAccess.Frozen registryAccess;
        final StructureTemplateManager templateManager;
        final ChunkAccess dummyChunk;
        final List<CompiledSpec> preSpecs;
        final List<CompiledSpec> postSpecs;
        final List<CompiledSpec> replaySpecs;

        private Engine() {
            DirectoryValidator validator = new DirectoryValidator(p -> true);
            PackRepository packRepo = new PackRepository(
                    new ServerPacksSource(validator),
                    createProcessorCompatSource()
            );
            packRepo.reload();
            WorldDataConfiguration dataConfig = new WorldDataConfiguration(
                    new DataPackConfig(List.of("vanilla", "seedbase_ug_compat"), List.of()),
                    FeatureFlags.VANILLA_SET
            );
            WorldLoader.InitConfig initConfig = new WorldLoader.InitConfig(
                    new WorldLoader.PackConfig(packRepo, dataConfig, false, true),
                    Commands.CommandSelection.DEDICATED,
                    net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER
            );
            record RegBundle(CloseableResourceManager rm, RegistryAccess.Frozen ra, ReloadableServerResources dpr) {}
            RegBundle bundle = Util.blockUntilDone(exec -> WorldLoader.load(
                    initConfig,
                    ctx -> new WorldLoader.DataLoadOutput<>(Boolean.TRUE, ctx.datapackDimensions()),
                    (rm, dpr, regs, cookie) -> new RegBundle(rm, regs.compositeAccess(), dpr),
                    Util.backgroundExecutor(), exec
            )).join();

            // Bind static block/fluid tags only when running outside an active game session.
            try {
                Blocks.STONE.builtInRegistryHolder().is(BlockTags.FEATURES_CANNOT_REPLACE);
            } catch (IllegalStateException unbound) {
                bundle.dpr().updateComponentsAndStaticRegistryTags();
            }

            this.resourceManager = bundle.rm();
            this.registryAccess = bundle.ra();
            this.templateManager = createTemplateManager(bundle.rm(), bundle.ra());
            LevelHeightAccessor overworldHeight = new LevelHeightAccessor() {
                @Override public int getHeight() { return 384; }
                @Override public int getMinY() { return -64; }
            };
            this.dummyChunk = new ProtoChunk(
                    ChunkPos.ZERO, UpgradeData.EMPTY, overworldHeight,
                    PalettedContainerFactory.create(bundle.ra()), null
            ) {
                @Override
                public void markPosForPostProcessing(BlockPos pos) {}
            };
            prewarmTemplates(bundle.ra(), this.templateManager);
            this.preSpecs = compileSpecs(bundle.ra(), PRE_STEP3_SPECS, 0);
            this.postSpecs = compileSpecs(bundle.ra(), POST_STEP3_SPECS, PRE_STEP3_SPECS.length);
            this.replaySpecs = compileSpecs(bundle.ra(), REPLAY_SPECS, PRE_STEP3_SPECS.length + POST_STEP3_SPECS.length);
        }

        private static RepositorySource createProcessorCompatSource() {
            // Trail Ruins archaeology processor lists wrap solid-to-solid suspicious gravel swaps in
            // CappedProcessor, which queries WorldGenLevel.getLevel().getSeed(). Override those three
            // lists inside Engine's isolated registry to drop only the capped wrapper while keeping
            // all rule replacements (gravel/mud -> dirt/packed_mud), preserving exact solid/air geometry.
            String ruleOnly = "{\"processors\":[{\"processor_type\":\"minecraft:rule\",\"rules\":["
                    + "{\"input_predicate\":{\"block\":\"minecraft:gravel\",\"predicate_type\":\"minecraft:random_block_match\",\"probability\":0.2},"
                    + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},\"output_state\":\"minecraft:dirt\"},"
                    + "{\"input_predicate\":{\"block\":\"minecraft:gravel\",\"predicate_type\":\"minecraft:random_block_match\",\"probability\":0.1},"
                    + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},\"output_state\":\"minecraft:coarse_dirt\"},"
                    + "{\"input_predicate\":{\"block\":\"minecraft:mud_bricks\",\"predicate_type\":\"minecraft:random_block_match\",\"probability\":0.1},"
                    + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},\"output_state\":\"minecraft:packed_mud\"}"
                    + "]}]}";
            String empty = "{\"processors\":[]}";
            Map<Identifier, byte[]> overrides = Map.of(
                    Identifier.withDefaultNamespace("worldgen/processor_list/trail_ruins_houses_archaeology.json"),
                    ruleOnly.getBytes(StandardCharsets.UTF_8),
                    Identifier.withDefaultNamespace("worldgen/processor_list/trail_ruins_roads_archaeology.json"),
                    ruleOnly.getBytes(StandardCharsets.UTF_8),
                    Identifier.withDefaultNamespace("worldgen/processor_list/trail_ruins_tower_top_archaeology.json"),
                    empty.getBytes(StandardCharsets.UTF_8)
            );
            PackLocationInfo info = new PackLocationInfo(
                    "seedbase_ug_compat",
                    Component.literal("SeedBase Overlay Compat"),
                    PackSource.BUILT_IN,
                    Optional.empty()
            );
            PackResources packRes = new PackResources() {
                @Override
                public PackLocationInfo location() {
                    return info;
                }

                @Override
                public IoSupplier<InputStream> getRootResource(String... elements) {
                    return null;
                }

                @Override
                public <T> T getMetadataSection(MetadataSectionType<T> type) {
                    return null;
                }

                @Override
                public void close() {}

                @Override
                public IoSupplier<InputStream> getResource(PackType type, Identifier location) {
                    if (type != PackType.SERVER_DATA) return null;
                    byte[] bytes = overrides.get(location);
                    return bytes != null ? () -> new ByteArrayInputStream(bytes) : null;
                }

                @Override
                public void listResources(PackType type, String namespace, String path, ResourceOutput output) {
                    if (type != PackType.SERVER_DATA || !"minecraft".equals(namespace)) return;
                    String prefix = path.endsWith("/") ? path : path + "/";
                    for (var entry : overrides.entrySet()) {
                        if (entry.getKey().getPath().startsWith(prefix)) {
                            byte[] bytes = entry.getValue();
                            output.accept(entry.getKey(), () -> new ByteArrayInputStream(bytes));
                        }
                    }
                }

                @Override
                public Set<String> getNamespaces(PackType type) {
                    return type == PackType.SERVER_DATA ? Set.of("minecraft") : Set.of();
                }
            };
            Pack.ResourcesSupplier supplier = new Pack.ResourcesSupplier() {
                @Override
                public net.minecraft.server.packs.PackMetadataResources openMetadata(PackLocationInfo i) {
                    return packRes;
                }

                @Override
                public Stream<PackResources> openResources(PackLocationInfo i, Pack.Metadata md) {
                    return Stream.of(packRes);
                }
            };
            Pack.Metadata meta = new Pack.Metadata(
                    Component.empty(), PackCompatibility.COMPATIBLE, FeatureFlagSet.of(), List.of()
            );
            Pack pack = new Pack(info, supplier, meta, new PackSelectionConfig(true, Pack.Position.TOP, true));
            return consumer -> consumer.accept(pack);
        }

        private static void prewarmTemplates(RegistryAccess ra, StructureTemplateManager tm) {
            // Populate StructureTemplatePool max sizes and Palette caches on a single thread
            // so parallel tile scans read immutable template structures lock-free.
            RandomSource dummy = RandomSource.create(0L);
            ra.lookupOrThrow(Registries.TEMPLATE_POOL).listElements().forEach(holder -> {
                String path = holder.key().identifier().getPath();
                if (path.startsWith("trial_chambers")
                        || path.startsWith("trail_ruins")
                        || path.startsWith("ancient_city")) {
                    StructureTemplatePool pool = holder.value();
                    pool.getMaxSize(tm);
                    for (var pair : pool.getTemplates()) {
                        warmPoolElement(pair.getFirst(), tm, dummy);
                    }
                }
            });
        }

        private static void warmPoolElement(StructurePoolElement element, StructureTemplateManager tm, RandomSource rand) {
            if (element instanceof SinglePoolElement single) {
                single.getDataMarkers(tm, BlockPos.ZERO, Rotation.NONE, false);
                single.getShuffledJigsawBlocks(tm, BlockPos.ZERO, Rotation.NONE, rand);
            } else if (element instanceof ListPoolElement listElem) {
                for (StructurePoolElement child : listElem.getElements()) {
                    warmPoolElement(child, tm, rand);
                }
            }
        }

        private static StructureTemplateManager createTemplateManager(CloseableResourceManager rm, RegistryAccess ra) {
            try {
                Path tmp = Files.createTempDirectory("seedbase_ug_tpl_");
                try (var acc = LevelStorageSource.createDefault(tmp).createAccess("v")) {
                    return new StructureTemplateManager(
                            rm, acc, DataFixers.getDataFixer(), ra.lookupOrThrow(Registries.BLOCK)
                    );
                } finally {
                    try (var walk = Files.walk(tmp)) {
                        walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {}
                        });
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Failed to initialize StructureTemplateManager", e);
            }
        }

        private static List<CompiledSpec> compileSpecs(RegistryAccess ra, StructureSpec[] rawSpecs, int ordinalOffset) {
            Registry<Structure> structReg = ra.lookupOrThrow(Registries.STRUCTURE);
            Registry<StructureSet> setReg = ra.lookupOrThrow(Registries.STRUCTURE_SET);

            int[] stepCounts = new int[GenerationStep.Decoration.values().length];
            Map<ResourceKey<Structure>, Integer> idxInStep = new HashMap<>();
            structReg.listElements().forEach(ref -> {
                int stepOrd = ref.value().step().ordinal();
                idxInStep.put(ref.key(), stepCounts[stepOrd]++);
            });

            List<CompiledSpec> list = new ArrayList<>(rawSpecs.length);
            for (int i = 0; i < rawSpecs.length; i++) {
                StructureSpec raw = rawSpecs[i];
                Holder<Structure> holder = structReg.getOrThrow(raw.structureKey());
                Structure structure = holder.value();
                StructureSet set = setReg.getOrThrow(raw.setKey()).value();
                RandomSpreadStructurePlacement rsp = (set.placement() instanceof RandomSpreadStructurePlacement r) ? r : null;
                Set<ResourceKey<Biome>> validBiomes = new HashSet<>();
                structure.biomes().forEach(bh -> bh.unwrapKey().ifPresent(validBiomes::add));
                int stepOrd = structure.step().ordinal();
                int idx = idxInStep.getOrDefault(raw.structureKey(), 0);
                list.add(new CompiledSpec(ordinalOffset + i, holder, structure, rsp, validBiomes, stepOrd, idx, raw.searchRadiusChunks()));
            }
            // Keep execution sorted by (stepOrdinal, featureIndexInStep) matching applyBiomeDecoration.
            list.sort(Comparator.comparingInt((CompiledSpec s) -> s.stepOrdinal).thenComparingInt(s -> s.featureIndexInStep));
            return List.copyOf(list);
        }
    }

    private static volatile Engine cachedEngine;

    private static final Map<StartKey, Optional<StartEntry>> START_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<StartKey, Optional<StartEntry>> eldest) {
                    return size() > MAX_CACHED_STARTS;
                }
            }
    );

    private UndergroundStructureOverlay() {}

    static void clearCache() {
        START_CACHE.clear();
    }

    /** Frees the registries and templates; the next search loads them again. Starts belong to them, so they go too. */
    static void release() {
        synchronized (UndergroundStructureOverlay.class) {
            cachedEngine = null;
            START_CACHE.clear();
        }
    }

    /** Full vanilla worldgen registries (placed features, biomes, noise settings) loaded from the built-in datapack. */
    static RegistryAccess.Frozen engineRegistryAccess() {
        return getEngine().registryAccess;
    }

    /** Vanilla structure templates from the same built-in datapack. */
    static StructureTemplateManager engineTemplateManager() {
        return getEngine().templateManager;
    }

    private static Engine getEngine() {
        Engine e = cachedEngine;
        if (e == null) {
            synchronized (UndergroundStructureOverlay.class) {
                e = cachedEngine;
                if (e == null) {
                    e = new Engine();
                    cachedEngine = e;
                }
            }
        }
        return e;
    }

    static TileStarts findIntersectingStarts(
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            int tileOriginChunkX,
            int tileOriginChunkZ,
            int tileSizeChunks
    ) {
        Engine engine = getEngine();
        return findStarts(engine, engine.preSpecs, cctx, bctx, tileOriginChunkX, tileOriginChunkZ, tileSizeChunks);
    }

    static TileStarts findPostStep3Starts(
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            int tileOriginChunkX,
            int tileOriginChunkZ,
            int tileSizeChunks
    ) {
        Engine engine = getEngine();
        return findStarts(engine, engine.postSpecs, cctx, bctx, tileOriginChunkX, tileOriginChunkZ, tileSizeChunks);
    }

    /** Starts of {@link #REPLAY_SPECS} with a piece within one chunk of the given chunk. */
    static TileStarts findReplayStarts(
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            int chunkX,
            int chunkZ
    ) {
        Engine engine = getEngine();
        return findStarts(engine, engine.replaySpecs, cctx, bctx, chunkX, chunkZ, 1);
    }

    /**
     * Places, through vanilla piece code, every start in {@code starts} that belongs to decoration step
     * {@code stepOrdinal}, the way ChunkGenerator#applyBiomeDecoration does before that step's features.
     */
    static void placeStartsForStep(
            TileStarts starts,
            WorldGenLevel level,
            net.minecraft.world.level.chunk.ChunkGenerator generator,
            long decorationSeed,
            int stepOrdinal,
            int chunkX,
            int chunkZ
    ) {
        if (starts.isEmpty()) return;
        int cMinX = chunkX << 4;
        int cMinZ = chunkZ << 4;
        BoundingBox chunkBB = new BoundingBox(cMinX, -64, cMinZ, cMinX + 15, 319, cMinZ + 15);
        ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);
        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));
        int lastIdx = -1;
        for (StartEntry entry : starts.entries) {
            if (entry.spec.stepOrdinal != stepOrdinal) continue;
            if (!entry.intersectsAnyPiece(cMinX, -64, cMinZ, cMinX + 15, 319, cMinZ + 15)) continue;
            if (entry.spec.featureIndexInStep != lastIdx) {
                rand.setFeatureSeed(decorationSeed, entry.spec.featureIndexInStep, stepOrdinal);
                lastIdx = entry.spec.featureIndexInStep;
            }
            entry.start.placeInChunk(level, null, generator, rand, chunkBB, chunkPos);
        }
    }

    private static TileStarts findStarts(
            Engine engine,
            List<CompiledSpec> specs,
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            int tileOriginChunkX,
            int tileOriginChunkZ,
            int tileSizeChunks
    ) {
        // Pad by 1 chunk around the tile so structures overlapping only a dungeon's neighbor chunk
        // are still collected and applied consistently across tile/chunk boundaries.
        int padMinCx = tileOriginChunkX - 1;
        int padMinCz = tileOriginChunkZ - 1;
        int padMaxCx = tileOriginChunkX + tileSizeChunks;
        int padMaxCz = tileOriginChunkZ + tileSizeChunks;
        int padMinX = padMinCx << 4;
        int padMinZ = padMinCz << 4;
        int padMaxX = (padMaxCx << 4) + 15;
        int padMaxZ = (padMaxCz << 4) + 15;

        List<StartEntry> found = null;
        for (CompiledSpec spec : specs) {
            List<ChunkPos> candidateStarts = collectCandidateStarts(
                    cctx.seed, spec, padMinCx, padMinCz, padMaxCx, padMaxCz
            );
            for (ChunkPos startChunk : candidateStarts) {
                Optional<StartEntry> entryOpt = getOrGenerateStart(engine, cctx, bctx, spec, startChunk);
                if (entryOpt.isEmpty()) continue;
                StartEntry entry = entryOpt.get();
                BoundingBox tb = entry.totalBox;
                if (tb.maxX() >= padMinX && tb.minX() <= padMaxX
                        && tb.maxZ() >= padMinZ && tb.minZ() <= padMaxZ) {
                    if (found == null) found = new ArrayList<>(4);
                    found.add(entry);
                }
            }
        }
        return (found == null) ? TileStarts.EMPTY : new TileStarts(found);
    }

    static void applyChunkOverrides(
            TileStarts tileStarts,
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides,
            int chunkX,
            int chunkZ
    ) {
        if (tileStarts.isEmpty()) return;
        Engine engine = getEngine();
        int cMinX = chunkX << 4;
        int cMinZ = chunkZ << 4;
        BoundingBox chunkBB = new BoundingBox(cMinX, -64, cMinZ, cMinX + 15, 319, cMinZ + 15);
        ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);

        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));
        long decSeed = rand.setDecorationSeed(cctx.seed, cMinX, cMinZ);
        WorldGenLevel wgl = createWriteProxy(
                engine.registryAccess, engine.dummyChunk, cctx, bctx, biomeMgr, baseBlocks, overrides
        );

        int lastStep = -1;
        int lastIdx = -1;
        for (StartEntry entry : tileStarts.entries) {
            BoundingBox tb = entry.totalBox;
            if (tb.maxX() < cMinX || tb.minX() > cMinX + 15 || tb.maxZ() < cMinZ || tb.minZ() > cMinZ + 15) {
                continue;
            }
            if (!entry.intersectsAnyPiece(cMinX, -64, cMinZ, cMinX + 15, 319, cMinZ + 15)) {
                continue;
            }
            if (entry.spec.stepOrdinal != lastStep || entry.spec.featureIndexInStep != lastIdx) {
                rand.setFeatureSeed(decSeed, entry.spec.featureIndexInStep, entry.spec.stepOrdinal);
                lastStep = entry.spec.stepOrdinal;
                lastIdx = entry.spec.featureIndexInStep;
            }
            entry.start.placeInChunk(wgl, null, bctx.generator(), rand, chunkBB, chunkPos);
        }
    }

    private static List<ChunkPos> collectCandidateStarts(
            long seed, CompiledSpec spec, int minCx, int minCz, int maxCx, int maxCz
    ) {
        int rad = spec.searchRadiusChunks;
        RandomSpreadStructurePlacement rsp = spec.randomSpread;
        if (rsp == null) {
            if (!spec.holder.is(BuiltinStructures.STRONGHOLD)) {
                return Collections.emptyList();
            }
            List<ChunkPos> ringChunks = StrongholdLocator.getRingChunks(seed);
            List<ChunkPos> hits = null;
            for (ChunkPos sc : ringChunks) {
                if (sc.x() >= minCx - rad && sc.x() <= maxCx + rad
                        && sc.z() >= minCz - rad && sc.z() <= maxCz + rad) {
                    if (hits == null) hits = new ArrayList<>(2);
                    hits.add(sc);
                }
            }
            return hits == null ? Collections.emptyList() : hits;
        }
        int spacing = rsp.spacing();
        int minGx = Math.floorDiv(minCx - rad, spacing);
        int maxGx = Math.floorDiv(maxCx + rad, spacing);
        int minGz = Math.floorDiv(minCz - rad, spacing);
        int maxGz = Math.floorDiv(maxCz + rad, spacing);
        List<ChunkPos> hits = null;
        for (int gx = minGx; gx <= maxGx; gx++) {
            for (int gz = minGz; gz <= maxGz; gz++) {
                ChunkPos sc = rsp.getPotentialStructureChunk(seed, gx * spacing, gz * spacing);
                if (sc.x() >= minCx - rad && sc.x() <= maxCx + rad
                        && sc.z() >= minCz - rad && sc.z() <= maxCz + rad
                        && rsp.applyAdditionalChunkRestrictions(sc.x(), sc.z(), seed)) {
                    if (hits == null) hits = new ArrayList<>(2);
                    hits.add(sc);
                }
            }
        }
        return hits == null ? Collections.emptyList() : hits;
    }

    private static Optional<StartEntry> getOrGenerateStart(
            Engine engine,
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            CompiledSpec spec,
            ChunkPos startChunk
    ) {
        StartKey key = new StartKey(cctx.seed, spec.kindOrdinal, startChunk.x(), startChunk.z());
        Optional<StartEntry> cached = START_CACHE.get(key);
        if (cached != null) return cached;

        Predicate<Holder<Biome>> biomePred = h -> h.unwrapKey().map(spec.validBiomes::contains).orElse(false);
        StructureStart start;
        if (spec.randomSpread == null) {
            // Vanilla StrongholdStructure.generate resets static piece lists in StrongholdPieces.
            synchronized (StrongholdLocator.PIECE_GEN_LOCK) {
                start = spec.structure.generate(
                        spec.holder,
                        Level.OVERWORLD,
                        engine.registryAccess,
                        bctx.generator(),
                        bctx.generator().getBiomeSource(),
                        bctx.climate(),
                        bctx.randomState(),
                        engine.templateManager,
                        cctx.seed,
                        startChunk,
                        bctx.heightAcc(),
                        biomePred
                );
            }
        } else {
            start = spec.structure.generate(
                    spec.holder,
                    Level.OVERWORLD,
                    engine.registryAccess,
                    bctx.generator(),
                    bctx.generator().getBiomeSource(),
                    bctx.climate(),
                    bctx.randomState(),
                    engine.templateManager,
                    cctx.seed,
                    startChunk,
                    bctx.heightAcc(),
                    biomePred
            );
        }
        Optional<StartEntry> result = (start != null && !start.getPieces().isEmpty())
                ? Optional.of(new StartEntry(spec, startChunk, start))
                : Optional.empty();
        START_CACHE.put(key, result);
        return result;
    }

    private static WorldGenLevel createWriteProxy(
            RegistryAccess ra,
            ChunkAccess dummyChunk,
            CarvedTerrainHelper.CarvedContext cctx,
            ExactStructureHelper.BiomeContext bctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup baseBlocks,
            Map<Long, BlockState> overrides
    ) {
        RandomSource dummyRand = RandomSource.create(0L);
        return (WorldGenLevel) Proxy.newProxyInstance(
                WorldGenLevel.class.getClassLoader(),
                new Class<?>[]{WorldGenLevel.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setBlock": {
                            BlockPos pos = (BlockPos) args[0];
                            BlockState st = (BlockState) args[1];
                            overrides.put(BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ()), st);
                            return true;
                        }
                        case "removeBlock": {
                            BlockPos pos = (BlockPos) args[0];
                            overrides.put(BlockPos.asLong(pos.getX(), pos.getY(), pos.getZ()), Blocks.AIR.defaultBlockState());
                            return true;
                        }
                        case "getBlockState": {
                            BlockPos pos = (BlockPos) args[0];
                            return readState(baseBlocks, overrides, pos.getX(), pos.getY(), pos.getZ());
                        }
                        case "getFluidState": {
                            BlockPos pos = (BlockPos) args[0];
                            return readState(baseBlocks, overrides, pos.getX(), pos.getY(), pos.getZ()).getFluidState();
                        }
                        case "isEmptyBlock": {
                            BlockPos pos = (BlockPos) args[0];
                            return readState(baseBlocks, overrides, pos.getX(), pos.getY(), pos.getZ()).isAir();
                        }
                        case "isStateAtPosition": {
                            BlockPos pos = (BlockPos) args[0];
                            @SuppressWarnings("unchecked")
                            Predicate<BlockState> pred = (Predicate<BlockState>) args[1];
                            return pred.test(readState(baseBlocks, overrides, pos.getX(), pos.getY(), pos.getZ()));
                        }
                        case "isFluidAtPosition": {
                            BlockPos pos = (BlockPos) args[0];
                            @SuppressWarnings("unchecked")
                            Predicate<net.minecraft.world.level.material.FluidState> pred =
                                    (Predicate<net.minecraft.world.level.material.FluidState>) args[1];
                            return pred.test(readState(baseBlocks, overrides, pos.getX(), pos.getY(), pos.getZ()).getFluidState());
                        }
                        case "getBiome": {
                            BlockPos pos = (BlockPos) args[0];
                            return biomeMgr.getBiome(pos);
                        }
                        case "getNoiseBiome":
                        case "getUncachedNoiseBiome": {
                            int qx = (int) args[0], qy = (int) args[1], qz = (int) args[2];
                            return bctx.biomeResolver().getNoiseBiome(qx, qy, qz);
                        }
                        case "getHeight": {
                            if (args == null || args.length == 0) return 384;
                            Heightmap.Types hmType = (Heightmap.Types) args[0];
                            int hx, hz;
                            if (args[1] instanceof BlockPos bp) {
                                hx = bp.getX();
                                hz = bp.getZ();
                            } else {
                                hx = (int) args[1];
                                hz = (int) args[2];
                            }
                            return bctx.generator().getFirstFreeHeight(hx, hz, hmType, bctx.heightAcc(), bctx.randomState());
                        }
                        case "getMinY":
                            return -64;
                        case "getMaxY":
                            return 319;
                        case "getSeaLevel":
                            return 63;
                        case "getSeed":
                            return cctx.seed;
                        case "getRandom":
                            return dummyRand;
                        case "getBiomeManager":
                            return biomeMgr;
                        case "registryAccess":
                            return ra;
                        case "enabledFeatures":
                            return FeatureFlags.VANILLA_SET;
                        case "ensureCanWrite":
                        case "hasChunk":
                        case "hasChunkAt":
                        case "hasChunksAt":
                            return true;
                        case "isClientSide":
                            return false;
                        case "getChunk":
                            return dummyChunk;
                        case "getBlockEntity":
                        case "getLevel":
                            return null;
                        case "holderLookup":
                        case "lookupOrThrow": {
                            @SuppressWarnings({"rawtypes", "unchecked"})
                            ResourceKey key = (ResourceKey) args[0];
                            return lookupOrThrowUnchecked(ra, key);
                        }
                        case "lookup": {
                            @SuppressWarnings({"rawtypes", "unchecked"})
                            ResourceKey key = (ResourceKey) args[0];
                            return lookupUnchecked(ra, key);
                        }
                        default:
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
        );
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object lookupOrThrowUnchecked(RegistryAccess ra, ResourceKey key) {
        return ra.lookupOrThrow(key);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object lookupUnchecked(RegistryAccess ra, ResourceKey key) {
        return ra.lookup(key);
    }

    private static BlockState readState(
            CarvedTerrainHelper.BlockStateLookup baseBlocks, Map<Long, BlockState> overrides, int x, int y, int z
    ) {
        BlockState ov = overrides.get(BlockPos.asLong(x, y, z));
        return ov != null ? ov : baseBlocks.getBlock(x, y, z);
    }
}
