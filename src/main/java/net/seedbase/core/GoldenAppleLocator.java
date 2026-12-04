package net.seedbase.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/**
 * Exact vanilla 26.3 Enchanted Golden Apple chest predictor for deterministic Overworld
 * loot sources: Simple Dungeons ({@code simple_dungeon}) and Desert Temples ({@code desert_pyramid}).
 */
final class GoldenAppleLocator {
    private static final int[] DUNGEON_WEIGHTS = {20, 15, 2, 2, 15, 15, 20, 10, 15, 15, 5, 10};
    private static final int DUNGEON_TOTAL_WEIGHT = 144;

    private static final int[] PYRAMID_WEIGHTS = {5, 15, 15, 15, 25, 25, 25, 20, 15, 15, 10, 5, 20, 20, 2, 15};
    private static final int[] PYRAMID_COUNT_MIN = {1, 1, 2, 1, 4, 1, 3, 1, 0, 0, 0, 0, 0, 0, 0, 0};
    private static final int[] PYRAMID_COUNT_MAX = {3, 5, 7, 3, 6, 3, 7, 5, 0, 0, 0, 0, 0, 0, 0, 0};
    private static final int PYRAMID_TOTAL_WEIGHT = 247;

    private static final Direction[] CHEST_DIRS = {
            Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST
    };

    private static volatile HolderLookup.Provider cachedLookup = null;
    private static volatile int cachedPyramidStructIdx = 0;
    private static volatile List<Holder<Enchantment>> cachedRandomLootEnchants = List.of();

    private record PyramidCellKey(long seed, int rx, int rz) {}

    // Cache only RNG-passing Desert Temple cells (~9% of grid); cleared automatically on seed switch.
    private static final Map<PyramidCellKey, List<StructureLocation>> DESERT_APPLE_CELL_CACHE =
            ExactStructureHelper.createLruMap(16384);

    private GoldenAppleLocator() {}

