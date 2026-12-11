package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Exact vanilla 26.4 locator for outer {@code minecraft:end_gateway_return} features in {@code end_highlands}.
 */
final class EndGatewayLocator {
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(4096);
    private static volatile NoiseBasedChunkGenerator cachedGen = null;
    private static volatile int cachedReturnFeatureIdx = 0;

    private EndGatewayLocator() {}

    static List<StructureCalculator.StructureLocation> findInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        return findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, () -> false);
    }

    static List<StructureCalculator.StructureLocation> findInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            BooleanSupplier cancelled
    ) {
        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.getOrCreateEndContext(worldSeed);
        if (ctx == null) {
            return results;
        }

        int stepOrd = GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal();
        int featIdx = resolveReturnGatewayIndex(ctx.generator());
        BiomeManager biomeMgr = new BiomeManager(ctx.biomeResolver(), BiomeManager.obfuscateSeed(worldSeed));
        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            if (cancelled.getAsBoolean()) {
                return results;
            }
            long maxSecX = Math.abs((long) cx) + 1L;
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                long maxSecZ = Math.abs((long) cz) + 1L;
                // TheEndBiomeSource returns the_end inside radius 64 chunks, including 1-chunk Voronoi border.
                if (maxSecX * maxSecX + maxSecZ * maxSecZ <= 4096L) {
                    continue;
                }

                long decSeed = rand.setDecorationSeed(worldSeed, cx << 4, cz << 4);
                rand.setFeatureSeed(decSeed, featIdx, stepOrd);
                if (rand.nextFloat() >= 1.0f / 700.0f) {
                    continue;
                }

                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
                if (cached != null) {
                    cached.ifPresent(results::add);
                    continue;
                }

                int wx = (cx << 4) + rand.nextInt(16);
                int wz = (cz << 4) + rand.nextInt(16);
                int freeY = ctx.generator().getFirstFreeHeight(
                        wx, wz, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState()
                );

                Optional<StructureCalculator.StructureLocation> computed = Optional.empty();
                if (freeY > ctx.heightAcc().getMinY()) {
                    int wy = freeY + Mth.randomBetweenInclusive(rand, 3, 9);
                    String biomeId = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, wy, wz)));
                    if ("end_highlands".equals(biomeId)) {
                        computed = Optional.of(new StructureCalculator.StructureLocation(
                                StructureType.END_GATEWAY, wx, wy, wz, cx, cz
                        ));
                    }
                }
                CACHE.put(key, computed);
                computed.ifPresent(results::add);
            }
        }

        return results;
    }

    private static int resolveReturnGatewayIndex(NoiseBasedChunkGenerator generator) {
        if (cachedGen == generator) {
            return cachedReturnFeatureIdx;
        }
        int resolved = 0;
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup != null) {
            try {
                HolderGetter<PlacedFeature> pfGetter = lookup.lookupOrThrow(Registries.PLACED_FEATURE);
                PlacedFeature pf = pfGetter.getOrThrow(
                        ResourceKey.create(Registries.PLACED_FEATURE, Identifier.withDefaultNamespace("end_gateway_return"))
                ).value();
                List<Holder<Biome>> biomes = List.copyOf(generator.getBiomeSource().possibleBiomes());
                List<FeatureSorter.StepFeatureData> steps = FeatureSorter.buildFeaturesPerStep(
                        biomes, b -> b.value().getGenerationSettings().features(), true
                );
                int stepOrd = GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal();
                if (stepOrd < steps.size()) {
                    int idx = steps.get(stepOrd).indexMapping().applyAsInt(pf);
                    if (idx >= 0) {
                        resolved = idx;
                    }
                }
            } catch (Exception ignored) {}
        }
        cachedReturnFeatureIdx = resolved;
        cachedGen = generator;
        return resolved;
    }
}
