package net.seedbase.core;

import net.seedbase.core.ServerRules.Feature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerRulesTest {
    @AfterEach
    void reset() {
        ServerRules.reset();
    }

    /** Spells a code the way servers send it: a section sign before every letter. */
    private static String hidden(String code) {
        return code.replaceAll("(.)", "§$1");
    }

    @Test
    void eachCodeTurnsOffItsFeature() {
        assertTrue(ServerRules.read(hidden("seedbasenoradar")));
        assertEquals(Set.of(Feature.RADAR), ServerRules.turnedOff());
        ServerRules.read(hidden("seedbasenocaves"));
        ServerRules.read(hidden("seedbasenoseedmap"));
        assertEquals(Set.of(Feature.RADAR, Feature.CAVES, Feature.SEED_MAP), ServerRules.turnedOff());
        ServerRules.read(hidden("seedbasereset"));
        assertEquals(Set.of(), ServerRules.turnedOff());
    }

    @Test
    void codesWorkInsideAWelcomeMessageAndTogether() {
        assertTrue(ServerRules.read("§6Welcome to the server!" + hidden("seedbasenoradar") + hidden("seedbasenoseedmap") + "§r Have fun"));
        assertEquals(Set.of(Feature.RADAR, Feature.SEED_MAP), ServerRules.turnedOff());
    }

    @Test
    void ordinaryMessagesChangeNothing() {
        assertFalse(ServerRules.read("§c§lWarning: §r§efairxaero is a word, and so is seedbasenoradar"));
        assertFalse(ServerRules.read(""));
        assertEquals(Set.of(), ServerRules.turnedOff());
    }

    @Test
    void theCodesOfXaerosMapsCount() {
        assertTrue(ServerRules.read("§f§a§i§r§x§a§e§r§o"));
        assertEquals(Set.of(Feature.RADAR, Feature.CAVES), ServerRules.turnedOff());
        assertFalse(ServerRules.allowsCaves(true));
        ServerRules.read("§x§a§e§r§o§w§m§n§e§t§h§e§r§i§s§f§a§i§r");
        assertTrue(ServerRules.allowsCaves(true), "caves are fair in the Nether");
        assertFalse(ServerRules.allowsCaves(false));
        ServerRules.read("§n§o§m§i§n§i§m§a§p");
        assertFalse(ServerRules.allows(Feature.MINIMAP));
    }

    @Test
    void aResetOnlyUndoesItsOwnKindOfCodesAndCountsInOrder() {
        ServerRules.read(hidden("seedbasenoseedmap") + hidden("fairxaero"));
        ServerRules.read(hidden("resetxaero"));
        assertEquals(Set.of(Feature.SEED_MAP), ServerRules.turnedOff());
        ServerRules.read(hidden("resetxaero") + hidden("fairxaero"));
        assertEquals(Set.of(Feature.SEED_MAP, Feature.RADAR, Feature.CAVES), ServerRules.turnedOff());
    }

    @Test
    void ourOwnCodeForCavesIncludesTheNether() {
        ServerRules.read(hidden("xaerommnetherisfair") + hidden("seedbasenocaves"));
        assertFalse(ServerRules.allowsCaves(true));
    }

    @Test
    void withoutTheSeedMapThereIsNoSeed() {
        SeedManager seeds = SeedManager.getInstance();
        seeds.startPreview(1234L);
        try {
            assertEquals(1234L, seeds.getActiveSeed());
            ServerRules.read(hidden("seedbasenoseedmap"));
            assertEquals(0L, seeds.getActiveSeed());
            assertFalse(seeds.hasActiveSeed());
            ServerRules.reset();
            assertEquals(1234L, seeds.getActiveSeed(), "the seed is remembered");
        } finally {
            seeds.endPreview();
        }
    }
}
