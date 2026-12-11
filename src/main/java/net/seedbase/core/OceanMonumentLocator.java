package net.seedbase.core;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.4 Ocean Monument locator.
 * Replicates {@code OceanMonumentStructure}: center {@code #minecraft:is_deep_ocean}
 * column and {@code OCEAN_FLOOR_WG} height validation plus the full 29-block radius
 * {@code #minecraft:required_ocean_monument_surrounding} biome check around offset (9, seaLevel, 9).
 */
public final class OceanMonumentLocator {
    private static final int SURROUNDING_OFFSET_IN_CHUNK = 9;
    private static final int BIOME_RANGE_CHECK = 29;
    // MonumentBuilding always spans [bx-29..bx+28, 39..61, bz-29..bz+28]; Y=61 sits right atop its crown.
    private static final int MONUMENT_TOP_Y = 61;

    private static final Set<String> DEEP_OCEAN_BIOMES = Set.of(
            "deep_frozen_ocean", "deep_cold_ocean", "deep_ocean", "deep_lukewarm_ocean"
    );

    private static final Set<String> SURROUNDING_BIOMES = Set.of(
            "deep_frozen_ocean", "deep_cold_ocean", "deep_ocean", "deep_lukewarm_ocean",
            "frozen_ocean", "ocean", "cold_ocean", "lukewarm_ocean", "warm_ocean",
            "river", "frozen_river"
    );

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(512);

    private OceanMonumentLocator() {}

    static Optional<StructureLocation> locateInChunk(long worldSeed, int chunkX, int chunkZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureLocation> computed = compute(chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureLocation> compute(int chunkX, int chunkZ) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx == null) {
            return Optional.empty();
        }

        int centerX = (chunkX << 4) + 8;
        int centerZ = (chunkZ << 4) + 8;
        if (!ExactStructureHelper.couldBiomeExistInColumn(ctx, centerX, centerZ, DEEP_OCEAN_BIOMES::contains)) {
            return Optional.empty();
        }

        int oceanFloorY = ExactStructureHelper.getOceanFloorOccupiedY(ctx, centerX, centerZ);
        if (!ExactStructureHelper.isValidBiomeAt(ctx, centerX, oceanFloorY, centerZ, DEEP_OCEAN_BIOMES::contains)) {
            return Optional.empty();
        }

        int checkX = (chunkX << 4) + SURROUNDING_OFFSET_IN_CHUNK;
        int checkZ = (chunkZ << 4) + SURROUNDING_OFFSET_IN_CHUNK;
        int seaLevel = ctx.generator().getSeaLevel();
        if (!hasValidSurroundingBiomes(ctx.biomeResolver(), checkX, seaLevel, checkZ)) {
            return Optional.empty();
        }

        return Optional.of(new StructureLocation(
                StructureType.MONUMENT, chunkX << 4, MONUMENT_TOP_Y, chunkZ << 4, chunkX, chunkZ
        ));
    }

    private static boolean hasValidSurroundingBiomes(NoiseBiomeResolver resolver, int checkX, int seaLevel, int checkZ) {
        int qx0 = QuartPos.fromBlock(checkX - BIOME_RANGE_CHECK);
        int qy0 = QuartPos.fromBlock(seaLevel - BIOME_RANGE_CHECK);
        int qz0 = QuartPos.fromBlock(checkZ - BIOME_RANGE_CHECK);
        int qx1 = QuartPos.fromBlock(checkX + BIOME_RANGE_CHECK);
        int qy1 = QuartPos.fromBlock(seaLevel + BIOME_RANGE_CHECK);
        int qz1 = QuartPos.fromBlock(checkZ + BIOME_RANGE_CHECK);

        // Sample the sea-level horizontal slice first so land/beach coasts fail fast.
        int qSea = Math.max(qy0, Math.min(qy1, QuartPos.fromBlock(seaLevel)));
        if (!isSliceValid(resolver, qx0, qx1, qz0, qz1, qSea)) {
            return false;
        }

        for (int qy = qy0; qy <= qy1; qy++) {
            if (qy == qSea) continue;
            if (!isSliceValid(resolver, qx0, qx1, qz0, qz1, qy)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSliceValid(NoiseBiomeResolver resolver, int qx0, int qx1, int qz0, int qz1, int qy) {
        for (int qz = qz0; qz <= qz1; qz++) {
            for (int qx = qx0; qx <= qx1; qx++) {
                String id = ExactStructureHelper.biomeId(resolver.getNoiseBiome(qx, qy, qz));
                if (!SURROUNDING_BIOMES.contains(id)) {
                    return false;
                }
            }
        }
        return true;
    }
}
