package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Exact vanilla 26.4 Mineshaft locator replicating ChunkGenerator's multi-variant
 * StructureSet selection, real piece/height generation via MineshaftStructure,
 * 3D biome tag validation (excluding deep_dark / void / invalid caves), and
 * MINESHAFT_BLOCKING room checks.
 */
final class MineshaftLocator {
    private static final Set<String> NORMAL_BIOMES = Set.of(
            "bamboo_jungle", "beach", "birch_forest", "cherry_grove", "cold_ocean",
            "dappled_forest", "dark_forest", "deep_cold_ocean", "deep_frozen_ocean",
            "deep_lukewarm_ocean", "deep_ocean", "desert", "dripstone_caves",
            "flower_forest", "forest", "frozen_ocean", "frozen_peaks", "frozen_river",
            "grove", "ice_caves", "ice_spikes", "jagged_peaks", "jungle", "lukewarm_ocean",
            "lush_caves", "mangrove_swamp", "meadow", "mushroom_fields", "ocean",
            "old_growth_birch_forest", "old_growth_pine_taiga", "old_growth_spruce_taiga",
            "pale_garden", "plains", "river", "savanna", "savanna_plateau",
            "snowy_beach", "snowy_plains", "snowy_slopes", "snowy_taiga",
            "sparse_jungle", "stony_peaks", "stony_shore", "sulfur_caves",
            "sunflower_plains", "swamp", "taiga", "warm_ocean", "windswept_forest",
            "windswept_gravelly_hills", "windswept_hills", "windswept_savanna"
    );

    private static final Set<String> MESA_BIOMES = Set.of(
            "badlands", "eroded_badlands", "wooded_badlands"
    );

    private static final int MAX_CACHE_ENTRIES = 1024;
    private static final Map<MineshaftKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<MineshaftKey, Optional<StructureCalculator.StructureLocation>> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    static void clearCache() {
        CACHE.clear();
    }

    private record MineshaftKey(long seed, int chunkX, int chunkZ) {}

    record GeneratedMineshaft(boolean isMesa, List<StructurePiece> pieces) {}

    private MineshaftLocator() {}

