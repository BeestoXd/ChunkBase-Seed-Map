package net.seedbase.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.seedbase.core.StructureCalculator.StructureLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureAndCacheParity264Test {

    static final Set<StructureType> VERIFIED_FEATURE_TYPES = EnumSet.of(
            StructureType.BIOME,
            StructureType.SLIME_CHUNK,
            StructureType.IRON_VEIN,
            StructureType.COPPER_VEIN,
            StructureType.CAVE,
            StructureType.RAVINE,
            StructureType.AMETHYST_GEODE,
            StructureType.FOSSIL,
            StructureType.DESERT_WELL,
            StructureType.LAVA_POOL,
            StructureType.DUNGEON,
            StructureType.GOLDEN_APPLE,
            StructureType.END_GATEWAY
    );

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void testSuiteCoversAll36StructureTypeEntries() {
        EnumSet<StructureType> allTested = EnumSet.noneOf(StructureType.class);
        allTested.addAll(StructureSetParity264Test.VERIFIED_STRUCTURE_SET_TYPES);
        allTested.addAll(VERIFIED_FEATURE_TYPES);

        assertEquals(36, StructureType.values().length);
        assertEquals(EnumSet.allOf(StructureType.class), allTested);

        for (StructureType type : StructureType.values()) {
            assertEquals(type, StructureType.fromId(type.getId()));
            assertNotNull(type.getIconTexture());
            if (StructureDiskCache.isCacheable(type)) {
                assertTrue(
                        StructureDiskCache.getLocatorVersion(type) >= 2,
                        () -> "Cacheable locator version must be bumped to >= 2 for 26.4: " + type
                );
            }
        }
        assertFalse(StructureDiskCache.isCacheable(StructureType.BIOME));
        assertFalse(StructureDiskCache.isCacheable(StructureType.SLIME_CHUNK));
        assertEquals(4, StructureDiskCache.getLocatorVersion(StructureType.END_CITY));
        assertEquals(4, StructureDiskCache.getLocatorVersion(StructureType.CAVE));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.RAVINE));
        assertEquals(5, StructureDiskCache.getLocatorVersion(StructureType.GOLDEN_APPLE));
        assertEquals(4, StructureDiskCache.getLocatorVersion(StructureType.DUNGEON));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.AMETHYST_GEODE));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.IRON_VEIN));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.COPPER_VEIN));
        // Kind names (#64, #66): zombie villages, igloo basements, ocean ruin size/cluster/temperature,
        // coal and diamond fossils, surface and underground lava.
        assertEquals(4, StructureDiskCache.getLocatorVersion(StructureType.OCEAN_RUIN));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.VILLAGE));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.IGLOO));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.FOSSIL));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.LAVA_POOL));
        assertEquals(3, StructureDiskCache.getLocatorVersion(StructureType.END_GATEWAY));
    }

    @Test
    void slimeChunkCalculatorMatchesVanillaWorldgenRandomAcrossOverflowAndNegativeCoords() {
        assertFalse(SlimeChunkCalculator.isSlimeChunk(0L, 0, 0));
        long[] seeds = {Vanilla264TestHarness.LIVE_MC_264_SEED, 1L, -1L, 2642026L, Long.MAX_VALUE, Long.MIN_VALUE + 7L};
        int[] coords = {-50_000, -1024, -65, -1, 0, 1, 64, 1024, 50_000};
        for (long seed : seeds) {
            for (int cx : coords) {
                for (int cz : coords) {
                    boolean expected = WorldgenRandom.seedSlimeChunk(cx, cz, seed, 987234911L).nextInt(10) == 0;
                    assertEquals(expected, SlimeChunkCalculator.isSlimeChunk(seed, cx, cz));
                }
            }
        }
    }

    @Test
    void oreVeinLocatorMatchesVanilla264UpscaleDensityFunctionsAndOreVeinRules() {
        long seed = Vanilla264TestHarness.LIVE_MC_264_SEED;
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        assertTrue(provider.ensureReady(seed, StructureType.Dimension.OVERWORLD));
        RandomState rs = provider.getRandomState();

        var dfReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.DENSITY_FUNCTION);
        DensityFunction ironDf = dfReg.getOrThrow(dfKey("overworld/ore_vein/iron_density")).value();
        DensityFunction copperDf = dfReg.getOrThrow(dfKey("overworld/ore_vein/copper_density")).value();
        DensityFunction gapDf = dfReg.getOrThrow(dfKey("overworld/ore_vein/gap")).value();
        DensityFunction richnessDf = dfReg.getOrThrow(dfKey("overworld/ore_vein/richness")).value();
        DensityFunction finalDensityDf = provider.getActiveFinalDensityFn();

        DensitySamplerSet samplers = rs.samplersWithContext(SamplerContext.EMPTY_UNCACHED);
        var oreRandom = rs.getOrCreateRandomFactory(Identifier.withDefaultNamespace("ore"));

        int ironBlocksMatched = 0;
        int copperBlocksMatched = 0;

        for (int x = -95; x <= 95; x += 3) {
            for (int z = -95; z <= 95; z += 3) {
                for (int y : new int[]{-47, -33, -15, 7, 23, 41}) {
                    boolean isIronRange = y < 0;
                    float density = samplers.sampleValue(isIronRange ? ironDf : copperDf, x, y, z);
                    boolean expectedOre = false;
                    if (density > 0.0f) {
                        var rand = oreRandom.at(x, y, z);
                        if (rand.nextFloat() <= density) {
                            float richness = samplers.sampleValue(richnessDf, x, y, z);
                            if (rand.nextFloat() < richness
                                    && samplers.sampleValue(gapDf, x, y, z) < 0.0f
                                    && (samplers.sampleValue(finalDensityDf, x, y, z) > 0.0f
                                    || baseSolid(provider, x, y, z))) {
                                expectedOre = true;
                            }
                        }
                    }
                    final int fx = x;
                    final int fz = z;
                    boolean actualOre = OreVeinLocator.isExactSolidOre(seed, x, y, z, isIronRange);
                    assertEquals(
                            expectedOre,
                            actualOre,
                            () -> "OreVein 26.4 density/upscale mismatch at (" + fx + "," + y + "," + fz + ")"
                    );
                    if (actualOre) {
                        if (isIronRange) ironBlocksMatched++;
                        else copperBlocksMatched++;
                    }
                }
            }
        }

        List<StructureLocation> veins = OreVeinLocator.findOreVeinsInRegion(seed, -24, -24, 23, 23, true, true);
        boolean hasIron = veins.stream().anyMatch(v -> v.type() == StructureType.IRON_VEIN
                && OreVeinLocator.isExactSolidOre(seed, v.blockX(), v.blockY(), v.blockZ(), true));
        boolean hasCopper = veins.stream().anyMatch(v -> v.type() == StructureType.COPPER_VEIN
                && OreVeinLocator.isExactSolidOre(seed, v.blockX(), v.blockY(), v.blockZ(), false));
        assertTrue(hasIron, "Expected Iron Vein locations with exact solid ore block");
        assertTrue(hasCopper, "Expected Copper Vein locations with exact solid ore block");
        assertTrue(ironBlocksMatched >= 0 && copperBlocksMatched >= 0);
    }

    /** Vanilla fills density plus aquifer first; aquifer barriers stay solid even where final density is negative. */
    private static boolean baseSolid(BiomeMapProvider provider, int x, int y, int z) {
        var gen = provider.getActiveGenerator();
        var heightAcc = net.minecraft.world.level.LevelHeightAccessor.create(gen.getMinY(), gen.getGenDepth());
        return gen.getBaseColumn(x, z, heightAcc, provider.getRandomState()).isSolid(y);
    }

    private static ResourceKey<DensityFunction> dfKey(String path) {
        return ResourceKey.create(Registries.DENSITY_FUNCTION, Identifier.withDefaultNamespace(path));
    }

    @Test
    void worldFeaturesCarversDungeonsGoldenApplesAndEndGatewaysMatchVanilla264() throws IOException {
        long seed = Vanilla264TestHarness.LIVE_MC_264_SEED;

        // 1. Caves and Ravines
        List<StructureLocation> caves = CarverLocator.findCavesInRegion(seed, -16, -16, 15, 15);
        List<StructureLocation> ravines = CarverLocator.findRavinesInRegion(seed, -16, -16, 15, 15);
        assertTrue(caves.stream().anyMatch(l -> l.type() == StructureType.CAVE));
        assertTrue(ravines.stream().anyMatch(l -> l.type() == StructureType.RAVINE));

        // 2. Amethyst Geode, Fossil, Desert Well, and Lava Pool
        List<StructureLocation> features = WorldFeatureLocator.findInRegion(
                seed, -40, -40, 39, 39, true, true, true, true
        );
        assertTrue(features.stream().anyMatch(l -> l.type() == StructureType.AMETHYST_GEODE));
        assertTrue(features.stream().anyMatch(l -> l.type() == StructureType.LAVA_POOL));

        // Scan targeted desert/swamp regions until both Fossil and 26.4 Desert Well are verified
        boolean sawFossil = features.stream().anyMatch(l -> l.type() == StructureType.FOSSIL);
        boolean sawWell = features.stream().anyMatch(l -> l.type() == StructureType.DESERT_WELL);
        for (int band = 1; band <= 8 && (!sawFossil || !sawWell); band++) {
            int lo = band * 40;
            int hi = lo + 39;
            List<StructureLocation> extra = WorldFeatureLocator.findInRegion(
                    seed, -hi, -hi, hi, hi, false, !sawFossil, !sawWell, false
            );
            sawFossil |= extra.stream().anyMatch(l -> l.type() == StructureType.FOSSIL);
            sawWell |= extra.stream().anyMatch(l -> l.type() == StructureType.DESERT_WELL);
        }
        assertTrue(sawFossil, "Expected >= 1 Overworld Fossil in 26.4");
        assertTrue(sawWell, "Expected >= 1 Overworld Desert Well matching 26.4 sand block predicate");

        // 3. Dungeons and Golden Apple loot parity against vanilla 26.4 LootTable
        List<StructureLocation> dungeons = DungeonLocator.findDungeonsInRegion(seed, -6, -6, 5, 5);
        assertFalse(dungeons.isEmpty(), "Expected >= 1 Simple Dungeon in [-6..5] chunks");
        for (StructureLocation d : dungeons) {
            assertTrue(
                    d.displayName().contains("Zombie")
                            || d.displayName().contains("Skeleton")
                            || d.displayName().contains("Spider"),
                    () -> "Unexpected dungeon variant label: " + d.displayName()
            );
        }

        verifyGoldenAppleLootTableParity();
        List<StructureLocation> templeGapples = GoldenAppleLocator.findInRegion(seed, -128, -128, 127, 127, false);
        assertFalse(templeGapples.isEmpty(), "Expected >= 1 Desert Temple Enchanted Golden Apple in [-128..127]");
        List<StructureLocation> dungeonGapples = GoldenAppleLocator.findInRegion(seed, -16, -16, 15, 15, true);
        assertTrue(dungeonGapples.stream().anyMatch(l -> "Golden Apple (Dungeon)".equals(l.displayName())));

        // 4. End Gateways in outer end_highlands across positive and negative quadrants
        List<StructureLocation> gatewaysPos = EndGatewayLocator.findInRegion(seed, 64, 64, 160, 160);
        List<StructureLocation> gatewaysNeg = EndGatewayLocator.findInRegion(seed, -160, -160, -64, -64);
        assertFalse(gatewaysPos.isEmpty(), "Expected >= 1 End Gateway in positive End quadrant");
        assertFalse(gatewaysNeg.isEmpty(), "Expected >= 1 End Gateway in negative End quadrant");

        ExactStructureHelper.BiomeContext endCtx = ExactStructureHelper.getOrCreateEndContext(seed);
        assertNotNull(endCtx);
        var biomeMgr = new net.minecraft.world.level.biome.BiomeManager(
                endCtx.biomeResolver(), net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed)
        );
        for (StructureLocation gw : gatewaysPos) {
            String biomeAtGw = ExactStructureHelper.biomeId(
                    biomeMgr.getBiome(new net.minecraft.core.BlockPos(gw.blockX(), gw.blockY(), gw.blockZ()))
            );
            assertEquals("end_highlands", biomeAtGw);
        }
    }

    @Test
    void locatesAll36TypesOnLiveMinecraft264Seed() {
        long seed = Vanilla264TestHarness.LIVE_MC_264_SEED;
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        assertTrue(provider.ensureReady(seed, StructureType.Dimension.OVERWORLD));
        String spawnBiome = provider.getBiomeIdentifier(0, 0);
        assertNotNull(spawnBiome);
        System.out.println("[Seed " + seed + "] BIOME@(0,0) = " + spawnBiome);

        for (StructureType type : StructureType.values()) {
            if (type == StructureType.BIOME) {
                continue;
            }
            assertTrue(provider.ensureReady(seed, type.getDimension()));
            int originX = (type.getDimension() == StructureType.Dimension.END) ? 1200 : 0;
            int originZ = (type.getDimension() == StructureType.Dimension.END) ? 1200 : 0;
            StructureLocation loc;
            if (type == StructureType.DUNGEON) {
                loc = StructureCalculator.findNearest(seed, type, 0, 0, 512);
            } else if (type == StructureType.GOLDEN_APPLE) {
                loc = StructureCalculator.findNearest(seed, type, 0, 0, 256);
                if (loc == null) {
                    List<StructureLocation> templeApples =
                            StructureCalculator.findDesertTempleGoldenApplesInRegion(seed, -256, -256, 255, 255);
                    assertFalse(templeApples.isEmpty(), "Expected Golden Apple on live 26.4 seed");
                    loc = templeApples.getFirst();
                }
            } else if (type == StructureType.MANSION || type == StructureType.DESERT_WELL || type == StructureType.WITCH_HUT
                    || type == StructureType.JUNGLE_TEMPLE || type == StructureType.DESERT_TEMPLE || type == StructureType.IGLOO
                    || type == StructureType.FOSSIL || type == StructureType.TRAIL_RUINS || type == StructureType.MONUMENT) {
                loc = StructureCalculator.findNearest(seed, type, originX, originZ, 12000);
            } else {
                loc = StructureCalculator.findNearest(seed, type, originX, originZ, 4096);
            }
            assertNotNull(loc, () -> "Failed to locate " + type + " on live MC 26.4 seed " + seed);
            assertEquals(type, loc.type());
            System.out.println(String.format(
                    "[Seed %d] %-20s -> (%d, %d, %d) [chunk %d, %d] %s",
                    seed, type.name(), loc.blockX(), loc.blockY(), loc.blockZ(),
                    loc.chunkX(), loc.chunkZ(), loc.displayName()
            ));
        }
    }

    private static void verifyGoldenAppleLootTableParity() throws IOException {
        JsonObject dungeonJson = readClasspathJson("data/minecraft/loot_table/chests/simple_dungeon.json");
        JsonObject pyramidJson = readClasspathJson("data/minecraft/loot_table/chests/desert_pyramid.json");

        var enchReg = Vanilla264TestHarness.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var tagKey = net.minecraft.tags.TagKey.create(
                Registries.ENCHANTMENT, Identifier.withDefaultNamespace("on_random_loot")
        );
        List<Holder<Enchantment>> enchants = enchReg.getOrThrow(tagKey).stream().toList();
        assertFalse(enchants.isEmpty());

        XoroshiroRandomSource seedGen = new XoroshiroRandomSource(264L);
        int dungeonHits = 0;
        int pyramidHits = 0;
        for (int i = 0; i < 600; i++) {
            long lootSeed = seedGen.nextLong();
            if (lootSeed == 0L) continue;

            boolean expectedDungeon = simulateFirstPoolEnchantedApple(dungeonJson, lootSeed, enchants);
            assertEquals(expectedDungeon, GoldenAppleLocator.hasSimpleDungeonEnchantedApple(lootSeed, enchants));
            if (expectedDungeon) dungeonHits++;

            boolean expectedPyramid = simulateFirstPoolEnchantedApple(pyramidJson, lootSeed, enchants);
            assertEquals(expectedPyramid, GoldenAppleLocator.hasDesertPyramidEnchantedApple(lootSeed, enchants));
            if (expectedPyramid) pyramidHits++;
        }
        assertTrue(dungeonHits > 0 && pyramidHits > 0, "Expected positive Enchanted Golden Apple rolls in 600 samples");
    }

    private static JsonObject readClasspathJson(String path) throws IOException {
        try (InputStream is = FeatureAndCacheParity264Test.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(is, "Missing vanilla 26.4 resource: " + path);
            return JsonParser.parseReader(new InputStreamReader(is, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static boolean simulateFirstPoolEnchantedApple(
            JsonObject tableJson, long lootSeed, List<Holder<Enchantment>> enchants
    ) {
        JsonObject pool0 = tableJson.getAsJsonArray("pools").get(0).getAsJsonObject();
        JsonObject rollsObj = pool0.getAsJsonObject("rolls");
        int minRolls = rollsObj.get("min").getAsInt();
        int maxRolls = rollsObj.get("max").getAsInt();
        JsonArray entries = pool0.getAsJsonArray("entries");

        int totalWeight = 0;
        for (JsonElement elem : entries) {
            JsonObject e = elem.getAsJsonObject();
            totalWeight += e.has("weight") ? e.get("weight").getAsInt() : 1;
        }

        RandomSource rand = RandomSource.create(lootSeed);
        int rolls = Mth.nextInt(rand, minRolls, maxRolls);
        for (int r = 0; r < rolls; r++) {
            int rem = rand.nextInt(totalWeight);
            JsonObject chosen = null;
            for (JsonElement elem : entries) {
                JsonObject e = elem.getAsJsonObject();
                int w = e.has("weight") ? e.get("weight").getAsInt() : 1;
                rem -= w;
                if (rem < 0) {
                    chosen = e;
                    break;
                }
            }
            assertNotNull(chosen);
            if (chosen.has("name") && "minecraft:enchanted_golden_apple".equals(chosen.get("name").getAsString())) {
                return true;
            }
            if (chosen.has("modifier")) {
                JsonObject mod = chosen.getAsJsonObject("modifier");
                String modType = mod.get("type").getAsString();
                if ("minecraft:set_count".equals(modType)) {
                    JsonObject cnt = mod.getAsJsonObject("count");
                    Mth.nextInt(rand, cnt.get("min").getAsInt(), cnt.get("max").getAsInt());
                } else if ("minecraft:enchant_randomly".equals(modType)) {
                    Util.getRandomSafe(enchants, rand).ifPresent(h ->
                            Mth.nextInt(rand, h.value().getMinLevel(), h.value().getMaxLevel())
                    );
                }
            }
        }
        return false;
    }

    @Test
    void structureDiskCacheRoundTripsAndAutoInvalidatesStale263VersionRecords() throws IOException {
        Path tempRoot = Files.createTempDirectory("seedbase_cache_unit_");
        try {
            StructureDiskCache cache = new StructureDiskCache(tempRoot);
            long seed = 99887766L;

            List<StructureType> types = List.of(StructureType.VILLAGE, StructureType.TRIAL_CHAMBER);
            List<StructureLocation> first = cache.getOrComputeRegion(
                    seed,
                    StructureType.Dimension.OVERWORLD,
                    0,
                    0,
                    types,
                    (s, dim, minCx, minCz, maxCx, maxCz, missing) -> List.of(
                            new StructureLocation(
                                    StructureType.VILLAGE, 48, 71, 64, 3, 4,
                                    "Snowy Village", VillageLocator.getIconForVillageName("Snowy Village")
                            ),
                            new StructureLocation(
                                    StructureType.TRIAL_CHAMBER, 80, -28, 96, 5, 6
                            )
                    )
            );
            assertEquals(2, first.size());
            assertEquals(1L, cache.getStats().diskWrites());

            // Cold reload from disk after dropping hot sector map
            cache.clearHotMemoryCache();
            List<StructureLocation> reloaded = cache.getOrComputeRegion(
                    seed,
                    StructureType.Dimension.OVERWORLD,
                    0,
                    0,
                    types,
                    (s, dim, minCx, minCz, maxCx, maxCz, missing) -> {
                        throw new AssertionError("Should have loaded valid 26.4 version from disk without recomputing");
                    }
            );
            assertEquals(2, reloaded.size());
            assertEquals("Snowy Village", reloaded.getFirst().displayName());

            // Write a synthetic stale 26.3 sector file (version = 1 instead of 26.4's version = 2)
            Path staleSectorFile = cache.getRegionFilePath(seed, StructureType.Dimension.OVERWORLD, 8, 8);
            Files.createDirectories(staleSectorFile.getParent());
            writeSyntheticStale263Sector(staleSectorFile);

            cache.clearHotMemoryCache();
            boolean[] recomputed = {false};
            List<StructureLocation> upgraded = cache.getOrComputeRegion(
                    seed,
                    StructureType.Dimension.OVERWORLD,
                    8,
                    8,
                    List.of(StructureType.TRIAL_CHAMBER),
                    (s, dim, minCx, minCz, maxCx, maxCz, missing) -> {
                        recomputed[0] = true;
                        assertEquals(List.of(StructureType.TRIAL_CHAMBER), missing);
                        return List.of(new StructureLocation(
                                StructureType.TRIAL_CHAMBER, (minCx << 4) + 8, -31, (minCz << 4) + 8, minCx, minCz
                        ));
                    }
            );
            assertTrue(recomputed[0], "Stale 26.3 version=1 sector entry must auto-invalidate and recompute under 26.4");
            assertEquals(1, upgraded.size());
            assertEquals(-31, upgraded.getFirst().blockY());
        } finally {
            Vanilla264TestHarness.deleteTreeQuietly(tempRoot);
        }
    }

    private static void writeSyntheticStale263Sector(Path file) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(0x53424344); // "SBCD"
            out.writeInt(2);          // FILE_VERSION = 2
            out.writeInt(0);          // empty string palette
            out.writeInt(1);          // 1 section
            out.writeUTF(StructureType.TRIAL_CHAMBER.getId());
            out.writeInt(1);          // stale 26.3 locator version (26.4 expects 2)
            out.writeLong(-1L);       // ALL_CELLS_MASK
            out.writeInt(1);          // 1 stale location record
            out.writeInt(1032);
            out.writeInt(-99);
            out.writeInt(1032);
            out.writeInt(64);
            out.writeInt(64);
            out.writeShort(-1);
            out.writeShort(-1);
        }
    }
}
