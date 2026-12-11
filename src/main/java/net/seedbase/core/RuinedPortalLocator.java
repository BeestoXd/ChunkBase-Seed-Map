package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece.VerticalPlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.io.InputStream;
import java.util.*;

/**
 * Exact vanilla Ruined Portal predictor matching Minecraft's multi-variant selection,
 * template bounding boxes, NoiseColumn height scan, and 3D biome validation.
 */
final class RuinedPortalLocator {
    private static final String[] PORTALS = {
            "ruined_portal/portal_1", "ruined_portal/portal_2", "ruined_portal/portal_3",
            "ruined_portal/portal_4", "ruined_portal/portal_5", "ruined_portal/portal_6",
            "ruined_portal/portal_7", "ruined_portal/portal_8", "ruined_portal/portal_9",
            "ruined_portal/portal_10"
    };
    private static final String[] GIANT_PORTALS = {
            "ruined_portal/giant_portal_1", "ruined_portal/giant_portal_2", "ruined_portal/giant_portal_3"
    };

    private static final Map<String, StructureTemplate> TEMPLATES = new HashMap<>();
    private static boolean templatesLoaded = false;

    private static final int MAX_CACHE_ENTRIES = 512;
    private static final Map<PortalKey, Optional<StructureCalculator.StructureLocation>> CACHE =
            ExactStructureHelper.createLruMap(MAX_CACHE_ENTRIES);

    private record PortalKey(StructureType.Dimension dimension, long seed, int chunkX, int chunkZ) {}

    private RuinedPortalLocator() {}

    static void clearCache() {
        CACHE.clear();
    }

    private static synchronized void ensureTemplatesLoaded() {
        if (templatesLoaded) return;
        var lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) return;