    static void invalidateCache() {
        CACHE.clear();
    }

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, StructureSet mineshaftSet, int chunkX, int chunkZ
    ) {
        MineshaftKey key = new MineshaftKey(worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureCalculator.StructureLocation> computed = computeExactLocation(worldSeed, mineshaftSet, chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> computeExactLocation(
            long worldSeed, StructureSet mineshaftSet, int chunkX, int chunkZ
    ) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator = provider.getActiveGenerator();
        RandomState randomState = provider.getRandomState();
        if (generator == null || randomState == null) {
            return Optional.empty();
        }

        Climate.Sampler climate = randomState.createClimateSampler(SamplerContext.EMPTY_UNCACHED);
        GeneratedMineshaft generated = generatePieces(worldSeed, mineshaftSet, generator, randomState, climate, chunkX, chunkZ);
        if (generated == null) {
            return Optional.empty();
        }
        List<StructurePiece> pieces = generated.pieces();
        NoiseBiomeResolver biomeResolver = generator.getBiomeSource().createResolver(climate);

        // Prefer the nearest wooden corridor/crossing piece overlapping this chunk outside deep_dark
        // (MineShaftRoom itself is an empty dirt box without wooden planks/rails; keeping the point
        // inside (chunkX, chunkZ) preserves chunk-height invariance).
        int chunkMinX = chunkX << 4;
        int chunkMinZ = chunkZ << 4;
        int chunkMaxX = chunkMinX + 15;
        int chunkMaxZ = chunkMinZ + 15;
        BoundingBox roomBox = pieces.get(0).getBoundingBox();
        BlockPos roomCenter = roomBox.getCenter();

        StructurePiece bestPiece = null;
        int bestX = roomCenter.getX();
        int bestY = roomBox.minY() + 1;
        int bestZ = roomCenter.getZ();
        double bestDistSq = Double.POSITIVE_INFINITY;

        for (StructurePiece piece : pieces) {
            if ((piece instanceof MineshaftPieces.MineShaftRoom) && pieces.size() > 1) {
                continue;
            }
            BoundingBox pb = piece.getBoundingBox();
            int ix0 = Math.max(chunkMinX, pb.minX());
            int ix1 = Math.min(chunkMaxX, pb.maxX());
            int iz0 = Math.max(chunkMinZ, pb.minZ());
            int iz1 = Math.min(chunkMaxZ, pb.maxZ());
            if (ix0 > ix1 || iz0 > iz1) {
                continue;
            }

            int cx = (ix0 + ix1) >> 1;
            int cz = (iz0 + iz1) >> 1;
            double dx = cx - roomCenter.getX();
            double dz = cz - roomCenter.getZ();
            double distSq = dx * dx + dz * dz;
            if (distSq >= bestDistSq) {
                continue;
            }

            int cy = pb.minY();
            if (isDeepDarkAt(biomeResolver, cx, cy, cz)) {
                continue;
            }

            bestDistSq = distSq;
            bestPiece = piece;
            bestX = cx;
            bestY = cy;
            bestZ = cz;
        }

        if (bestPiece == null) {
            int rx = Math.max(chunkMinX, Math.min(chunkMaxX, roomCenter.getX()));
            int rz = Math.max(chunkMinZ, Math.min(chunkMaxZ, roomCenter.getZ()));
            int ry = roomBox.minY() + 1;
            if (isDeepDarkAt(biomeResolver, rx, ry, rz)) {
                return Optional.empty();
            }
            bestX = rx;
            bestY = ry;
            bestZ = rz;
        }

        return Optional.of(new StructureCalculator.StructureLocation(
                StructureType.MINESHAFT, bestX, bestY, bestZ, chunkX, chunkZ
        ));
    }

    static GeneratedMineshaft generatePieces(
            long worldSeed,
            StructureSet mineshaftSet,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            Climate.Sampler climate,
            int chunkX,
            int chunkZ
    ) {
        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(mineshaftSet.structures());
        int totalWeight = 0;
        for (var entry : pool) {
            totalWeight += entry.weight();
        }
        if (totalWeight <= 0) return null;

        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(-64, 384);
        ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);

        while (!pool.isEmpty()) {
            int roll = pickRand.nextInt(totalWeight);
            int chosenIdx = 0;
            for (var entry : pool) {
                roll -= entry.weight();
                if (roll < 0) break;
                chosenIdx++;
            }
            var chosen = pool.remove(chosenIdx);
            totalWeight -= chosen.weight();

            Structure structure = chosen.structure().value();
            String variant = chosen.structure().unwrapKey().map(k -> k.identifier().getPath()).orElse("mineshaft");
            boolean isMesa = variant.equals("mineshaft_mesa");
            Predicate<Holder<Biome>> validBiome = holder -> {
                String path = holder.unwrapKey().map(k -> k.identifier().getPath()).orElse("");
                return isMesa ? MESA_BIOMES.contains(path) : NORMAL_BIOMES.contains(path);
            };

            var ctx = new Structure.GenerationContext(
                    null,
                    generator,
                    generator.getBiomeSource(),
                    climate,
                    randomState,
                    null,
                    worldSeed,
                    chunkPos,
                    heightAcc,
                    validBiome
            );

            Optional<Structure.GenerationStub> stubOpt = structure.findValidGenerationPoint(ctx);
            if (stubOpt.isEmpty()) {
                continue;
            }

            List<StructurePiece> pieces = stubOpt.get().getPiecesBuilder().build().pieces();
            if (!pieces.isEmpty()) {
                return new GeneratedMineshaft(isMesa, pieces);
            }
        }
        return null;
    }

    private static boolean isDeepDarkAt(NoiseBiomeResolver resolver, int blockX, int blockY, int blockZ) {
        Holder<Biome> holder = resolver.getNoiseBiome(
                QuartPos.fromBlock(blockX), QuartPos.fromBlock(blockY), QuartPos.fromBlock(blockZ)
        );
        return holder.unwrapKey().map(k -> k.identifier().getPath().equals("deep_dark")).orElse(false);
    }
}
