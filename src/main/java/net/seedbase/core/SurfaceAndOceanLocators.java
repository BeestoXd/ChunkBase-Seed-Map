package net.seedbase.core;

import net.minecraft.util.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Exact vanilla 26.4 locators for Shipwreck (standard & beached), Ocean Ruins (cold & warm), and Igloo.
 */
final class SurfaceAndOceanLocators {
    private static final Set<String> IGLOO_BIOMES = Set.of(
            "snowy_taiga", "snowy_plains", "snowy_slopes"
    );
    private static final Set<String> BEACH_BIOMES = Set.of(
            "beach", "snowy_beach"
    );
    private static final Set<String> OCEAN_COLD_BIOMES = Set.of(
            "frozen_ocean", "cold_ocean", "ocean",
            "deep_frozen_ocean", "deep_cold_ocean", "deep_ocean"
    );
    private static final Set<String> OCEAN_WARM_BIOMES = Set.of(
            "lukewarm_ocean", "warm_ocean", "deep_lukewarm_ocean"
    );
    private static final Set<String> ALL_OCEAN_BIOMES = Set.of(
            "frozen_ocean", "cold_ocean", "ocean",
            "deep_frozen_ocean", "deep_cold_ocean", "deep_ocean",
            "lukewarm_ocean", "warm_ocean", "deep_lukewarm_ocean"
    );

    private static final BlockPos SHIPWRECK_PIVOT = new BlockPos(4, 0, 15);
    private static final String[] SHIPWRECK_TEMPLATES_BEACHED = {
            "shipwreck/with_mast",
            "shipwreck/sideways_full",
            "shipwreck/sideways_fronthalf",
            "shipwreck/sideways_backhalf",
            "shipwreck/rightsideup_full",
            "shipwreck/rightsideup_fronthalf",
            "shipwreck/rightsideup_backhalf",
            "shipwreck/with_mast_degraded",
            "shipwreck/rightsideup_full_degraded",
            "shipwreck/rightsideup_fronthalf_degraded",
            "shipwreck/rightsideup_backhalf_degraded"
    };
    private static final String[] SHIPWRECK_TEMPLATES_OCEAN = {
            "shipwreck/with_mast",
            "shipwreck/upsidedown_full",
            "shipwreck/upsidedown_fronthalf",
            "shipwreck/upsidedown_backhalf",
            "shipwreck/sideways_full",
            "shipwreck/sideways_fronthalf",
            "shipwreck/sideways_backhalf",
            "shipwreck/rightsideup_full",
            "shipwreck/rightsideup_fronthalf",
            "shipwreck/rightsideup_backhalf",
            "shipwreck/with_mast_degraded",
            "shipwreck/upsidedown_full_degraded",
            "shipwreck/upsidedown_fronthalf_degraded",
            "shipwreck/upsidedown_backhalf_degraded",
            "shipwreck/sideways_full_degraded",
            "shipwreck/sideways_fronthalf_degraded",
            "shipwreck/sideways_backhalf_degraded",
            "shipwreck/rightsideup_full_degraded",
            "shipwreck/rightsideup_fronthalf_degraded",
            "shipwreck/rightsideup_backhalf_degraded"
    };
    private static final String[] OCEAN_RUIN_WARM_SMALL = {
            "underwater_ruin/warm_1", "underwater_ruin/warm_2", "underwater_ruin/warm_3", "underwater_ruin/warm_4",
            "underwater_ruin/warm_5", "underwater_ruin/warm_6", "underwater_ruin/warm_7", "underwater_ruin/warm_8"
    };
    private static final String[] OCEAN_RUIN_WARM_BIG = {
            "underwater_ruin/big_warm_4", "underwater_ruin/big_warm_5",
            "underwater_ruin/big_warm_6", "underwater_ruin/big_warm_7"
    };
    private static final String[] OCEAN_RUIN_COLD_SMALL = {
            "underwater_ruin/brick_1", "underwater_ruin/brick_2", "underwater_ruin/brick_3", "underwater_ruin/brick_4",
            "underwater_ruin/brick_5", "underwater_ruin/brick_6", "underwater_ruin/brick_7", "underwater_ruin/brick_8"
    };
    private static final String[] OCEAN_RUIN_COLD_BIG = {
            "underwater_ruin/big_brick_1", "underwater_ruin/big_brick_2",
            "underwater_ruin/big_brick_3", "underwater_ruin/big_brick_8"
    };

    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> IGLOO_CACHE =
            ExactStructureHelper.createLruCache(512);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> SHIPWRECK_CACHE =
            ExactStructureHelper.createLruCache(512);
    private static final Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> OCEAN_RUIN_CACHE =
            ExactStructureHelper.createLruCache(512);

