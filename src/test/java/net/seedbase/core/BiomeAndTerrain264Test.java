package net.seedbase.core;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeAndTerrain264Test {

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void detectsMinecraft264AndCoversAll68VanillaBiomes() {
        assertEquals("26.4.1", SharedConstants.getCurrentVersion().name());

        HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
        Set<String> vanillaBiomes = new HashSet<>();
        lookup.lookupOrThrow(Registries.BIOME).listElements().forEach(ref ->
                vanillaBiomes.add(ref.key().identifier().getPath())
        );

        assertEquals(68, vanillaBiomes.size(), "Minecraft 26.4 should define 68 vanilla biomes");
        assertTrue(vanillaBiomes.contains("ice_caves"), "Minecraft 26.4 registry must include minecraft:ice_caves");

        for (String biomeId : vanillaBiomes) {
            assertTrue(
                    BiomeColorHelper.hasExplicitColor(biomeId),
                    () -> "Missing explicit BiomeColorHelper color for biome: " + biomeId
            );
            assertTrue(
                    BiomeColorHelper.hasExplicitColor("minecraft:" + biomeId),
                    () -> "Namespaced biome id failed explicit lookup: minecraft:" + biomeId
            );
        }
        assertEquals(68, BiomeColorHelper.getDefinedBiomeIds().size());
        assertEquals(0xFF7FA8D6, BiomeColorHelper.getColorForBiome("ice_caves"));
        assertEquals(0xFF14559B, BiomeColorHelper.getWaterColorForBiome("ice_caves"));
        assertEquals(0xFF14559B, BiomeColorHelper.getWaterColorForBiome("minecraft:ice_caves"));
    }

    @Test
    void resolvesSurfaceAnd3DIceCavesBiomesIdenticallyToVanillaAcrossDimensions() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        long[] seeds = {Vanilla264TestHarness.LIVE_MC_264_SEED, 123456789L};

        boolean sawIceCaves = false;
        for (long seed : seeds) {
            assertTrue(provider.ensureReady(seed, StructureType.Dimension.OVERWORLD));
            Climate.Sampler owClimate = provider.getRandomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED);
            NoiseBiomeResolver owResolver = provider.getActiveBiomeSource().createResolver(owClimate);

            for (int bx = -4096; bx <= 4096; bx += 256) {
                for (int bz = -4096; bz <= 4096; bz += 256) {
                    String expectedSurface = owResolver.getNoiseBiome(QuartPos.fromBlock(bx), 64, QuartPos.fromBlock(bz))
                            .unwrapKey().orElseThrow().identifier().getPath();
                    assertEquals(expectedSurface, provider.getBiomeIdentifier(bx, bz));

                    for (int y : new int[]{-32, 0, 32}) {
                        int qy = QuartPos.fromBlock(y);
                        Holder<Biome> expected3dHolder = owResolver.getNoiseBiome(
                                QuartPos.fromBlock(bx), qy, QuartPos.fromBlock(bz)
                        );
                        String expected3d = expected3dHolder.unwrapKey().orElseThrow().identifier().getPath();
                        String actual3d = provider.getCaveBiomeIdentifier(bx, qy, bz);
                        assertEquals(expected3d, actual3d);
                        if ("ice_caves".equals(actual3d)) {
                            sawIceCaves = true;
                        }
                    }
                }
            }

            for (StructureType.Dimension dim : new StructureType.Dimension[]{
                    StructureType.Dimension.NETHER, StructureType.Dimension.END
            }) {
                assertTrue(provider.ensureReady(seed, dim));
                Climate.Sampler dimClimate = provider.getRandomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED);
                NoiseBiomeResolver dimResolver = provider.getActiveBiomeSource().createResolver(dimClimate);
                for (int bx = -2048; bx <= 2048; bx += 512) {
                    for (int bz = -2048; bz <= 2048; bz += 512) {
                        String expected = dimResolver.getNoiseBiome(QuartPos.fromBlock(bx), 16, QuartPos.fromBlock(bz))
                                .unwrapKey().orElseThrow().identifier().getPath();
                        assertEquals(expected, provider.getBiomeIdentifier(bx, bz));
                    }
                }
            }
        }
        assertTrue(sawIceCaves, "Expected 3D Overworld sampling to encounter minecraft:ice_caves underground");
    }

    @Test
    void mapTileBiomesMatchVanillaPerBlockBiomesAtEveryZoom() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        for (long seed : new long[]{Vanilla264TestHarness.LIVE_MC_264_SEED, 123456789L}) {
            for (StructureType.Dimension dim : StructureType.Dimension.values()) {
                assertTrue(provider.ensureReady(seed, dim));
                var wg = Vanilla264TestHarness.worldgen(seed, dim);
                Climate.Sampler sampler = wg.randomState().createClimateSampler(SamplerContext.EMPTY_UNCACHED);
                NoiseBiomeResolver vanilla = wg.generator().getBiomeSource().createResolver(sampler);
                // What 26.4 stores per block (and F3 shows): the seeded fuzzy zoom of the noise biomes.
                var stored = new net.minecraft.world.level.biome.BiomeManager(vanilla::getNoiseBiome,
                        net.minecraft.world.level.biome.BiomeManager.obfuscateSeed(seed));
                int y = WorldTerrainProvider.tileBiomeY(dim);
                int tileMinX = dim == StructureType.Dimension.END ? 1024 : -700;
                int tileMinZ = dim == StructureType.Dimension.END ? 1024 : 300;
                for (int blockStep : new int[]{1, 2, 4, 16}) {
                    var tile = WorldTerrainProvider.createTileBiomeManager(provider.getActiveResolver(), seed, dim,
                            tileMinX, tileMinZ, 128, blockStep, () -> false);
                    for (int pz = 0; pz < 128; pz += 3) {
                        for (int px = 0; px < 128; px += 3) {
                            int x = tileMinX + px * blockStep;
                            int z = tileMinZ + pz * blockStep;
                            assertEquals(stored.getBiome(new net.minecraft.core.BlockPos(x, y, z)).unwrapKey().orElseThrow(),
                                    tile.getBiome(x, y, z).unwrapKey().orElseThrow(),
                                    "seed " + seed + " " + dim + " step " + blockStep + " block " + x + "," + z);
                        }
                    }
                }
            }
        }
    }

    @Test
    void rendersShadedTerrainTilesAcrossOverworldNetherAndEnd() {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        WorldTerrainProvider terrain = WorldTerrainProvider.getInstance();
        long seed = Vanilla264TestHarness.LIVE_MC_264_SEED;
        int tilePx = 32;
        int[] pixels = new int[tilePx * tilePx];

        for (StructureType.Dimension dim : StructureType.Dimension.values()) {
            assertTrue(provider.ensureReady(seed, dim));
            int originCoord = (dim == StructureType.Dimension.END) ? 1024 : -256;
            for (int step : new int[]{1, 4, 32}) {
                boolean ok = terrain.renderTile(seed, dim, originCoord, originCoord, tilePx, step, pixels, () -> false);
                assertTrue(ok, () -> "WorldTerrainProvider.renderTile failed for " + dim + " step=" + step);
                Set<Integer> distinct = new HashSet<>();
                for (int argb : pixels) {
                    assertEquals(0xFF000000, argb & 0xFF000000, "Tile pixel alpha must be opaque");
                    distinct.add(argb);
                }
                assertTrue(distinct.size() > 1, () -> "Expected shaded variation in " + dim + " tile");
            }
            int sampleColor = terrain.getPixelColor(128, -128, dim);
            assertNotNull(provider.getBiomeName(128, -128));
            assertFalse(provider.getBiomeName(128, -128).isBlank());
            assertNotEquals(0, sampleColor);
        }
    }
}
