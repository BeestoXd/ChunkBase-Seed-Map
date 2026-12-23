package net.seedbase.gui;

import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.ServerRules;
import net.seedbase.core.StructureType.Dimension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A cave height that was fixed for the Overworld must not blank out the Nether and The End. */
class FixedCaveHeightTest {
    @AfterEach
    void reset() {
        SeedConfigManager.mapOptions().caveTopY = null;
        SeedConfigManager.mapOptions().caveMode = true;
    }

    @Test
    void aHeightBelowADimensionIsIgnoredThere() {
        SeedConfigManager.mapOptions().caveTopY = -16;
        assertEquals(-16, SeedMapScreen.fixedCaveTop(Dimension.OVERWORLD));
        assertNull(SeedMapScreen.fixedCaveTop(Dimension.NETHER));
        assertNull(SeedMapScreen.fixedCaveTop(Dimension.END));

        SeedConfigManager.mapOptions().caveTopY = 40;
        for (Dimension dimension : Dimension.values()) assertEquals(40, SeedMapScreen.fixedCaveTop(dimension));
    }

    @Test
    void aServerCanTurnItOff() {
        SeedConfigManager.mapOptions().caveTopY = 40;
        ServerRules.read("§f§a§i§r§x§a§e§r§o");
        try {
            for (Dimension dimension : Dimension.values()) assertNull(SeedMapScreen.fixedCaveTop(dimension));
        } finally {
            ServerRules.reset();
        }
    }

    @Test
    void noHeightIsFixedWhileCaveModeIsOff() {
        SeedConfigManager.mapOptions().caveTopY = 40;
        SeedConfigManager.mapOptions().caveMode = false;
        assertNull(SeedMapScreen.fixedCaveTop(Dimension.OVERWORLD));
    }
}
