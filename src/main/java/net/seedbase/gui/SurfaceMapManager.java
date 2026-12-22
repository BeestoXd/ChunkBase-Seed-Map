package net.seedbase.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.seedbase.core.ServerRules;
import net.seedbase.gui.scene.GroundTiles;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Block map of the chunks the client has loaded, one pixel per block, shared by the minimap and the world map. Chunks
 * are read on the render thread within a small time budget per frame, nearest first, and read again in turn so
 * building and mining show up. Explored tiles of every dimension stay until the player leaves the world.
 */
public final class SurfaceMapManager {
    private static final SurfaceMapManager INSTANCE = new SurfaceMapManager();

    private static final int TILE_CHUNKS = 4;
    private static final int TILE_PX = TILE_CHUNKS * 16;
    private static final int MAX_TILES = 512;
    private static final int MAX_UPLOADS_PER_FRAME = 6;
    private static final long NEW_CHUNK_BUDGET_NANOS = 1_500_000L;
    private static final long REFRESH_INTERVAL_NANOS = 16_000_000L;
    private static final long SEARCH_INTERVAL_NANOS = 8_000_000L;
    private static final long IDLE_SEARCH_INTERVAL_NANOS = 200_000_000L;
    /** The chunks right around the player are refreshed every other time, the rest take turns in between. */
    private static final int NEAR_CHUNKS = 25;
    private static final long MODE_DELAY_NANOS = 500_000_000L;

    /** In caves and in the Nether the map shows the layer around the player instead of the surface. */
    static final int CAVE_ABOVE = 4;
    static final int CAVE_DEPTH = 30;

    private static final int NEVER = Integer.MIN_VALUE;
    private static final int NO_FLOOR = Integer.MIN_VALUE;
    private static final int NOT_LOADED = Integer.MIN_VALUE + 1;
    private static final float HEIGHT_ONLY = 0.0f;
    private static final int EMPTY_PIXEL = 0xFF000000;
    private static final int END_VOID_PIXEL = 0xFF0A0017;

    /** Ground cover that would only add noise to the map. */
    private static final Set<Block> GROUND_COVER = Set.of(
            Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN,
            Blocks.SHORT_DRY_GRASS, Blocks.TALL_DRY_GRASS, Blocks.TALL_SEAGRASS
    );

    private static final class Tile {
        final NativeImage image = new NativeImage(TILE_PX, TILE_PX, true);
        final int[] scannedAt = new int[TILE_CHUNKS * TILE_CHUNKS];
        TextureResources texture;
        boolean dirty;

        Tile() {
            Arrays.fill(scannedAt, NEVER);
        }

        void close() {
            image.close();
            if (texture != null) {
                texture.close();
            }
        }
    }

    private final BlockColorTable colors = new BlockColorTable();
    private final Map<ResourceKey<Level>, Map<Long, Tile>> surfaceTiles = new HashMap<>();
    private final Map<Long, Tile> caveTiles = new LinkedHashMap<>(64, 0.75f, true);

    private ClientLevel level;
    private SurfaceShading.Ambience ambience = SurfaceShading.Ambience.OVERWORLD;
    private boolean caveMode;
    private boolean shownCave;
    private long modeChangeSince;
    private float daylight = 1.0f;

    private int[][] offsets = new int[0][];
    private int offsetsRadius = -1;
    private int nearCursor;
    private int farCursor;
    private boolean nearTurn;
    private long lastRefresh;
    private long lastSearch;
    private boolean searchAgain;
    private int scannedCenterX = Integer.MIN_VALUE;
    private int scannedCenterZ;
    private int scannedFor;
    private Map<Long, Tile> scannedTiles;

    // Scan state, reused so reading a chunk allocates nothing.
    private final SurfaceShading.Blend blend = new SurfaceShading.Blend();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final int[] heights = new int[17 * 17];
    private int caveTop;

    private SurfaceMapManager() {}

    public static SurfaceMapManager getInstance() {
        return INSTANCE;
    }

