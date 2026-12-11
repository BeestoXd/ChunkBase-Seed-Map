package net.seedbase.core;

import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.4 Jungle Pyramid (Jungle Temple) locator.
 * Replicates {@code JungleTempleStructure} ({@code SinglePieceStructure} 12x15):
 * center {@code #minecraft:has_structure/jungle_temple} column check,
 * 4-corner {@code WORLD_SURFACE_WG} lowest-Y >= sea level (63) check, and
 * 3D biome validation at the chunk center surface stub.
 */
public final class JunglePyramidLocator {
    private static final int PIECE_WIDTH = 12;
    private static final int PIECE_DEPTH = 15;
    private static final Set<String> VALID_BIOMES = Set.of("jungle", "bamboo_jungle");

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(512);

    private JunglePyramidLocator() {}

    static Optional<StructureLocation> locateInChunk(long worldSeed, int chunkX, int chunkZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureLocation> computed = ExactStructureHelper.locateSurfaceChunkCenter(
                StructureType.JUNGLE_TEMPLE, chunkX, chunkZ, PIECE_WIDTH, PIECE_DEPTH, VALID_BIOMES::contains
        );
        CACHE.put(key, computed);
        return computed;
    }
}
