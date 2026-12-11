package net.seedbase.core;

import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.validation.DirectoryValidator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

final class Vanilla264TestHarness {
    static final long LIVE_MC_264_SEED = -1957703069225567757L;

    record VanillaStartResult(ResourceKey<Structure> structureKey, Holder<Structure> holder, StructureStart start) {}

    private record StateCacheKey(long seed, StructureType.Dimension dim) {}

    private static volatile boolean initialized = false;
    private static CloseableResourceManager resourceManager;
    private static RegistryAccess.Frozen registryAccess;
    private static ReloadableServerResources serverResources;
    private static StructureTemplateManager templateManager;
    private static Path testCacheRoot;
    record DimWorldgen(
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ChunkGeneratorStructureState structureState
    ) {}

    private static final Map<StateCacheKey, DimWorldgen> WORLDGEN_CACHE = new HashMap<>();

    private Vanilla264TestHarness() {}

    static synchronized void ensureBootstrapped() {
        if (initialized) {
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        try {
            testCacheRoot = Files.createTempDirectory("seedbase_test_cache_");
            StructureDiskCache.setTestInstance(new StructureDiskCache(testCacheRoot));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTreeQuietly(testCacheRoot)));

            DirectoryValidator validator = new DirectoryValidator(p -> true);
            PackRepository packRepo = new PackRepository(new ServerPacksSource(validator));
            packRepo.reload();
            WorldDataConfiguration dataConfig = new WorldDataConfiguration(
                    new DataPackConfig(List.of("vanilla"), List.of()),
                    FeatureFlags.VANILLA_SET
            );
            WorldLoader.InitConfig initConfig = new WorldLoader.InitConfig(
                    new WorldLoader.PackConfig(packRepo, dataConfig, false, true),
                    Commands.CommandSelection.DEDICATED,
                    LevelBasedPermissionSet.OWNER
            );
            record Bundle(CloseableResourceManager rm, RegistryAccess.Frozen ra, ReloadableServerResources dpr) {}
            Bundle bundle = Util.blockUntilDone(exec -> WorldLoader.load(
                    initConfig,
                    ctx -> new WorldLoader.DataLoadOutput<>(Boolean.TRUE, ctx.datapackDimensions()),
                    (rm, dpr, regs, cookie) -> new Bundle(rm, regs.compositeAccess(), dpr),
                    Util.backgroundExecutor(),
                    exec
            )).join();

            try {
                Blocks.STONE.builtInRegistryHolder().is(BlockTags.FEATURES_CANNOT_REPLACE);
            } catch (IllegalStateException unbound) {
                bundle.dpr().updateComponentsAndStaticRegistryTags();
            }

            resourceManager = bundle.rm();
            registryAccess = bundle.ra();
            serverResources = bundle.dpr();

            Path tplDir = Files.createTempDirectory("seedbase_test_tpl_");
            try (var acc = LevelStorageSource.createDefault(tplDir).createAccess("v")) {
                templateManager = new StructureTemplateManager(
                        resourceManager, acc, DataFixers.getDataFixer(), registryAccess.lookupOrThrow(Registries.BLOCK)
                );
            } finally {
                deleteTreeQuietly(tplDir);
            }
            initialized = true;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to bootstrap Minecraft 26.4 test harness", e);
        }
    }

    static RegistryAccess.Frozen registryAccess() {
        ensureBootstrapped();
        return registryAccess;
    }

    static ReloadableServerResources serverResources() {
        ensureBootstrapped();
        return serverResources;
    }

    static StructureTemplateManager templateManager() {
        ensureBootstrapped();
        return templateManager;
    }

    static synchronized DimWorldgen worldgen(long seed, StructureType.Dimension dim) {
        ensureBootstrapped();
        StateCacheKey key = new StateCacheKey(seed, dim);
        DimWorldgen existing = WORLDGEN_CACHE.get(key);
        if (existing != null) {
            return existing;
        }
        var noiseGetter = registryAccess.lookupOrThrow(Registries.NOISE);
        var biomeGetter = registryAccess.lookupOrThrow(Registries.BIOME);
        var settingsLookup = registryAccess.lookupOrThrow(Registries.NOISE_SETTINGS);
        var presetLookup = registryAccess.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);

        BiomeSource source;
        Holder<NoiseGeneratorSettings> settingsHolder;
        if (dim == StructureType.Dimension.OVERWORLD) {
            source = MultiNoiseBiomeSource.createFromPreset(
                    presetLookup.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
            );
            settingsHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        } else if (dim == StructureType.Dimension.NETHER) {
            source = MultiNoiseBiomeSource.createFromPreset(
                    presetLookup.getOrThrow(MultiNoiseBiomeSourceParameterLists.NETHER)
            );
            settingsHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.NETHER);
        } else {
            source = TheEndBiomeSource.create(biomeGetter);
            settingsHolder = settingsLookup.getOrThrow(NoiseGeneratorSettings.END);
        }

        NoiseBasedChunkGenerator gen = new NoiseBasedChunkGenerator(source, settingsHolder);
        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
        RandomState rs = RandomState.createForGenerator(noiseGetter, seed, gen, heightAcc);
        ChunkGeneratorStructureState state = ChunkGeneratorStructureState.createForNormal(
                rs,
                seed,
                gen.getOrigin(rs),
                source,
                registryAccess.lookupOrThrow(Registries.STRUCTURE_SET)
        );
        state.ensureStructuresGenerated();
        DimWorldgen created = new DimWorldgen(gen, rs, state);
        WORLDGEN_CACHE.put(key, created);
        return created;
    }

    static List<ChunkPos> vanillaConcentricRingChunks(long seed, ResourceKey<StructureSet> setKey) {
        ChunkGeneratorStructureState state = worldgen(seed, StructureType.Dimension.OVERWORLD).structureState();
        StructureSet set = registryAccess.lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(setKey).value();
        ConcentricRingsStructurePlacement placement = (ConcentricRingsStructurePlacement) set.placement();
        return state.getRingPositionsFor(placement);
    }

    static Optional<VanillaStartResult> generateVanillaSetChunk(
            long seed,
            StructureType.Dimension dim,
            ResourceKey<StructureSet> setKey,
            int chunkX,
            int chunkZ
    ) {
        ensureBootstrapped();
        DimWorldgen wg = worldgen(seed, dim);
        ChunkGeneratorStructureState state = wg.structureState();
        NoiseBasedChunkGenerator gen = wg.generator();
        RandomState rs = wg.randomState();
        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
        Climate.Sampler climate = rs.createClimateSampler(SamplerContext.EMPTY_UNCACHED);

        Registry<StructureSet> setReg = registryAccess.lookupOrThrow(Registries.STRUCTURE_SET);
        StructureSet set = setReg.getOrThrow(setKey).value();
        StructurePlacement placement = set.placement();
        if (!placement.isStructureChunk(state, chunkX, chunkZ)) {
            return Optional.empty();
        }

        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(set.structures());
        if (pool.size() == 1) {
            return tryGenerateEntry(pool.getFirst().structure(), seed, dim, gen, rs, climate, heightAcc, chunkX, chunkZ);
        }

        int totalWeight = 0;
        for (StructureSet.StructureSelectionEntry e : pool) {
            totalWeight += e.weight();
        }
        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(seed, chunkX, chunkZ);

        while (!pool.isEmpty()) {
            int roll = pickRand.nextInt(totalWeight);
            int idx = 0;
            for (StructureSet.StructureSelectionEntry e : pool) {
                roll -= e.weight();
                if (roll < 0) {
                    break;
                }
                idx++;
            }
            StructureSet.StructureSelectionEntry chosen = pool.remove(idx);
            totalWeight -= chosen.weight();

            Optional<VanillaStartResult> res = tryGenerateEntry(
                    chosen.structure(), seed, dim, gen, rs, climate, heightAcc, chunkX, chunkZ
            );
            if (res.isPresent()) {
                return res;
            }
        }
        return Optional.empty();
    }

    private static Optional<VanillaStartResult> tryGenerateEntry(
            Holder<Structure> holder,
            long seed,
            StructureType.Dimension dim,
            NoiseBasedChunkGenerator gen,
            RandomState rs,
            Climate.Sampler climate,
            LevelHeightAccessor heightAcc,
            int chunkX,
            int chunkZ
    ) {
        ResourceKey<Structure> key = holder.unwrapKey().orElseThrow();
        Holder<Structure> fullHolder = registryAccess.lookupOrThrow(Registries.STRUCTURE).getOrThrow(key);
        Structure structure = fullHolder.value();
        HolderSet<Biome> allowedBiomes = structure.biomes();
        Predicate<Holder<Biome>> biomePred = allowedBiomes::contains;
        ResourceKey<Level> levelKey = switch (dim) {
            case OVERWORLD -> Level.OVERWORLD;
            case NETHER -> Level.NETHER;
            case END -> Level.END;
        };

        StructureStart start;
        synchronized (StrongholdLocator.PIECE_GEN_LOCK) {
            start = structure.generate(
                    fullHolder,
                    levelKey,
                    registryAccess,
                    gen,
                    gen.getBiomeSource(),
                    climate,
                    rs,
                    templateManager,
                    seed,
                    new ChunkPos(chunkX, chunkZ),
                    heightAcc,
                    biomePred
            );
        }
        if (start == null || start.getPieces().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new VanillaStartResult(key, fullHolder, start));
    }

    static void deleteTreeQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
