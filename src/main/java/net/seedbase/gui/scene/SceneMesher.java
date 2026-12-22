package net.seedbase.gui.scene;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3fc;

/**
 * Turns the visible blocks of one chunk into textured quads with the light already in the vertex colors. Uses the
 * game's block and fluid renderers, so models, connected shapes, tints and resource packs look as they do in the world.
 */
final class SceneMesher implements AutoCloseable {
    /** Light a block keeps where daylight does not reach. */
    private static final float DARKEST = 0.22f;
    private static final float SMOOTH_LIGHT_SCALE = 240.0f;
    private static final int INITIAL_BYTES = 256 * 1024;
    private static final int OPAQUE_ALPHA = 0xFF000000;
    /** Tells the shader that a texture has holes. */
    private static final int CUTOUT_ALPHA = 0xFE000000;

    /** @param solid opaque and cut-out quads, or null, @param translucent water, ice and glass, or null */
    record Mesh(MeshData solid, MeshData translucent, ByteBufferBuilder solidMemory, ByteBufferBuilder translucentMemory,
                int lowest, int highest) implements AutoCloseable {
        @Override
        public void close() {
            if (solid != null) solid.close();
            if (translucent != null) translucent.close();
            solidMemory.close();
            translucentMemory.close();
        }
    }

    private final SceneBlocks blocks;
    private final BlockStateModelSet models;
    private final ModelBlockRenderer blockRenderer;
    private final FluidRenderer fluidRenderer;
    private final ByteBufferBuilder solidMemory = new ByteBufferBuilder(INITIAL_BYTES);
    private final ByteBufferBuilder translucentMemory = new ByteBufferBuilder(INITIAL_BYTES / 4);
    private final BufferBuilder solid = new BufferBuilder(solidMemory, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
    private final BufferBuilder translucent = new BufferBuilder(translucentMemory, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
    private boolean handedOver;

    // The block being drawn.
    private int x;
    private int y;
    private int z;
    private boolean leaves;

    SceneMesher(SceneBlocks blocks, BlockStateModelSet models, FluidStateModelSet fluids, BlockColors colors) {
        this.blocks = blocks;
        this.models = models;
        this.blockRenderer = new ModelBlockRenderer(true, true, colors);
        this.fluidRenderer = new FluidRenderer(fluids);
    }

    Mesh build(int originX, int originZ) {
        int lowest = blocks.lowestVisible();
        int highest = blocks.highestVisible();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BlockModelLighter.enableCaching();
        try {
            for (y = lowest; y <= highest; y++) {
                for (z = 0; z < 16; z++) {
                    for (x = 0; x < 16; x++) {
                        BlockState state = blocks.block(x, y, z);
                        if (state.isAir() || !blocks.visible(x, y, z)) continue;
                        pos.set(originX + x, y, originZ + z);
                        FluidState fluid = state.getFluidState();
                        if (!fluid.isEmpty()) {
                            fluidRenderer.tesselate(blocks, pos, this::putFluid, state, fluid);
                        }
                        if (state.getRenderShape() == RenderShape.MODEL) {
                            leaves = state.getBlock() instanceof LeavesBlock;
                            blockRenderer.tesselateBlock(this::putBlock, x, y, z, blocks, pos, state, models.get(state), state.getSeed(pos));
                        }
                    }
                }
            }
        } finally {
            BlockModelLighter.clearCache();
        }
        handedOver = true;
        return new Mesh(solid.build(), translucent.build(), solidMemory, translucentMemory, lowest, highest);
    }

    private void putBlock(float dx, float dy, float dz, BakedQuad quad, QuadInstance instance) {
        // Leaves let light through, so vanilla draws every leaf inside a crown. The map only needs the outside.
        if (leaves && hiddenByLeaves(quad.direction())) return;
        int emission = quad.materialInfo().lightEmission();
        boolean lit = emission > 0;
        for (int i = 0; i < 4 && !lit; i++) {
            lit = LightCoordsUtil.smoothSky(instance.getLightCoords(i)) > 0 || LightCoordsUtil.smoothBlock(instance.getLightCoords(i)) > 0;
        }
        if (!lit) return;
        ChunkSectionLayer layer = quad.materialInfo().layer();
        BufferBuilder out = layer == ChunkSectionLayer.TRANSLUCENT ? translucent : solid;
        int alpha = layer == ChunkSectionLayer.CUTOUT ? CUTOUT_ALPHA : OPAQUE_ALPHA;
        for (int i = 0; i < 4; i++) {
            float shade = instance.getBrightness(i) / 255.0f * brightness(instance.getLightCoordsWithEmission(i, emission));
            vertex(out, dx, dy, dz, quad, i, ARGB.scaleRGB(instance.getColor(), shade) & 0xFFFFFF | alpha);
        }
    }

    private boolean hiddenByLeaves(Direction side) {
        return blocks.block(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ()).getBlock() instanceof LeavesBlock;
    }

    /** Fluid quads come relative to their 16-block section. */
    private void putFluid(ChunkSectionLayer layer, float dx, float dy, float dz, BakedQuad quad, int color, int shade, int lightCoords) {
        BufferBuilder out = layer == ChunkSectionLayer.TRANSLUCENT ? translucent : solid;
        int lit = ARGB.scaleRGB(color, shade / 255.0f * brightness(lightCoords)) & 0xFFFFFF | OPAQUE_ALPHA;
        for (int i = 0; i < 4; i++) {
            vertex(out, dx, dy + (y & ~15), dz, quad, i, lit);
        }
    }

    private static void vertex(BufferBuilder out, float dx, float dy, float dz, BakedQuad quad, int i, int color) {
        Vector3fc at = quad.position(i);
        long uv = quad.packedUV(i);
        out.addVertex(at.x() + dx, at.y() + dy, at.z() + dz).setUv(UVPair.unpackU(uv), UVPair.unpackV(uv)).setColor(color);
    }

    /** From daylight or a lamp, whichever is stronger. Falls off slowly at first, like light in the game. */
    private static float brightness(int lightCoords) {
        float level = Math.max(LightCoordsUtil.smoothSky(lightCoords), LightCoordsUtil.smoothBlock(lightCoords)) / SMOOTH_LIGHT_SCALE;
        float dark = 1.0f - Math.min(1.0f, level);
        return DARKEST + (1.0f - DARKEST) * (1.0f - dark * dark) * (0.6f + 0.4f * Math.min(1.0f, level));
    }

    /** Frees the vertex memory of a build that failed; a finished mesh owns it. */
    @Override
    public void close() {
        if (!handedOver) {
            solidMemory.close();
            translucentMemory.close();
        }
    }
}
