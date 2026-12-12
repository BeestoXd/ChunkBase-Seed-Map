package net.seedbase.gui;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkerClustererTest {
    @Test
    void overlappingIconsJoinTheFirstMarkerAndDistantOnesStayApart() {
        int[] xs = {100, 105, 92, 130, 100};
        int[] ys = {100, 96, 108, 100, 111};
        int[] anchors = MarkerClusterer.cluster(xs, ys, xs.length, 10);
        assertArrayEquals(new int[]{0, 0, 0, 3, 4}, anchors);
    }

    @Test
    void emptyInputGivesNoGroups() {
        assertEquals(0, MarkerClusterer.cluster(new int[0], new int[0], 0, 10).length);
    }

    @Test
    void panningTheMapDoesNotChangeTheGroups() {
        Random random = new Random(26_4L);
        int n = 5_000;
        int[] xs = new int[n];
        int[] ys = new int[n];
        for (int i = 0; i < n; i++) {
            xs[i] = random.nextInt(1_900) - 950;
            ys[i] = random.nextInt(1_000) - 500;
        }
        int[] base = MarkerClusterer.cluster(xs, ys, n, 10);
        for (int shift : new int[]{1, 7, 13, -29, 333}) {
            int[] movedX = new int[n];
            int[] movedY = new int[n];
            for (int i = 0; i < n; i++) {
                movedX[i] = xs[i] + shift;
                movedY[i] = ys[i] - shift;
            }
            assertArrayEquals(base, MarkerClusterer.cluster(movedX, movedY, n, 10), "shift " + shift);
        }
    }

    @Test
    void everyMarkerSitsWithinRangeOfItsAnchorAndAnchorsNeverOverlap() {
        Random random = new Random(7L);
        int n = 20_000;
        int[] xs = new int[n];
        int[] ys = new int[n];
        for (int i = 0; i < n; i++) {
            xs[i] = random.nextInt(1_920);
            ys[i] = random.nextInt(1_080);
        }
        int[] anchors = MarkerClusterer.cluster(xs, ys, n, 10);
        for (int i = 0; i < n; i++) {
            int a = anchors[i];
            assertTrue(a <= i);
            assertEquals(a, anchors[a]);
            assertTrue(Math.abs(xs[i] - xs[a]) <= 10 && Math.abs(ys[i] - ys[a]) <= 10);
        }
        for (int i = 0; i < n; i++) {
            if (anchors[i] != i) continue;
            for (int j = 0; j < i; j++) {
                if (anchors[j] != j) continue;
                assertTrue(Math.abs(xs[i] - xs[j]) > 10 || Math.abs(ys[i] - ys[j]) > 10,
                        "anchors " + j + " and " + i + " overlap");
            }
        }
    }
}
