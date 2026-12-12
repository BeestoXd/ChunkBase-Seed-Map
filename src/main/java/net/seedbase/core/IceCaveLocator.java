package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Exact vanilla 26.4 locators for the underground {@code minecraft:ice_caves} biome and the
 * {@code minecraft:ice_crevasse} feature.
 *
 * <p>Both run vanilla code instead of re-deriving it: chunks are built with the real
 * {@link NoiseBasedChunkGenerator} biome and terrain passes (noise, carvers, aquifers and material
 * rules, so packed ice and calcite bands are exact), and the crevasse is found by replaying
 * {@code ChunkGenerator#applyBiomeDecoration} for the chunk up to and including
 * {@code ice_crevasse}, with the same decoration seeds and feature order, on a level view backed by
 * those chunks. The neighbours of the decorated chunk are taken undecorated, which is what vanilla
 * sees for every neighbour that has not been decorated yet.
 */
final class IceCaveLocator {
    /**
     * The map shows Ice Caves through the Biome dropdown (BiomeLocator, same result as /locate biome). This
     * class keeps one internal ice caves marker per cell of CELL_CHUNKS x CELL_CHUNKS chunks only to decide
     * which chunks can hold an Ice Crevasse.
     */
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
    private static final int MIN_Y = -64;

    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> CELL_CACHE =
            ExactStructureHelper.createLruMap(16384);
    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> CREVASSE_CACHE =
            ExactStructureHelper.createLruMap(65536);

    private static final Object SIM_LOCK = new Object();
    private static volatile Sim cachedSim;

    private IceCaveLocator() {}

    // ------------------------------------------------------------------------------------------
    // Public entry points
    // ------------------------------------------------------------------------------------------

    static List<StructureCalculator.StructureLocation> findIceCavesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, BooleanSupplier cancelled
    ) {
        List<StructureCalculator.StructureLocation> out = new ArrayList<>();
        int minCell = Math.floorDiv(minChunkX, CELL_CHUNKS);
        int maxCell = Math.floorDiv(maxChunkX, CELL_CHUNKS);
        int minCellZ = Math.floorDiv(minChunkZ, CELL_CHUNKS);
        int maxCellZ = Math.floorDiv(maxChunkZ, CELL_CHUNKS);
        Sim sim = null;
        for (int gx = minCell; gx <= maxCell; gx++) {
            for (int gz = minCellZ; gz <= maxCellZ; gz++) {
                if (cancelled != null && cancelled.getAsBoolean()) return out;
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, gx, gz);
                List<StructureCalculator.StructureLocation> cached = CELL_CACHE.get(key);
                if (cached == null) {
                    if (sim == null) {
                        sim = getSim(worldSeed);
                        if (sim == null) return out;
                    }
                    cached = locateIceCavesCell(sim, gx, gz);
                    CELL_CACHE.put(key, cached);
                }
                for (StructureCalculator.StructureLocation loc : cached) {
                    if (loc.chunkX() >= minChunkX && loc.chunkX() <= maxChunkX
                            && loc.chunkZ() >= minChunkZ && loc.chunkZ() <= maxChunkZ) {
                        out.add(loc);
                    }
                }
            }
        }
        return out;
    }

    static List<StructureCalculator.StructureLocation> findCrevassesInRegion(
            long worldSeed, int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ, BooleanSupplier cancelled
    ) {
        List<StructureCalculator.StructureLocation> out = new ArrayList<>();
        Sim sim = null;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (cancelled != null && cancelled.getAsBoolean()) return out;
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                List<StructureCalculator.StructureLocation> cached = CREVASSE_CACHE.get(key);
                if (cached == null) {
                    if (sim == null) {
                        sim = getSim(worldSeed);
                        if (sim == null) return out;
                    }
                    cached = sim.locateCrevasses(cx, cz);
                    CREVASSE_CACHE.put(key, cached);
                }
                out.addAll(cached);
            }
        }
        return out;
    }

    /** Ice Caves pin of a cell (empty when the cell has none), cached. */
    static List<StructureCalculator.StructureLocation> cellPins(Sim sim, int cellX, int cellZ) {
        var key = new ExactStructureHelper.ChunkSeedKey(sim.seed, cellX, cellZ);
        List<StructureCalculator.StructureLocation> cached = CELL_CACHE.get(key);
        if (cached == null) {
            cached = locateIceCavesCell(sim, cellX, cellZ);
            CELL_CACHE.put(key, cached);
        }
        return cached;
    }

    private static List<StructureCalculator.StructureLocation> crevassesInCell(Sim sim, int cellX, int cellZ) {
        List<StructureCalculator.StructureLocation> out = new ArrayList<>();
        for (int cx = cellX * CELL_CHUNKS; cx < cellX * CELL_CHUNKS + CELL_CHUNKS; cx++) {
            for (int cz = cellZ * CELL_CHUNKS; cz < cellZ * CELL_CHUNKS + CELL_CHUNKS; cz++) {
                var key = new ExactStructureHelper.ChunkSeedKey(sim.seed, cx, cz);
                List<StructureCalculator.StructureLocation> cached = CREVASSE_CACHE.get(key);
                if (cached == null) {
                    cached = sim.locateCrevasses(cx, cz);
                    CREVASSE_CACHE.put(key, cached);
                }
                out.addAll(cached);
            }
        }
        return out;
    }

    /**
     * Nearest Ice Crevasse to a point. Cells are searched ring by ring outwards (each ring
     * in parallel) and the search stops once no unsearched cell can be closer than the best hit.
     */
    static StructureCalculator.StructureLocation findNearest(
            long worldSeed, StructureType type, int originX, int originZ, int maxRadiusBlocks
    ) {
        Sim sim = getSim(worldSeed);
        if (sim == null) return null;
        int cellBlocks = CELL_CHUNKS * 16;
        int ocx = Math.floorDiv(originX, cellBlocks);
        int ocz = Math.floorDiv(originZ, cellBlocks);
        int maxRing = maxRadiusBlocks / cellBlocks + 1;
        StructureCalculator.StructureLocation best = null;
        double bestSq = Double.MAX_VALUE;
        for (int r = 0; r <= maxRing; r++) {
            List<int[]> ring = new ArrayList<>();
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == r) ring.add(new int[]{ocx + dx, ocz + dz});
                }
            }
            List<StructureCalculator.StructureLocation> hits = ring.parallelStream()
                    .flatMap(c -> (sim.cellMayHaveIceCaves(c[0], c[1])
                            ? crevassesInCell(sim, c[0], c[1]) : List.<StructureCalculator.StructureLocation>of()
                    ).stream())
                    .toList();
            for (StructureCalculator.StructureLocation l : hits) {
                double dx = l.blockX() - originX, dz = l.blockZ() - originZ;
                double d = dx * dx + dz * dz;
                if (d < bestSq) {
                    bestSq = d;
                    best = l;
                }
            }
            // Every cell of ring r + 1 and beyond is at least r cells away from the origin's cell.
            double reach = (double) r * cellBlocks;
            if (best != null && bestSq <= reach * reach) break;
        }
        return best != null && bestSq <= (double) maxRadiusBlocks * maxRadiusBlocks ? best : null;
    }

    static void clearCache() {
        synchronized (SIM_LOCK) {
            cachedSim = null;
        }
        CELL_CACHE.clear();
        CREVASSE_CACHE.clear();
    }

    // ------------------------------------------------------------------------------------------
    // Ice Caves biome
    // ------------------------------------------------------------------------------------------

    /** Quart columns of a cell ordered from the cell centre outwards. */
    private static final int[][] CELL_ORDER = buildCellOrder();
    /** Stop looking for open cave air once this many ice caves columns have been checked. */
    private static final int MAX_ICE_COLUMNS_FOR_OPEN_AIR = 48;

    private static int[][] buildCellOrder() {
        int span = CELL_CHUNKS * 4;
        double centre = (span - 1) / 2.0;
        List<int[]> order = new ArrayList<>(span * span);
        for (int dx = 0; dx < span; dx++) {
            for (int dz = 0; dz < span; dz++) {
                order.add(new int[]{dx, dz});
            }
        }
        order.sort((a, b) -> Double.compare(
                (a[0] - centre) * (a[0] - centre) + (a[1] - centre) * (a[1] - centre),
                (b[0] - centre) * (b[0] - centre) + (b[1] - centre) * (b[1] - centre)));
        return order.toArray(new int[0][]);
    }

    /**
     * One pin per cell that contains ice caves. Quart columns are visited from the cell centre
     * outwards; in each one the quarts whose noise biome is ice_caves are refined to a block whose
     * stored biome (the seeded fuzzy zoom of the noise biomes, which is what the game saves and F3
     * shows) is ice_caves. A block in open cave air, nearest to Y 0, wins; if none of the first
     * columns has open air, the first ice caves block found is used.
     */
    private static List<StructureCalculator.StructureLocation> locateIceCavesCell(Sim sim, int cellX, int cellZ) {
        if (!sim.cellMayHaveIceCaves(cellX, cellZ)) {
            return List.of();
        }
        int baseQx = cellX * CELL_CHUNKS * 4;
        int baseQz = cellZ * CELL_CHUNKS * 4;
        int minQy = QuartPos.fromBlock(MIN_Y) + 1;
        int maxQy = QuartPos.fromBlock(256) - 1;
        int[] iceQys = new int[maxQy - minQy + 1];
        Map<Long, net.minecraft.world.level.levelgen.NoiseColumn> columns = new HashMap<>();

        BlockPos fallback = null;
        BlockPos open = null;
        int iceColumns = 0;
        for (int[] d : CELL_ORDER) {
            int qx = baseQx + d[0];
            int qz = baseQz + d[1];
            if (!climateAllowsIceCaves(sim.climate.sample(qx, 0, qz))) {
                continue;
            }
            int n = 0;
            for (int qy = minQy; qy <= maxQy; qy++) {
                if (sim.resolver.getNoiseBiome(qx, qy, qz).is(Biomes.ICE_CAVES)) {
                    iceQys[n++] = qy;
                }
            }
            if (n == 0) {
                continue;
            }
            iceColumns++;
            Integer[] byDepth = new Integer[n];
            for (int i = 0; i < n; i++) byDepth[i] = iceQys[i];
            Arrays.sort(byDepth, (a, b) -> Integer.compare(Math.abs(QuartPos.toBlock(a) + 2), Math.abs(QuartPos.toBlock(b) + 2)));
            for (int qy : byDepth) {
                BlockPos exact = sim.refineToIceCavesBlock(qx, qy, qz);
                if (exact == null) continue;
                if (fallback == null) fallback = exact;
                var column = columns.computeIfAbsent(ChunkPos.pack(exact.getX(), exact.getZ()),
                        k -> sim.generator.getBaseColumn(exact.getX(), exact.getZ(), sim.heightAcc, sim.rs));
                if (!column.isSolid(exact.getY())) {
                    open = exact;
                    break;
                }
            }
            if (open != null || (fallback != null && iceColumns >= MAX_ICE_COLUMNS_FOR_OPEN_AIR)) {
                break;
            }
        }
        BlockPos pin = open != null ? open : fallback;
        if (pin == null) {
            return List.of();
        }
        return List.of(new StructureCalculator.StructureLocation(
                StructureType.BIOME, pin.getX(), pin.getY(), pin.getZ(),
                SectionPos.blockToSectionCoord(pin.getX()), SectionPos.blockToSectionCoord(pin.getZ())
        ));
    }

    // ------------------------------------------------------------------------------------------
    // Simulation engine
    // ------------------------------------------------------------------------------------------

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
        final NoiseBasedChunkGenerator generator;
        final RandomState rs;
        final NoiseBiomeResolver resolver;
        final Climate.Sampler climate;
        final BiomeManager biomeManager;
        final LevelHeightAccessor heightAcc;
        final int crevasseStep;
        final int crevasseIndex;
        private final Map<Long, Boolean> cellGate = ExactStructureHelper.createLruMap(16384);

        Sim(long seed) {
            this.seed = seed;
            this.engine = VanillaDecorationReplay.engine(seed);
            if (engine == null) {
                throw new IllegalStateException("vanilla worldgen replay is unavailable");
            }
            this.generator = engine.generator;
            this.rs = engine.rs;
            this.resolver = engine.resolver;
            this.climate = engine.climate;
            this.biomeManager = engine.biomeManager;
            this.heightAcc = engine.heightAcc;
            this.crevasseStep = GenerationStep.Decoration.UNDERGROUND_DECORATION.ordinal();
            this.crevasseIndex = engine.featureIndex(crevasseStep, "ice_crevasse");
        }

        BlockPos refineToIceCavesBlock(int qx, int qy, int qz) {
            int cx = QuartPos.toBlock(qx);
            int cy = QuartPos.toBlock(qy);
            int cz = QuartPos.toBlock(qz);
            BlockPos best = null;
            int bestDist = Integer.MAX_VALUE;
            for (int dx = 0; dx < 4; dx++) {
                for (int dy = 0; dy < 4; dy++) {
                    for (int dz = 0; dz < 4; dz++) {
                        int dist = Math.abs(dx * 2 - 3) + Math.abs(dy * 2 - 3) + Math.abs(dz * 2 - 3);
                        if (dist >= bestDist) continue;
                        if (biomeManager.getBiome(new BlockPos(cx + dx, cy + dy, cz + dz)).is(Biomes.ICE_CAVES)) {
                            best = new BlockPos(cx + dx, cy + dy, cz + dz);
                            bestDist = dist;
                        }
                    }
                }
            }
            return best;
        }

        /**
         * Cheap 2D pre-check on the temperature noise: ice caves only win the climate lookup where the
         * temperature is low, so a cell (plus one quart of margin for the fuzzy zoom) whose coldest
         * sampled point is still above {@link #ICE_CAVES_MAX_TEMPERATURE} cannot hold ice caves.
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

        boolean chunkHasIceCaves(int cx, int cz) {
            // A block's stored biome comes from the quarts at most one quart away, all inside the chunk's
            // cell or the cells around it, so without ice caves there the chunk can't have any.
            int cellX = Math.floorDiv(cx, CELL_CHUNKS), cellZ = Math.floorDiv(cz, CELL_CHUNKS);
            boolean near = false;
            for (int dx = -1; dx <= 1 && !near; dx++) {
                for (int dz = -1; dz <= 1 && !near; dz++) {
                    near = !cellPins(this, cellX + dx, cellZ + dz).isEmpty();
                }
            }
            if (!near) {
                return false;
            }
            return engine.chunkHasBiome(cx, cz, Biomes.ICE_CAVES);
        }

        private List<BlockPos> crevasseOrigins(VanillaDecorationReplay.Region region, int cx, int cz) {
            List<BlockPos> origins = new ArrayList<>();
            region.decorate(cx, cz, crevasseStep, crevasseIndex, Set.of(crevasseIndex), (step, index, pos) -> origins.add(pos));
            return origins;
        }

        List<StructureCalculator.StructureLocation> locateCrevasses(int cx, int cz) {
            if (!chunkHasIceCaves(cx, cz)) {
                return List.of();
            }
            // Vanilla decorates a chunk after any subset of its neighbours, in an order the seed does not
            // fix. Keep only crevasses that form both when no neighbour and when every neighbour has
            // been decorated first, so a pin does not depend on that order.
            List<BlockPos> origins = crevasseOrigins(engine.newRegion(), cx, cz);
            if (origins.isEmpty()) {
                return List.of();
            }
            VanillaDecorationReplay.Region afterNeighbours = engine.newRegion();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if ((dx != 0 || dz != 0) && chunkHasIceCaves(cx + dx, cz + dz)) {
                        afterNeighbours.decorate(cx + dx, cz + dz, crevasseStep, -1, Set.of(), null);
                    }
                }
            }
            origins.retainAll(crevasseOrigins(afterNeighbours, cx, cz));
            if (origins.isEmpty()) {
                return List.of();
            }
            List<StructureCalculator.StructureLocation> out = new ArrayList<>(origins.size());
            for (BlockPos p : origins) {
                out.add(new StructureCalculator.StructureLocation(
                        StructureType.ICE_CREVASSE, p.getX(), p.getY(), p.getZ(), cx, cz
                ));
            }
            return out;
        }
    }
}
