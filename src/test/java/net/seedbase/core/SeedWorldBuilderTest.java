package net.seedbase.core;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.seedbase.core.SeedWorldBuilder.Column;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Places were looked up in a world Minecraft 26.4.1 generated with the same seed. */
class SeedWorldBuilderTest {
    private static final long SEED = -1957703069225567757L;

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @AfterAll
    static void tearDown() {
        SeedWorldBuilder.release();
    }

    private static int count(Column column, Block block) {
        int found = 0;
        for (int y = column.minY(); y <= column.maxY(); y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (column.block(x, y, z).is(block)) found++;
                }
            }
        }
        return found;
    }

    @Test
    void overworldHasItsVillageTreesAndOres() {
        SeedWorldBuilder world = SeedWorldBuilder.of(SEED, StructureType.Dimension.OVERWORLD);
        int paths = 0;
        int planks = 0;
        int logs = 0;
        int andesite = 0;
        for (int cz = -11; cz <= -8; cz++) {
            for (int cx = 9; cx <= 12; cx++) {
                Column column = world.column(cx, cz);
                paths += count(column, Blocks.DIRT_PATH);
                planks += count(column, Blocks.ACACIA_PLANKS);
                logs += count(column, Blocks.ACACIA_LOG);
                andesite += count(column, Blocks.ANDESITE);
            }
        }
        assertTrue(paths > 50, "village streets: " + paths);
        assertTrue(planks > 50, "village houses: " + planks);
        assertTrue(logs > 10, "trees: " + logs);
        assertTrue(andesite > 500, "stone veins: " + andesite);
    }

    @Test
    void netherHasItsRoofAndLavaSea() {
        Column column = SeedWorldBuilder.of(SEED, StructureType.Dimension.NETHER).column(-16, 2);
        assertEquals(0, column.minY());
        for (int i = 0; i < 16; i++) {
            assertTrue(column.block(i, 0, i).is(Blocks.BEDROCK));
            assertTrue(column.block(i, 127, i).is(Blocks.BEDROCK));
        }
        assertTrue(count(column, Blocks.LAVA) > 50);
    }

    @Test
    void endCityStandsOnItsIsland() {
        SeedWorldBuilder world = SeedWorldBuilder.of(SEED, StructureType.Dimension.END);
        int purpur = 0;
        for (int cz = 68; cz <= 72; cz++) {
            for (int cx = 43; cx <= 46; cx++) purpur += count(world.column(cx, cz), Blocks.PURPUR_BLOCK);
        }
        assertTrue(purpur > 100, "purpur blocks: " + purpur);
    }

    @Test
    void theResultDoesNotDependOnThreadsOrOrder() throws Exception {
        Column alone = SeedWorldBuilder.of(SEED, StructureType.Dimension.OVERWORLD).column(3, 3);
        SeedWorldBuilder.release();
        SeedWorldBuilder world = SeedWorldBuilder.of(SEED, StructureType.Dimension.OVERWORLD);
        try (var threads = Executors.newFixedThreadPool(4)) {
            for (int cz = 5; cz >= 1; cz--) {
                for (int cx = 5; cx >= 1; cx--) {
                    int x = cx;
                    int z = cz;
                    threads.execute(() -> world.column(x, z));
                }
            }
            threads.shutdown();
            assertTrue(threads.awaitTermination(60, TimeUnit.SECONDS));
        }
        Column among = world.column(3, 3);
        for (int y = among.minY(); y <= among.maxY(); y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) assertSame(alone.block(x, y, z), among.block(x, y, z));
            }
        }
    }
}
