package net.seedbase.core;

import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Exact vanilla 26.3 Buried Treasure locator.
 * Replicates {@code buried_treasures} ({@code spacing=1, separation=0},
 * {@code legacy_type_2} arbitrary-salt {@code 10387320} {@code frequency=0.01f},
 * {@code locate_offset=[9, 0, 9]}) and {@code BuriedTreasureStructure}
 * ({@code onTopOfChunkCenter(OCEAN_FLOOR_WG)} with {@code #minecraft:has_structure/buried_treasure}
 * = {@code #minecraft:is_beach} validation).
 */
public final class BuriedTreasureLocator {
    private static final int LEGACY_FREQUENCY_SALT = 10387320;
    private static final float FREQUENCY = 0.01f;
    private static final int CHEST_OFFSET = 9;
    private static final Set<String> VALID_BIOMES = Set.of("beach", "snowy_beach");

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureLocation>> CACHE =
            ExactStructureHelper.createLruCache(1024);

    private BuriedTreasureLocator() {}

    public static List<StructureLocation> findInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        List<StructureLocation> results = new ArrayList<>();
        if (worldSeed == 0L) {
            return results;
        }

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        ExactStructureHelper.BiomeContext ctx = null;

        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                rand.setLargeFeatureWithSalt(worldSeed, cx, cz, LEGACY_FREQUENCY_SALT);
                if (rand.nextFloat() >= FREQUENCY) {
                    continue;
                }

                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                Optional<StructureLocation> cached = CACHE.get(key);
                if (cached != null) {
                    cached.ifPresent(results::add);
                    continue;
                }

                if (ctx == null) {
                    ctx = ExactStructureHelper.createBiomeContext();
                    if (ctx == null) {
                        return results;
                    }
                }

                Optional<StructureLocation> computed = computePassedFrequency(ctx, cx, cz);
                CACHE.put(key, computed);
                computed.ifPresent(results::add);
            }
        }
        return results;
    }

    private static Optional<StructureLocation> computePassedFrequency(
            ExactStructureHelper.BiomeContext ctx, int chunkX, int chunkZ
    ) {
        int centerX = (chunkX << 4) + 8;
        int centerZ = (chunkZ << 4) + 8;
        if (!ExactStructureHelper.couldBiomeExistInColumn(ctx, centerX, centerZ, VALID_BIOMES::contains)) {
            return Optional.empty();
        }

        int oceanFloorY = ExactStructureHelper.getOceanFloorOccupiedY(ctx, centerX, centerZ);
        if (!ExactStructureHelper.isValidBiomeAt(ctx, centerX, oceanFloorY, centerZ, VALID_BIOMES::contains)) {
            return Optional.empty();
        }

        int chestX = (chunkX << 4) + CHEST_OFFSET;
        int chestZ = (chunkZ << 4) + CHEST_OFFSET;
        int chestY = computeChestY(ctx, chestX, chestZ);
        return Optional.of(new StructureLocation(StructureType.BURIED_TREASURE, chestX, chestY, chestZ, chunkX, chunkZ));
    }

    private static int computeChestY(ExactStructureHelper.BiomeContext ctx, int x, int z) {
        var rs = ctx.randomState();
        var gen = ctx.generator();
        var height = ctx.heightAcc();
        int minY = height.getMinY();
        int maxY = height.getMaxY();

        double surfNoise = rs.getOrCreateNoise(net.minecraft.world.level.levelgen.Noises.SURFACE).get(x, 0.0, z);
        double randJitter = gen.generatorSettings().value().getRandomSource()
                .newInstance(rs.seed()).forkPositional().at(x, 0, z).nextDouble();
        int surfaceDepth = (int) (surfNoise * 2.75 + 3.0 + randJitter * 0.25);

        float rawPrelim = rs.samplersWithContext(net.minecraft.world.level.levelgen.densityfunction.SamplerContext.EMPTY_UNCACHED)
                .sampleValue(rs.surfaceSystem().preliminarySurfaceFunction(), x, 0, z);
        int prelimY = net.minecraft.util.Mth.floor(rawPrelim) + surfaceDepth - 8;

        net.minecraft.world.level.NoiseColumn col = gen.getBaseColumn(x, z, height, rs);
        int wgSurf = gen.getBaseHeight(x, z, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, height, rs);
        int topStart = Math.min(maxY - 1, Math.max(minY, wgSurf + 1));

        int stoneDepthAbove = 0;
        int waterHeight = Integer.MIN_VALUE;
        for (int y = topStart; y >= minY; y--) {
            net.minecraft.world.level.block.state.BlockState b = col.getBlock(y);
            if (b.isAir()) {
                stoneDepthAbove = 0;
                waterHeight = Integer.MIN_VALUE;
            } else if (!b.getFluidState().isEmpty()) {
                if (waterHeight == Integer.MIN_VALUE) {
                    waterHeight = y + 1;
                }
            } else {
                stoneDepthAbove++;
                boolean abovePrelim = y >= prelimY;
                boolean notUnderDeepWater = waterHeight == Integer.MIN_VALUE
                        || (y + stoneDepthAbove >= waterHeight - 6 - surfaceDepth);
                boolean onCeiling = (y - 1 >= minY)
                        && (col.getBlock(y - 1).isAir() || !col.getBlock(y - 1).getFluidState().isEmpty());
                if (abovePrelim && notUnderDeepWater && stoneDepthAbove <= 1 + surfaceDepth) {
                    if (onCeiling) {
                        return Math.max(minY, y + 1);
                    }
                } else if (!(abovePrelim && stoneDepthAbove == 1 && !onCeiling)) {
                    return Math.max(minY, y + 1);
                }
            }
        }
        return minY;
    }
}
