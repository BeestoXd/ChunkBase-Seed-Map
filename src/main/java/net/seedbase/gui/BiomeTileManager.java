package net.seedbase.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.TextureResources;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.StructureType;
import net.seedbase.core.WorldTerrainProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Xaero-style multi-LOD GPU tile cache and async renderer.
 * Manages world-aligned 128x128 pixel DynamicTexture tiles across block-step LODs
 * (1, 2, 4, 8, 16, 32) so panning and zooming never recomputes visible pixels from scratch.
 */
public final class BiomeTileManager {
    private static final BiomeTileManager INSTANCE = new BiomeTileManager();

    public static final int TILE_PX = 128;
    private static final int MAX_CACHED_TILES = 480;
    private static final int MAX_PENDING_TILES = 192;
    private static final int MAX_UPLOADS_PER_FRAME = 6;
    private static final int MAX_STEP = 128;

    public record TileKey(long seed, StructureType.Dimension dim, int blockStep, int tx, int tz) {}

    private static final class CachedTile {
        final TextureResources texture;
        CachedTile(TextureResources texture) {
            this.texture = texture;
        }
        void close() {
            texture.close();
        }
    }

    private record PendingTask(TileKey key, long generation) {}
    private record CompletedTile(TileKey key, long generation, int[] pixels) {}

    private final AtomicLong generation = new AtomicLong(1L);
    private long activeSeed = Long.MIN_VALUE;
    private StructureType.Dimension activeDim = null;

    // Render-thread LRU GPU cache
    private final Map<TileKey, CachedTile> gpuTiles = new LinkedHashMap<>(128, 0.75f, true);
    private final ConcurrentLinkedQueue<CompletedTile> completedQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<TileKey, Long> inFlight = new ConcurrentHashMap<>();

    // Worker coordination
    private final Object workLock = new Object();
    private final Map<TileKey, PendingTask> pendingMap = new HashMap<>();
    private volatile double focusWorldX = 0.0;
    private volatile double focusWorldZ = 0.0;
    private volatile int priorityStep = 4;

