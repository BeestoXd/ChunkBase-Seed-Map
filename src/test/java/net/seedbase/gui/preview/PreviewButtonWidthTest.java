package net.seedbase.gui.preview;

import org.junit.jupiter.api.Test;

import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The preview's button row has to fit the default window (427 units wide) as well as a maximized one. */
class PreviewButtonWidthTest {
    private static final int[] LABELS = {60, 88, 74, 74, 78};

    @Test
    void buttonsAreEqualWhenEveryLabelFits() {
        assertArrayEquals(new int[]{88, 88, 88, 88, 88}, SeedPreviewTab.buttonWidths(LABELS, 444));
        assertArrayEquals(new int[]{110, 110, 110, 110, 110}, SeedPreviewTab.buttonWidths(LABELS, 2000));
    }

    @Test
    void aLongLabelIsNotCutOffInASmallWindow() {
        int[] widths = SeedPreviewTab.buttonWidths(LABELS, 391);
        for (int i = 0; i < widths.length; i++) {
            assertTrue(widths[i] >= LABELS[i], "button " + i + " is " + widths[i] + " wide for a label of " + LABELS[i]);
        }
        assertTrue(IntStream.of(widths).sum() <= 391);
    }

    @Test
    void theRowStaysInsideTheSmallestWindow() {
        assertTrue(IntStream.of(SeedPreviewTab.buttonWidths(LABELS, 284)).sum() <= 284);
    }
}
