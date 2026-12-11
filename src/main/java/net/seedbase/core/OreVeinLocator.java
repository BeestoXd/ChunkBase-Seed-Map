package net.seedbase.core;

import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.seedbase.core.StructureCalculator.StructureLocation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Accurate Minecraft 26.4 Ore Vein locator using the data-driven
 * {@code overworld/ore_vein/*} density rules, trilinear {@code (4, 8, 4)}
 * interpolation bounds, exact gap/richness RNG, and solid stone checks.
 */
public final class OreVeinLocator {
    private static final int CELL_TILE_CHUNKS = 4;
    private static final int MACRO_TILE_CHUNKS = 8;
    private static final int HALO_CHUNKS = 8;
    private static final int NMS_RADIUS = 48;
    private static final int MIN_ESTIMATED_ORES = 64;
    private static final int MEDIUM_ORE_THRESHOLD = 450;
    private static final int LARGE_ORE_THRESHOLD = 1000;
    private static final int SAMPLE_SCALE = 16; // dyStep=4, dxStep=2, dzStep=2 -> 1/16 blocks
    private static final int MAX_CELL_TILES = 1024;
    private static final int MAX_MACRO_TILES = 512;
    private static final Identifier ORE_RANDOM_ID = Identifier.withDefaultNamespace("ore");

    private record CellOre(int x, int y, int z, boolean iron, int ores) {}

    private static final class VeinContext {
        final RandomState rs;
        final Noise nVein;
        final Noise nA;
        final Noise nB;
        final Noise nGap;
        final PositionalRandomFactory oreRand;
        final DensitySampler finalSampler;
        final NoiseBasedChunkGenerator generator;
        final net.minecraft.world.level.LevelHeightAccessor heightAcc;
        private final java.util.Map<Long, net.minecraft.world.level.levelgen.NoiseColumn> baseColumns =
                new java.util.LinkedHashMap<>(256, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(java.util.Map.Entry<Long, net.minecraft.world.level.levelgen.NoiseColumn> e) {
                        return size() > 256;
                    }
                };

        VeinContext(RandomState rs, NoiseBasedChunkGenerator generator) {
            this.rs = rs;
            this.generator = generator;
            this.heightAcc = generator != null
                    ? net.minecraft.world.level.LevelHeightAccessor.create(generator.getMinY(), generator.getGenDepth())
                    : null;
            this.nVein = rs.getOrCreateNoise(Noises.ORE_VEININESS);
            this.nA = rs.getOrCreateNoise(Noises.ORE_VEIN_A);
            this.nB = rs.getOrCreateNoise(Noises.ORE_VEIN_B);
            this.nGap = rs.getOrCreateNoise(Noises.ORE_GAP);
            this.oreRand = rs.getOrCreateRandomFactory(ORE_RANDOM_ID);
            this.finalSampler = (generator != null && generator.generatorSettings().is(NoiseGeneratorSettings.OVERWORLD))
                    ? rs.getSampler(generator.generatorSettings().value().noiseRouter().finalDensity())
                    : null;
        }

        /** Pre-carve noise block: density plus aquifer, as vanilla fills the chunk before material rules. */
        boolean isBaseSolid(int x, int y, int z) {
            long key = (((long) x) << 32) ^ (z & 0xFFFFFFFFL);
            net.minecraft.world.level.levelgen.NoiseColumn col;
            synchronized (baseColumns) {
                col = baseColumns.get(key);
            }
            if (col == null) {
                col = generator.getBaseColumn(x, z, heightAcc, rs);
                synchronized (baseColumns) {
                    baseColumns.put(key, col);
                }
            }
            return col.isSolid(y);
        }
    }

    private static final Object LOCK = new Object();
    private static long cachedSeed = Long.MIN_VALUE;
    private static RandomState cachedRandomState = null;
    private static VeinContext cachedCtx = null;

    private static final Map<Long, List<CellOre>> cellTileCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, List<CellOre>> eldest) {
            return size() > MAX_CELL_TILES;
        }
    };

    private static final Map<Long, List<StructureLocation>> macroTileCache = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, List<StructureLocation>> eldest) {
            return size() > MAX_MACRO_TILES;
        }
    };

    private OreVeinLocator() {}

    static void clearCache() {
        synchronized (LOCK) {
            cachedSeed = Long.MIN_VALUE;
            cellTileCache.clear();
            macroTileCache.clear();
        }
    }

    public static List<StructureLocation> findOreVeinsInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            boolean includeIron,
            boolean includeCopper
    ) {
        List<StructureLocation> results = new ArrayList<>();
        if (!includeIron && !includeCopper) {
            return results;
        }

        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        RandomState rs;
        NoiseBasedChunkGenerator generator;
        synchronized (provider) {
            provider.ensureReady(worldSeed, StructureType.Dimension.OVERWORLD);
            rs = provider.getRandomState();
            generator = provider.getActiveGenerator();
        }
        if (rs == null) {
            return results;
        }

        VeinContext ctx;
        synchronized (LOCK) {
            if (cachedSeed != worldSeed) {
                cellTileCache.clear();
                macroTileCache.clear();
                cachedSeed = worldSeed;
                cachedRandomState = null;
                cachedCtx = null;
            }
            if (cachedCtx == null || cachedRandomState != rs) {
                cachedRandomState = rs;
                cachedCtx = new VeinContext(rs, generator);
            }
            ctx = cachedCtx;
        }

        int mMinX = Math.floorDiv(minChunkX, MACRO_TILE_CHUNKS);
        int mMaxX = Math.floorDiv(maxChunkX, MACRO_TILE_CHUNKS);
        int mMinZ = Math.floorDiv(minChunkZ, MACRO_TILE_CHUNKS);
        int mMaxZ = Math.floorDiv(maxChunkZ, MACRO_TILE_CHUNKS);

        for (int mx = mMinX; mx <= mMaxX; mx++) {
            for (int mz = mMinZ; mz <= mMaxZ; mz++) {
                List<StructureLocation> tileVeins = getOrComputeMacroTile(mx, mz, ctx);
                for (StructureLocation loc : tileVeins) {
                    if (loc.chunkX() < minChunkX || loc.chunkX() > maxChunkX
                            || loc.chunkZ() < minChunkZ || loc.chunkZ() > maxChunkZ) {
                        continue;
                    }
                    if ((loc.type() == StructureType.IRON_VEIN && includeIron)
                            || (loc.type() == StructureType.COPPER_VEIN && includeCopper)) {
                        results.add(loc);
                    }
                }
            }
        }
        return results;
    }

    private static List<StructureLocation> getOrComputeMacroTile(int mx, int mz, VeinContext ctx) {
        long macroKey = packKey(mx, mz);
        synchronized (LOCK) {
            List<StructureLocation> cached = macroTileCache.get(macroKey);
            if (cached != null) {
                return cached;
            }
        }

        int tileMinCX = mx * MACRO_TILE_CHUNKS;
        int tileMaxCX = tileMinCX + MACRO_TILE_CHUNKS - 1;
        int tileMinCZ = mz * MACRO_TILE_CHUNKS;
        int tileMaxCZ = tileMinCZ + MACRO_TILE_CHUNKS - 1;

        int tMinX = Math.floorDiv(tileMinCX - HALO_CHUNKS, CELL_TILE_CHUNKS);
        int tMaxX = Math.floorDiv(tileMaxCX + HALO_CHUNKS, CELL_TILE_CHUNKS);
        int tMinZ = Math.floorDiv(tileMinCZ - HALO_CHUNKS, CELL_TILE_CHUNKS);
        int tMaxZ = Math.floorDiv(tileMaxCZ + HALO_CHUNKS, CELL_TILE_CHUNKS);

        List<CellOre> haloCells = new ArrayList<>();
        for (int tx = tMinX; tx <= tMaxX; tx++) {
            for (int tz = tMinZ; tz <= tMaxZ; tz++) {
                haloCells.addAll(getOrComputeCellTile(tx, tz, ctx));
            }
        }

        int qMinX = tileMinCX << 4;
        int qMaxX = (tileMaxCX << 4) + 15;
        int qMinZ = tileMinCZ << 4;
        int qMaxZ = (tileMaxCZ << 4) + 15;

        List<StructureLocation> resolved = new ArrayList<>();
        resolveType(haloCells, true, qMinX, qMaxX, qMinZ, qMaxZ, ctx, resolved);
        resolveType(haloCells, false, qMinX, qMaxX, qMinZ, qMaxZ, ctx, resolved);

        List<StructureLocation> immutable = List.copyOf(resolved);
        synchronized (LOCK) {
            macroTileCache.putIfAbsent(macroKey, immutable);
            return macroTileCache.get(macroKey);
        }
    }

    private static void resolveType(
            List<CellOre> haloCells,
            boolean isIron,
            int qMinX,
            int qMaxX,
            int qMinZ,
            int qMaxZ,
            VeinContext ctx,
            List<StructureLocation> out
    ) {
        List<CellOre> pts = new ArrayList<>();
        for (CellOre c : haloCells) {
            if (c.iron() == isIron) {
                pts.add(c);
            }
        }
        int n = pts.size();
        if (n == 0) {
            return;
        }

        int[] rad16 = new int[n];
        for (int i = 0; i < n; i++) {
            CellOre ci = pts.get(i);
            int sum = 0;
            for (int j = 0; j < n; j++) {
                CellOre cj = pts.get(j);
                int dx = ci.x() - cj.x();
                int dy = ci.y() - cj.y();
                int dz = ci.z() - cj.z();
                if (dx * dx + dy * dy + dz * dz <= 16 * 16) {
                    sum += cj.ores();
                }
            }
            rad16[i] = sum;
        }

        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (u, v) -> {
            int cmp = Integer.compare(rad16[v], rad16[u]);
            if (cmp != 0) return cmp;
            CellOre pu = pts.get(u);
            CellOre pv = pts.get(v);
            cmp = Integer.compare(pu.x(), pv.x());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(pu.z(), pv.z());
            return cmp != 0 ? cmp : Integer.compare(pu.y(), pv.y());
        });

        boolean[] killed = new boolean[n];
        StructureType type = isIron ? StructureType.IRON_VEIN : StructureType.COPPER_VEIN;

        for (int idx : order) {
            if (killed[idx]) {
                continue;
            }
            CellOre p = pts.get(idx);
            int rad48 = 0;
            for (int j = 0; j < n; j++) {
                CellOre cj = pts.get(j);
                int dx = p.x() - cj.x();
                int dy = p.y() - cj.y();
                int dz = p.z() - cj.z();
                if (dx * dx + dy * dy + dz * dz <= NMS_RADIUS * NMS_RADIUS) {
                    rad48 += cj.ores();
                    if (dx * dx + dz * dz < NMS_RADIUS * NMS_RADIUS) {
                        killed[j] = true;
                    }
                }
            }

            int estOres = rad48 * SAMPLE_SCALE;
            if (estOres < MIN_ESTIMATED_ORES) {
                continue;
            }

            int[] snapped = snapToExactOreBlock(p.x(), p.y(), p.z(), isIron, ctx);
            if (snapped == null) {
                continue;
            }
            int bx = snapped[0];
            int by = snapped[1];
            int bz = snapped[2];
            if (bx < qMinX || bx > qMaxX || bz < qMinZ || bz > qMaxZ) {
                continue;
            }

            String size = (estOres >= LARGE_ORE_THRESHOLD) ? " (large)"
                    : (estOres >= MEDIUM_ORE_THRESHOLD ? " (medium)" : " (small)");
            out.add(new StructureLocation(type, bx, by, bz, bx >> 4, bz >> 4, type.getDisplayName() + size));
        }
    }

    private static List<CellOre> getOrComputeCellTile(int tx, int tz, VeinContext ctx) {
        long key = packKey(tx, tz);
        synchronized (LOCK) {
            List<CellOre> cached = cellTileCache.get(key);
            if (cached != null) {
                return cached;
            }
        }

        List<CellOre> computed = List.copyOf(scanCellTile(tx, tz, ctx));
        synchronized (LOCK) {
            cellTileCache.putIfAbsent(key, computed);
            return cellTileCache.get(key);
        }
    }

    private static List<CellOre> scanCellTile(int tx, int tz, VeinContext ctx) {
        int minCX = tx * CELL_TILE_CHUNKS;
        int maxCX = minCX + CELL_TILE_CHUNKS - 1;
        int minCZ = tz * CELL_TILE_CHUNKS;
        int maxCZ = minCZ + CELL_TILE_CHUNKS - 1;

        int gx0 = Math.floorDiv(minCX << 4, 4);
        int gx1 = Math.floorDiv((maxCX << 4) + 15, 4);
        int gz0 = Math.floorDiv(minCZ << 4, 4);
        int gz1 = Math.floorDiv((maxCZ << 4) + 15, 4);
        int nx = gx1 - gx0 + 2;
        int nz = gz1 - gz0 + 2;
        int ny = 16; // Y grid: -64..56 step 8

        float[][][] tGrid = new float[nx][nz][ny];
        for (int ix = 0; ix < nx; ix++) {
            int wx = (gx0 + ix) * 4;
            for (int iz = 0; iz < nz; iz++) {
                int wz = (gz0 + iz) * 4;
                float[] col = tGrid[ix][iz];
                for (int iy = 0; iy < ny; iy++) {
                    int wy = -64 + iy * 8;
                    col[iy] = (wy >= 57) ? 0.0f : ctx.nVein.get(wx * 1.5, wy * 1.5, wz * 1.5);
                }
            }
        }

        float[][][] aGrid = new float[nx][nz][ny];
        float[][][] bGrid = new float[nx][nz][ny];
        boolean[][][] abComputed = new boolean[nx][nz][ny];
        List<CellOre> cells = new ArrayList<>();

        for (int ix = 0; ix < nx - 1; ix++) {
            int wx0 = (gx0 + ix) * 4;
            for (int iz = 0; iz < nz - 1; iz++) {
                int wz0 = (gz0 + iz) * 4;
                for (int iy = 0; iy < ny - 1; iy++) {
                    int wy0 = -64 + iy * 8;
                    int wy1 = wy0 + 8;
                    boolean maybeIron = wy1 > -59 && wy0 < -8;
                    boolean maybeCopper = wy1 > 0 && wy0 < 50;
                    if (!maybeIron && !maybeCopper) {
                        continue;
                    }

                    float t000 = tGrid[ix][iz][iy], t100 = tGrid[ix + 1][iz][iy];
                    float t010 = tGrid[ix][iz][iy + 1], t110 = tGrid[ix + 1][iz][iy + 1];
                    float t001 = tGrid[ix][iz + 1][iy], t101 = tGrid[ix + 1][iz + 1][iy];
                    float t011 = tGrid[ix][iz + 1][iy + 1], t111 = tGrid[ix + 1][iz + 1][iy + 1];
                    float tMin = Math.min(Math.min(Math.min(t000, t100), Math.min(t010, t110)),
                            Math.min(Math.min(t001, t101), Math.min(t011, t111)));
                    float tMax = Math.max(Math.max(Math.max(t000, t100), Math.max(t010, t110)),
                            Math.max(Math.max(t001, t101), Math.max(t011, t111)));

                    boolean passIron = false;
                    if (maybeIron) {
                        int cyLo = Math.max(-59, wy0);
                        int cyHi = Math.min(-9, wy1 - 1);
                        float minTh = Math.min(ironThresh(cyLo), Math.min(ironThresh(cyHi),
                                (cyLo <= -28 && -28 <= cyHi) ? 0.40f : 999f));
                        passIron = (-tMin >= minTh);
                    }
                    boolean passCopper = false;
                    if (maybeCopper) {
                        int cyLo = Math.max(0, wy0);
                        int cyHi = Math.min(49, wy1 - 1);
                        float minTh = Math.min(copperThresh(cyLo), Math.min(copperThresh(cyHi),
                                (cyLo <= 20 && 20 <= cyHi) ? 0.40f : 999f));
                        passCopper = (tMax >= minTh);
                    }
                    if (!passIron && !passCopper) {
                        continue;
                    }

                    for (int dx = 0; dx <= 1; dx++) {
                        for (int dz = 0; dz <= 1; dz++) {
                            for (int dy = 0; dy <= 1; dy++) {
                                if (!abComputed[ix + dx][iz + dz][iy + dy]) {
                                    abComputed[ix + dx][iz + dz][iy + dy] = true;
                                    int cx = (gx0 + ix + dx) * 4;
                                    int cz = (gz0 + iz + dz) * 4;
                                    int cy = -64 + (iy + dy) * 8;
                                    if (cy >= 57) {
                                        aGrid[ix + dx][iz + dz][iy + dy] = 1.0f;
                                        bGrid[ix + dx][iz + dz][iy + dy] = 1.0f;
                                    } else {
                                        aGrid[ix + dx][iz + dz][iy + dy] = ctx.nA.get(cx * 4.0, cy * 4.0, cz * 4.0);
                                        bGrid[ix + dx][iz + dz][iy + dy] = ctx.nB.get(cx * 4.0, cy * 4.0, cz * 4.0);
                                    }
                                }
                            }
                        }
                    }

                    float a000 = aGrid[ix][iz][iy], a100 = aGrid[ix + 1][iz][iy];
                    float a010 = aGrid[ix][iz][iy + 1], a110 = aGrid[ix + 1][iz][iy + 1];
                    float a001 = aGrid[ix][iz + 1][iy], a101 = aGrid[ix + 1][iz + 1][iy];
                    float a011 = aGrid[ix][iz + 1][iy + 1], a111 = aGrid[ix + 1][iz + 1][iy + 1];
                    float aMin = Math.min(Math.min(Math.min(a000, a100), Math.min(a010, a110)),
                            Math.min(Math.min(a001, a101), Math.min(a011, a111)));
                    float aMax = Math.max(Math.max(Math.max(a000, a100), Math.max(a010, a110)),
                            Math.max(Math.max(a001, a101), Math.max(a011, a111)));
                    if (aMin > 0.08f || aMax < -0.08f) {
                        continue;
                    }

                    float b000 = bGrid[ix][iz][iy], b100 = bGrid[ix + 1][iz][iy];
                    float b010 = bGrid[ix][iz][iy + 1], b110 = bGrid[ix + 1][iz][iy + 1];
                    float b001 = bGrid[ix][iz + 1][iy], b101 = bGrid[ix + 1][iz + 1][iy];
                    float b011 = bGrid[ix][iz + 1][iy + 1], b111 = bGrid[ix + 1][iz + 1][iy + 1];
                    float bMin = Math.min(Math.min(Math.min(b000, b100), Math.min(b010, b110)),
                            Math.min(Math.min(b001, b101), Math.min(b011, b111)));
                    float bMax = Math.max(Math.max(Math.max(b000, b100), Math.max(b010, b110)),
                            Math.max(Math.max(b001, b101), Math.max(b011, b111)));
                    if (bMin > 0.08f || bMax < -0.08f) {
                        continue;
                    }

                    int iOres = 0, cOres = 0;
                    int iSX = 0, iSY = 0, iSZ = 0;
                    int cSX = 0, cSY = 0, cSZ = 0;
                    for (int dy = 2; dy < 8; dy += 4) {
                        int y = wy0 + dy;
                        boolean inIronY = passIron && y >= -59 && y < -8;
                        boolean inCopperY = passCopper && y >= 0 && y < 50;
                        if (!inIronY && !inCopperY) {
                            continue;
                        }
                        float fy = dy * 0.125f;
                        float iTh = inIronY ? ironThresh(y) : 999f;
                        float cTh = inCopperY ? copperThresh(y) : 999f;

                        for (int dx = 1; dx < 4; dx += 2) {
                            float fx = dx * 0.25f;
                            int x = wx0 + dx;
                            for (int dz = 1; dz < 4; dz += 2) {
                                float fz = dz * 0.25f;
                                float tog = lerp3(fx, fy, fz, t000, t100, t010, t110, t001, t101, t011, t111);
                                boolean isI = inIronY && (-tog >= iTh);
                                boolean isC = inCopperY && (tog >= cTh);
                                if (!isI && !isC) {
                                    continue;
                                }
                                float va = lerp3(fx, fy, fz, a000, a100, a010, a110, a001, a101, a011, a111);
                                if (Math.abs(va) > 0.08f) {
                                    continue;
                                }
                                float vb = lerp3(fx, fy, fz, b000, b100, b010, b110, b001, b101, b011, b111);
                                if (Math.abs(vb) > 0.08f) {
                                    continue;
                                }

                                int z = wz0 + dz;
                                RandomSource r = ctx.oreRand.at(x, y, z);
                                if (r.nextFloat() > 0.7f) {
                                    continue;
                                }
                                float rich = Math.clamp(Math.abs(tog), 0.4f, 0.6f) - 0.3f;
                                if (r.nextFloat() >= rich) {
                                    continue;
                                }
                                if ((-0.3f - ctx.nGap.get(x, y, z)) >= 0.0f) {
                                    continue;
                                }
                                if (!isSolidStone(x, y, z, ctx)) {
                                    continue;
                                }

                                if (isI) {
                                    iOres++;
                                    iSX += x;
                                    iSY += y;
                                    iSZ += z;
                                } else {
                                    cOres++;
                                    cSX += x;
                                    cSY += y;
                                    cSZ += z;
                                }
                            }
                        }
                    }
                    if (iOres > 0) {
                        cells.add(new CellOre(iSX / iOres, iSY / iOres, iSZ / iOres, true, iOres));
                    }
                    if (cOres > 0) {
                        cells.add(new CellOre(cSX / cOres, cSY / cOres, cSZ / cOres, false, cOres));
                    }
                }
            }
        }
        return cells;
    }

    /**
     * Picks the nearest exact vein ore block to the cell estimate. Carvers run after the noise fill and
     * remove vein ore, so carved voxels are skipped to keep the pin on a block that survives in the world.
     */
    private static int[] snapToExactOreBlock(int px, int py, int pz, boolean isIron, VeinContext ctx) {
        CarvedTerrainHelper.ChunkCarveCache carve = null;
        var lookup = BiomeMapProvider.getInstance().getRegistryLookup();
        if (ctx.generator != null && lookup != null) {
            carve = new CarvedTerrainHelper.ChunkCarveCache(
                    CarvedTerrainHelper.getOrCreateContext(ctx.rs.seed(), ctx.rs, ctx.generator, lookup)
            );
        }
        if (isPinnableOre(px, py, pz, isIron, ctx, carve)) {
            return new int[]{px, py, pz};
        }
        int bestX = 0, bestY = 0, bestZ = 0;
        int bestDistSq = Integer.MAX_VALUE;
        for (int r = 1; r <= 7 && bestDistSq == Integer.MAX_VALUE; r++) {
            for (int ox = -r; ox <= r; ox++) {
                for (int oz = -r; oz <= r; oz++) {
                    for (int oy = -r; oy <= r; oy++) {
                        int d2 = ox * ox + oy * oy + oz * oz;
                        if (d2 >= bestDistSq) {
                            continue;
                        }
                        if (isPinnableOre(px + ox, py + oy, pz + oz, isIron, ctx, carve)) {
                            bestDistSq = d2;
                            bestX = px + ox;
                            bestY = py + oy;
                            bestZ = pz + oz;
                        }
                    }
                }
            }
        }
        return (bestDistSq != Integer.MAX_VALUE) ? new int[]{bestX, bestY, bestZ} : null;
    }

    private static boolean isPinnableOre(int x, int y, int z, boolean isIron, VeinContext ctx, CarvedTerrainHelper.ChunkCarveCache carve) {
        return isExactSolidOre(x, y, z, isIron, ctx) && (carve == null || !carve.isCarved(x, y, z));
    }

    static boolean isExactSolidOre(long worldSeed, int x, int y, int z, boolean isIron) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        RandomState rs;
        NoiseBasedChunkGenerator generator;
        synchronized (provider) {
            if (!provider.ensureReady(worldSeed, StructureType.Dimension.OVERWORLD)) {
                return false;
            }
            rs = provider.getRandomState();
            generator = provider.getActiveGenerator();
        }
        if (rs == null || generator == null) {
            return false;
        }
        return isExactSolidOre(x, y, z, isIron, new VeinContext(rs, generator));
    }

    public static boolean isExactSolidOre(int x, int y, int z, boolean isIron, VeinContext ctx) {
        if (isIron ? (y < -60 || y >= -8) : (y < 0 || y >= 50)) {
            return false;
        }
        float tog = interp(ctx.nVein, x, y, z, 1.5, 1.5, 0.0f);
        if (tog >= -0.4f && tog < 0.4f) {
            return false;
        }
        if (isIron ? !passesIronToggle(tog, y) : !passesCopperToggle(tog, y)) {
            return false;
        }
        float maxAb = Math.max(
                Math.abs(interp(ctx.nA, x, y, z, 4.0, 4.0, 1.0f)),
                Math.abs(interp(ctx.nB, x, y, z, 4.0, 4.0, 1.0f))
        );
        if ((0.08f - maxAb) < 0.0f) {
            return false;
        }
        RandomSource r = ctx.oreRand.at(x, y, z);
        if (r.nextFloat() > 0.7f) {
            return false;
        }
        float rich = Math.clamp(Math.abs(tog), 0.4f, 0.6f) - 0.3f;
        if (r.nextFloat() >= rich) {
            return false;
        }
        if ((-0.3f - ctx.nGap.get(x, y, z)) >= 0.0f) {
            return false;
        }
        return isSolidStone(x, y, z, ctx);
    }

    private static boolean isSolidStone(int x, int y, int z, VeinContext ctx) {
        if (ctx.finalSampler != null) {
            if (ctx.finalSampler.sampleValue(SamplerContext.EMPTY_UNCACHED, x, y, z) > 0.0f) {
                return true;
            }
            // Aquifer barriers keep negative-density voxels solid, and the ore vein material rule still applies there.
            return ctx.generator != null && ctx.isBaseSolid(x, y, z);
        }
        return y < BiomeMapProvider.getInstance().getHeight(x, z);
    }

    private static boolean passesIronToggle(float tog, int y) {
        float edge = Math.clamp(Math.min(-8.0f - y, y - (-60.0f)), 0.0f, 20.0f);
        return ((-tog - 0.4f) + (edge * 0.01f + (-0.2f))) >= 0.0f;
    }

    private static boolean passesCopperToggle(float tog, int y) {
        float edge = Math.clamp(Math.min(50.0f - y, (float) y), 0.0f, 20.0f);
        return ((tog - 0.4f) + (edge * 0.01f + (-0.2f))) >= 0.0f;
    }

    private static float ironThresh(int y) {
        float edge = Math.clamp(Math.min(-8 - y, y + 60), 0, 20);
        return 0.6f - edge * 0.01f;
    }

    private static float copperThresh(int y) {
        float edge = Math.clamp(Math.min(50 - y, y), 0, 20);
        return 0.6f - edge * 0.01f;
    }

    private static float interp(Noise n, int x, int y, int z, double xzS, double yS, float oobVal) {
        int cx = Math.floorDiv(x, 4) * 4;
        int cy = Math.floorDiv(y, 8) * 8;
        int cz = Math.floorDiv(z, 4) * 4;
        return lerp3(
                (x - cx) * 0.25f,
                (y - cy) * 0.125f,
                (z - cz) * 0.25f,
                corner(n, cx, cy, cz, xzS, yS, oobVal),
                corner(n, cx + 4, cy, cz, xzS, yS, oobVal),
                corner(n, cx, cy + 8, cz, xzS, yS, oobVal),
                corner(n, cx + 4, cy + 8, cz, xzS, yS, oobVal),
                corner(n, cx, cy, cz + 4, xzS, yS, oobVal),
                corner(n, cx + 4, cy, cz + 4, xzS, yS, oobVal),
                corner(n, cx, cy + 8, cz + 4, xzS, yS, oobVal),
                corner(n, cx + 4, cy + 8, cz + 4, xzS, yS, oobVal)
        );
    }

    private static float corner(Noise n, int x, int y, int z, double xzS, double yS, float oobVal) {
        return (y < -64 || y >= 57) ? oobVal : n.get(x * xzS, y * yS, z * xzS);
    }

    private static float lerp3(
            float fx, float fy, float fz,
            float c000, float c100, float c010, float c110,
            float c001, float c101, float c011, float c111
    ) {
        float wx0 = 1.0f - fx;
        float wy0 = 1.0f - fy;
        float wz0 = 1.0f - fz;
        float x00 = wx0 * c000 + fx * c100;
        float x01 = wx0 * c001 + fx * c101;
        float x10 = wx0 * c010 + fx * c110;
        float x11 = wx0 * c011 + fx * c111;
        float xz0 = wz0 * x00 + fz * x01;
        float xz1 = wz0 * x10 + fz * x11;
        return wy0 * xz0 + fy * xz1;
    }

    private static long packKey(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }
}
