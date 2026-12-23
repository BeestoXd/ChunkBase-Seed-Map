package net.seedbase.gui.scene;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.seedbase.core.SeedWorldBuilder;
import net.seedbase.core.SeedWorldBuilder.Column;
import net.seedbase.core.StructureType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneBlocksTest {
    private static final Column[] PLAINS = new Column[9];

    @BeforeAll
    static void setUp() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        SeedWorldBuilder world = SeedWorldBuilder.of(-1957703069225567757L, StructureType.Dimension.OVERWORLD);
        for (int i = 0; i < 9; i++) PLAINS[i] = world.column(2 + i % 3 - 1, -2 + i / 3 - 1);
    }

    @AfterAll
    static void tearDown() {
        SeedWorldBuilder.release();
    }

    @Test
    void daylightReachesTheGroundButNotTheRockBelow() {
        SceneBlocks blocks = new SceneBlocks(PLAINS, MapScene.NO_CUT_OFF);
        short[] surface = blocks.surface();
        int hidden = 0;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int top = surface[z << 4 | x];
                assertEquals(SceneBlocks.FULL_LIGHT, blocks.light(x, top, z));
                assertTrue(blocks.visible(x, top - 1, z), "the highest block is in the open");
                BlockState below = blocks.block(x, top - 20, z);
                if (below.isSolidRender() && !blocks.visible(x, top - 20, z)) hidden++;
            }
        }
        assertTrue(hidden > 200, "most of the rock is hidden: " + hidden);
        assertTrue(blocks.lowestVisible() > blocks.getMinY() || blocks.highestVisible() >= blocks.lowestVisible());
    }

    @Test
    void onAServerTheCutShowsPlainRockInsteadOfOres() {
        int ores = 0;
        for (int cut : new int[]{-40, -20, 5, 20, 35}) {
            SceneBlocks open = new SceneBlocks(PLAINS, cut);
            SceneBlocks covered = new SceneBlocks(PLAINS, cut, StructureType.Dimension.OVERWORLD);
            BlockState rock = (cut < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState shown = covered.block(x, cut, z);
                    boolean buried = !PLAINS[4].block(x, cut + 1, z).isAir() && open.block(x, cut, z).isSolidRender();
                    assertEquals(buried ? rock : open.block(x, cut, z), shown);
                    assertEquals(open.block(x, cut - 1, z), covered.block(x, cut - 1, z), "only the cut itself is covered");
                    if (buried && open.block(x, cut, z) != rock) ores++;
                }
            }
        }
        assertTrue(ores > 0, "there was something to hide");
    }

    @Test
    void aCutOffBelowTheWorldIsNoError() {
        SceneBlocks blocks = new SceneBlocks(PLAINS, -200);
        assertEquals(blocks.getMinY(), blocks.highestVisible());
        assertTrue(blocks.block(8, blocks.getMinY() + 1, 8).isAir());
    }

    @Test
    void cuttingOffTheTopOpensTheLayerBelow() {
        SceneBlocks blocks = new SceneBlocks(PLAINS, 10);
        assertEquals(10, blocks.highestVisible());
        assertTrue(blocks.block(8, 11, 8).isAir());
        for (int x = 0; x < 16; x++) {
            assertTrue(blocks.visible(x, 10, 5));
            assertEquals(SceneBlocks.FULL_LIGHT, blocks.light(x, 11, 5));
        }
        assertFalse(blocks.visible(8, -50, 8) && blocks.block(8, -49, 8).isSolidRender() && blocks.light(8, -49, 8) > 0);
    }
}