    private BiomeTileManager() {
        int workerCount = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() / 2));
        for (int i = 0; i < workerCount; i++) {
            Thread t = new Thread(this::workerLoop, "SeedBase-TileWorker-" + i);
            t.setDaemon(true);
            t.start();
        }
    }

    public static BiomeTileManager getInstance() {
        return INSTANCE;
    }

    /**
     * Clears pending jobs and invalidates existing tiles across seed/dimension switches.
     * Safe to invoke from any thread; GPU textures are disposed immediately on the render thread.
     */
    public void invalidate() {
        generation.incrementAndGet();
        synchronized (workLock) {
            pendingMap.clear();
        }
        inFlight.clear();
        completedQueue.clear();
        if (RenderSystem.isOnRenderThread()) {
            disposeAllGpuTiles();
        }
    }

    private void disposeAllGpuTiles() {
        Iterator<CachedTile> it = gpuTiles.values().iterator();
        while (it.hasNext()) {
            it.next().close();
            it.remove();
        }
    }

    /**
     * Selects crisp block-per-pixel LOD matching current zoom.
     */
    public static int selectBlockStep(double zoomPixelsPerBlock) {
        if (zoomPixelsPerBlock >= 0.65) return 1;
        if (zoomPixelsPerBlock >= 0.32) return 2;
        if (zoomPixelsPerBlock >= 0.16) return 4;
        if (zoomPixelsPerBlock >= 0.08) return 8;
        if (zoomPixelsPerBlock >= 0.04) return 16;
        if (zoomPixelsPerBlock >= 0.02) return 32;
        if (zoomPixelsPerBlock >= 0.01) return 64;
        return 128;
    }

    /**
     * Renders the cached terrain/biome map region into {@code [screenX, screenY, screenX + width, screenY + height]}
     * while scheduling missing tiles asynchronously around the viewport center.
     *
     * @return fraction of primary-LOD tiles currently ready (0.0 .. 1.0)
     */
    public float renderRegion(
            GuiGraphicsExtractor context,
            long seed,
            StructureType.Dimension dim,
            int screenX,
            int screenY,
            int width,
            int height,
            double centerWorldX,
            double centerWorldZ,
            double zoomPixelsPerBlock
    ) {
        if (seed == 0L || width <= 0 || height <= 0 || zoomPixelsPerBlock <= 0.0) {
            return 0.0f;
        }

        if (seed != activeSeed || dim != activeDim) {
            activeSeed = seed;
            activeDim = dim;
            invalidate();
        }

        if (!BiomeMapProvider.getInstance().ensureReady(seed, dim)) {
            context.fill(screenX, screenY, screenX + width, screenY + height, 0xFF1A2029);
            return 0.0f;
        }

        int blockStep = selectBlockStep(zoomPixelsPerBlock);
        this.focusWorldX = centerWorldX;
        this.focusWorldZ = centerWorldZ;
        this.priorityStep = blockStep;

        long curGen = generation.get();
        uploadCompletedTiles(curGen);
        evictExcessTiles();

        double viewLeft = centerWorldX - (width * 0.5) / zoomPixelsPerBlock;
        double viewTop = centerWorldZ - (height * 0.5) / zoomPixelsPerBlock;
        double viewRight = viewLeft + width / zoomPixelsPerBlock;
        double viewBottom = viewTop + height / zoomPixelsPerBlock;

        int tileSpan = TILE_PX * blockStep;
        int minTx = Math.floorDiv((int) Math.floor(viewLeft), tileSpan);
        int maxTx = Math.floorDiv((int) Math.floor(viewRight), tileSpan);
        int minTz = Math.floorDiv((int) Math.floor(viewTop), tileSpan);
        int maxTz = Math.floorDiv((int) Math.floor(viewBottom), tileSpan);

        GpuSampler nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        context.enableScissor(screenX, screenY, screenX + width, screenY + height);
        context.fill(screenX, screenY, screenX + width, screenY + height, 0xFF141920);

        int totalTiles = 0;
        int readyTiles = 0;
        List<TileKey> missingTiles = new ArrayList<>();

        for (int tz = minTz; tz <= maxTz; tz++) {
            double wz0 = (double) tz * tileSpan;
            double wz1 = wz0 + tileSpan;
            int sy0 = screenY + (int) Math.round((wz0 - viewTop) * zoomPixelsPerBlock);
            int sy1 = screenY + (int) Math.round((wz1 - viewTop) * zoomPixelsPerBlock);
            if (sy1 <= sy0) continue;

            for (int tx = minTx; tx <= maxTx; tx++) {
                double wx0 = (double) tx * tileSpan;
                double wx1 = wx0 + tileSpan;
                int sx0 = screenX + (int) Math.round((wx0 - viewLeft) * zoomPixelsPerBlock);
                int sx1 = screenX + (int) Math.round((wx1 - viewLeft) * zoomPixelsPerBlock);
                if (sx1 <= sx0) continue;

                totalTiles++;
                TileKey key = new TileKey(seed, dim, blockStep, tx, tz);
                CachedTile cached = gpuTiles.get(key);
                if (cached != null) {
                    readyTiles++;
                    context.blit(cached.texture.textureView(), nearestSampler, sx0, sy0, sx1, sy1, 0.0f, 1.0f, 0.0f, 1.0f);
                } else {
                    drawFallbackTile(context, nearestSampler, seed, dim, blockStep, tx, tz, sx0, sy0, sx1, sy1);
                    missingTiles.add(key);
                }
            }
        }

        context.disableScissor();
        enqueueMissingTiles(missingTiles, curGen);
        return totalTiles > 0 ? (float) readyTiles / totalTiles : 1.0f;
    }

    private void drawFallbackTile(
            GuiGraphicsExtractor context,
            GpuSampler sampler,
            long seed,
            StructureType.Dimension dim,
            int blockStep,
            int tx,
            int tz,
            int sx0,
            int sy0,
            int sx1,
            int sy1
    ) {
        // Check coarser parent LODs first (smooth instant coverage when zooming in)
        for (int pStep = blockStep * 2, mul = 2; pStep <= MAX_STEP; pStep *= 2, mul *= 2) {
            int pTx = Math.floorDiv(tx, mul);
            int pTz = Math.floorDiv(tz, mul);
            CachedTile parent = gpuTiles.get(new TileKey(seed, dim, pStep, pTx, pTz));
            if (parent != null) {
                float u0 = (float) (tx - pTx * mul) / mul;
                float u1 = u0 + 1.0f / mul;
                float v0 = (float) (tz - pTz * mul) / mul;
                float v1 = v0 + 1.0f / mul;
                context.blit(parent.texture.textureView(), sampler, sx0, sy0, sx1, sy1, u0, u1, v0, v1);
                return;
            }
        }

        // Otherwise check finer child LODs (instant coverage when zooming out)
        if (blockStep > 1) {
            int cStep = blockStep / 2;
            int midX = (sx0 + sx1) / 2;
            int midY = (sy0 + sy1) / 2;
            for (int cz = 0; cz < 2; cz++) {
                int y0 = cz == 0 ? sy0 : midY;
                int y1 = cz == 0 ? midY : sy1;
                for (int cx = 0; cx < 2; cx++) {
                    int x0 = cx == 0 ? sx0 : midX;
                    int x1 = cx == 0 ? midX : sx1;
                    CachedTile child = gpuTiles.get(new TileKey(seed, dim, cStep, tx * 2 + cx, tz * 2 + cz));
                    if (child != null) {
                        context.blit(child.texture.textureView(), sampler, x0, y0, x1, y1, 0.0f, 1.0f, 0.0f, 1.0f);
                    }
                }
            }
        }
    }

    private void enqueueMissingTiles(List<TileKey> missingTiles, long curGen) {
        if (missingTiles.isEmpty()) return;
        synchronized (workLock) {
            // Drop stale generation queue entries cleanly
            pendingMap.entrySet().removeIf(e -> e.getValue().generation() != curGen);
            for (TileKey key : missingTiles) {
                if (inFlight.containsKey(key) || pendingMap.containsKey(key)) continue;
                if (pendingMap.size() >= MAX_PENDING_TILES) break;
                pendingMap.put(key, new PendingTask(key, curGen));
            }
            workLock.notifyAll();
        }
    }

    private void uploadCompletedTiles(long curGen) {
        int uploads = 0;
        CompletedTile done;
        while (uploads < MAX_UPLOADS_PER_FRAME && (done = completedQueue.poll()) != null) {
            if (done.generation() != curGen) continue;
            if (gpuTiles.containsKey(done.key())) continue;

            TileKey k = done.key();
            String label = "seedbase_tile_" + k.blockStep() + "_" + k.tx() + "_" + k.tz();
            GpuSampler nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            TextureResources texRes;
            try (NativeImage img = new NativeImage(TILE_PX, TILE_PX, false)) {
                int[] pixels = done.pixels();
                for (int py = 0; py < TILE_PX; py++) {
                    int row = py * TILE_PX;
                    for (int px = 0; px < TILE_PX; px++) {
                        img.setPixel(px, py, pixels[row + px]);
                    }
                }
                texRes = TextureResources.from2dImage(() -> label, img, nearestSampler);
            }
            gpuTiles.put(k, new CachedTile(texRes));
            uploads++;
        }
    }

    private void evictExcessTiles() {
        if (gpuTiles.size() <= MAX_CACHED_TILES) return;
        Iterator<Map.Entry<TileKey, CachedTile>> it = gpuTiles.entrySet().iterator();
        while (gpuTiles.size() > MAX_CACHED_TILES && it.hasNext()) {
            CachedTile oldest = it.next().getValue();
            it.remove();
            oldest.close();
        }
    }

    private void workerLoop() {
        while (true) {
            PendingTask task;
            synchronized (workLock) {
                while (pendingMap.isEmpty()) {
                    try {
                        workLock.wait();
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
                task = pickClosestTask();
                if (task != null) {
                    pendingMap.remove(task.key());
                }
            }
            if (task == null) continue;

            TileKey k = task.key();
            if (task.generation() != generation.get()) continue;
            if (inFlight.putIfAbsent(k, task.generation()) != null) continue;

            try {
                int[] pixels = new int[TILE_PX * TILE_PX];
                int span = TILE_PX * k.blockStep();
                int minX = k.tx() * span;
                int minZ = k.tz() * span;
                boolean ok = WorldTerrainProvider.getInstance().renderTile(
                        k.seed(),
                        k.dim(),
                        minX,
                        minZ,
                        TILE_PX,
                        k.blockStep(),
                        pixels,
                        () -> task.generation() != generation.get()
                );
                if (ok && task.generation() == generation.get()) {
                    completedQueue.add(new CompletedTile(k, task.generation(), pixels));
                }
            } catch (Throwable ignored) {
                // Keep worker thread alive on transient state swaps
            } finally {
                inFlight.remove(k);
            }
        }
    }

    private PendingTask pickClosestTask() {
        long curGen = generation.get();
        double fx = this.focusWorldX;
        double fz = this.focusWorldZ;
        int curStep = this.priorityStep;

        PendingTask best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        Iterator<Map.Entry<TileKey, PendingTask>> it = pendingMap.entrySet().iterator();
        while (it.hasNext()) {
            PendingTask t = it.next().getValue();
            if (t.generation() != curGen) {
                it.remove();
                continue;
            }
            TileKey k = t.key();
            int span = TILE_PX * k.blockStep();
            double cx = k.tx() * (double) span + span * 0.5;
            double cz = k.tz() * (double) span + span * 0.5;
            double dx = (cx - fx) / span;
            double dz = (cz - fz) / span;
            double stepPenalty = (k.blockStep() == curStep) ? 0.0 : 1000.0;
            double score = stepPenalty + (dx * dx + dz * dz);
            if (score < bestScore) {
                bestScore = score;
                best = t;
            }
        }
        return best;
    }
}
