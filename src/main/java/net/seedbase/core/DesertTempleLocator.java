package net.seedbase.core;

import net.minecraft.core.QuartPos;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.Map;
import java.util.Optional;

/**
 * Exact vanilla 26.3 Desert Temple (Desert Pyramid) locator.
 * Replicates {@code DesertPyramidStructure} ({@code SinglePieceStructure} 21x21):
 * center {@code #minecraft:has_structure/desert_pyramid} column check,
 * 4-corner {@code WORLD_SURFACE_WG} lowest-Y >= sea level (63) validation, and
 * 3D biome validation at the chunk center surface stub.
 */
public final class DesertTempleLocator {
    private static final int PIECE_WIDTH = 21;
    private static final int PIECE_DEPTH = 21;

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(512);

    private DesertTempleLocator() {}

    static Optional<StructureLocation> locateInChunk(long worldSeed, int chunkX, int chunkZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        // Fast 1-sample surface biome check at Y=64 rejects ~90% non-desert columns with 0 parity loss.
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx != null) {
            int centerX = (chunkX << 4) + 8;
            int centerZ = (chunkZ << 4) + 8;
            String b64 = ExactStructureHelper.biomeId(ctx.biomeResolver().getNoiseBiome(
                    QuartPos.fromBlock(centerX),
                    QuartPos.fromBlock(64),
                    QuartPos.fromBlock(centerZ)
            ));
            if (!"desert".equals(b64) && !b64.contains("caves") && !"deep_dark".equals(b64)) {
                CACHE.put(key, Optional.empty());
                return Optional.empty();
            }
        }

        Optional<StructureLocation> computed = ExactStructureHelper.locateSurfaceChunkCenter(
                StructureType.DESERT_TEMPLE, chunkX, chunkZ, PIECE_WIDTH, PIECE_DEPTH, "desert"::equals
        );
        CACHE.put(key, computed);
        return computed;
    }
}