    private SurfaceAndOceanLocators() {}

    public static final String IGLOO_WITH_BASEMENT = "Igloo (with basement)";
    public static final String IGLOO_WITHOUT_BASEMENT = "Igloo (without basement)";

    /** "Warm Ocean Ruin (large, cluster)", "Cold Ocean Ruin (small)" and so on. */
    public static String oceanRuinName(boolean warm, boolean large, boolean cluster) {
        return (warm ? "Warm" : "Cold") + " Ocean Ruin (" + (large ? "large" : "small") + (cluster ? ", cluster" : "") + ")";
    }

    static Optional<StructureCalculator.StructureLocation> locateIgloo(
            long worldSeed, int chunkX, int chunkZ
    ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        var cached = IGLOO_CACHE.get(key);
        if (cached != null) return cached;

        var centerCheck = ExactStructureHelper.locateSurfaceChunkCenter(
                StructureType.IGLOO, chunkX, chunkZ, 0, 0, IGLOO_BIOMES::contains
        );
        if (centerCheck.isEmpty()) {
            IGLOO_CACHE.put(key, Optional.empty());
            return Optional.empty();
        }

        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        StructureCalculator.StructureLocation fallback = centerCheck.get();
        StructureCalculator.StructureLocation loc = (ctx != null)
                ? computeIglooTopCenter(ctx, worldSeed, chunkX, chunkZ)
                : fallback;
        var computed = Optional.of(loc);
        IGLOO_CACHE.put(key, computed);
        return computed;
    }

    private static StructureCalculator.StructureLocation computeIglooTopCenter(
            ExactStructureHelper.BiomeContext ctx, long worldSeed, int chunkX, int chunkZ
    ) {
        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        Rotation rotation = Rotation.getRandom(rand);
        // IglooPieces#addPieces: the next roll decides the laboratory basement (#66).
        boolean basement = rand.nextDouble() < 0.5;
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;

        // Vanilla IglooPiece samples WORLD_SURFACE_WG at local (3,0,0) rotated around (3,5,5);
        // top snow cap (localY=4) is a 3x3 crown whose middle block sits at (rxOff, rzOff).
        int hxOff, hzOff, rxOff, rzOff;
        switch (rotation) {
            case CLOCKWISE_90 -> { hxOff = 8; hzOff = 5; rxOff = 4; rzOff = 5; }
            case CLOCKWISE_180 -> { hxOff = 3; hzOff = 10; rxOff = 3; rzOff = 6; }
            case COUNTERCLOCKWISE_90 -> { hxOff = -2; hzOff = 5; rxOff = 2; rzOff = 5; }
            default -> { hxOff = 3; hzOff = 0; rxOff = 3; rzOff = 4; }
        }
        int surfFreeY = ctx.generator().getFirstFreeHeight(
                baseX + hxOff, baseZ + hzOff, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState()
        );
        // IglooPiece embeds floor at surfFreeY - 1, putting localY=4 dome cap at surfFreeY + 3 (stand at + 4).
        return new StructureCalculator.StructureLocation(
                StructureType.IGLOO, baseX + rxOff, surfFreeY + 4, baseZ + rzOff, chunkX, chunkZ,
                basement ? IGLOO_WITH_BASEMENT : IGLOO_WITHOUT_BASEMENT
        );
    }

    static Optional<StructureCalculator.StructureLocation> locateShipwreck(
            long worldSeed, StructureSet shipwreckSet, int chunkX, int chunkZ
    ) {
        return locateWeightedOnTop(
                SHIPWRECK_CACHE, StructureType.SHIPWRECK, worldSeed, shipwreckSet, chunkX, chunkZ,
                variant -> switch (variant) {
                    case "shipwreck" -> new VariantSpec(false, ALL_OCEAN_BIOMES::contains);
                    case "shipwreck_beached" -> new VariantSpec(true, BEACH_BIOMES::contains);
                    default -> null;
                },
                (ctx, chosenStructure, variant, centerX, y, centerZ, isBeached) ->
                        computeShipwreckTopCenter(ctx, worldSeed, chunkX, chunkZ, isBeached, centerX, y, centerZ)
        );
    }

