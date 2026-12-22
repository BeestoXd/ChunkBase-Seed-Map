package net.seedbase.gui.scene;

import com.mojang.renderpearl.api.textures.GpuTextureView;

/** Receives the textures of the flat map, so the 3D view can lay them out as the ground. */
@FunctionalInterface
public interface GroundTiles {
    /** One piece of a texture and the blocks it covers. */
    void tile(GpuTextureView texture, int x0, int z0, int x1, int z1, float u0, float v0, float u1, float v1);

    /** Supplies the tiles that touch an area, coarser ones where a finer one is not ready. */
    @FunctionalInterface
    interface Source {
        void collect(int minX, int minZ, int maxX, int maxZ, double pixelsPerBlock, GroundTiles out);
    }
}
