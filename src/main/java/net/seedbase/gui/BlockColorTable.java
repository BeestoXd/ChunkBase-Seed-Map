package net.seedbase.gui;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Average colour of every block as seen from above, read from the textures of the active resource packs.
 * Render thread only.
 */
final class BlockColorTable {
    /**
     * @param rgb   average of the visible texture pixels, before any biome tint
     * @param alpha how much of what lies below is covered; 1 for opaque blocks and leaves
     * @param tint  biome tint to multiply with, or null
     */
    record Entry(int rgb, float alpha, BlockTintSource tint) {
        boolean opaque() {
            return alpha >= 0.98f;
        }

        int colorAt(BlockState state, ClientLevel level, BlockPos pos) {
            return tint == null ? rgb : SurfaceShading.multiply(rgb, tint.colorInWorld(state, level, pos));
        }
    }

    /** Textures are sampled on an 8x8 grid, which is every second pixel at the default resolution. */
    private static final int SAMPLES = 8;

    /** @param coverage share of pixels that are not fully transparent, @param alpha mean alpha of those pixels */
    private record SpriteAverage(int rgb, float coverage, float alpha) {}

    private final Map<BlockState, Entry> blocks = new IdentityHashMap<>();
    private final Map<Fluid, Entry> fluids = new IdentityHashMap<>();
    private final Map<Identifier, SpriteAverage> sprites = new HashMap<>();
    private BlockStateModelSet models;

    /** Drops every colour after a resource reload. Returns true when that happened. */
    boolean refresh() {
        BlockStateModelSet current = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
        if (current == models) return false;
        models = current;
        blocks.clear();
        fluids.clear();
        sprites.clear();
        return true;
    }

    Entry block(BlockState state) {
        Entry entry = blocks.get(state);
        if (entry == null) {
            entry = computeBlock(state);
            blocks.put(state, entry);
        }
        return entry;
    }

    Entry fluid(FluidState state) {
        Entry entry = fluids.get(state.getType());
        if (entry == null) {
            FluidModel model = Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(state);
            SpriteAverage average = average(model.stillMaterial().sprite());
            entry = average == null
                    ? new Entry(state.createLegacyBlock().getMapColor(null, BlockPos.ZERO).col, 1.0f, null)
                    : new Entry(average.rgb(), average.alpha(), model.tintSource());
            fluids.put(state.getType(), entry);
        }
        return entry;
    }

    private Entry computeBlock(BlockState state) {
        BlockStateModel model = models.get(state);
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(42L), parts);

        TextureAtlasSprite particle = model.particleMaterial().sprite();
        BakedQuad face = topFace(parts, particle);
        TextureAtlasSprite sprite = face != null ? face.materialInfo().sprite() : particle;
        SpriteAverage average = average(sprite);
        if (average == null) {
            return new Entry(state.getMapColor(null, BlockPos.ZERO).col, 1.0f, null);
        }
        int tintIndex = face != null ? face.materialInfo().tintIndex() : -1;
        BlockTintSource tint = tintIndex < 0 ? null : Minecraft.getInstance().getBlockColors().getTintSource(state, tintIndex);
        // Clear glass has solid pixels only along its rim; leaves and plants have holes too but read as solid.
        float alpha = state.getBlock() instanceof TransparentBlock ? average.alpha() * average.coverage() : average.alpha();
        return new Entry(average.rgb(), alpha, tint);
    }

    /** The largest upward face, or the one with the particle texture for models such as crossed plants. */
    private static BakedQuad topFace(List<BlockStateModelPart> parts, TextureAtlasSprite particle) {
        BakedQuad best = null;
        float bestArea = 0.0f;
        BakedQuad fallback = null;
        for (BlockStateModelPart part : parts) {
            for (BakedQuad quad : part.getQuads(Direction.UP)) {
                float area = area(quad);
                if (area > bestArea) {
                    best = quad;
                    bestArea = area;
                }
            }
            for (BakedQuad quad : part.getQuads(null)) {
                if (quad.direction() == Direction.UP) {
                    float area = area(quad);
                    if (area > bestArea) {
                        best = quad;
                        bestArea = area;
                    }
                } else if (fallback == null && quad.materialInfo().sprite() == particle) {
                    fallback = quad;
                }
            }
        }
        return best != null ? best : fallback;
    }

    private static float area(BakedQuad quad) {
        float width = Math.max(Math.abs(quad.position2().x() - quad.position0().x()), 0.01f);
        float depth = Math.max(Math.abs(quad.position2().z() - quad.position0().z()), 0.01f);
        return width * depth;
    }

    private SpriteAverage average(TextureAtlasSprite sprite) {
        SpriteContents contents = sprite.contents();
        return sprites.computeIfAbsent(contents.name(), name -> readAverage(name, contents.width(), contents.height()));
    }

    private static SpriteAverage readAverage(Identifier name, int width, int height) {
        Identifier file = name.withPath(path -> "textures/" + path + ".png");
        try (InputStream in = Minecraft.getInstance().getResourceManager().open(file);
             NativeImage image = NativeImage.read(in)) {
            // Animated textures stack their frames, so only the first one is read.
            int w = Math.min(width, image.getWidth());
            int h = Math.min(height, image.getHeight());
            long red = 0;
            long green = 0;
            long blue = 0;
            long alpha = 0;
            int visible = 0;
            int sampled = 0;
            int stepX = Math.max(1, w / SAMPLES);
            int stepY = Math.max(1, h / SAMPLES);
            for (int y = 0; y < h; y += stepY) {
                for (int x = 0; x < w; x += stepX) {
                    sampled++;
                    int argb = image.getPixel(x, y);
                    int a = argb >>> 24;
                    if (a == 0) continue;
                    red += argb >> 16 & 255;
                    green += argb >> 8 & 255;
                    blue += argb & 255;
                    alpha += a;
                    visible++;
                }
            }
            if (visible == 0) return null;
            int rgb = Math.round((float) red / visible) << 16 | Math.round((float) green / visible) << 8
                    | Math.round((float) blue / visible);
            return new SpriteAverage(rgb, (float) visible / sampled, alpha / (255.0f * visible));
        } catch (IOException missing) {
            return null;
        }
    }
}
