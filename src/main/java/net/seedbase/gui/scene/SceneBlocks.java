package net.seedbase.gui.scene;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.seedbase.core.SeedWorldBuilder.Column;
import net.seedbase.core.StructureType;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * One chunk and the eight around it, as the block renderer wants to see them. Light is worked out here: daylight falls
 * from above the cut-off height and spreads sideways, so everything it never reaches is known to be hidden.
 */
final class SceneBlocks implements BlockAndTintGetter {
    static final int FULL_LIGHT = 15;
    /** Blocks around the chunk that light is followed through. */
    private static final int MARGIN = 8;
    private static final int SPAN = 16 + 2 * MARGIN;
    /** Water never gets darker than this, so deep sea floors stay visible. */
    private static final int LEAST_WATER_LIGHT = 5;
    private static final int BLEND = 2;
    private static final int NO_TINT = 0;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final Column[] columns;
    private final StructureType.Dimension coverWith;
    private final int originX;
    private final int originZ;
    private final int minY;
    private final int maxY;
    private final byte[] light;
    /** Per column, the lowest block that still has the open sky above it and nothing in it. */
    private final int[] openFrom = new int[SPAN * SPAN];
    private int lowestLit = Integer.MAX_VALUE;
    private int highestSolid = Integer.MIN_VALUE;
    private int[] queue = new int[4096];
    private int queued;
    private final Map<ColorResolver, int[]> tints = new IdentityHashMap<>();

    SceneBlocks(Column[] columns, int cutOffY) {
        this(columns, cutOffY, null);
    }

    /**
     * @param columns   the 3x3 chunks, row by row from the north-west
     * @param cutOffY   blocks above this height are left out
     * @param coverWith dimension whose plain rock stands in for solid blocks that only the cut-off lays open, or null to
     *                  show them as they are
     */
    SceneBlocks(Column[] columns, int cutOffY, StructureType.Dimension coverWith) {
        this.columns = columns;
        this.coverWith = coverWith;
        Column center = columns[4];
        this.originX = center.chunkX() << 4;
        this.originZ = center.chunkZ() << 4;
        this.minY = center.minY();
        // A cut-off below the world leaves its lowest layer.
        this.maxY = Math.max(minY, Math.min(center.maxY(), cutOffY));
        this.light = new byte[SPAN * SPAN * (maxY - minY + 1)];
        spreadLight();
    }

    /** Lowest and highest heights worth looking for visible blocks at. */
    int lowestVisible() {
        return Math.max(minY, lowestLit - 1);
    }

    int highestVisible() {
        return Math.min(maxY, highestSolid);
    }

