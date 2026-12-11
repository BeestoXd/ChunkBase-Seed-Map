package net.seedbase.core;

import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.4 Woodland Mansion locator.
 * Replicates {@code WoodlandMansionStructure}: offset (7, 7) column biome pre-check,
 * {@code setLargeFeatureSeed} rotation, 5x5 corner {@code WORLD_SURFACE_WG} lowest-Y >= 60
 * validation, and 3D {@code #minecraft:has_structure/woodland_mansion} biome check.
 */
public final class WoodlandMansionLocator {
    private static final int START_OFFSET_IN_CHUNK = 7;
    private static final int MIN_MANSION_Y = 60;
    private static final Set<String> VALID_BIOMES = Set.of("dark_forest", "pale_garden");

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(512);

    private WoodlandMansionLocator() {}

    static Optional<StructureLocation> locateInChunk(long worldSeed, int chunkX, int chunkZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        Optional<StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureLocation> computed = compute(worldSeed, chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureLocation> compute(long worldSeed, int chunkX, int chunkZ) {
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx == null) {
            return Optional.empty();
        }

        int x = (chunkX << 4) + START_OFFSET_IN_CHUNK;
        int z = (chunkZ << 4) + START_OFFSET_IN_CHUNK;
        if (!ExactStructureHelper.couldBiomeExistInColumn(ctx, x, z, VALID_BIOMES::contains)) {
            return Optional.empty();
        }

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        Rotation rotation = Rotation.getRandom(rand);

        int dx = (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.CLOCKWISE_180) ? -5 : 5;
        int dz = (rotation == Rotation.CLOCKWISE_180 || rotation == Rotation.COUNTERCLOCKWISE_90) ? -5 : 5;
        int lowestY = ExactStructureHelper.getLowestOccupiedY(ctx, x, z, dx, dz, Heightmap.Types.WORLD_SURFACE_WG);
        if (lowestY < MIN_MANSION_Y) {
            return Optional.empty();
        }

        if (!ExactStructureHelper.isValidBiomeAt(ctx, x, lowestY, z, VALID_BIOMES::contains)) {
            return Optional.empty();
        }

        return Optional.of(new StructureLocation(StructureType.MANSION, x, lowestY, z, chunkX, chunkZ));
    }
}
