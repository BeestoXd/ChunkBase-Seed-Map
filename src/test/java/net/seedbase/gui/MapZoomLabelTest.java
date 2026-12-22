package net.seedbase.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MapZoomLabelTest {
    @Test
    void showsOnlyTheDecimalsItNeeds() {
        assertEquals("3.0x", SeedMapScreen.formatZoomLabel(3.0));
        assertEquals("1.736x", SeedMapScreen.formatZoomLabel(3.0 / (1.2 * 1.2 * 1.2)));
        assertEquals("0.5x", SeedMapScreen.formatZoomLabel(0.5));
        assertEquals("50.0x", SeedMapScreen.formatZoomLabel(50.0));
        assertEquals("0.063x", SeedMapScreen.formatZoomLabel(0.0625));
    }
}
