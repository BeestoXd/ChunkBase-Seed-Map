package net.seedbase.core;

import net.seedbase.core.StructureCalculator.StructureLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Dungeons whose room only works when a neighbouring chunk's structures are not placed yet. */
class DungeonNeighbourOrder264Test {
    private static final long SEED = Vanilla264TestHarness.LIVE_MC_264_SEED;

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @Test
    void dungeonNextToMineshaftCorridorIsNotReported() {
        // Issue #8: a mineshaft corridor (chunk 824,189) and stairs (chunk 825,190) cut into the walls of this
        // room. The real 26.4 world has no spawner here, only a cave spider spawner in the corridor nearby.
        List<StructureLocation> dungeons = DungeonLocator.findDungeonsInRegion(SEED, 822, 188, 826, 192);
        assertTrue(dungeons.stream().noneMatch(l -> l.blockX() == 13199 && l.blockY() == -39 && l.blockZ() == 3044),
                "Dungeon (Zombie) at 13199 -39 3044 does not exist in-game; " + dungeons);
    }
}