    static Optional<StructureCalculator.StructureLocation> locateOceanRuin(
            long worldSeed, StructureSet ruinSet, int chunkX, int chunkZ
    ) {
        return locateWeightedOnTop(
                OCEAN_RUIN_CACHE, StructureType.OCEAN_RUIN, worldSeed, ruinSet, chunkX, chunkZ,
                variant -> switch (variant) {
                    case "ocean_ruin_cold" -> new VariantSpec(false, OCEAN_COLD_BIOMES::contains);
                    case "ocean_ruin_warm" -> new VariantSpec(false, OCEAN_WARM_BIOMES::contains);
                    default -> null;
                },
                (ctx, chosenStructure, variant, centerX, y, centerZ, surfaceWg) ->
                        computeOceanRuinTopCenter(ctx, worldSeed, chunkX, chunkZ, chosenStructure, variant, centerX, y, centerZ)
        );
    }

    private record VariantSpec(boolean surfaceWg, Predicate<String> validBiome) {}

    @FunctionalInterface
    private interface LocationBuilder {
        StructureCalculator.StructureLocation build(
                ExactStructureHelper.BiomeContext ctx,
                Structure chosenStructure,
                String variant,
                int centerX,
                int y,
                int centerZ,
                boolean surfaceWg
        );
    }

    private static Optional<StructureCalculator.StructureLocation> locateWeightedOnTop(
            Map<ExactStructureHelper.ChunkSeedKey, Optional<StructureCalculator.StructureLocation>> cache,
            StructureType type,
            long worldSeed,
            StructureSet structureSet,
            int chunkX,
            int chunkZ,
            java.util.function.Function<String, VariantSpec> specResolver,
            LocationBuilder customBuilder
    ) {
        var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, chunkX, chunkZ);
        var cached = cache.get(key);
        if (cached != null) return cached;

        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        if (ctx == null) return Optional.empty();

        List<StructureSet.StructureSelectionEntry> pool = new ArrayList<>(structureSet.structures());
        int totalWeight = 0;
        for (var e : pool) totalWeight += e.weight();
        if (totalWeight <= 0) {
            cache.put(key, Optional.empty());
            return Optional.empty();
        }