    /** Drops everything that was explored. Textures belong to the render thread, so calls from elsewhere are handed over to it. */
    public void clear() {
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(this::clear);
            return;
        }
        surfaceTiles.values().forEach(SurfaceMapManager::closeAll);
        surfaceTiles.clear();
        closeAll(caveTiles);
        level = null;
        caveMode = false;
        modeChangeSince = 0L;
    }

    private static void closeAll(Map<Long, Tile> tiles) {
        tiles.values().forEach(Tile::close);
        tiles.clear();
    }

    /** Follows the player into a new dimension or cave. Returns true while the map shows the cave layer. */
    public boolean track(ClientLevel currentLevel, LocalPlayer player, float partialTick) {
        if (colors.refresh()) clear();
        if (currentLevel != level) {
            closeAll(caveTiles);
            level = currentLevel;
            modeChangeSince = 0L;
            ambience = switch (currentLevel.dimension().identifier().getPath()) {
                case "the_nether" -> SurfaceShading.Ambience.NETHER;
                case "the_end" -> SurfaceShading.Ambience.END;
                default -> SurfaceShading.Ambience.OVERWORLD;
            };
            caveMode = isUnderground(player);
        }
        daylight = SurfaceShading.daylight(Minecraft.getInstance().gameRenderer.mainCamera().attributeProbe()
                .getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, partialTick));

        // Walking past a doorway should not flip the map back and forth.
        if (isUnderground(player) == caveMode) {
            modeChangeSince = 0L;
        } else {
            long now = System.nanoTime();
            if (modeChangeSince == 0L) {
                modeChangeSince = now;
            } else if (now - modeChangeSince > MODE_DELAY_NANOS) {
                caveMode = !caveMode;
                modeChangeSince = 0L;
                closeAll(caveTiles);
            }
        }
        caveTop = Mth.floor(player.getY()) + CAVE_ABOVE;
        shownCave = caveMode;
        return caveMode;
    }

    /** Overrides what {@link #track} found out about caves, until it is called again. */
    public void showCaves(boolean cave, Integer topY) {
        shownCave = cave;
        if (topY != null) caveTop = topY;
    }

    private Map<Long, Tile> tiles() {
        return shownCave ? caveTiles : surfaceTiles.computeIfAbsent(level.dimension(), d -> new LinkedHashMap<>(64, 0.75f, true));
    }

    private boolean isUnderground(LocalPlayer player) {
        if (!ServerRules.allowsCaves(level.dimensionType().hasCeiling())) return false;
        if (level.dimensionType().hasCeiling()) return true;
        if (ambience != SurfaceShading.Ambience.OVERWORLD) return false;
        BlockPos eye = BlockPos.containing(player.getEyePosition());
        return level.getBrightness(LightLayer.SKY, eye) == 0
                && level.getHeight(Heightmap.Types.MOTION_BLOCKING, eye.getX(), eye.getZ()) > eye.getY()
                && level.getFluidState(eye).isEmpty();
    }

    /** Reads new chunks around the player, or refreshes one that was read before. */
    public void scan(int centerX, int centerZ, int radiusBlocks) {
        // Without its caves, all there is to see of the Nether is the bedrock above it.
        if (level.dimensionType().hasCeiling() && !shownCave) return;
        int centerChunkX = centerX >> 4;
        int centerChunkZ = centerZ >> 4;
        prepareOffsets((radiusBlocks >> 4) + 1);
        Map<Long, Tile> tiles = tiles();
        int wanted = shownCave ? caveTop : 0;

        long now = System.nanoTime();
        boolean moved = centerChunkX != scannedCenterX || centerChunkZ != scannedCenterZ || tiles != scannedTiles || wanted != scannedFor;
        boolean waiting = false;
        // Looking for unread chunks means looking at every chunk in reach, so at high frame rates not every frame does.
        if (now - lastSearch > SEARCH_INTERVAL_NANOS && (moved || searchAgain || now - lastSearch > IDLE_SEARCH_INTERVAL_NANOS)) {
            waiting = readNewChunks(tiles, centerChunkX, centerChunkZ, wanted);
            searchAgain = waiting;
            scannedCenterX = centerChunkX;
            scannedCenterZ = centerChunkZ;
            scannedTiles = tiles;
            scannedFor = wanted;
            now = System.nanoTime();
            lastSearch = now;
        } else {
            waiting = searchAgain;
        }

        if (!waiting && offsets.length > 0 && now - lastRefresh > REFRESH_INTERVAL_NANOS) {
            lastRefresh = now;
            nearTurn = !nearTurn;
            int[] offset;
            if (nearTurn) {
                nearCursor = (nearCursor + 1) % Math.min(NEAR_CHUNKS, offsets.length);
                offset = offsets[nearCursor];
            } else {
                farCursor = (farCursor + 1) % offsets.length;
                offset = offsets[farCursor];
            }
            int cx = centerChunkX + offset[0];
            int cz = centerChunkZ + offset[1];
            LevelChunk chunk = loadedChunk(cx, cz);
            if (chunk != null) {
                scanChunk(tiles, chunk, cx, cz, wanted);
            }
        }
        evict(tiles);
    }

    /** Reads chunks that have been loaded since, nearest first. Returns true when time ran out before the last one. */
    private boolean readNewChunks(Map<Long, Tile> tiles, int centerChunkX, int centerChunkZ, int wanted) {
        long start = System.nanoTime();
        long lastKey = Long.MIN_VALUE;
        Tile tile = null;
        for (int[] offset : offsets) {
            int cx = centerChunkX + offset[0];
            int cz = centerChunkZ + offset[1];
            long key = tileKey(cx, cz);
            if (key != lastKey) {
                lastKey = key;
                tile = tiles.get(key);
            }
            if (tile != null && tile.scannedAt[slot(cx, cz)] == wanted) continue;
            LevelChunk chunk = loadedChunk(cx, cz);
            // Light arrives shortly after the blocks. A chunk read before that stays dark on the map for several seconds.
            if (chunk == null || !level.getLightEngine().lightOnInColumn(SectionPos.getZeroNode(cx, cz))) continue;
            if (System.nanoTime() - start > NEW_CHUNK_BUDGET_NANOS) return true;
            scanChunk(tiles, chunk, cx, cz, wanted);
            tile = tiles.get(key);
        }
        return false;
    }

    /** Draws the block map in block units with (originX, originZ) at the pose origin. Unread chunks stay clear. */
    public void render(GuiGraphicsExtractor context, int originX, int originZ, int radiusBlocks) {
        // Enlarged cave blocks keep hard edges; the surface at one pixel per block needs smoothing when it turns.
        renderArea(context, tiles(), originX, originZ, radiusBlocks, radiusBlocks, shownCave ? FilterMode.NEAREST : FilterMode.LINEAR);
    }

    /**
     * Draws what was explored of a dimension the same way, whichever dimension the player is in now. Caves are only
     * known around the player, so other dimensions always show their surface.
     */
    public void renderExplored(
            GuiGraphicsExtractor context, ResourceKey<Level> dimension, int originX, int originZ, int radiusX, int radiusZ, FilterMode filter
    ) {
        Map<Long, Tile> tiles = exploredTiles(dimension);
        if (tiles != null) renderArea(context, tiles, originX, originZ, radiusX, radiusZ, filter);
    }

    private Map<Long, Tile> exploredTiles(ResourceKey<Level> dimension) {
        return shownCave && level != null && level.dimension() == dimension ? caveTiles : surfaceTiles.get(dimension);
    }

    private static void renderArea(
            GuiGraphicsExtractor context, Map<Long, Tile> tiles, int originX, int originZ, int radiusX, int radiusZ, FilterMode filter
    ) {
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(filter);
        visitTiles(tiles, originX - radiusX, originZ - radiusZ, originX + radiusX, originZ + radiusZ, (view, x0, z0, x1, z1, u0, v0, u1, v1) ->
                context.blit(view, sampler, x0 - originX, z0 - originZ, x1 - originX, z1 - originZ, u0, u1, v0, v1));
    }

    /** Hands out the explored textures of a dimension that touch an area in blocks. */
    public void collectTiles(ResourceKey<Level> dimension, int minX, int minZ, int maxX, int maxZ, GroundTiles out) {
        Map<Long, Tile> tiles = exploredTiles(dimension);
        if (tiles != null) visitTiles(tiles, minX, minZ, maxX, maxZ, out);
    }

    private static void visitTiles(Map<Long, Tile> tiles, int minX, int minZ, int maxX, int maxZ, GroundTiles out) {
        int fromX = Math.floorDiv(minX, TILE_PX);
        int fromZ = Math.floorDiv(minZ, TILE_PX);
        int toX = Math.floorDiv(maxX, TILE_PX);
        int toZ = Math.floorDiv(maxZ, TILE_PX);
        int uploads = 0;
        // Zoomed out, the area holds far more places than there are tiles.
        boolean sparse = (long) (toX - fromX + 1) * (toZ - fromZ + 1) > tiles.size();
        List<Long> keys = new ArrayList<>();
        if (sparse) {
            keys.addAll(tiles.keySet());
        } else {
            for (int tz = fromZ; tz <= toZ; tz++) {
                for (int tx = fromX; tx <= toX; tx++) keys.add(key(tx, tz));
            }
        }
        for (long key : keys) {
            int tx = (int) (key >> 32);
            int tz = (int) key;
            if (tx < fromX || tx > toX || tz < fromZ || tz > toZ) continue;
            Tile tile = tiles.get(key);
            if (tile == null) continue;
            if (tile.dirty && uploads < MAX_UPLOADS_PER_FRAME) {
                upload(tile, tx, tz);
                uploads++;
            }
            if (tile.texture == null) continue;
            out.tile(tile.texture.textureView(), tx * TILE_PX, tz * TILE_PX, (tx + 1) * TILE_PX, (tz + 1) * TILE_PX, 0.0f, 0.0f, 1.0f, 1.0f);
        }
    }

    private static void upload(Tile tile, int tx, int tz) {
        if (tile.texture == null) {
            String label = "seedbase_blocks_" + tx + "_" + tz;
            tile.texture = TextureResources.from2dImage(() -> label, tile.image);
        } else {
            tile.image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), tile.texture.texture());
        }
        tile.dirty = false;
    }

    private static void evict(Map<Long, Tile> tiles) {
        Iterator<Tile> oldest = tiles.values().iterator();
        while (tiles.size() > MAX_TILES && oldest.hasNext()) {
            Tile tile = oldest.next();
            oldest.remove();
            tile.close();
        }
    }

    private void prepareOffsets(int radiusChunks) {
        if (radiusChunks == offsetsRadius) return;
        offsetsRadius = radiusChunks;
        List<int[]> list = new ArrayList<>();
        for (int dz = -radiusChunks; dz <= radiusChunks; dz++) {
            for (int dx = -radiusChunks; dx <= radiusChunks; dx++) {
                if (dx * dx + dz * dz <= (radiusChunks + 1) * (radiusChunks + 1)) {
                    list.add(new int[]{dx, dz});
                }
            }
        }
        list.sort(Comparator.comparingInt(o -> o[0] * o[0] + o[1] * o[1]));
        offsets = list.toArray(new int[0][]);
        nearCursor = 0;
        farCursor = 0;
    }

    private LevelChunk loadedChunk(int cx, int cz) {
        return level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
    }

    private static long key(int tx, int tz) {
        return (long) tx << 32 ^ (tz & 0xFFFFFFFFL);
    }

    private static long tileKey(int cx, int cz) {
        return key(Math.floorDiv(cx, TILE_CHUNKS), Math.floorDiv(cz, TILE_CHUNKS));
    }

    private static int slot(int cx, int cz) {
        return Math.floorMod(cz, TILE_CHUNKS) * TILE_CHUNKS + Math.floorMod(cx, TILE_CHUNKS);
    }

    private void scanChunk(Map<Long, Tile> tiles, LevelChunk chunk, int cx, int cz, int wanted) {
        Tile tile = tiles.computeIfAbsent(tileKey(cx, cz), k -> new Tile());
        tile.scannedAt[slot(cx, cz)] = wanted;

        LevelChunk north = loadedChunk(cx, cz - 1);
        LevelChunk west = loadedChunk(cx - 1, cz);
        LevelChunk northWest = loadedChunk(cx - 1, cz - 1);
        for (int z = -1; z < 16; z++) {
            for (int x = -1; x < 16; x++) {
                LevelChunk source = z < 0 ? (x < 0 ? northWest : north) : (x < 0 ? west : chunk);
                heights[(z + 1) * 17 + x + 1] = source == null ? NOT_LOADED : readColumn(source, x & 15, z & 15, HEIGHT_ONLY);
            }
        }

        int px = Math.floorMod(cx, TILE_CHUNKS) * 16;
        int pz = Math.floorMod(cz, TILE_CHUNKS) * 16;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int here = heights[(z + 1) * 17 + x + 1];
                int northern = heights[z * 17 + x + 1];
                int northWestern = heights[z * 17 + x];
                float relief = here == NO_FLOOR ? SurfaceShading.FLAT : SurfaceShading.relief(
                        heightStep(here, northern), heightStep(here, northWestern)
                );
                blend.reset();
                int floor = readColumn(chunk, x, z, relief);
                int pixel = floor != NO_FLOOR || !blend.isEmpty() ? blend.toArgb()
                        : ambience == SurfaceShading.Ambience.END ? END_VOID_PIXEL : EMPTY_PIXEL;
                if (tile.image.getPixel(px + x, pz + z) != pixel) {
                    tile.image.setPixel(px + x, pz + z, pixel);
                    tile.dirty = true;
                }
            }
        }
    }

    /** The void and unopened rock count as height 0, which gives island and cave edges a clear outline. */
    private static int heightStep(int here, int neighbour) {
        return neighbour == NOT_LOADED ? 0 : here - (neighbour == NO_FLOOR ? 0 : neighbour);
    }

    /**
     * Walks one column down to its first opaque block and returns that height, or {@link #NO_FLOOR}.
     * The layers on the way are mixed into {@link #blend}, unless the relief is {@link #HEIGHT_ONLY}.
     */
    private int readColumn(LevelChunk chunk, int x, int z, float relief) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        int bottom = level.getMinY();
        boolean open = true;
        if (shownCave) {
            open = top < caveTop;
            top = Math.min(top, caveTop);
            bottom = Math.max(bottom, caveTop - CAVE_DEPTH + 1);
        }

        LevelChunkSection[] sections = chunk.getSections();
        int worldX = chunk.getPos().getMinBlockX() + x;
        int worldZ = chunk.getPos().getMinBlockZ() + z;
        boolean inFluid = false;
        for (int y = top; y >= bottom; y--) {
            int index = chunk.getSectionIndex(y);
            if (index < 0 || index >= sections.length) continue;
            LevelChunkSection section = sections[index];
            if (section.hasOnlyAir()) {
                open = true;
                inFluid = false;
                y = y & ~15;
                continue;
            }
            BlockState state = section.getBlockState(x, y & 15, z);
            if (state.isAir()) {
                open = true;
                inFluid = false;
                continue;
            }
            // A cave starts at the first air or fluid below the player's ceiling.
            FluidState fluid = state.getFluidState();
            if (!open && fluid.isEmpty()) continue;
            open = true;
            if (fluid.isEmpty()) {
                inFluid = false;
            } else if (!inFluid) {
                inFluid = true;
                BlockColorTable.Entry entry = colors.fluid(fluid);
                if (relief != HEIGHT_ONLY) {
                    addLayer(
                            entry, fluid.createLegacyBlock(), worldX, y, worldZ,
                            entry.opaque() ? relief : SurfaceShading.FLAT, SurfaceShading.FLUID_BRIGHTNESS
                    );
                }
                if (entry.opaque()) return y;
            }
            if (state.getBlock() instanceof LiquidBlock || GROUND_COVER.contains(state.getBlock())
                    || state.getRenderShape() == RenderShape.INVISIBLE) {
                continue;
            }

            BlockColorTable.Entry entry = colors.block(state);
            if (relief != HEIGHT_ONLY) {
                // Below water the fading sky light already darkens the ground.
                float depth = entry.opaque() && !inFluid ? SurfaceShading.depth(y) : 1.0f;
                addLayer(entry, state, worldX, y, worldZ, entry.opaque() ? relief : SurfaceShading.FLAT, depth);
            }
            if (entry.opaque()) return y;
        }
        return NO_FLOOR;
    }

    private void addLayer(
            BlockColorTable.Entry entry, BlockState state, int x, int y, int z, float relief, float dimming
    ) {
        int rgb = entry.colorAt(state, level, cursor.set(x, y, z));
        if (state.getLightEmission() >= SurfaceShading.GLOWING) {
            blend.addGlowing(rgb, state.getBlock() instanceof LiquidBlock ? SurfaceShading.lavaGlow(relief) : 1.0f);
            return;
        }
        cursor.set(x, y + 1, z);
        float light = SurfaceShading.brightness(
                ambience, level.getBrightness(LightLayer.BLOCK, cursor), level.getBrightness(LightLayer.SKY, cursor), daylight
        );
        blend.add(rgb, entry.opaque() ? 1.0f : entry.alpha(), ambience, relief, light * dimming);
    }
}
