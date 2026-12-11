package net.seedbase.core;

import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutPiece;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.Map;
import java.util.Optional;

/**
 * Exact vanilla 26.4 Witch Hut (Swamp Hut) locator.
 * Replicates {@code SwampHutStructure}: validates chunk center
 * {@code #minecraft:has_structure/swamp_hut} via {@code onTopOfChunkCenter(WORLD_SURFACE_WG)}
 * and resolves the exact rotated {@code SwampHutPiece} roof center coordinates.
 */
public final class WitchHutLocator {
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(512);

    private WitchHutLocator() {}

    static Optional<StructureLocation> locateInChunk(long worldSeed, int chunkX, int chunkZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureLocation> centerCheck = ExactStructureHelper.locateSurfaceChunkCenter(
                StructureType.WITCH_HUT, chunkX, chunkZ, 0, 0, "swamp"::equals
        );
        if (centerCheck.isEmpty()) {
            CACHE.put(key, Optional.empty());
            return Optional.empty();
        }

        double[] roofXZ = getExactRoofCenterXZ(worldSeed, chunkX, chunkZ);
        int blockX = (int) Math.floor(roofXZ[0]);
        int blockZ = (int) Math.floor(roofXZ[1]);
        int roofTopY = estimateRoofTopY(worldSeed, chunkX, chunkZ, centerCheck.get().blockY());

        Optional<StructureLocation> computed = Optional.of(
                new StructureLocation(StructureType.WITCH_HUT, blockX, roofTopY, blockZ, chunkX, chunkZ)
        );
        CACHE.put(key, computed);
        return computed;
    }

    /**
     * Computes the exact world-space (X, Z) center of the 5x6 spruce planks roof
     * of a {@link SwampHutPiece} in {@code (chunkX, chunkZ)} for {@code worldSeed}.
     */
    public static double[] getExactRoofCenterXZ(long worldSeed, int chunkX, int chunkZ) {
        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        SwampHutPiece piece = new SwampHutPiece(rand, chunkX << 4, chunkZ << 4);
        BoundingBox box = piece.getBoundingBox();
        Direction orientation = piece.getOrientation();

        double cx;
        double cz;
        if (orientation == Direction.NORTH) {
            cx = box.minX() + 3.5;
            cz = box.minZ() + 4.0;
        } else if (orientation == Direction.SOUTH) {
            cx = box.minX() + 3.5;
            cz = box.minZ() + 5.0;
        } else if (orientation == Direction.WEST) {
            cx = box.minX() + 4.0;
            cz = box.minZ() + 3.5;
        } else {
            cx = box.minX() + 5.0;
            cz = box.minZ() + 3.5;
        }
        return new double[]{cx, cz};
    }

    private static int estimateRoofTopY(long worldSeed, int chunkX, int chunkZ, int fallbackSurfaceY) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx == null) {
            return fallbackSurfaceY + 4;
        }
        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        SwampHutPiece piece = new SwampHutPiece(rand, chunkX << 4, chunkZ << 4);
        BoundingBox box = piece.getBoundingBox();
        long sum = 0;
        int count = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                sum += ctx.generator().getFirstFreeHeight(
                        x, z, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, ctx.heightAcc(), ctx.randomState()
                );
                count++;
            }
        }
        if (count == 0) {
            return fallbackSurfaceY + 4;
        }
        return (int) (sum / count) + 6;
    }
}
