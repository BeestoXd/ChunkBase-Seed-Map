package net.seedbase.core;

import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Exact vanilla 26.4 Jigsaw locators for Abandoned Camp, Trial Chambers, and Trail Ruins.
 */
final class VanillaJigsawLocators {
    private static final String CAMP_PREFIX = "abandoned_camp_";

    private static final Set<String> TRAIL_RUINS_BIOMES = Set.of(
            "taiga", "snowy_taiga", "old_growth_pine_taiga",
            "old_growth_spruce_taiga", "old_growth_birch_forest", "jungle"
    );

    private static final Set<String> TRIAL_CHAMBER_BIOMES = Set.of(
            "mushroom_fields", "deep_frozen_ocean", "frozen_ocean", "deep_cold_ocean",
            "cold_ocean", "deep_ocean", "ocean", "deep_lukewarm_ocean", "lukewarm_ocean",
            "warm_ocean", "stony_shore", "swamp", "mangrove_swamp", "snowy_slopes",
            "snowy_plains", "snowy_beach", "windswept_gravelly_hills", "grove",
            "windswept_hills", "snowy_taiga", "windswept_forest", "taiga", "plains",
            "meadow", "beach", "forest", "old_growth_spruce_taiga", "flower_forest",
            "birch_forest", "dark_forest", "pale_garden", "savanna_plateau", "savanna",
            "jungle", "badlands", "desert", "wooded_badlands", "jagged_peaks",
            "stony_peaks", "frozen_river", "river", "ice_spikes", "dappled_forest",
            "old_growth_pine_taiga", "sunflower_plains", "old_growth_birch_forest",
            "sparse_jungle", "bamboo_jungle", "eroded_badlands", "windswept_savanna",
            "cherry_grove", "frozen_peaks", "dripstone_caves", "lush_caves", "sulfur_caves",
            "ice_caves"
    );

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> CAMP_CACHE =
            ExactStructureHelper.createLruCache(512);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> TRIAL_CACHE =
            ExactStructureHelper.createLruCache(512);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> TRAIL_CACHE =
            ExactStructureHelper.createLruCache(512);

    private VanillaJigsawLocators() {}

    static Optional<StructureCalculator.StructureLocation> locateCamp(
            long worldSeed, StructureSet campSet, int chunkX, int chunkZ
    ) {
        return locateCached(CAMP_CACHE, StructureType.CAMP, worldSeed, campSet, chunkX, chunkZ, variant -> {
            if (!variant.startsWith(CAMP_PREFIX)) return null;
            String biome = variant.substring(CAMP_PREFIX.length());
            return new JigsawStructureLocator.JigsawRule(
                    "abandoned_camp/tent/" + biome, 0, true, null, biome::equals
            );
        });
    }

    static Optional<StructureCalculator.StructureLocation> locateTrialChamber(
            long worldSeed, StructureSet trialSet, int chunkX, int chunkZ
    ) {
        return locateCached(TRIAL_CACHE, StructureType.TRIAL_CHAMBER, worldSeed, trialSet, chunkX, chunkZ, variant ->
                "trial_chambers".equals(variant)
                        ? new JigsawStructureLocator.JigsawRule(
                                "trial_chambers/chamber/end", -40, -20, 10, false, null, TRIAL_CHAMBER_BIOMES::contains
                        )
                        : null
        );
    }

    static Optional<StructureCalculator.StructureLocation> locateTrailRuins(
            long worldSeed, StructureSet trailSet, int chunkX, int chunkZ
    ) {
        return locateCached(TRAIL_CACHE, StructureType.TRAIL_RUINS, worldSeed, trailSet, chunkX, chunkZ, variant ->
                "trail_ruins".equals(variant)
                        ? new JigsawStructureLocator.JigsawRule(
                                "trail_ruins/tower", -15, true, null, TRAIL_RUINS_BIOMES::contains
                        )
                        : null
        );
    }

    private static Optional<StructureCalculator.StructureLocation> locateCached(
            Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> cache,
            StructureType type,
            long worldSeed,
            StructureSet structureSet,
            int chunkX,
            int chunkZ,
            Function<String, JigsawStructureLocator.JigsawRule> ruleResolver
    ) {
        ExactStructureHelper.ChunkSeedKey key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = cache.get(key);
        if (cached != null) return cached;

        Optional<StructureCalculator.StructureLocation> computed = JigsawStructureLocator
                .locateStartPiece(worldSeed, structureSet, chunkX, chunkZ, ruleResolver)
                .map(m -> new StructureCalculator.StructureLocation(
                        type, m.blockX(), m.blockY(), m.blockZ(), chunkX, chunkZ
                ));
        cache.put(key, computed);
        return computed;
    }
}