    static List<StructureLocation> findInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ
    ) {
        return findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, true, () -> false);
    }

    static List<StructureLocation> findInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, boolean includeDungeons
    ) {
        return findInRegion(worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ, includeDungeons, () -> false);
    }

    static List<StructureLocation> findInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            boolean includeDungeons,
            BooleanSupplier cancelled
    ) {
        List<StructureLocation> results = new ArrayList<>();
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        HolderLookup.Provider lookup = provider.getRegistryLookup();
        ensureMetadata(lookup);
        List<Holder<Enchantment>> enchants = cachedRandomLootEnchants;

        // 1. Simple Dungeon chests (100% deterministic from MonsterRoomFeature RNG + carve/density checks)
        if (includeDungeons) {
            List<DungeonLocator.DungeonChest> dungeonChests = DungeonLocator.findDungeonChestsInRegion(
                    worldSeed, minChunkX, minChunkZ, maxChunkX, maxChunkZ
            );
            for (DungeonLocator.DungeonChest chest : dungeonChests) {
                if (hasSimpleDungeonEnchantedApple(chest.lootSeed(), enchants)) {
                    results.add(new StructureLocation(
                            StructureType.GOLDEN_APPLE,
                            chest.blockX(), chest.blockY(), chest.blockZ(),
                            chest.chunkX(), chest.chunkZ(),
                            "Golden Apple (Dungeon)"
                    ));
                }
            }
        }

        // 2. Desert Temple chests (RNG chest loot checked before biome/heightmap evaluation)
        if (lookup != null) {
            try {
                var setOpt = lookup.lookupOrThrow(Registries.STRUCTURE_SET).get(BuiltinStructureSets.DESERT_PYRAMIDS);
                if (setOpt.isPresent() && setOpt.get().value().placement() instanceof RandomSpreadStructurePlacement rs) {
                    int spacing = rs.spacing();
                    // Pad region search by 1 chunk because the 21x21 pyramid can cross chunk boundaries
                    int minRx = Math.floorDiv(minChunkX - 1, spacing);
                    int maxRx = Math.floorDiv(maxChunkX + 1, spacing);
                    int minRz = Math.floorDiv(minChunkZ - 1, spacing);
                    int maxRz = Math.floorDiv(maxChunkZ + 1, spacing);

                    int rzSpan = maxRz - minRz + 1;
                    long cellCount = (long) (maxRx - minRx + 1) * (long) rzSpan;
                    if (cellCount <= 64L || cellCount > Integer.MAX_VALUE) {
                        WorldgenRandom pieceRand = new WorldgenRandom(new LegacyRandomSource(0L));
                        WorldgenRandom decorRand = new WorldgenRandom(new XoroshiroRandomSource(0L));
                        for (int rx = minRx; rx <= maxRx; rx++) {
                            if (cancelled.getAsBoolean()) break;
                            for (int rz = minRz; rz <= maxRz; rz++) {
                                evaluateDesertPyramidCell(
                                        worldSeed, rs, spacing, rx, rz,
                                        minChunkX, minChunkZ, maxChunkX, maxChunkZ,
                                        pieceRand, decorRand, enchants, results
                                );
                            }
                        }
                    } else {
                        ExactStructureHelper.createBiomeContext();
                        List<StructureLocation> parallelFound = IntStream.range(0, (int) cellCount)
                                .parallel()
                                .mapToObj(idx -> {
                                    if (cancelled.getAsBoolean()) {
                                        return List.<StructureLocation>of();
                                    }
                                    int rx = minRx + (idx / rzSpan);
                                    int rz = minRz + (idx % rzSpan);
                                    List<StructureLocation> localOut = new ArrayList<>(2);
                                    WorldgenRandom pieceRand = new WorldgenRandom(new LegacyRandomSource(0L));
                                    WorldgenRandom decorRand = new WorldgenRandom(new XoroshiroRandomSource(0L));
                                    evaluateDesertPyramidCell(
                                            worldSeed, rs, spacing, rx, rz,
                                            minChunkX, minChunkZ, maxChunkX, maxChunkZ,
                                            pieceRand, decorRand, enchants, localOut
                                    );
                                    return localOut;
                                })
                                .flatMap(List::stream)
                                .toList();
                        results.addAll(parallelFound);
                    }
                }
            } catch (Exception ignored) {}
        }

        return results;
    }

    private static void evaluateDesertPyramidCell(
            long worldSeed,
            RandomSpreadStructurePlacement rs,
            int spacing,
            int rx,
            int rz,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            WorldgenRandom pieceRand,
            WorldgenRandom decorRand,
            List<Holder<Enchantment>> enchants,
            List<StructureLocation> out
    ) {
        ChunkPos startChunk = rs.getPotentialStructureChunk(worldSeed, rx * spacing, rz * spacing);
        int startChunkX = startChunk.x();
        int startChunkZ = startChunk.z();
        if (startChunkX < minChunkX - 1 || startChunkX > maxChunkX + 1
                || startChunkZ < minChunkZ - 1 || startChunkZ > maxChunkZ + 1) {
            return;
        }
        if (!rs.applyAdditionalChunkRestrictions(startChunkX, startChunkZ, worldSeed)) {
            return;
        }

        pieceRand.setLargeFeatureSeed(worldSeed, startChunkX, startChunkZ);
        Direction orientation = Direction.Plane.HORIZONTAL.getRandomDirection(pieceRand);
        int minX = startChunkX << 4;
        int minZ = startChunkZ << 4;
        int maxX = minX + 20;
        int maxZ = minZ + 20;

        int[] chestX = new int[4];
        int[] chestZ = new int[4];
        int[] chestCx = new int[4];
        int[] chestCz = new int[4];

        for (int i = 0; i < 4; i++) {
            Direction d = CHEST_DIRS[i];
            int lx = 10 + d.getStepX() * 2;
            int lz = 10 + d.getStepZ() * 2;
            int wx = getPieceWorldX(orientation, minX, maxX, lx, lz);
            int wz = getPieceWorldZ(orientation, minZ, maxZ, lx, lz);
            chestX[i] = wx;
            chestZ[i] = wz;
            chestCx[i] = wx >> 4;
            chestCz[i] = wz >> 4;
        }

        int stepOrd = GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal();
        int structIdx = cachedPyramidStructIdx;
        int hitMask = 0;
        int[] hitYJitter = new int[4];

        for (int i = 0; i < 4; i++) {
            int cx = chestCx[i];
            int cz = chestCz[i];
            boolean seen = false;
            for (int prev = 0; prev < i; prev++) {
                if (chestCx[prev] == cx && chestCz[prev] == cz) {
                    seen = true;
                    break;
                }
            }
            if (seen) continue;

            long decSeed = decorRand.setDecorationSeed(worldSeed, cx << 4, cz << 4);
            decorRand.setFeatureSeed(decSeed, structIdx, stepOrd);
            int yJitter = decorRand.nextInt(3);

            for (int j = i; j < 4; j++) {
                if (chestCx[j] == cx && chestCz[j] == cz) {
                    long lootSeed = decorRand.nextLong();
                    if (hasDesertPyramidEnchantedApple(lootSeed, enchants)) {
                        hitMask |= (1 << j);
                        hitYJitter[j] = yJitter;
                    }
                }
            }
        }

        if (hitMask == 0) {
            return;
        }

        PyramidCellKey cellKey = new PyramidCellKey(worldSeed, rx, rz);
        List<StructureLocation> cellLocs = DESERT_APPLE_CELL_CACHE.get(cellKey);
        if (cellLocs == null) {
            Optional<StructureLocation> pyramidOpt = DesertTempleLocator.locateInChunk(worldSeed, startChunkX, startChunkZ);
            if (pyramidOpt.isEmpty()) {
                cellLocs = List.of();
            } else {
                int minSurfaceY = computePyramidMinSurfaceY(worldSeed, pyramidOpt.get().blockY(), minX, minZ, maxX, maxZ);
                List<StructureLocation> built = new ArrayList<>(2);
                for (int j = 0; j < 4; j++) {
                    if ((hitMask & (1 << j)) != 0) {
                        int chestY = Math.max(-52, minSurfaceY - hitYJitter[j] - 11);
                        built.add(new StructureLocation(
                                StructureType.GOLDEN_APPLE,
                                chestX[j], chestY, chestZ[j],
                                chestCx[j], chestCz[j],
                                "Golden Apple (Desert Temple)"
                        ));
                    }
                }
                cellLocs = Collections.unmodifiableList(built);
            }
            DESERT_APPLE_CELL_CACHE.putIfAbsent(cellKey, cellLocs);
        }

        for (int i = 0; i < cellLocs.size(); i++) {
            StructureLocation loc = cellLocs.get(i);
            if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                    && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                out.add(loc);
            }
        }
    }

    private static int computePyramidMinSurfaceY(long worldSeed, int fallbackY, int minX, int minZ, int maxX, int maxZ) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        RandomState rs = provider.getRandomState();
        NoiseBasedChunkGenerator gen = provider.getActiveGenerator();
        HolderLookup.Provider lookup = provider.getRegistryLookup();
        if (rs == null || gen == null) {
            return fallbackY;
        }
        CarvedTerrainHelper.CarvedContext cctx = CarvedTerrainHelper.getOrCreateContext(worldSeed, rs, gen, lookup);
        int worldMinY = cctx.ngs.noiseSettings().minY();
        int worldMaxY = worldMinY + cctx.ngs.noiseSettings().height() - 1;
        int loY = Math.max(worldMinY, 48);
        int hiY = Math.min(worldMaxY, Math.max(fallbackY + 48, 128));
        if (hiY <= loY) {
            return fallbackY;
        }
        int hSpan = hiY - loY + 1;

        DensitySampler df = cctx.acquireFinalDensitySampler();
        DensityBufferPool pool = cctx.acquireBufferPool();
        SamplerContext sctx = SamplerContext.builder().useBufferArena(pool).enableCaches().build();
        DensityVolume vol = new DensityVolume(21, hSpan, 21, minX, loY, minZ);
        ExactStructureHelper.BiomeContext ctx = ExactStructureHelper.createBiomeContext();
        int minSurfaceY = Integer.MAX_VALUE;
        try (ScopedDensityBuffer buf = sctx.acquireBuffer(vol)) {
            df.sampleVolume(sctx, buf, vol);
            for (int x = 0; x < 21; x++) {
                for (int z = 0; z < 21; z++) {
                    int colFree = Integer.MAX_VALUE;
                    if (buf.get(vol.indexUnchecked(x, hSpan - 1, z)) <= 0.0f) {
                        for (int ly = hSpan - 2; ly >= 0; ly--) {
                            if (buf.get(vol.indexUnchecked(x, ly, z)) > 0.0f) {
                                colFree = loY + ly + 1;
                                break;
                            }
                        }
                    }
                    if (colFree == Integer.MAX_VALUE && ctx != null) {
                        colFree = gen.getFirstFreeHeight(
                                minX + x, minZ + z,
                                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,
                                ctx.heightAcc(), rs
                        );
                    }
                    if (colFree < minSurfaceY) {
                        minSurfaceY = colFree;
                    }
                }
            }
        } finally {
            cctx.releaseBufferPool(pool);
        }
        return (minSurfaceY == Integer.MAX_VALUE) ? fallbackY : minSurfaceY;
    }

    static boolean hasSimpleDungeonEnchantedApple(long lootSeed, List<Holder<Enchantment>> enchants) {
        RandomSource rand = RandomSource.create(lootSeed);
        int rolls = Mth.nextInt(rand, 1, 3);
        for (int i = 0; i < rolls; i++) {
            int roll = rand.nextInt(DUNGEON_TOTAL_WEIGHT);
            int chosen = pickWeightedEntry(DUNGEON_WEIGHTS, roll);
            if (chosen == 2) {
                return true; // minecraft:enchanted_golden_apple
            } else if (chosen == 0) {
                Mth.nextInt(rand, 1, 5); // leather set_count
            } else if (chosen == 11) {
                consumeEnchantRandomly(rand, enchants); // book enchant_randomly
            }
        }
        return false;
    }

    static boolean hasDesertPyramidEnchantedApple(long lootSeed, List<Holder<Enchantment>> enchants) {
        RandomSource rand = RandomSource.create(lootSeed);
        int rolls = Mth.nextInt(rand, 2, 4);
        for (int i = 0; i < rolls; i++) {
            int roll = rand.nextInt(PYRAMID_TOTAL_WEIGHT);
            int chosen = pickWeightedEntry(PYRAMID_WEIGHTS, roll);
            if (chosen == 14) {
                return true; // minecraft:enchanted_golden_apple
            } else if (PYRAMID_COUNT_MAX[chosen] > 0) {
                Mth.nextInt(rand, PYRAMID_COUNT_MIN[chosen], PYRAMID_COUNT_MAX[chosen]);
            } else if (chosen == 12) {
                consumeEnchantRandomly(rand, enchants); // book enchant_randomly
            }
        }
        return false;
    }

    private static int pickWeightedEntry(int[] weights, int roll) {
        int rem = roll;
        for (int i = 0; i < weights.length; i++) {
            rem -= weights[i];
            if (rem < 0) {
                return i;
            }
        }
        return weights.length - 1;
    }

    private static void consumeEnchantRandomly(RandomSource rand, List<Holder<Enchantment>> enchants) {
        if (enchants.isEmpty()) return;
        Optional<Holder<Enchantment>> picked = Util.getRandomSafe(enchants, rand);
        picked.ifPresent(holder -> {
            Enchantment e = holder.value();
            Mth.nextInt(rand, e.getMinLevel(), e.getMaxLevel());
        });
    }

    private static int getPieceWorldX(Direction orientation, int minX, int maxX, int lx, int lz) {
        return switch (orientation) {
            case NORTH, SOUTH -> minX + lx;
            case WEST -> maxX - lz;
            case EAST -> minX + lz;
            default -> lx;
        };
    }

    private static int getPieceWorldZ(Direction orientation, int minZ, int maxZ, int lx, int lz) {
        return switch (orientation) {
            case NORTH -> maxZ - lz;
            case SOUTH -> minZ + lz;
            case WEST, EAST -> minZ + lx;
            default -> lz;
        };
    }

    private static synchronized void ensureMetadata(HolderLookup.Provider lookup) {
        if (lookup == null || lookup == cachedLookup) return;
        try {
            var structLookup = lookup.lookupOrThrow(Registries.STRUCTURE);
            Structure pyramid = structLookup.getOrThrow(BuiltinStructures.DESERT_PYRAMID).value();
            int idx = 0;
            // Match server RegistryDataLoader order (sorted by Identifier) for ChunkGenerator.applyBiomeDecoration
            List<Holder.Reference<Structure>> sorted = new ArrayList<>(structLookup.listElements().toList());
            sorted.sort(java.util.Comparator.comparing(ref -> ref.key().identifier()));
            for (Holder.Reference<Structure> ref : sorted) {
                if (ref.value().step() == GenerationStep.Decoration.SURFACE_STRUCTURES) {
                    if (ref.value() == pyramid) {
                        cachedPyramidStructIdx = idx;
                        break;
                    }
                    idx++;
                }
            }

            var enchLookup = lookup.lookupOrThrow(Registries.ENCHANTMENT);
            Set<Holder<Enchantment>> loaded = new LinkedHashSet<>();
            loadEnchantmentTagRecursive("minecraft", "on_random_loot", enchLookup, loaded);
            if (!loaded.isEmpty()) {
                cachedRandomLootEnchants = List.copyOf(loaded);
            }
            cachedLookup = lookup;
        } catch (Exception ignored) {}
    }

    private static void loadEnchantmentTagRecursive(
            String namespace,
            String tagPath,
            HolderLookup.RegistryLookup<Enchantment> enchLookup,
            Set<Holder<Enchantment>> out
    ) {
        String res = "data/" + namespace + "/tags/enchantment/" + tagPath + ".json";
        try (InputStream is = GoldenAppleLocator.class.getClassLoader().getResourceAsStream(res)) {
            if (is == null) return;
            JsonObject root = JsonParser.parseReader(new InputStreamReader(is, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!root.has("values")) return;
            for (JsonElement elem : root.getAsJsonArray("values")) {
                String val = elem.isJsonPrimitive() ? elem.getAsString()
                        : elem.getAsJsonObject().get("id").getAsString();
                if (val.startsWith("#")) {
                    Identifier sub = Identifier.parse(val.substring(1));
                    loadEnchantmentTagRecursive(sub.getNamespace(), sub.getPath(), enchLookup, out);
                } else {
                    Identifier id = Identifier.parse(val);
                    enchLookup.get(ResourceKey.create(Registries.ENCHANTMENT, id)).ifPresent(out::add);
                }
            }
        } catch (Exception ignored) {}
    }
}
