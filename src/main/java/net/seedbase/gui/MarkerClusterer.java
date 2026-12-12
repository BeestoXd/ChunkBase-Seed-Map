package net.seedbase.gui;

import java.util.Arrays;

/**
 * Groups map markers whose icons would overlap on screen. Markers are taken in the given order and the first
 * marker of a group is its anchor, so callers put the marker they want drawn on top (selected, tracked) first.
 * Grouping depends only on the distance between markers, never on a fixed screen grid, so panning the map does
 * not reshuffle groups.
 */
public final class MarkerClusterer {
    private MarkerClusterer() {}

    /**
     * Assigns every marker to a group.
     *
     * @param xs         screen X of each marker
     * @param ys         screen Y of each marker
     * @param count      how many entries of {@code xs}/{@code ys} are used
     * @param mergeRange markers whose X and Y both lie within this many pixels of a group's anchor join that group
     * @return for each marker, the index of its group's anchor (an anchor maps to itself)
     */
    public static int[] cluster(int[] xs, int[] ys, int count, int mergeRange) {
        int[] anchorOf = new int[count];
        if (count == 0) {
            return anchorOf;
        }
        int cell = Math.max(1, mergeRange);
        int capacity = Integer.highestOneBit(Math.max(16, count * 2 - 1)) << 1;
        long[] keys = new long[capacity];
        int[] heads = new int[capacity];
        boolean[] used = new boolean[capacity];
        int[] nextAnchor = new int[count];
        Arrays.fill(nextAnchor, -1);
        int mask = capacity - 1;

        for (int i = 0; i < count; i++) {
            int x = xs[i];
            int y = ys[i];
            int cx = Math.floorDiv(x, cell);
            int cy = Math.floorDiv(y, cell);
            // Join the earliest group in range, whichever grid cell it sits in, so the result never depends on
            // where the grid lines fall.
            int found = -1;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    long key = pack(cx + dx, cy + dy);
                    int slot = find(keys, used, mask, key);
                    if (slot < 0) {
                        continue;
                    }
                    for (int a = heads[slot]; a >= 0; a = nextAnchor[a]) {
                        if ((found < 0 || a < found)
                                && Math.abs(xs[a] - x) <= mergeRange && Math.abs(ys[a] - y) <= mergeRange) {
                            found = a;
                        }
                    }
                }
            }
            if (found >= 0) {
                anchorOf[i] = found;
                continue;
            }
            anchorOf[i] = i;
            long key = pack(cx, cy);
            int slot = insert(keys, used, heads, mask, key);
            nextAnchor[i] = heads[slot];
            heads[slot] = i;
        }
        return anchorOf;
    }

    private static long pack(int a, int b) {
        return ((long) a << 32) ^ (b & 0xFFFFFFFFL);
    }

    private static int hash(long key, int mask) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h ^ (h >>> 32)) & mask;
    }

    private static int find(long[] keys, boolean[] used, int mask, long key) {
        int i = hash(key, mask);
        while (used[i]) {
            if (keys[i] == key) {
                return i;
            }
            i = (i + 1) & mask;
        }
        return -1;
    }

    private static int insert(long[] keys, boolean[] used, int[] heads, int mask, long key) {
        int i = hash(key, mask);
        while (used[i]) {
            if (keys[i] == key) {
                return i;
            }
            i = (i + 1) & mask;
        }
        used[i] = true;
        keys[i] = key;
        heads[i] = -1;
        return i;
    }
}
