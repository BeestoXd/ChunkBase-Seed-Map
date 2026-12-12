package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Exact vanilla 26.4 PlacedFeature locators for Overworld underground and surface features:
 * Amethyst Geode, Fossils (upper coal / lower diamond), Desert Well, and Lava Pools
 * (surface & underground lakes) evaluated against post-carve terrain and aquifers.
 */
final class WorldFeatureLocator {
    private static final int MAX_CACHED_CHUNKS = 1024;
    private static final int BIT_GEODE = 1;
    private static final int BIT_FOSSIL = 2;
    public static final String COAL_FOSSIL = "Coal Fossil";
    public static final String DIAMOND_FOSSIL = "Diamond Fossil";
    /** lake_lava_surface and lake_lava_underground. */
    public static final String SURFACE_LAVA_POOL = "Surface Lava Pool";
    public static final String UNDERGROUND_LAVA_LAKE = "Underground Lava Lake";
    private static final int BIT_WELL = 4;
    private static final int BIT_LAVA = 8;

    private static final Set<String> FOSSIL_BIOMES = Set.of("desert", "swamp", "mangrove_swamp");
    private static final String[] FOSSIL_TEMPLATES = {
            "fossil/spine_1", "fossil/spine_2", "fossil/spine_3", "fossil/spine_4",
            "fossil/skull_1", "fossil/skull_2", "fossil/skull_3", "fossil/skull_4"
    };

    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> GEODE_CACHE = createChunkCache();
    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> FOSSIL_CACHE = createChunkCache();
    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> WELL_CACHE = createChunkCache();
    private static final Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> LAVA_CACHE = createChunkCache();

    private record MissingChunk(int cx, int cz, ExactStructureHelper.ChunkSeedKey key, int mask) {}

    private static Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> createChunkCache() {
        return ExactStructureHelper.createLruMap(MAX_CACHED_CHUNKS);
    }

    private WorldFeatureLocator() {}

