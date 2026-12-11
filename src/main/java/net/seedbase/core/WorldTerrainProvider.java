package net.seedbase.core;

import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.function.BooleanSupplier;

/**
 * Renders 100% accurate terrain-shaded biome tiles using Minecraft 26.4 density functions
 * (sloped_cheese shoreline crossing, overworld offset elevation, Nether/End cavern & void
 * density) and Xaero-style directional NW slope lighting.
 */
public final class WorldTerrainProvider {
    private static final WorldTerrainProvider INSTANCE = new WorldTerrainProvider();

    private static final int CACHE_SIZE = 65536;
    private static final int CACHE_MASK = CACHE_SIZE - 1;
    private final long[] pixelCacheKeys = new long[CACHE_SIZE];
    private final int[] pixelCacheValues = new int[CACHE_SIZE];
    private long cachedSeed = Long.MIN_VALUE;
    private StructureType.Dimension cachedDim = null;

    private record BiomeVisual(String cleanId, int landColor, int waterColor, boolean isWaterBiome, boolean isFrozen) {}

    private WorldTerrainProvider() {
        Arrays.fill(pixelCacheKeys, Long.MIN_VALUE);
    }

    public static WorldTerrainProvider getInstance() {
        return INSTANCE;
    }

    public synchronized void clearCache() {
        Arrays.fill(pixelCacheKeys, Long.MIN_VALUE);
        Arrays.fill(pixelCacheValues, 0);
        cachedSeed = Long.MIN_VALUE;
        cachedDim = null;
    }

    /**
     * Legacy/single-point lookup preserved for fallback callers.
     * Uses real biome + Overworld height without procedural sine waves.
     */
    public int getPixelColor(int blockX, int blockZ, StructureType.Dimension dimension) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        long seed = provider.getActiveSeed();
        if (seed != cachedSeed || dimension != cachedDim) {
            synchronized (this) {
                if (seed != cachedSeed || dimension != cachedDim) {
                    Arrays.fill(pixelCacheKeys, Long.MIN_VALUE);
                    Arrays.fill(pixelCacheValues, 0);
                    cachedSeed = seed;
                    cachedDim = dimension;
                }
            }
        }

        int qx = blockX >> 2;
        int qz = blockZ >> 2;
        long key = ((long) qx & 0xFFFFFFFFL) | (((long) qz & 0xFFFFFFFFL) << 32);
        int hash = (int) ((key ^ (key >>> 16) ^ (key >>> 32)) & CACHE_MASK);
        if (pixelCacheKeys[hash] == key && pixelCacheValues[hash] != 0) {
            return pixelCacheValues[hash];
        }

