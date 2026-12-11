package net.seedbase.core;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.4 Pillager Outpost locator.
 * Enforces the 0.2 legacy_type_1 frequency check, 10-chunk Village exclusion zone,
 * Jigsaw base_plate rotation/center projection onto WORLD_SURFACE_WG, and exact
 * #minecraft:has_structure/pillager_outpost biome validation.
 */
public final class PillagerOutpostLocator {
    private static final int VILLAGE_EXCLUSION_CHUNKS = 10;

    private static final Set<String> VALID_OUTPOST_BIOMES = Set.of(
            "desert", "plains", "savanna", "snowy_plains", "taiga", "grove",
            "meadow", "frozen_peaks", "jagged_peaks", "stony_peaks", "snowy_slopes", "cherry_grove"
    );

    private static final JigsawStructureLocator.JigsawRule OUTPOST_RULE =
            new JigsawStructureLocator.JigsawRule(
                    "pillager_outpost/base_plates",
                    0,
                    true,
                    null,
                    VALID_OUTPOST_BIOMES::contains
            );

    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Map<OutpostKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruMap(MAX_CACHE_ENTRIES);

    private record OutpostKey(long seed, int chunkX, int chunkZ) {}

    private PillagerOutpostLocator() {}

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, StructureSet outpostSet, int chunkX, int chunkZ
    ) {
        OutpostKey key = new OutpostKey(worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureCalculator.StructureLocation> computed = compute(worldSeed, outpostSet, chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> compute(
            long worldSeed, StructureSet outpostSet, int chunkX, int chunkZ
    ) {
        if (!outpostSet.placement().applyAdditionalChunkRestrictions(chunkX, chunkZ, worldSeed)) {
            return Optional.empty();
        }
        if (isInsideVillageExclusionZone(worldSeed, chunkX, chunkZ)) {
            return Optional.empty();
        }

        return JigsawStructureLocator.locateStartPiece(
                worldSeed,
                outpostSet,
                chunkX,
                chunkZ,
                variant -> "pillager_outpost".equals(variant) ? OUTPOST_RULE : null
        ).map(match -> new StructureCalculator.StructureLocation(
                StructureType.PILLAGER_OUTPOST,
                match.blockX(), match.blockY(), match.blockZ(),
                chunkX, chunkZ
        ));
    }

    /**
     * Replicates ChunkGeneratorStructureState.hasStructureChunkInRange(villages, chunkX, chunkZ, 10)
     * in O(1) without requiring server tag-binding.
     */
    static boolean isInsideVillageExclusionZone(long worldSeed, int chunkX, int chunkZ) {
        var lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) return false;
        try {
            var setOpt = lookup.lookupOrThrow(Registries.STRUCTURE_SET).get(BuiltinStructureSets.VILLAGES);
            if (setOpt.isEmpty() || !(setOpt.get().value().placement() instanceof RandomSpreadStructurePlacement vRs)) {
                return false;
            }
            int spacing = vRs.spacing();
            int minRx = Math.floorDiv(chunkX - VILLAGE_EXCLUSION_CHUNKS, spacing);
            int maxRx = Math.floorDiv(chunkX + VILLAGE_EXCLUSION_CHUNKS, spacing);
            int minRz = Math.floorDiv(chunkZ - VILLAGE_EXCLUSION_CHUNKS, spacing);
            int maxRz = Math.floorDiv(chunkZ + VILLAGE_EXCLUSION_CHUNKS, spacing);

            for (int rx = minRx; rx <= maxRx; rx++) {
                for (int rz = minRz; rz <= maxRz; rz++) {
                    ChunkPos vc = vRs.getPotentialStructureChunk(worldSeed, rx * spacing, rz * spacing);
                    if (Math.abs(vc.x() - chunkX) <= VILLAGE_EXCLUSION_CHUNKS
                            && Math.abs(vc.z() - chunkZ) <= VILLAGE_EXCLUSION_CHUNKS
                            && vRs.applyAdditionalChunkRestrictions(vc.x(), vc.z(), worldSeed)) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {}
        return false;
    }
}