        WorldgenRandom pickRand = new WorldgenRandom(new LegacyRandomSource(0L));
        pickRand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);

        int centerX = (chunkX << 4) + 8;
        int centerZ = (chunkZ << 4) + 8;

        Optional<StructureCalculator.StructureLocation> result = Optional.empty();
        while (!pool.isEmpty()) {
            int roll = pickRand.nextInt(totalWeight);
            int idx = 0;
            for (var e : pool) {
                roll -= e.weight();
                if (roll < 0) break;
                idx++;
            }
            var chosen = pool.remove(idx);
            totalWeight -= chosen.weight();

            String variant = chosen.structure().unwrapKey().map(k -> k.identifier().getPath()).orElse("");
            VariantSpec spec = specResolver.apply(variant);
            if (spec == null) continue;

            if (!ExactStructureHelper.couldBiomeExistInColumn(ctx, centerX, centerZ, spec.validBiome())) {
                continue;
            }
            int y = spec.surfaceWg()
                    ? ctx.generator().getFirstOccupiedHeight(centerX, centerZ, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState())
                    : ExactStructureHelper.getOceanFloorOccupiedY(ctx, centerX, centerZ);
            if (ExactStructureHelper.isValidBiomeAt(ctx, centerX, y, centerZ, spec.validBiome())) {
                StructureCalculator.StructureLocation loc = (customBuilder != null)
                        ? customBuilder.build(ctx, chosen.structure().value(), variant, centerX, y, centerZ, spec.surfaceWg())
                        : new StructureCalculator.StructureLocation(type, centerX, y, centerZ, chunkX, chunkZ);
                result = Optional.of(loc);
                break;
            }
        }

        cache.put(key, result);
        return result;
    }

    private static StructureCalculator.StructureLocation computeShipwreckTopCenter(
            ExactStructureHelper.BiomeContext ctx,
            long worldSeed,
            int chunkX,
            int chunkZ,
            boolean isBeached,
            int fallbackX,
            int fallbackY,
            int fallbackZ
    ) {
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) {
            return new StructureCalculator.StructureLocation(StructureType.SHIPWRECK, fallbackX, fallbackY, fallbackZ, chunkX, chunkZ);
        }
        HolderGetter<Block> blockLookup = lookup.lookupOrThrow(Registries.BLOCK);

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        Rotation rotation = Rotation.getRandom(rand);
        String templatePath = Util.getRandom(isBeached ? SHIPWRECK_TEMPLATES_BEACHED : SHIPWRECK_TEMPLATES_OCEAN, rand);
        StructureTemplate template = JigsawStructureLocator.loadTemplate(blockLookup, Identifier.withDefaultNamespace(templatePath));
        if (template == null) {
            return new StructureCalculator.StructureLocation(StructureType.SHIPWRECK, fallbackX, fallbackY, fallbackZ, chunkX, chunkZ);
        }

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE)
                .setRotationPivot(SHIPWRECK_PIVOT);
        Vec3i size = template.getSize();
        int originX = chunkX << 4;
        int originZ = chunkZ << 4;

        int baseY;
        if (size.getX() > 32 || size.getY() > 32) {
            BoundingBox rotBb = template.getBoundingBox(settings, new BlockPos(originX, 90, originZ));
            if (isBeached) {
                int lowestY = ExactStructureHelper.getLowestOccupiedY(
                        ctx, rotBb.minX(), rotBb.minZ(), rotBb.getXSpan(), rotBb.getZSpan(), Heightmap.Types.WORLD_SURFACE_WG
                );
                baseY = lowestY - size.getY() / 2 - rand.nextInt(3);
            } else {
                baseY = getCornerMeanOccupiedY(ctx, rotBb.minX(), rotBb.minZ(), rotBb.getXSpan(), rotBb.getZSpan());
            }
        } else {
            var gen = ctx.generator();
            var rs = ctx.randomState();
            var ha = ctx.heightAcc();
            int count = size.getX() * size.getZ();
            if (count <= 0) {
                baseY = isBeached
                        ? gen.getFirstFreeHeight(originX, originZ, Heightmap.Types.WORLD_SURFACE_WG, ha, rs)
                        : ExactStructureHelper.getOceanFloorOccupiedY(ctx, originX, originZ) + 1;
            } else if (isBeached) {
                ExactStructureHelper.TerrainPatch patch = ExactStructureHelper.sampleTerrainPatch(
                        ctx, originX, originZ, originX + size.getX() - 1, originZ + size.getZ() - 1
                );
                int minH = Integer.MAX_VALUE;
                for (int dx = 0; dx < size.getX(); dx++) {
                    for (int dz = 0; dz < size.getZ(); dz++) {
                        int h = patch.surfaceOccupiedY(originX + dx, originZ + dz) + 1;
                        if (h < minH) minH = h;
                    }
                }
                // Decoration subtracts 0..2 via WorldgenRandom#nextInt(3); keeping offset 0 ensures the pin stays atop the hull.
                baseY = minH - size.getY() / 2;
            } else {
                ExactStructureHelper.TerrainPatch patch = ExactStructureHelper.sampleTerrainPatch(
                        ctx, originX, originZ, originX + size.getX() - 1, originZ + size.getZ() - 1
                );
                long sumH = 0;
                for (int dx = 0; dx < size.getX(); dx++) {
                    for (int dz = 0; dz < size.getZ(); dz++) {
                        sumH += patch.oceanFloorOccupiedY(originX + dx, originZ + dz) + 1;
                    }
                }
                baseY = (int) (sumH / count);
            }
        }

        BoundingBox finalBb = template.getBoundingBox(settings, new BlockPos(originX, baseY, originZ));
        BlockPos center = finalBb.getCenter();
        return new StructureCalculator.StructureLocation(
                StructureType.SHIPWRECK, center.getX(), finalBb.maxY(), center.getZ(), chunkX, chunkZ
        );
    }

    private static StructureCalculator.StructureLocation computeOceanRuinTopCenter(
            ExactStructureHelper.BiomeContext ctx,
            long worldSeed,
            int chunkX,
            int chunkZ,
            Structure chosenStructure,
            String variant,
            int fallbackX,
            int fallbackY,
            int fallbackZ
    ) {
        HolderLookup.Provider lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (lookup == null) {
            return new StructureCalculator.StructureLocation(StructureType.OCEAN_RUIN, fallbackX, fallbackY, fallbackZ, chunkX, chunkZ);
        }
        HolderGetter<Block> blockLookup = lookup.lookupOrThrow(Registries.BLOCK);

        boolean isWarm;
        float largeProb;
        float clusterProb;
        if (chosenStructure instanceof OceanRuinStructure ors) {
            isWarm = ors.biomeTemp == OceanRuinStructure.Type.WARM;
            largeProb = ors.largeProbability;
            clusterProb = ors.clusterProbability;
        } else {
            isWarm = "ocean_ruin_warm".equals(variant);
            largeProb = 0.3f;
            clusterProb = 0.9f;
        }

        WorldgenRandom rand = new WorldgenRandom(new LegacyRandomSource(0L));
        rand.setLargeFeatureSeed(worldSeed, chunkX, chunkZ);
        Rotation rotation = Rotation.getRandom(rand);
        boolean isLarge = rand.nextFloat() <= largeProb;
        String[] templates = isWarm
                ? (isLarge ? OCEAN_RUIN_WARM_BIG : OCEAN_RUIN_WARM_SMALL)
                : (isLarge ? OCEAN_RUIN_COLD_BIG : OCEAN_RUIN_COLD_SMALL);
        String templatePath = templates[rand.nextInt(templates.length)];
        // OceanRuinPieces#addPieces: a large ruin then rolls for the cluster of small ruins around it (#66).
        boolean cluster = isLarge && rand.nextFloat() <= clusterProb;
        String name = oceanRuinName(isWarm, isLarge, cluster);

        StructureTemplate template = JigsawStructureLocator.loadTemplate(blockLookup, Identifier.withDefaultNamespace(templatePath));
        if (template == null) {
            return new StructureCalculator.StructureLocation(StructureType.OCEAN_RUIN, fallbackX, fallbackY, fallbackZ, chunkX, chunkZ);
        }

        int originX = chunkX << 4;
        int originZ = chunkZ << 4;
        Vec3i size = template.getSize();
        BlockPos footprintEnd = StructureTemplate.transform(
                new BlockPos(Math.max(0, size.getX() - 1), 0, Math.max(0, size.getZ() - 1)),
                Mirror.NONE, rotation, BlockPos.ZERO
        );
        // The footprint rectangle always contains the origin column used for startY.
        ExactStructureHelper.TerrainPatch patch = ExactStructureHelper.sampleTerrainPatch(
                ctx,
                originX + Math.min(0, footprintEnd.getX()), originZ + Math.min(0, footprintEnd.getZ()),
                originX + Math.max(0, footprintEnd.getX()), originZ + Math.max(0, footprintEnd.getZ())
        );
        int startY = patch.oceanFloorOccupiedY(originX, originZ) + 1;

        BlockPos pos1 = new BlockPos(originX, startY, originZ);
        BlockPos pos2 = footprintEnd.offset(pos1);

        int baseY = startY;
        int minFloor = 512;
        int refFloor = startY - 1;
        int deepCount = 0;
        int minFloorBound = ctx.heightAcc().getMinY() + 1;
        int minX = Math.min(pos1.getX(), pos2.getX());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                int floorY = patch.oceanFloorOccupiedY(bx, bz);
                int clampedY = Math.min(refFloor, Math.max(minFloorBound, floorY));
                if (clampedY < minFloor) minFloor = clampedY;
                if (clampedY < refFloor - 2) deepCount++;
            }
        }
        int spanX = Math.abs(pos1.getX() - pos2.getX());
        if (refFloor - minFloor > 2 && deepCount > spanX - 2) {
            baseY = minFloor + 1;
        }

        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(rotation)
                .setMirror(Mirror.NONE);
        BoundingBox finalBb = template.getBoundingBox(settings, new BlockPos(originX, baseY, originZ));
        BlockPos center = finalBb.getCenter();
        return new StructureCalculator.StructureLocation(
                StructureType.OCEAN_RUIN, center.getX(), finalBb.maxY(), center.getZ(), chunkX, chunkZ, name
        );
    }

    private static int getCornerMeanOccupiedY(
            ExactStructureHelper.BiomeContext ctx, int minX, int minZ, int dx, int dz
    ) {
        var gen = ctx.generator();
        var ha = ctx.heightAcc();
        var rs = ctx.randomState();
        int sum = gen.getFirstOccupiedHeight(minX, minZ, Heightmap.Types.WORLD_SURFACE_WG, ha, rs)
                + gen.getFirstOccupiedHeight(minX, minZ + dz, Heightmap.Types.WORLD_SURFACE_WG, ha, rs)
                + gen.getFirstOccupiedHeight(minX + dx, minZ, Heightmap.Types.WORLD_SURFACE_WG, ha, rs)
                + gen.getFirstOccupiedHeight(minX + dx, minZ + dz, Heightmap.Types.WORLD_SURFACE_WG, ha, rs);
        return sum / 4;
    }
}