        try {
            HolderGetter<Block> blockGetter = lookup.lookupOrThrow(Registries.BLOCK);
            loadGroup(blockGetter, PORTALS);
            loadGroup(blockGetter, GIANT_PORTALS);
            templatesLoaded = !TEMPLATES.isEmpty();
        } catch (Throwable ignored) {}
    }

    private static void loadGroup(HolderGetter<Block> blockGetter, String[] names) {
        for (String name : names) {
            String path = "data/minecraft/structure/" + name + ".nbt";
            try (InputStream is = RuinedPortalLocator.class.getClassLoader().getResourceAsStream(path)) {
                if (is == null) continue;
                CompoundTag tag = NbtIo.readCompressed(is, NbtAccounter.unlimitedHeap());
                StructureTemplate tpl = StructureTemplate.load(blockGetter, tag);
                TEMPLATES.put(name, tpl);
            } catch (Throwable ignored) {}
        }
    }

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            long worldSeed, StructureSet ruinedSet, int chunkX, int chunkZ
    ) {
        return locateInChunk(StructureType.RUINED_PORTAL, worldSeed, ruinedSet, chunkX, chunkZ);
    }

    static Optional<StructureCalculator.StructureLocation> locateInChunk(
            StructureType targetType, long worldSeed, StructureSet ruinedSet, int chunkX, int chunkZ
    ) {
        StructureType.Dimension dim = targetType.getDimension();
        PortalKey key = new PortalKey(dim, worldSeed, chunkX, chunkZ);
        Optional<StructureCalculator.StructureLocation> cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }

        Optional<StructureCalculator.StructureLocation> computed = computeExactLocation(targetType, dim, worldSeed, ruinedSet, chunkX, chunkZ);
        CACHE.put(key, computed);
        return computed;
    }

    private static Optional<StructureCalculator.StructureLocation> computeExactLocation(
            StructureType targetType, StructureType.Dimension dimension, long worldSeed, StructureSet ruinedSet, int chunkX, int chunkZ
    ) {
        ensureTemplatesLoaded();
        BiomeMapProvider biomeProvider = BiomeMapProvider.getInstance();
        NoiseBasedChunkGenerator generator = biomeProvider.getActiveGenerator();
        RandomState randomState = biomeProvider.getRandomState();
        if (generator == null || randomState == null || TEMPLATES.isEmpty()) {
            int fallbackX = (chunkX << 4) + 8;
            int fallbackZ = (chunkZ << 4) + 8;
            return Optional.of(new StructureCalculator.StructureLocation(
                    targetType, fallbackX, biomeProvider.getHeight(fallbackX, fallbackZ), fallbackZ, chunkX, chunkZ
            ));
        }

        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(ruinedSet.structures());
        int totalWeight = 0;
        for (var entry : pool) {
            totalWeight += entry.weight();
        }
        if (totalWeight <= 0) return Optional.empty();

        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        LevelHeightAccessor heightAcc = LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth());
        BlockPos worldPos = new ChunkPos(chunkX, chunkZ).getWorldPosition();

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

            String variant = chosen.structure().unwrapKey().map(k -> k.identifier().getPath()).orElse("");
            boolean isNetherVariant = variant.equals("ruined_portal_nether");
            if (dimension == StructureType.Dimension.NETHER && !isNetherVariant) continue;
            if (dimension != StructureType.Dimension.NETHER && isNetherVariant) continue;

            Optional<StructureCalculator.StructureLocation> loc = tryVariant(
                    targetType, worldSeed, chunkX, chunkZ, worldPos, variant, biomeProvider, generator, randomState, heightAcc
            );
            if (loc.isPresent()) {
                return loc;
            }
        }

        return Optional.empty();
    }

    private static Optional<StructureCalculator.StructureLocation> tryVariant(
            StructureType targetType, long worldSeed, int chunkX, int chunkZ, BlockPos worldPos, String variant,
            BiomeMapProvider biomeProvider, NoiseBasedChunkGenerator generator,
            RandomState randomState, LevelHeightAccessor heightAcc
    ) {
        WorldgenRandom genRand = new WorldgenRandom(new LegacyRandomSource(0L));
        genRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        VerticalPlacement placement = pickVerticalPlacement(variant, genRand);
        boolean giant = genRand.nextFloat() < 0.05f;
        String tplName = giant
                ? GIANT_PORTALS[genRand.nextInt(GIANT_PORTALS.length)]
                : PORTALS[genRand.nextInt(PORTALS.length)];
        StructureTemplate tpl = TEMPLATES.get(tplName);
        if (tpl == null) return Optional.empty();

        Rotation rot = Util.getRandom(Rotation.values(), genRand);
        Mirror mir = genRand.nextFloat() < 0.5f ? Mirror.NONE : Mirror.FRONT_BACK;
        BlockPos pivot = new BlockPos(tpl.getSize().getX() / 2, 0, tpl.getSize().getZ() / 2);
        BoundingBox bb = tpl.getBoundingBox(worldPos, rot, pivot, mir);
        BlockPos center = bb.getCenter();

        int baseH = (placement == VerticalPlacement.ON_OCEAN_FLOOR)
                ? biomeProvider.getProceduralOceanFloorHeight(center.getX(), center.getZ()) - 1
                : biomeProvider.getProceduralSurfaceHeight(center.getX(), center.getZ()) - 1;

        int y = findSuitableY(genRand, placement, baseH, bb, generator, randomState, heightAcc);
        String stubBiome = biomeProvider.getCaveBiomeIdentifier(worldPos.getX(), QuartPos.fromBlock(y), worldPos.getZ());
        if (!isBiomeValidForVariant(variant, stubBiome)) {
            return Optional.empty();
        }

        return Optional.of(new StructureCalculator.StructureLocation(
                targetType, center.getX(), y, center.getZ(), chunkX, chunkZ
        ));
    }

    private static VerticalPlacement pickVerticalPlacement(String variant, RandomSource rand) {
        return switch (variant) {
            case "ruined_portal" -> (rand.nextFloat() < 0.5f) ? VerticalPlacement.UNDERGROUND : VerticalPlacement.ON_LAND_SURFACE;
            case "ruined_portal_mountain" -> (rand.nextFloat() < 0.5f) ? VerticalPlacement.IN_MOUNTAIN : VerticalPlacement.ON_LAND_SURFACE;
            case "ruined_portal_desert" -> VerticalPlacement.PARTLY_BURIED;
            case "ruined_portal_jungle" -> VerticalPlacement.ON_LAND_SURFACE;
            case "ruined_portal_nether" -> VerticalPlacement.IN_NETHER;
            default -> VerticalPlacement.ON_OCEAN_FLOOR;
        };
    }

    private static int findSuitableY(
            RandomSource rand, VerticalPlacement placement, int baseH, BoundingBox bb,
            NoiseBasedChunkGenerator generator, RandomState randomState, LevelHeightAccessor heightAcc
    ) {
        int minYBound = heightAcc.getMinY() + 15;
        int ySpan = bb.getYSpan();

        int startY;
        if (placement == VerticalPlacement.IN_NETHER) {
            if (rand.nextFloat() < 0.5f) {
                startY = Mth.randomBetweenInclusive(rand, 27, 29);
            } else {
                startY = Mth.randomBetweenInclusive(rand, 29, 100);
            }
        } else if (placement == VerticalPlacement.IN_MOUNTAIN) {
            int maxInt = baseH - ySpan;
            startY = (70 < maxInt) ? Mth.randomBetweenInclusive(rand, 70, maxInt) : maxInt;
        } else if (placement == VerticalPlacement.UNDERGROUND) {
            int maxInt = baseH - ySpan;
            startY = (minYBound < maxInt) ? Mth.randomBetweenInclusive(rand, minYBound, maxInt) : maxInt;
        } else if (placement == VerticalPlacement.PARTLY_BURIED) {
            startY = baseH - ySpan + Mth.randomBetweenInclusive(rand, 2, 8);
        } else {
            startY = baseH;
        }

        NoiseColumn c0 = generator.getBaseColumn(bb.minX(), bb.minZ(), heightAcc, randomState);
        NoiseColumn c1 = generator.getBaseColumn(bb.maxX(), bb.minZ(), heightAcc, randomState);
        NoiseColumn c2 = generator.getBaseColumn(bb.minX(), bb.maxZ(), heightAcc, randomState);
        NoiseColumn c3 = generator.getBaseColumn(bb.maxX(), bb.maxZ(), heightAcc, randomState);

        int y = startY;
        boolean needDry = (placement == VerticalPlacement.ON_OCEAN_FLOOR);
        while (y > minYBound) {
            int solid = 0;
            if (isCornerSolid(c0, y, needDry)) solid++;
            if (isCornerSolid(c1, y, needDry)) solid++;
            if (isCornerSolid(c2, y, needDry)) solid++;
            if (solid < 3 && isCornerSolid(c3, y, needDry)) solid++;
            if (solid >= 3) break;
            y--;
        }
        return y;
    }

    private static boolean isCornerSolid(NoiseColumn col, int y, boolean needDry) {
        return needDry ? col.isSolid(y) : !col.isEmpty(y);
    }

    private static boolean isBiomeValidForVariant(String variant, String biome) {
        if (biome == null) return false;
        return switch (variant) {
            case "ruined_portal_nether" -> biome.equals("nether_wastes") || biome.equals("soul_sand_valley")
                    || biome.equals("crimson_forest") || biome.equals("warped_forest") || biome.equals("basalt_deltas");
            case "ruined_portal_desert" -> biome.equals("desert");
            case "ruined_portal_jungle" -> biome.equals("jungle") || biome.equals("sparse_jungle") || biome.equals("bamboo_jungle");
            case "ruined_portal_swamp" -> biome.equals("swamp") || biome.equals("mangrove_swamp");
            case "ruined_portal_ocean" -> biome.contains("ocean");
            case "ruined_portal_mountain" -> biome.equals("badlands") || biome.equals("eroded_badlands") || biome.equals("wooded_badlands")
                    || biome.equals("windswept_hills") || biome.equals("windswept_forest") || biome.equals("windswept_gravelly_hills")
                    || biome.equals("savanna_plateau") || biome.equals("windswept_savanna") || biome.equals("stony_shore")
                    || biome.equals("meadow") || biome.equals("frozen_peaks") || biome.equals("jagged_peaks")
                    || biome.equals("stony_peaks") || biome.equals("snowy_slopes") || biome.equals("cherry_grove");
            case "ruined_portal" -> biome.equals("beach") || biome.equals("snowy_beach")
                    || biome.equals("river") || biome.equals("frozen_river")
                    || biome.equals("taiga") || biome.equals("snowy_taiga") || biome.equals("old_growth_pine_taiga") || biome.equals("old_growth_spruce_taiga")
                    || biome.equals("forest") || biome.equals("flower_forest") || biome.equals("birch_forest") || biome.equals("old_growth_birch_forest")
                    || biome.equals("dappled_forest") || biome.equals("dark_forest") || biome.equals("pale_garden") || biome.equals("grove")
                    || biome.equals("mushroom_fields") || biome.equals("ice_spikes")
                    || biome.equals("dripstone_caves") || biome.equals("lush_caves") || biome.equals("sulfur_caves") || biome.equals("ice_caves")
                    || biome.equals("savanna") || biome.equals("snowy_plains") || biome.equals("plains") || biome.equals("sunflower_plains");
            default -> false;
        };
    }
}