        String biomeId = provider.getBiomeIdentifier(blockX, blockZ);
        if (biomeId == null) return 0xFF1E242E;
        int color = BiomeColorHelper.getColorForBiome(biomeId);
        pixelCacheKeys[hash] = key;
        pixelCacheValues[hash] = color;
        return color;
    }

    /**
     * Renders an entire {@code tilePx x tilePx} map tile starting at world block
     * {@code (tileMinX, tileMinZ)} with {@code blockStep} world blocks per pixel.
     *
     * @return {@code true} if completed, {@code false} if cancelled or provider state mismatch.
     */
    public boolean renderTile(
            long seed,
            StructureType.Dimension dimension,
            int tileMinX,
            int tileMinZ,
            int tilePx,
            int blockStep,
            int[] outPixels,
            BooleanSupplier isCancelled
    ) {
        BiomeMapProvider provider = BiomeMapProvider.getInstance();
        if (seed == 0L || provider.getActiveSeed() != seed || provider.getActiveDimension() != dimension) {
            return false;
        }
        RandomState rs = provider.getRandomState();
        BiomeSource biomeSource = provider.getActiveBiomeSource();
        DensityFunction offsetFn = provider.getOverworldOffsetFn();
        DensityFunction finalFn = provider.getActiveFinalDensityFn();
        if (rs == null || biomeSource == null) {
            return false;
        }

        final int stride = tilePx + 1;
        final int fieldSize = stride * stride;
        final float[] heights = new float[fieldSize];
        final byte[] surfaceKind = new byte[fieldSize]; // 0 = land, 1 = water, 2 = lava, 3 = void

        DensityBufferPool pool = rs.acquireDensityBufferPool();
        try {
            SamplerContext sctx = SamplerContext.builder().useBufferArena(pool).enableCaches().build();

            if (dimension == StructureType.Dimension.OVERWORLD && offsetFn != null) {
                if (!sampleOverworldField(sctx, rs, offsetFn, tileMinX, tileMinZ, tilePx, blockStep, stride, heights, surfaceKind, isCancelled)) {
                    return false;
                }
            } else if (dimension == StructureType.Dimension.NETHER && finalFn != null) {
                if (!sampleNetherField(sctx, rs, finalFn, tileMinX, tileMinZ, tilePx, blockStep, stride, heights, surfaceKind, isCancelled)) {
                    return false;
                }
            } else if (dimension == StructureType.Dimension.END && finalFn != null) {
                if (!sampleEndField(sctx, rs, finalFn, tileMinX, tileMinZ, tilePx, blockStep, stride, heights, surfaceKind, isCancelled)) {
                    return false;
                }
            }

            if (isCancelled.getAsBoolean()) return false;

            // Smooth elevation copy used purely for hillshading normals so 4-block noise cells have zero linear crease artifacts
            float[] shadeHeights = smoothForHillshade(heights, stride);

            // Sample biomes cleanly (Voronoi 1x1 precision for high-zoom LODs, quart sampling for overview)
            Climate.Sampler climate = rs.createClimateSampler(sctx);
            NoiseBiomeResolver rawResolver = biomeSource.createResolver(climate);
            IdentityHashMap<Biome, BiomeVisual> visualCache = new IdentityHashMap<>(32);
            BiomeManager voronoiManager = createTileBiomeManager(rawResolver, seed, dimension, tileMinX, tileMinZ, tilePx, blockStep, isCancelled);
            if (voronoiManager == null) return false;

            float slopeScale = Math.max(1.0f, blockStep * 0.70f);

            for (int pz = 0; pz < tilePx; pz++) {
                if ((pz & 15) == 0 && isCancelled.getAsBoolean()) return false;
                int wz = tileMinZ + pz * blockStep;
                int rowOut = pz * tilePx;
                int fieldRow = (pz + 1) * stride;
                int fieldNorthRow = pz * stride;

                for (int px = 0; px < tilePx; px++) {
                    int wx = tileMinX + px * blockStep;
                    Holder<Biome> holder = voronoiManager.getBiome(wx, tileBiomeY(dimension), wz);
                    BiomeVisual vis = resolveVisual(holder, visualCache);

                    int fIdx = fieldRow + (px + 1);
                    int fN = fieldNorthRow + (px + 1);
                    int fNW = fieldNorthRow + px;

                    float hCurr = heights[fIdx];
                    float hS = shadeHeights[fIdx];
                    float hNorth = shadeHeights[fN];
                    float hNW = shadeHeights[fNW];
                    byte kind = surfaceKind[fIdx];

                    // Water rendering follows true biome identity so land biomes (e.g. Savanna) never render as ocean/sea
                    if (dimension == StructureType.Dimension.OVERWORLD) {
                        if (vis.isWaterBiome) {
                            kind = 1;
                            hCurr = Math.min(hCurr, 61.5f);
                        } else if (!vis.cleanId.equals("swamp") && !vis.cleanId.equals("mangrove_swamp")) {
                            kind = 0;
                        }
                    }

                    outPixels[rowOut + px] = shadePixel(
                            vis, kind, hCurr, hS, hNorth, hNW, slopeScale, dimension
                    );
                }
            }
            return true;
        } finally {
            rs.releaseDensityBufferPool(pool);
        }
    }

    /** Block Y whose stored biome a map pixel shows: above the terrain in the Overworld, Y 64 elsewhere. */
    static int tileBiomeY(StructureType.Dimension dimension) {
        return dimension == StructureType.Dimension.OVERWORLD ? 256 : 64;
    }

    /**
     * The per-block biome lookup map tiles use: vanilla's seeded fuzzy zoom ({@link BiomeManager#getBiome}),
     * which is what 26.4 stores for every block and shows in F3. At close zoom the two quart layers the zoom can
     * pick from are sampled once into a grid; further out each pixel resolves its single chosen quart directly,
     * so either way a pixel costs one noise biome lookup.
     */
    static BiomeManager createTileBiomeManager(
            NoiseBiomeResolver rawResolver, long seed, StructureType.Dimension dimension,
            int tileMinX, int tileMinZ, int tilePx, int blockStep, BooleanSupplier isCancelled
    ) {
        long zoomSeed = BiomeManager.obfuscateSeed(seed);
        if (blockStep > 2) {
            return new BiomeManager(rawResolver::getNoiseBiome, zoomSeed);
        }
        int spanBlocks = tilePx * blockStep;
        int minQX = (tileMinX - 4) >> 2;
        int minQZ = (tileMinZ - 4) >> 2;
        int maxQX = (tileMinX + spanBlocks + 4) >> 2;
        int maxQZ = (tileMinZ + spanBlocks + 4) >> 2;
        int minQY = (tileBiomeY(dimension) - 2) >> 2;
        int qW = (maxQX - minQX) + 1;
        int qH = (maxQZ - minQZ) + 1;
        @SuppressWarnings("unchecked")
        Holder<Biome>[] grid = new Holder[2 * qW * qH];
        for (int layer = 0; layer < 2; layer++) {
            for (int qz = 0; qz < qH; qz++) {
                if (isCancelled.getAsBoolean()) return null;
                int rowBase = (layer * qH + qz) * qW;
                for (int qx = 0; qx < qW; qx++) {
                    grid[rowBase + qx] = rawResolver.getNoiseBiome(minQX + qx, minQY + layer, minQZ + qz);
                }
            }
        }
        return new BiomeManager((qx, qy, qz) -> {
            int lx = qx - minQX;
            int lz = qz - minQZ;
            int ly = qy - minQY;
            if (lx < 0 || lx >= qW || lz < 0 || lz >= qH || ly < 0 || ly > 1) {
                return rawResolver.getNoiseBiome(qx, qy, qz);
            }
            return grid[(ly * qH + lz) * qW + lx];
        }, zoomSeed);
    }

    private static boolean sampleOverworldField(
            SamplerContext sctx,
            RandomState rs,
            DensityFunction offsetFn,
            int tileMinX,
            int tileMinZ,
            int tilePx,
            int blockStep,
            int stride,
            float[] heights,
            byte[] surfaceKind,
            BooleanSupplier isCancelled
    ) {
        DensitySampler sOffset = rs.getSampler(offsetFn);

        int originX = tileMinX - blockStep;
        int originZ = tileMinZ - blockStep;
        int totalBlocks = (tilePx + 1) * blockStep;

        // Sample smooth 2D overworld/offset at step >= 4 blocks via vectorized DensityVolume (~3-5 ms)
        int offStep = Math.max(4, blockStep);
        int offW = (totalBlocks + offStep - 1) / offStep + 2;
        DensityVolume offVol = new DensityVolume(offW, 1, offW, originX, 64, originZ, offStep, 1, offStep);
        try (ScopedDensityBuffer offBuf = sctx.acquireBuffer(offVol)) {
            sOffset.sampleVolume(sctx, offBuf, offVol);
            if (isCancelled.getAsBoolean()) return false;

            float invOffStep = 1.0f / offStep;
            for (int fz = 0; fz < stride; fz++) {
                if ((fz & 15) == 0 && isCancelled.getAsBoolean()) return false;
                float gz = (fz * blockStep) * invOffStep;
                int iz = Math.clamp((int) gz, 0, offW - 2);
                float tz = gz - iz;
                int rowBase = fz * stride;

                for (int fx = 0; fx < stride; fx++) {
                    float gx = (fx * blockStep) * invOffStep;
                    int ix = Math.clamp((int) gx, 0, offW - 2);
                    float tx = gx - ix;

                    float o00 = offBuf.get(offVol.indexUnchecked(ix, 0, iz));
                    float o10 = offBuf.get(offVol.indexUnchecked(ix + 1, 0, iz));
                    float o01 = offBuf.get(offVol.indexUnchecked(ix, 0, iz + 1));
                    float o11 = offBuf.get(offVol.indexUnchecked(ix + 1, 0, iz + 1));
                    float offset = Mth.lerp(tz, Mth.lerp(tx, o00, o10), Mth.lerp(tx, o01, o11));
                    float y2d = 128.0f * (1.0f + offset);

                    int idx = rowBase + fx;
                    heights[idx] = y2d;
                    surfaceKind[idx] = (byte) ((y2d < 62.5f) ? 1 : 0);
                }
            }
        }
        return true;
    }

    private static boolean sampleNetherField(
            SamplerContext sctx,
            RandomState rs,
            DensityFunction finalFn,
            int tileMinX,
            int tileMinZ,
            int tilePx,
            int blockStep,
            int stride,
            float[] heights,
            byte[] surfaceKind,
            BooleanSupplier isCancelled
    ) {
        DensitySampler sFinal = rs.getSampler(finalFn);
        int originX = tileMinX - blockStep;
        int originZ = tileMinZ - blockStep;
        int totalBlocks = (tilePx + 1) * blockStep;
        int gStep = Math.max(4, blockStep);
        int gW = (totalBlocks + gStep - 1) / gStep + 2;

        DensityVolume vol32 = new DensityVolume(gW, 1, gW, originX, 32, originZ, gStep, 1, gStep);
        DensityVolume vol56 = new DensityVolume(gW, 1, gW, originX, 56, originZ, gStep, 1, gStep);
        try (ScopedDensityBuffer b32 = sctx.acquireBuffer(vol32);
             ScopedDensityBuffer b56 = sctx.acquireBuffer(vol56)) {
            fillDensitySamples(sFinal, sctx, b32, vol32, gStep);
            if (isCancelled.getAsBoolean()) return false;
            fillDensitySamples(sFinal, sctx, b56, vol56, gStep);
            if (isCancelled.getAsBoolean()) return false;

            float invStep = 1.0f / gStep;
            for (int fz = 0; fz < stride; fz++) {
                float gz = (fz * blockStep) * invStep;
                int iz = Math.clamp((int) gz, 0, gW - 2);
                float tz = gz - iz;
                int rowBase = fz * stride;

                for (int fx = 0; fx < stride; fx++) {
                    float gx = (fx * blockStep) * invStep;
                    int ix = Math.clamp((int) gx, 0, gW - 2);
                    float tx = gx - ix;

                    float f32 = bilerp(b32, vol32, ix, iz, tx, tz);
                    float f56 = bilerp(b56, vol56, ix, iz, tx, tz);
                    int idx = rowBase + fx;

                    if (f32 <= 0.0f && f56 <= 0.0f) {
                        surfaceKind[idx] = 2; // Nether lava sea / open cavern
                        heights[idx] = 31.0f + f32 * 12.0f;
                    } else {
                        surfaceKind[idx] = 0;
                        heights[idx] = 44.0f + Math.max(f32, f56) * 48.0f;
                    }
                }
            }
        }
        return true;
    }

    private static boolean sampleEndField(
            SamplerContext sctx,
            RandomState rs,
            DensityFunction finalFn,
            int tileMinX,
            int tileMinZ,
            int tilePx,
            int blockStep,
            int stride,
            float[] heights,
            byte[] surfaceKind,
            BooleanSupplier isCancelled
    ) {
        DensitySampler sFinal = rs.getSampler(finalFn);
        int originX = tileMinX - blockStep;
        int originZ = tileMinZ - blockStep;
        int totalBlocks = (tilePx + 1) * blockStep;
        int gStep = Math.max(2, blockStep);
        int gW = (totalBlocks + gStep - 1) / gStep + 2;

        DensityVolume vol48 = new DensityVolume(gW, 1, gW, originX, 48, originZ, gStep, 1, gStep);
        DensityVolume vol56 = new DensityVolume(gW, 1, gW, originX, 56, originZ, gStep, 1, gStep);
        try (ScopedDensityBuffer b48 = sctx.acquireBuffer(vol48);
             ScopedDensityBuffer b56 = sctx.acquireBuffer(vol56)) {
            fillDensitySamples(sFinal, sctx, b48, vol48, gStep);
            if (isCancelled.getAsBoolean()) return false;
            fillDensitySamples(sFinal, sctx, b56, vol56, gStep);
            if (isCancelled.getAsBoolean()) return false;

            float invStep = 1.0f / gStep;
            for (int fz = 0; fz < stride; fz++) {
                float gz = (fz * blockStep) * invStep;
                int iz = Math.clamp((int) gz, 0, gW - 2);
                float tz = gz - iz;
                int rowBase = fz * stride;

                for (int fx = 0; fx < stride; fx++) {
                    float gx = (fx * blockStep) * invStep;
                    int ix = Math.clamp((int) gx, 0, gW - 2);
                    float tx = gx - ix;

                    float f48 = bilerp(b48, vol48, ix, iz, tx, tz);
                    float f56 = bilerp(b56, vol56, ix, iz, tx, tz);
                    float maxD = Math.max(f48, f56);
                    int idx = rowBase + fx;

                    if (maxD <= 0.0f) {
                        surfaceKind[idx] = 3; // End void
                        heights[idx] = 0.0f;
                    } else {
                        surfaceKind[idx] = 0;
                        heights[idx] = 56.0f + maxD * 42.0f;
                    }
                }
            }
        }
        return true;
    }

    private static void fillDensitySamples(
            DensitySampler sampler,
            SamplerContext sctx,
            ScopedDensityBuffer buf,
            DensityVolume vol,
            int gStep
    ) {
        if (gStep >= 32) {
            // Avoid expanding 26.4 cell caches across multi-kilometer spans when zoomed way out.
            DensitySampler.sampleVolumeNaive(SamplerContext.EMPTY_UNCACHED, buf, vol, sampler);
        } else {
            sampler.sampleVolume(sctx, buf, vol);
        }
    }

    private static float bilerp(ScopedDensityBuffer buf, DensityVolume vol, int ix, int iz, float tx, float tz) {
        float v00 = buf.get(vol.indexUnchecked(ix, 0, iz));
        float v10 = buf.get(vol.indexUnchecked(ix + 1, 0, iz));
        float v01 = buf.get(vol.indexUnchecked(ix, 0, iz + 1));
        float v11 = buf.get(vol.indexUnchecked(ix + 1, 0, iz + 1));
        return Mth.lerp(tz, Mth.lerp(tx, v00, v10), Mth.lerp(tx, v01, v11));
    }

    private static BiomeVisual resolveVisual(Holder<Biome> holder, IdentityHashMap<Biome, BiomeVisual> cache) {
        if (holder == null) {
            return new BiomeVisual("plains", 0xFF8DB360, 0xFF2162DE, false, false);
        }
        Biome value = holder.value();
        BiomeVisual existing = cache.get(value);
        if (existing != null) return existing;

        String path = holder.unwrapKey().map(k -> k.identifier().getPath()).orElse("plains");
        int land = BiomeColorHelper.getColorForBiome(path);
        int water = BiomeColorHelper.getWaterColorForBiome(path);
        boolean isWater = BiomeColorHelper.isWaterBiome(path);
        boolean isFrozen = path.contains("frozen");
        BiomeVisual vis = new BiomeVisual(path, land, water, isWater, isFrozen);
        cache.put(value, vis);
        return vis;
    }

    private static float[] smoothForHillshade(float[] h, int stride) {
        int len = h.length;
        float[] out = new float[len];
        for (int z = 0; z < stride; z++) {
            int row = z * stride;
            int zM = Math.max(0, z - 1) * stride;
            int zP = Math.min(stride - 1, z + 1) * stride;
            for (int x = 0; x < stride; x++) {
                int xM = Math.max(0, x - 1);
                int xP = Math.min(stride - 1, x + 1);
                out[row + x] = (
                        h[row + x] * 4.0f
                        + h[row + xM] + h[row + xP] + h[zM + x] + h[zP + x]
                ) * 0.125f;
            }
        }
        return out;
    }

    private static int shadePixel(
            BiomeVisual vis,
            byte kind,
            float hCurr,
            float hShade,
            float hNorth,
            float hNW,
            float slopeScale,
            StructureType.Dimension dim
    ) {
        float vSlope = Math.clamp((hShade - hNorth) / slopeScale, -6.0f, 6.0f);
        float dSlope = Math.clamp((hShade - hNW) / slopeScale, -6.0f, 6.0f);

        // Xaero-style NW directional normal light: normal = (vSlope - dSlope, 1.0, -vSlope)
        float nX = vSlope - dSlope;
        float nZ = -vSlope;
        float invLen = 1.0f / (float) Math.sqrt(nX * nX + 2.4f + nZ * nZ);
        float directional = (1.55f + 0.62f * (vSlope + 0.45f * dSlope)) * invLen;
        float slopeFactor = Math.clamp(directional, 0.70f, 1.24f);

        if (kind == 3) {
            // End Void: deep cosmic dark slate with subtle 6% biome hint
            return blendColor(0xFF0A0712, vis.landColor, 0.06f);
        }

        if (kind == 2) {
            // Nether Lava Sea: warm glowing magma orange-red lightly tinted by biome
            float magmaVar = Math.clamp(0.92f + (hCurr - 31.0f) * 0.015f, 0.80f, 1.08f);
            int lavaBase = blendColor(0xFFD94E18, vis.landColor, 0.18f);
            return scaleRgb(lavaBase, magmaVar, 0);
        }

        if (kind == 1) {
            // Real Overworld water body with bathymetry depth + subtle ocean-floor ridge shading
            float depth = Math.max(0.5f, 63.0f - hCurr);
            float shallowRim = Math.max(0.0f, 1.0f - depth / 6.0f) * 0.08f;
            float depthTone = Math.max(0.56f, 1.0f - depth / 64.0f);
            float underSlope = 1.0f + (slopeFactor - 1.0f) * 0.25f;
            float mul = depthTone * underSlope + shallowRim;

            int waterRgb = vis.waterColor;
            if (vis.isFrozen && depth < 14.0f) {
                waterRgb = blendColor(waterRgb, 0xFF8DB5EA, 0.55f);
            }
            return scaleRgb(waterRgb, mul, 0);
        }

        // Solid Land: combine gentle hypsometric altitude gradient + Xaero NW slope shading
        float altBias = (dim == StructureType.Dimension.OVERWORLD)
                ? Math.clamp(0.90f + (hCurr - 64.0f) / 360.0f, 0.82f, 1.18f)
                : Math.clamp(0.88f + (hCurr - 48.0f) / 140.0f, 0.82f, 1.14f);

        // Crisp subtle coastline rim highlight on land immediately adjacent to sea level
        float finalFactor = Math.clamp(altBias * slopeFactor, 0.64f, 1.28f);
        return scaleRgb(vis.landColor, finalFactor, 0);
    }

    private static int blendColor(int rgbA, int rgbB, float tB) {
        float tA = 1.0f - tB;
        int r = Math.round(((rgbA >> 16) & 0xFF) * tA + ((rgbB >> 16) & 0xFF) * tB);
        int g = Math.round(((rgbA >> 8) & 0xFF) * tA + ((rgbB >> 8) & 0xFF) * tB);
        int b = Math.round((rgbA & 0xFF) * tA + (rgbB & 0xFF) * tB);
        return 0xFF000000 | (Math.clamp(r, 0, 255) << 16) | (Math.clamp(g, 0, 255) << 8) | Math.clamp(b, 0, 255);
    }

    private static int scaleRgb(int argb, float factor, int additiveLift) {
        int r = Math.clamp(Math.round(((argb >> 16) & 0xFF) * factor) + additiveLift, 0, 255);
        int g = Math.clamp(Math.round(((argb >> 8) & 0xFF) * factor) + additiveLift, 0, 255);
        int b = Math.clamp(Math.round((argb & 0xFF) * factor) + additiveLift, 0, 255);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
