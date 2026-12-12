package net.seedbase.core;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

import java.util.Map;

/**
 * Cheap climate gate for the underground {@code minecraft:ice_caves} biome. The Amethyst Geode locator
 * uses it to know where packed ice can sit in a geode's check points, and reads exact vanilla terrain
 * only there. Finding the biome itself on the map is {@link BiomeLocator}'s job.
 */
final class IceCaveLocator {
    static final int CELL_CHUNKS = 4;
    /**
     * Upper bound for the temperature noise where ice caves can win the climate lookup. Over a million
     * quart columns on two seeds the warmest ice caves column sat at -0.30; -0.15 keeps a wide margin.
     * Points are sampled every 16 blocks, far finer than the temperature noise varies.
     */
    static final double ICE_CAVES_MAX_TEMPERATURE = -0.15;
    /*
     * The other 2D climate values of every ice caves column on the same two seeds stayed inside humidity
     * <= 0.40, continentalness <= 0.29 and weirdness >= 0.00. Each bound below adds the same 0.15 margin.
     * Only depth varies with Y, so one sample per column rules the whole column in or out.
     */
    static final double ICE_CAVES_MAX_HUMIDITY = 0.55;
    static final double ICE_CAVES_MAX_CONTINENTALNESS = 0.45;
    static final double ICE_CAVES_MIN_WEIRDNESS = -0.15;

    static boolean climateAllowsIceCaves(Climate.TargetPoint tp) {
        return tp.temperature() / 10000.0 <= ICE_CAVES_MAX_TEMPERATURE
                && tp.humidity() / 10000.0 <= ICE_CAVES_MAX_HUMIDITY
                && tp.continentalness() / 10000.0 <= ICE_CAVES_MAX_CONTINENTALNESS
                && tp.weirdness() / 10000.0 >= ICE_CAVES_MIN_WEIRDNESS;
    }

    private static final Object SIM_LOCK = new Object();
    private static volatile Sim cachedSim;

    private IceCaveLocator() {}

    static void clearCache() {
        synchronized (SIM_LOCK) {
            cachedSim = null;
        }
    }

    static Sim getSim(long worldSeed) {
        Sim sim = cachedSim;
        if (sim != null && sim.seed == worldSeed) {
            return sim;
        }
        synchronized (SIM_LOCK) {
            sim = cachedSim;
            if (sim == null || sim.seed != worldSeed) {
                try {
                    sim = new Sim(worldSeed);
                } catch (Throwable t) {
                    t.printStackTrace();
                    return null;
                }
                cachedSim = sim;
            }
            return sim;
        }
    }

    static final class Sim {
        final long seed;
        final VanillaDecorationReplay.Engine engine;
        final NoiseBiomeResolver resolver;
        final Climate.Sampler climate;
        private final Map<Long, Boolean> cellGate = ExactStructureHelper.createLruMap(16384);

        Sim(long seed) {
            this.seed = seed;
            this.engine = VanillaDecorationReplay.engine(seed);
            if (engine == null) {
                throw new IllegalStateException("vanilla worldgen replay is unavailable");
            }
            this.resolver = engine.resolver;
            this.climate = engine.climate;
        }

        /**
         * Cheap 2D pre-check on the temperature noise: ice caves only win the climate lookup where the
         * temperature is low, so a cell (plus one quart of margin for the fuzzy zoom) whose coldest
         * sampled point fails {@link #climateAllowsIceCaves} cannot hold ice caves.
         */
        boolean cellMayHaveIceCaves(int cellX, int cellZ) {
            long key = ChunkPos.pack(cellX, cellZ);
            Boolean cached = cellGate.get(key);
            if (cached != null) return cached;
            int baseQx = cellX * CELL_CHUNKS * 4;
            int baseQz = cellZ * CELL_CHUNKS * 4;
            int span = CELL_CHUNKS * 4;
            boolean maybe = false;
            outer:
            for (int dx = -2; dx <= span + 2; dx += 4) {
                for (int dz = -2; dz <= span + 2; dz += 4) {
                    if (climateAllowsIceCaves(climate.sample(baseQx + dx, 0, baseQz + dz))) {
                        maybe = true;
                        break outer;
                    }
                }
            }
            cellGate.put(key, maybe);
            return maybe;
        }
    }
}
