package net.seedbase.core;

/**
 * Exact vanilla 26.3 Slime Chunk locator matching {@code WorldgenRandom.seedSlimeChunk}
 * and {@code BitRandomSource.nextInt(10)}. Preserves 32-bit int overflow in chunkX/chunkZ
 * multiplications before widening to long, matching vanilla past |chunkX| >= 21 (~336 blocks).
 */
public final class SlimeChunkCalculator {
    private static final long SLIME_SALT = 0x3AD8025FL; // 987234911L
    private static final long LCG_MULTIPLIER = 0x5DEECE66DL;
    private static final long LCG_ADDEND = 0xBL;
    private static final long LCG_MASK = (1L << 48) - 1L;
    private static final int DEFAULT_SLIME_SPAWN_Y = 39;

    private SlimeChunkCalculator() {}

    /**
     * Determines whether the given Overworld chunk coordinate is a Slime Chunk.
     * Bit-for-bit identical to vanilla 26.3 {@code WorldgenRandom.seedSlimeChunk(chunkX, chunkZ, worldSeed, 987234911L).nextInt(10) == 0}.
     */
    public static boolean isSlimeChunk(long worldSeed, int chunkX, int chunkZ) {
        if (worldSeed == 0L) {
            return false;
        }
        // Vanilla performs (int)(cx * cx * 0x4c1906), (int)(cx * 0x5ac0db), (long)(cz * cz) * 0x4307a7L, (int)(cz * 0x5f24f).
        long rawSeed = (worldSeed
                + (long) (chunkX * chunkX * 0x4C1906)
                + (long) (chunkX * 0x5AC0DB)
                + (long) (chunkZ * chunkZ) * 0x4307A7L
                + (long) (chunkZ * 0x5F24F)) ^ SLIME_SALT;

        long state = (rawSeed ^ LCG_MULTIPLIER) & LCG_MASK;
        int r;
        int v;
        do {
            state = (state * LCG_MULTIPLIER + LCG_ADDEND) & LCG_MASK;
            r = (int) (state >>> 17);
            v = r % 10;
        } while (r - v + 9 < 0);
        return v == 0;
    }

    /**
     * Finds the nearest Slime Chunk within {@code maxSearchRadiusBlocks} by expanding
     * Chebyshev chunk rings outward from {@code (originX, originZ)}.
     */
    public static StructureCalculator.StructureLocation findNearestSlimeChunk(
            long worldSeed, int originX, int originZ, int maxSearchRadiusBlocks
    ) {
        if (worldSeed == 0L) {
            return null;
        }
        int originCx = originX >> 4;
        int originCz = originZ >> 4;
        int maxRadiusChunks = Math.max(0, maxSearchRadiusBlocks >> 4);
        long maxDistSq = (long) maxSearchRadiusBlocks * maxSearchRadiusBlocks;

        StructureCalculator.StructureLocation best = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int ring = 0; ring <= maxRadiusChunks; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (ring > 0 && Math.abs(dx) != ring && Math.abs(dz) != ring) {
                        continue;
                    }
                    int cx = originCx + dx;
                    int cz = originCz + dz;
                    if (!isSlimeChunk(worldSeed, cx, cz)) {
                        continue;
                    }
                    int bx = (cx << 4) + 8;
                    int bz = (cz << 4) + 8;
                    double distSq = (double) (bx - originX) * (bx - originX) + (double) (bz - originZ) * (bz - originZ);
                    if (distSq <= maxDistSq && distSq < bestDistSq) {
                        bestDistSq = distSq;
                        best = new StructureCalculator.StructureLocation(
                                StructureType.SLIME_CHUNK,
                                bx, DEFAULT_SLIME_SPAWN_Y, bz,
                                cx, cz,
                                "Slime Chunk (" + cx + ", " + cz + ")"
                        );
                    }
                }
            }
            // Any chunk in ring r + 1 is at least max(0, r * 16 - 8) blocks away.
            if (best != null) {
                double guaranteedMin = Math.max(0.0, ring * 16.0 - 8.0);
                if (bestDistSq <= guaranteedMin * guaranteedMin) {
                    return best;
                }
            }
        }
        return best;
    }
}