    /** Top of the highest block in each column of the chunk, row by row. */
    short[] surface() {
        short[] tops = new short[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                tops[z << 4 | x] = (short) openFrom[(z + MARGIN) * SPAN + x + MARGIN];
            }
        }
        return tops;
    }

    /** Block at local coordinates, from {@code -MARGIN} to {@code 15 + MARGIN}. */
    BlockState block(int x, int y, int z) {
        if (y < minY || y > maxY) return AIR;
        Column column = columns[((z >> 4) + 1) * 3 + (x >> 4) + 1];
        if (y > column.maxY()) return AIR;
        BlockState state = column.block(x & 15, y, z & 15);
        boolean buried = coverWith != null && y == maxY && y < column.maxY() && state.isSolidRender()
                && !column.block(x & 15, y + 1, z & 15).isAir();
        return buried ? plainRock(y) : state;
    }

    private BlockState plainRock(int y) {
        return switch (coverWith) {
            case NETHER -> Blocks.NETHERRACK.defaultBlockState();
            case END -> Blocks.END_STONE.defaultBlockState();
            case OVERWORLD -> (y < 0 ? Blocks.DEEPSLATE : Blocks.STONE).defaultBlockState();
        };
    }

    int light(int x, int y, int z) {
        if (y > maxY) return FULL_LIGHT;
        if (y < minY) return 0;
        int flat = (z + MARGIN) * SPAN + x + MARGIN;
        return y >= openFrom[flat] ? FULL_LIGHT : light[(y - minY) * SPAN * SPAN + flat];
    }

    /** Whether light reaches this block or any side of it. */
    boolean visible(int x, int y, int z) {
        return light(x, y + 1, z) > 0 || light(x, y, z) > 0 || light(x - 1, y, z) > 0 || light(x + 1, y, z) > 0
                || light(x, y, z - 1) > 0 || light(x, y, z + 1) > 0 || light(x, y - 1, z) > 0;
    }

    private void spreadLight() {
        for (int z = -MARGIN; z < 16 + MARGIN; z++) {
            for (int x = -MARGIN; x < 16 + MARGIN; x++) {
                int y = maxY;
                Column column = columns[((z >> 4) + 1) * 3 + (x >> 4) + 1];
                while (y >= minY) {
                    if (column.sections()[(y - column.minY()) >> 4].hasOnlyAir()) {
                        y = Math.max(minY - 1, ((y - column.minY()) & ~15) + column.minY() - 1);
                    } else if (column.block(x & 15, y, z & 15).isAir()) {
                        y--;
                    } else {
                        break;
                    }
                }
                openFrom[(z + MARGIN) * SPAN + x + MARGIN] = y + 1;
                if (x >= -1 && x <= 16 && z >= -1 && z <= 16) {
                    highestSolid = Math.max(highestSolid, y);
                    lowestLit = Math.min(lowestLit, y + 1);
                }
            }
        }
        for (int z = -MARGIN; z < 16 + MARGIN; z++) {
            for (int x = -MARGIN; x < 16 + MARGIN; x++) {
                int from = openFrom[(z + MARGIN) * SPAN + x + MARGIN];
                int to = from;
                for (int side = 0; side < 4; side++) {
                    int nx = x + (side == 0 ? -1 : side == 1 ? 1 : 0);
                    int nz = z + (side == 2 ? -1 : side == 3 ? 1 : 0);
                    if (inside(nx, nz)) to = Math.max(to, openFrom[(nz + MARGIN) * SPAN + nx + MARGIN]);
                }
                for (int y = from; y <= Math.min(to, maxY); y++) {
                    spreadFrom(x, y, z, FULL_LIGHT);
                }
                if (from > maxY) spreadTo(x, maxY, z, FULL_LIGHT);
            }
        }
        for (int next = 0; next < queued; next++) {
            int at = queue[next];
            int flat = at % (SPAN * SPAN);
            int y = at / (SPAN * SPAN) + minY;
            spreadFrom(flat % SPAN - MARGIN, y, flat / SPAN - MARGIN, light[at]);
        }
        queue = null;
    }

    private static boolean inside(int x, int z) {
        return x >= -MARGIN && x < 16 + MARGIN && z >= -MARGIN && z < 16 + MARGIN;
    }

    private void spreadFrom(int x, int y, int z, int level) {
        spreadTo(x, y - 1, z, level);
        spreadTo(x, y + 1, z, level);
        spreadTo(x - 1, y, z, level);
        spreadTo(x + 1, y, z, level);
        spreadTo(x, y, z - 1, level);
        spreadTo(x, y, z + 1, level);
    }

    private void spreadTo(int x, int y, int z, int from) {
        if (y < minY || y > maxY || !inside(x, z)) return;
        int flat = (z + MARGIN) * SPAN + x + MARGIN;
        if (y >= openFrom[flat]) return;
        int at = (y - minY) * SPAN * SPAN + flat;
        int now = light[at];
        if (now >= from) return;
        BlockState state = block(x, y, z);
        int level = state.getLightEmission();
        int dampening = state.getLightDampening();
        if (dampening < FULL_LIGHT) {
            int passed = from - Math.max(1, dampening);
            if (!state.getFluidState().isEmpty()) passed = Math.max(passed, Math.min(from, LEAST_WATER_LIGHT));
            level = Math.max(level, passed);
        }
        if (level <= now) return;
        light[at] = (byte) level;
        if (x >= -1 && x <= 16 && z >= -1 && z <= 16) lowestLit = Math.min(lowestLit, y);
        if (queued == queue.length) queue = Arrays.copyOf(queue, queued * 2);
        queue[queued++] = at;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return block(pos.getX() - originX, pos.getY(), pos.getZ() - originZ);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        return layer == LightLayer.SKY ? light(pos.getX() - originX, pos.getY(), pos.getZ() - originZ) : 0;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int darkening) {
        return Math.max(0, getBrightness(LightLayer.SKY, pos) - darkening);
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return LevelLightEngine.EMPTY;
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return CardinalLighting.DEFAULT;
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        int x = pos.getX() - originX;
        int z = pos.getZ() - originZ;
        int[] cached = tints.computeIfAbsent(resolver, r -> new int[SPAN * SPAN]);
        int at = (z + MARGIN) * SPAN + x + MARGIN;
        int tint = cached[at];
        if (tint == NO_TINT) {
            tint = blendedTint(x, Math.clamp(pos.getY(), minY, maxY), z, resolver);
            cached[at] = tint;
        }
        return tint;
    }

    /** Average over a few blocks around, like the game's own biome blend. */
    private int blendedTint(int x, int y, int z, ColorResolver resolver) {
        int red = 0;
        int green = 0;
        int blue = 0;
        int count = 0;
        for (int dz = -BLEND; dz <= BLEND; dz++) {
            for (int dx = -BLEND; dx <= BLEND; dx++) {
                int bx = Math.clamp(x + dx, -MARGIN, 15 + MARGIN);
                int bz = Math.clamp(z + dz, -MARGIN, 15 + MARGIN);
                Column column = columns[((bz >> 4) + 1) * 3 + (bx >> 4) + 1];
                int color = resolver.getColor(column.biome(bx & 15, Math.min(y, column.maxY()), bz & 15).value(), originX + bx, originZ + bz);
                red += color >> 16 & 255;
                green += color >> 8 & 255;
                blue += color & 255;
                count++;
            }
        }
        return 0xFF000000 | red / count << 16 | green / count << 8 | blue / count;
    }

    @Override
    public int getHeight() {
        return columns[4].sections().length * 16;
    }

    @Override
    public int getMinY() {
        return minY;
    }
}
