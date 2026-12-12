package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ice caves climate gate the Amethyst Geode locator relies on, and the Ice Caves biome search,
 * against vanilla 26.4 worldgen.
 */
class IceCaves264Test {
    private static final long SEED = Vanilla264TestHarness.LIVE_MC_264_SEED;

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void iceCavesAndCrevasseAreNotStructures() {
        assertNull(StructureType.fromId("ice_caves"), "Ice Caves is a biome, picked from the Biome dropdown");
        assertNull(StructureType.fromId("ice_crevasse"), "the Ice Crevasse locator was removed");
        assertNull(StructureType.fromId("crevasse"));
    }

    @Test
    void temperatureGateNeverHidesIceCaves() {
        for (long seed : new long[]{SEED, 123456789L, 42L}) {
            IceCaveLocator.Sim sim = IceCaveLocator.getSim(seed);
            int gatedCells = 0;
            for (int cellX = -48; cellX < 48; cellX += 3) {
                for (int cellZ = -48; cellZ < 48; cellZ += 3) {
                    if (sim.cellMayHaveIceCaves(cellX, cellZ)) continue;
                    gatedCells++;
                    int baseQx = cellX * IceCaveLocator.CELL_CHUNKS * 4;
                    int baseQz = cellZ * IceCaveLocator.CELL_CHUNKS * 4;
                    for (int dx = -1; dx <= 16; dx += 3) {
                        for (int dz = -1; dz <= 16; dz += 3) {
                            for (int qy = -15; qy <= 63; qy += 2) {
                                assertFalse(sim.resolver.getNoiseBiome(baseQx + dx, qy, baseQz + dz).is(Biomes.ICE_CAVES),
                                        "seed " + seed + " cell " + cellX + "," + cellZ + " was skipped but holds ice caves");
                            }
                        }
                    }
                }
            }
            assertTrue(gatedCells > 0, "the gate should skip warm cells");
        }
    }

    @Test
    void climateColumnGateNeverHidesIceCaves() {
        // Every quart column holding ice caves must pass the 2D climate check the cell scan skips columns with.
        for (long seed : new long[]{SEED, 123456789L, 42L}) {
            IceCaveLocator.Sim sim = IceCaveLocator.getSim(seed);
            int iceColumns = 0;
            for (int qx = -1200; qx < 1200; qx += 7) {
                for (int qz = -1200; qz < 1200; qz += 7) {
                    Climate.TargetPoint tp = sim.climate.sample(qx, 0, qz);
                    if (IceCaveLocator.climateAllowsIceCaves(tp)) {
                        continue;
                    }
                    for (int qy = -15; qy <= 63; qy += 2) {
                        assertFalse(sim.resolver.getNoiseBiome(qx, qy, qz).is(Biomes.ICE_CAVES),
                                "seed " + seed + " column " + qx + "," + qz + " was skipped but holds ice caves");
                    }
                    iceColumns++;
                }
            }
            assertTrue(iceColumns > 0);
        }
    }

    @Test
    void locateFindsTheNearestIceCaves() {
        // Same as `/locate biome minecraft:ice_caves` from 0 64 0 on a vanilla 26.4 server.
        BlockPos caves = BiomeLocator.locate(SEED, BiomeLocator.byId("ice_caves").orElseThrow(), new BlockPos(0, 64, 0)).orElseThrow();
        assertEquals(new BlockPos(-1888, 0, 1856), caves);
    }
}