    static List<StructureCalculator.StructureLocation> findInRegion(
            long worldSeed,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            boolean wantGeode,
            boolean wantFossil,
            boolean wantWell,
            boolean wantLava
    ) {
        List<StructureCalculator.StructureLocation> results = new ArrayList<>();
        if (!wantGeode && !wantFossil && !wantWell && !wantLava) {
            return results;
        }

        List<MissingChunk> missing = null;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                var key = new ExactStructureHelper.ChunkSeedKey(worldSeed, cx, cz);
                int mask = 0;
                if (wantGeode) mask |= readCacheOrMask(GEODE_CACHE, key, BIT_GEODE, results);
                if (wantFossil) mask |= readCacheOrMask(FOSSIL_CACHE, key, BIT_FOSSIL, results);
                if (wantWell) mask |= readCacheOrMask(WELL_CACHE, key, BIT_WELL, results);
                if (wantLava) mask |= readCacheOrMask(LAVA_CACHE, key, BIT_LAVA, results);
                if (mask != 0) {
                    if (missing == null) missing = new ArrayList<>();
                    missing.add(new MissingChunk(cx, cz, key, mask));
                }
            }
        }
        if (missing == null) {
            return results;
        }

        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        ExactStructureHelper.BiomeContext ctx;
        HolderLookup.Provider lookup;
        RandomState rs;
        NoiseBasedChunkGenerator generator;
        synchronized (provider) {
            provider.ensureReady(worldSeed, StructureType.Dimension.OVERWORLD);
            ctx = ExactStructureHelper.createBiomeContext();
            lookup = provider.getRegistryLookup();
            rs = provider.getRandomState();
            generator = provider.getActiveGenerator();
        }
        if (ctx == null || lookup == null || rs == null || generator == null
                || !generator.generatorSettings().is(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD)) {
            return results;
        }

        CarvedTerrainHelper.CarvedContext cctx = CarvedTerrainHelper.getOrCreateContext(worldSeed, rs, generator, lookup);
        int stepLakes = GenerationStep.Decoration.LAKES.ordinal();
        int stepLocalMod = GenerationStep.Decoration.LOCAL_MODIFICATIONS.ordinal();
        int stepUnderground = GenerationStep.Decoration.UNDERGROUND_STRUCTURES.ordinal();
        int stepSurface = GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal();

        HolderGetter<Block> blockLookup = lookup.lookupOrThrow(Registries.BLOCK);
        BiomeManager biomeMgr = new BiomeManager(ctx.biomeResolver(), BiomeManager.obfuscateSeed(worldSeed));
        WorldgenRandom rand = new WorldgenRandom(new XoroshiroRandomSource(0L));

        DensitySampler finalSampler = cctx.acquireFinalDensitySampler();
        DensityBufferPool pool = cctx.acquireBufferPool();
        SamplerContext sctx = SamplerContext.builder().useBufferArena(pool).enableCaches().build();
        CarvedTerrainHelper.ChunkCarveCache carveCache = new CarvedTerrainHelper.ChunkCarveCache(cctx);
        List<StructureCalculator.StructureLocation> buf = new ArrayList<>(2);

        try (CarvedTerrainHelper.ChunkAquiferCache aqCache = new CarvedTerrainHelper.ChunkAquiferCache(cctx.rs, cctx.ngs)) {
            CarvedTerrainHelper.BlockStateLookup blocks =
                    (wx, wy, wz) -> aqCache.samplePostCarveState(finalSampler, sctx, carveCache, wx, wy, wz);

            for (MissingChunk mc : missing) {
                int cx = mc.cx;
                int cz = mc.cz;
                int originX = cx << 4;
                int originZ = cz << 4;
                long decSeed = rand.setDecorationSeed(worldSeed, originX, originZ);

                if ((mc.mask & BIT_GEODE) != 0) {
                    buf.clear();
                    locateGeode(cctx, blocks, rand, decSeed, stepLocalMod, originX, originZ, cx, cz, buf);
                    if (!buf.isEmpty()) {
                        // Trail ruins and trial chambers are placed in the next step and overwrite a geode
                        // whose middle they cover; the game then has no geode there.
                        UndergroundStructureOverlay.TileStarts later =
                                UndergroundStructureOverlay.findIntersectingStarts(cctx, ctx, cx, cz, 1);
                        if (!later.isEmpty()) {
                            buf.removeIf(g -> later.intersectsBox(g.blockX(), g.blockY(), g.blockZ(), g.blockX(), g.blockY(), g.blockZ()));
                        }
                    }
                    commitCache(GEODE_CACHE, mc.key, buf, results);
                }
                if ((mc.mask & BIT_FOSSIL) != 0) {
                    buf.clear();
                    // fossil_upper places fossil_coal and fossil_lower places fossil_diamonds (#66).
                    locateFossil(ctx, biomeMgr, blockLookup, blocks, rand, decSeed, cctx.idxFossilUpper, 0, 319, stepUnderground, originX, originZ, cx, cz, buf, COAL_FOSSIL);
                    locateFossil(ctx, biomeMgr, blockLookup, blocks, rand, decSeed, cctx.idxFossilLower, -64, -8, stepUnderground, originX, originZ, cx, cz, buf, DIAMOND_FOSSIL);
                    commitCache(FOSSIL_CACHE, mc.key, buf, results);
                }
                if ((mc.mask & BIT_WELL) != 0) {
                    buf.clear();
                    locateDesertWell(ctx, cctx, biomeMgr, blocks, rand, decSeed, stepSurface, originX, originZ, cx, cz, buf);
                    commitCache(WELL_CACHE, mc.key, buf, results);
                }
                if ((mc.mask & BIT_LAVA) != 0) {
                    buf.clear();
                    boolean addedSurface = locateLavaSurface(ctx, cctx, biomeMgr, blocks, rand, decSeed, stepLakes, originX, originZ, cx, cz, buf);
                    if (!addedSurface) {
                        locateLavaUnderground(ctx, cctx, biomeMgr, blocks, rand, decSeed, stepLakes, originX, originZ, cx, cz, buf);
                    }
                    commitCache(LAVA_CACHE, mc.key, buf, results);
                }
            }
        } finally {
            cctx.releaseBufferPool(pool);
        }
        return results;
    }

    private static int readCacheOrMask(
            Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> cache,
            ExactStructureHelper.ChunkSeedKey key,
            int bit,
            List<StructureCalculator.StructureLocation> out
    ) {
        List<StructureCalculator.StructureLocation> cached = cache.get(key);
        if (cached != null) {
            if (!cached.isEmpty()) {
                out.addAll(cached);
            }
            return 0;
        }
        return bit;
    }

    private static void commitCache(
            Map<ExactStructureHelper.ChunkSeedKey, List<StructureCalculator.StructureLocation>> cache,
            ExactStructureHelper.ChunkSeedKey key,
            List<StructureCalculator.StructureLocation> buf,
            List<StructureCalculator.StructureLocation> out
    ) {
        List<StructureCalculator.StructureLocation> immutable = buf.isEmpty() ? List.of() : List.copyOf(buf);
        cache.put(key, immutable);
        if (!immutable.isEmpty()) {
            out.addAll(immutable);
        }
    }

    private static void locateGeode(
            CarvedTerrainHelper.CarvedContext cctx,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            long decSeed,
            int stepOrd,
            int originX,
            int originZ,
            int cx,
            int cz,
            List<StructureCalculator.StructureLocation> out
    ) {
        rand.setFeatureSeed(decSeed, cctx.idxAmethystGeode, stepOrd);
        if (rand.nextFloat() >= 1.0f / 24.0f) return;

        int wx = originX + rand.nextInt(16);
        int wz = originZ + rand.nextInt(16);
        int wy = Mth.randomBetweenInclusive(rand, -58, 30);

        CarvedTerrainHelper.GeodePlacement gp =
                CarvedTerrainHelper.GeodePlacement.evaluate(cctx, rand, wx, wy, wz, blocks);
        if (gp == null) {
            return;
        }
        if (!survivesNeighbourGeodes(cctx, blocks, stepOrd, cx, cz, gp)) {
            return;
        }
        out.add(new StructureCalculator.StructureLocation(
                StructureType.AMETHYST_GEODE, gp.centerX(), gp.centerY(), gp.centerZ(), cx, cz
        ));
    }

    /**
     * GeodeFeature checks its distribution points (origin + 4..6 on each axis) and gives up when more than
     * one is air or an invalid block. Two things the terrain model in GeodePlacement misses (issue #15):
     * packed ice in ice caves, and a neighbouring geode's hollow. Which of two neighbouring chunks is
     * decorated first is not fixed by the seed, so a geode is kept only if it also forms when every
     * neighbouring geode is placed before it.
     */
    private static boolean survivesNeighbourGeodes(
            CarvedTerrainHelper.CarvedContext cctx,
            CarvedTerrainHelper.BlockStateLookup blocks,
            int stepOrd,
            int cx,
            int cz,
            CarvedTerrainHelper.GeodePlacement gp
    ) {
        int minY = cctx.ngs.noiseSettings().minY();
        int maxY = minY + cctx.ngs.noiseSettings().height() - 1;
        // Ice caves fill their bands with packed ice, which GeodeFeature refuses like water or lava, but the
        // post-carve terrain model above only knows stone. In cold cells read the points from the exact
        // vanilla terrain (material rules included) instead.
        CarvedTerrainHelper.BlockStateLookup pointBlocks = blocks;
        IceCaveLocator.Sim ice = IceCaveLocator.getSim(cctx.seed);
        if (ice != null && ice.cellMayHaveIceCaves(Math.floorDiv(cx, IceCaveLocator.CELL_CHUNKS), Math.floorDiv(cz, IceCaveLocator.CELL_CHUNKS))) {
            pointBlocks = (x, y, z) -> ice.engine.terrainChunk(x >> 4, z >> 4).getBlockState(new net.minecraft.core.BlockPos(x, y, z));
        }
        int invalid = 0;
        boolean[] pointInvalid = new boolean[gp.px().length];
        for (int i = 0; i < gp.px().length; i++) {
            pointInvalid[i] = gp.py()[i] < minY || gp.py()[i] > maxY
                    || CarvedTerrainHelper.isGeodeInvalidBlock(pointBlocks.getBlock(gp.px()[i], gp.py()[i], gp.pz()[i]));
            if (pointInvalid[i]) invalid++;
        }
        if (invalid > 1) {
            return false;
        }
        WorldgenRandom nr = new WorldgenRandom(new XoroshiroRandomSource(0L));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int ncx = cx + dx, ncz = cz + dz;
                long seed = nr.setDecorationSeed(cctx.seed, ncx << 4, ncz << 4);
                nr.setFeatureSeed(seed, cctx.idxAmethystGeode, stepOrd);
                if (nr.nextFloat() >= 1.0f / 24.0f) continue;
                int nx = (ncx << 4) + nr.nextInt(16);
                int nz = (ncz << 4) + nr.nextInt(16);
                int ny = Mth.randomBetweenInclusive(nr, -58, 30);
                // A geode reaches at most a few blocks past its points, so origins more than 16 apart on any
                // axis can't touch each other's check points.
                if (Math.abs(nx - gp.originX()) > 16 || Math.abs(ny - gp.originY()) > 16 || Math.abs(nz - gp.originZ()) > 16) continue;
                CarvedTerrainHelper.GeodePlacement other = CarvedTerrainHelper.GeodePlacement.evaluate(cctx, nr, nx, ny, nz, blocks);
                if (other == null || pointBlocks != blocks && invalidPoints(other, pointBlocks, minY, maxY) > 1) continue;
                for (int i = 0; i < gp.px().length; i++) {
                    if (!pointInvalid[i] && other.classifyBlock(cctx.geodeNoise, gp.px()[i], gp.py()[i], gp.pz()[i]) == CarvedTerrainHelper.GEODE_AIR) {
                        pointInvalid[i] = true;
                        if (++invalid > 1) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static int invalidPoints(
            CarvedTerrainHelper.GeodePlacement gp, CarvedTerrainHelper.BlockStateLookup blocks, int minY, int maxY
    ) {
        int n = 0;
        for (int i = 0; i < gp.px().length; i++) {
            if (gp.py()[i] < minY || gp.py()[i] > maxY
                    || CarvedTerrainHelper.isGeodeInvalidBlock(blocks.getBlock(gp.px()[i], gp.py()[i], gp.pz()[i]))) {
                n++;
            }
        }
        return n;
    }

    private static void locateFossil(
            ExactStructureHelper.BiomeContext ctx,
            BiomeManager biomeMgr,
            HolderGetter<Block> blockLookup,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            long decSeed,
            int featIdx,
            int minY,
            int maxY,
            int stepOrd,
            int originX,
            int originZ,
            int cx,
            int cz,
            List<StructureCalculator.StructureLocation> out,
            String name
    ) {
        rand.setFeatureSeed(decSeed, featIdx, stepOrd);
        if (rand.nextFloat() >= 1.0f / 64.0f) return;

        int wx = originX + rand.nextInt(16);
        int wz = originZ + rand.nextInt(16);
        int wy = Mth.randomBetweenInclusive(rand, minY, maxY);

        String biomeId = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, wy, wz)));
        if (!FOSSIL_BIOMES.contains(biomeId)) return;

        Rotation rot = Rotation.getRandom(rand);
        int tplIdx = rand.nextInt(FOSSIL_TEMPLATES.length);
        StructureTemplate tpl = JigsawStructureLocator.loadTemplate(
                blockLookup, Identifier.withDefaultNamespace(FOSSIL_TEMPLATES[tplIdx])
        );
        if (tpl == null) return;

        Vec3i size = tpl.getSize(rot);
        BlockPos minXZ = new BlockPos(wx - size.getX() / 2, wy, wz - size.getZ() / 2);
        int lowestY = wy;
        int minWorldY = ctx.heightAcc().getMinY();
        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dz = 0; dz < size.getZ(); dz++) {
                int bx = minXZ.getX() + dx;
                int bz = minXZ.getZ() + dz;
                int occY = ExactStructureHelper.getOceanFloorOccupiedY(ctx, bx, bz);
                while (occY >= minWorldY) {
                    BlockState top = blocks.getBlock(bx, occY, bz);
                    if (!top.isAir() && top.getFluidState().isEmpty()) {
                        break;
                    }
                    occY--;
                }
                int floorFreeY = occY + 1;
                if (floorFreeY < lowestY) {
                    lowestY = floorFreeY;
                }
            }
        }
        int finalY = Math.max(lowestY - 15 - rand.nextInt(10), ctx.heightAcc().getMinY() + 10);
        BlockPos zeroPos = tpl.getZeroPositionWithTransform(minXZ.atY(finalY), Mirror.NONE, rot);
        BoundingBox bb = tpl.getBoundingBox(new StructurePlaceSettings().setRotation(rot), zeroPos);

        int[] xs = {bb.minX(), bb.maxX()};
        int[] ys = {bb.minY(), bb.maxY()};
        int[] zs = {bb.minZ(), bb.maxZ()};
        int emptyCorners = 0;
        for (int bx : xs) {
            for (int bz : zs) {
                for (int by : ys) {
                    if (by < ctx.heightAcc().getMinY() || by > ctx.heightAcc().getMaxY()) {
                        emptyCorners++;
                    } else {
                        BlockState st = blocks.getBlock(bx, by, bz);
                        if (st.isAir() || st.is(Blocks.WATER) || st.is(Blocks.LAVA)) {
                            emptyCorners++;
                        }
                    }
                    if (emptyCorners > 4) return;
                }
            }
        }

        BlockPos center = bb.getCenter();
        out.add(new StructureCalculator.StructureLocation(
                StructureType.FOSSIL, center.getX(), center.getY(), center.getZ(), cx, cz, name
        ));
    }

    private static void locateDesertWell(
            ExactStructureHelper.BiomeContext ctx,
            CarvedTerrainHelper.CarvedContext cctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            long decSeed,
            int stepOrd,
            int originX,
            int originZ,
            int cx,
            int cz,
            List<StructureCalculator.StructureLocation> out
    ) {
        rand.setFeatureSeed(decSeed, cctx.idxDesertWell, stepOrd);
        if (rand.nextFloat() >= 1.0f / 1000.0f) return;

        int wx = originX + rand.nextInt(16);
        int wz = originZ + rand.nextInt(16);
        int minY = ctx.heightAcc().getMinY();
        int freeY = ctx.generator().getFirstFreeHeight(
                wx, wz, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState()
        );
        if (freeY <= minY) return;

        // Biome filter can fail quickly before evaluating post-carve blocks
        String biomeId = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, freeY - 1, wz)));
        if (!"desert".equals(biomeId)) return;

        // Post-carve MOTION_BLOCKING surface drops if a cave/canyon carved the top column
        int wy = freeY - 1;
        while (wy >= minY && blocks.getBlock(wx, wy, wz).isAir()) {
            wy--;
        }
        if (wy <= minY + 4) return;

        BlockState top = blocks.getBlock(wx, wy, wz);
        if (top.isAir() || !top.getFluidState().isEmpty()) return;

        // Replicate placed_feature/desert_well.json biome check at MOTION_BLOCKING - 1 and sand predicate
        String biomeAtTarget = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, wy, wz)));
        if (!"desert".equals(biomeAtTarget)) return;
        if (!isPreCarveDesertSand(ctx, wx, wy, wz, freeY)) return;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -2; dy <= -1; dy++) {
                    if (blocks.getBlock(wx + dx, wy + dy, wz + dz).isAir()) {
                        return;
                    }
                }
            }
        }

        out.add(new StructureCalculator.StructureLocation(
                StructureType.DESERT_WELL, wx, wy, wz, cx, cz
        ));
    }

    private static boolean isPreCarveDesertSand(
            ExactStructureHelper.BiomeContext ctx, int x, int targetY, int z, int wgSurfFreeY
    ) {
        var rs = ctx.randomState();
        var gen = ctx.generator();
        var height = ctx.heightAcc();
        int minY = height.getMinY();
        int maxY = height.getMaxY();

        double surfNoise = rs.getOrCreateNoise(Noises.SURFACE).get(x, 0.0, z);
        double randJitter = gen.generatorSettings().value().getRandomSource()
                .newInstance(rs.seed()).forkPositional().at(x, 0, z).nextDouble();
        int surfaceDepth = (int) (surfNoise * 2.75 + 3.0 + randJitter * 0.25);

        float rawPrelim = rs.samplersWithContext(SamplerContext.EMPTY_UNCACHED)
                .sampleValue(rs.materialSystem().preliminarySurfaceFunction(), x, 0, z);
        int prelimY = Mth.floor(rawPrelim) + surfaceDepth - 8;
        if (targetY < prelimY) {
            return false;
        }

        NoiseColumn col = gen.getBaseColumn(x, z, height, rs);
        if (!col.isSolid(targetY) || targetY - 1 < minY || !col.isSolid(targetY - 1)) {
            return false;
        }

        int topStart = Math.min(maxY - 1, Math.max(minY, wgSurfFreeY + 1));
        int stoneDepthAbove = 0;
        int waterHeight = Integer.MIN_VALUE;
        for (int y = topStart; y >= targetY; y--) {
            if (col.isEmpty(y)) {
                stoneDepthAbove = 0;
                waterHeight = Integer.MIN_VALUE;
            } else if (!col.isSolid(y)) {
                if (waterHeight == Integer.MIN_VALUE) {
                    waterHeight = y + 1;
                }
            } else {
                stoneDepthAbove++;
            }
        }
        boolean notUnderDeepWater = waterHeight == Integer.MIN_VALUE
                || (targetY + stoneDepthAbove >= waterHeight - 6 - surfaceDepth);
        return notUnderDeepWater && stoneDepthAbove <= 1 + surfaceDepth;
    }

    private static boolean locateLavaSurface(
            ExactStructureHelper.BiomeContext ctx,
            CarvedTerrainHelper.CarvedContext cctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            long decSeed,
            int stepOrd,
            int originX,
            int originZ,
            int cx,
            int cz,
            List<StructureCalculator.StructureLocation> out
    ) {
        rand.setFeatureSeed(decSeed, cctx.idxLavaSurface, stepOrd);
        if (rand.nextFloat() >= 1.0f / 200.0f) return false;

        int wx = originX + rand.nextInt(16);
        int wz = originZ + rand.nextInt(16);
        int wy = ctx.generator().getFirstFreeHeight(
                wx, wz, Heightmap.Types.WORLD_SURFACE_WG, ctx.heightAcc(), ctx.randomState()
        );
        if (wy <= ctx.heightAcc().getMinY() + 4) return false;

        String biomeId = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, wy, wz)));
        if ("deep_dark".equals(biomeId)) return false;
        if (!checkLakePlacement(ctx, blocks, rand, wx, wy, wz)) return false;

        out.add(new StructureCalculator.StructureLocation(
                StructureType.LAVA_POOL, wx, wy, wz, cx, cz, SURFACE_LAVA_POOL
        ));
        return true;
    }

    private static void locateLavaUnderground(
            ExactStructureHelper.BiomeContext ctx,
            CarvedTerrainHelper.CarvedContext cctx,
            BiomeManager biomeMgr,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            long decSeed,
            int stepOrd,
            int originX,
            int originZ,
            int cx,
            int cz,
            List<StructureCalculator.StructureLocation> out
    ) {
        rand.setFeatureSeed(decSeed, cctx.idxLavaUnderground, stepOrd);
        if (rand.nextFloat() >= 1.0f / 9.0f) return;

        int wx = originX + rand.nextInt(16);
        int wz = originZ + rand.nextInt(16);
        int maxY = ctx.heightAcc().getMaxY();
        int y = Mth.randomBetweenInclusive(rand, 0, maxY);

        int minY = ctx.heightAcc().getMinY();
        boolean hit = false;
        for (int step = 0; step < 32; step++) {
            if (!blocks.getBlock(wx, y, wz).isAir() && y - 5 >= minY) {
                hit = true;
                break;
            }
            y--;
            if (ctx.heightAcc().isOutsideBuildHeight(y)) {
                return;
            }
        }
        if (!hit && (blocks.getBlock(wx, y, wz).isAir() || y - 5 < minY)) {
            return;
        }
        if (y <= minY + 4) return;

        int occY = ExactStructureHelper.getOceanFloorOccupiedY(ctx, wx, wz);
        while (occY >= minY) {
            BlockState top = blocks.getBlock(wx, occY, wz);
            if (!top.isAir() && top.getFluidState().isEmpty()) {
                break;
            }
            occY--;
        }
        int oceanFloorFreeY = occY + 1;
        if (y > oceanFloorFreeY - 5) return;

        String biomeId = ExactStructureHelper.biomeId(biomeMgr.getBiome(new BlockPos(wx, y, wz)));
        if ("deep_dark".equals(biomeId)) return;
        if (!checkLakePlacement(ctx, blocks, rand, wx, y, wz)) return;

        out.add(new StructureCalculator.StructureLocation(
                StructureType.LAVA_POOL, wx, y, wz, cx, cz, UNDERGROUND_LAVA_LAKE
        ));
    }

    private static boolean checkLakePlacement(
            ExactStructureHelper.BiomeContext ctx,
            CarvedTerrainHelper.BlockStateLookup blocks,
            WorldgenRandom rand,
            int wx,
            int wy,
            int wz
    ) {
        int ox = wx - 8;
        int oy = wy - 4;
        int oz = wz - 8;
        boolean[] mask = new boolean[16 * 16 * 8];
        int count = rand.nextInt(4) + 4;
        for (int i = 0; i < count; i++) {
            double rx = rand.nextDouble() * 6.0 + 3.0;
            double ry = rand.nextDouble() * 4.0 + 2.0;
            double rz = rand.nextDouble() * 6.0 + 3.0;
            double cx = rand.nextDouble() * (16.0 - rx - 2.0) + 1.0 + rx / 2.0;
            double cy = rand.nextDouble() * (8.0 - ry - 4.0) + 2.0 + ry / 2.0;
            double cz = rand.nextDouble() * (16.0 - rz - 2.0) + 1.0 + rz / 2.0;
            for (int x = 1; x < 15; x++) {
                for (int z = 1; z < 15; z++) {
                    for (int y = 1; y < 7; y++) {
                        double dx = (x - cx) / (rx / 2.0);
                        double dy = (y - cy) / (ry / 2.0);
                        double dz = (z - cz) / (rz / 2.0);
                        if (dx * dx + dy * dy + dz * dz < 1.0) {
                            mask[(x * 16 + z) * 8 + y] = true;
                        }
                    }
                }
            }
        }

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y < 8; y++) {
                    int idx = (x * 16 + z) * 8 + y;
                    boolean border = !mask[idx] && (
                            (x < 15 && mask[((x + 1) * 16 + z) * 8 + y]) ||
                            (x > 0 && mask[((x - 1) * 16 + z) * 8 + y]) ||
                            (z < 15 && mask[(x * 16 + z + 1) * 8 + y]) ||
                            (z > 0 && mask[(x * 16 + z - 1) * 8 + y]) ||
                            (y < 7 && mask[(x * 16 + z) * 8 + y + 1]) ||
                            (y > 0 && mask[(x * 16 + z) * 8 + y - 1])
                    );
                    if (!border) continue;
                    int py = oy + y;
                    if (py < ctx.heightAcc().getMinY() || py > ctx.heightAcc().getMaxY()) return false;
                    BlockState st = blocks.getBlock(ox + x, py, oz + z);
                    if (y >= 4 && st.liquid()) return false;
                    if (y < 4 && !st.isSolid() && !st.is(Blocks.LAVA)) return false;
                }
            }
        }
        return true;
    }
}
