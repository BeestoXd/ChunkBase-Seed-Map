package net.seedbase.gui.preview;

import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureCalculator.StructureLocation;
import net.seedbase.core.StructureDiskCache;
import net.seedbase.core.StructureType;
import net.seedbase.gui.BiomeTileManager;
import net.seedbase.gui.MarkerClusterer;
import net.seedbase.gui.SeedMapScreen;
import net.seedbase.gui.StructureIconRenderer;
import net.seedbase.gui.map.MapStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Map of a world that does not exist yet, drawn from its seed. It can be dragged and zoomed. Everything slow runs on
 * a background thread, and changing the seed drops whatever is still being computed for the old one.
 */
public class PreviewMap extends AbstractWidget {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "SeedBase-Preview");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    /** Zoom in screen pixels per block. */
    private static final double START_ZOOM = 0.5;
    private static final double MIN_ZOOM = 1.0 / 32.0;
    private static final double MAX_ZOOM = 8.0;
    private static final double ZOOM_STEP = 1.2;
    private static final int ICON = 12;
    private static final int SPAWN_SIZE = 16;
    private static final int BACKGROUND = 0xFF101418;
    /** Chunks searched beyond the edge, so a small drag does not need a new search. */
    private static final int SEARCH_MARGIN = 24;
    /** A map that has not been drawn for this long is closed or on another tab, so its search stops. */
    private static final long ABANDONED_MS = 2000L;

    private record World(long seed, StructureType.Dimension dimension) {}

    private record Ready(World world, int spawnX, int spawnZ) {}

    private record Area(World world, int minX, int minZ, int maxX, int maxZ, List<StructureType> types) {
        boolean covers(Area other) {
            return world.equals(other.world) && types.equals(other.types)
                    && minX <= other.minX && minZ <= other.minZ && maxX >= other.maxX && maxZ >= other.maxZ;
        }
    }

    private record Found(Area area, List<StructureLocation> structures) {}

    private World world = new World(0L, StructureType.Dimension.OVERWORLD);
    private volatile World wanted = world;
    private volatile Ready ready;
    private volatile Area searched;
    private volatile Found found;
    private volatile long lastDrawn;
    private String notice;

    private double centerX;
    private double centerZ;
    private double zoom = START_ZOOM;
    private boolean atSpawn = true;

    public PreviewMap() {
        super(0, 0, 100, 100, Component.literal("Seed preview map"));
    }

    /** Shows another world. Keeps the view, except that a view that was never moved goes to the new spawn. */
    public void show(long seed, StructureType.Dimension dimension) {
        World next = new World(seed, dimension);
        if (next.equals(world)) return;
        world = next;
        wanted = next;
        searched = null;
        found = null;
        // Worlds that are only looked at should not leave files behind.
        StructureDiskCache.keepOffDisk(seed);
        if (seed == 0L) return;
        WORKER.execute(() -> {
            if (!next.equals(wanted) || !BiomeMapProvider.getInstance().ensureReady(seed, dimension)) return;
            ChunkPos spawn = BiomeMapProvider.getInstance().getSpawnChunk();
            ready = new Ready(next, spawn == null ? 0 : spawn.getMiddleBlockX(), spawn == null ? 0 : spawn.getMiddleBlockZ());
        });
    }

    /** Text laid over the map when it does not match the world that would be created, or null. */
    public void setNotice(String text) {
        notice = text;
    }

    public void goToSpawn() {
        atSpawn = true;
    }

    public double centerX() {
        return centerX;
    }

    public double centerZ() {
        return centerZ;
    }

    /** Stops the running search, before something else uses the world generator for other seeds. */
    public void stop() {
        searched = null;
    }

    private static float guiScale() {
        return Minecraft.getInstance().getWindow().getGuiScale();
    }

    private double blocksPerUnit() {
        return guiScale() / zoom;
    }

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor context) {
        lastDrawn = System.currentTimeMillis();
        Font font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        MapStyle.box(context, x, y, width, height, BACKGROUND, isFocused() ? MapStyle.WHITE : MapStyle.BORDER);
        context.enableScissor(x + 1, y + 1, getRight() - 1, getBottom() - 1);
        Ready now = ready;
        if (now == null || !now.world.equals(world)) {
            String text = world.seed == 0L ? "Seed 0 cannot be previewed" : "Preparing preview...";
            context.centeredText(font, text, x + width / 2, y + height / 2 - 4, MapStyle.WHITE);
            context.disableScissor();
            return;
        }
        if (atSpawn) {
            centerX = now.spawnX;
            centerZ = now.spawnZ;
        }
        drawBiomes(context);
        StructureLocation hovered = drawStructures(context, font);
        if (world.dimension == StructureType.Dimension.OVERWORLD) drawSpawn(context, font, now);
        drawReadouts(context, font);
        context.disableScissor();
        if (hovered != null) {
            MapStyle.tooltip(context, font, Component.literal(
                    hovered.displayName() + "\nX: " + hovered.blockX() + ", Z: " + hovered.blockZ()), context.mouseX(), context.mouseY());
        }
    }

    private void drawBiomes(GuiGraphicsExtractor context) {
        double perUnit = blocksPerUnit();
        int originX = (int) Math.floor(centerX);
        int originZ = (int) Math.floor(centerZ);
        context.pose().pushMatrix();
        context.pose().translate(getX() + width / 2.0f, getY() + height / 2.0f);
        context.pose().scale((float) (1.0 / perUnit), (float) (1.0 / perUnit));
        context.pose().translate((float) (originX - centerX), (float) (originZ - centerZ));
        BiomeTileManager.getInstance().renderArea(
                context, world.seed, world.dimension, originX, originZ,
                (int) Math.ceil(width / 2.0 * perUnit) + 2, (int) Math.ceil(height / 2.0 * perUnit) + 2,
                zoom, zoom >= 1.0 ? FilterMode.NEAREST : FilterMode.LINEAR
        );
        context.pose().popMatrix();
    }

    private int screenX(double blockX) {
        return (int) Math.round(getX() + width / 2.0 + (blockX - centerX) / blocksPerUnit());
    }

    private int screenY(double blockZ) {
        return (int) Math.round(getY() + height / 2.0 + (blockZ - centerZ) / blocksPerUnit());
    }

    /** Draws the icons and returns the structure under the mouse. */
    private StructureLocation drawStructures(GuiGraphicsExtractor context, Font font) {
        Area area = neededArea();
        if (area == null) {
            searched = null;
            return null;
        }
        search(area);
        Found shown = found;
        if (shown == null || !shown.area.world.equals(world)) return null;

        List<StructureLocation> visible = new ArrayList<>();
        for (StructureLocation loc : shown.structures) {
            int sx = screenX(loc.blockX());
            int sy = screenY(loc.blockZ());
            if (area.types.contains(loc.type()) && sx > getX() - ICON && sx < getRight() + ICON && sy > getY() - ICON && sy < getBottom() + ICON) {
                visible.add(loc);
            }
        }
        int count = visible.size();
        int[] xs = new int[count];
        int[] ys = new int[count];
        for (int i = 0; i < count; i++) {
            xs[i] = screenX(visible.get(i).blockX());
            ys[i] = screenY(visible.get(i).blockZ());
        }
        int[] anchorOf = MarkerClusterer.cluster(xs, ys, count, ICON - 3);
        StructureLocation hovered = null;
        for (int i = 0; i < count; i++) {
            if (anchorOf[i] != i) continue;
            boolean under = isHovered() && Math.abs(context.mouseX() - xs[i]) <= ICON / 2 && Math.abs(context.mouseY() - ys[i]) <= ICON / 2;
            if (under) hovered = visible.get(i);
            StructureIconRenderer.renderIcon(context, visible.get(i).getIcon(), xs[i] - ICON / 2, ys[i] - ICON / 2, ICON, ICON, under);
        }
        return hovered;
    }

    /** The chunks on screen and the structures to look for there, or null when there is nothing to look for. */
    private Area neededArea() {
        if (!SeedConfigManager.isStructureLocatorOn()) return null;
        double halfX = width / 2.0 * blocksPerUnit() / 16.0;
        double halfZ = height / 2.0 * blocksPerUnit() / 16.0;
        long chunks = (long) (halfX * 2.0 * halfZ * 2.0);
        List<StructureType> types = new ArrayList<>();
        for (StructureType type : SeedConfigManager.getEnabledStructures()) {
            if (type.getDimension() == world.dimension && !type.isMapLayer() && !type.isSlowToFind()
                    && !SeedMapScreen.isHiddenAtZoom(type, chunks)) types.add(type);
        }
        if (types.isEmpty()) return null;
        return new Area(world,
                (int) Math.floor(centerX / 16.0 - halfX), (int) Math.floor(centerZ / 16.0 - halfZ),
                (int) Math.ceil(centerX / 16.0 + halfX), (int) Math.ceil(centerZ / 16.0 + halfZ), types);
    }

    private void search(Area needed) {
        Area last = searched;
        if (last != null && last.covers(needed)) return;
        Area area = new Area(needed.world, needed.minX - SEARCH_MARGIN, needed.minZ - SEARCH_MARGIN,
                needed.maxX + SEARCH_MARGIN, needed.maxZ + SEARCH_MARGIN, needed.types);
        searched = area;
        WORKER.execute(() -> {
            if (searched != area) return;
            List<StructureLocation> result = StructureCalculator.findStructuresInRegion(
                    area.world.seed, area.world.dimension, area.minX, area.minZ, area.maxX, area.maxZ, area.types,
                    () -> isAbandoned(area), (soFar, done) -> {
                        Found shown = found;
                        // Partial results are only better than nothing, not than what an overlapping search found.
                        if (searched == area && (shown == null || !shown.area.world.equals(area.world))) {
                            found = new Found(area, List.copyOf(soFar));
                        }
                    }
            );
            if (searched == area) found = new Found(area, List.copyOf(result));
        });
    }

    private boolean isAbandoned(Area area) {
        if (searched == area && System.currentTimeMillis() - lastDrawn > ABANDONED_MS) {
            searched = null;
        }
        return searched != area;
    }

    private void drawSpawn(GuiGraphicsExtractor context, Font font, Ready now) {
        int sx = screenX(now.spawnX);
        int sy = screenY(now.spawnZ);
        StructureIconRenderer.renderIcon(context, StructureIconRenderer.SPAWN_ICON, sx - SPAWN_SIZE / 2, sy - SPAWN_SIZE / 2, SPAWN_SIZE, SPAWN_SIZE, false);
        MapStyle.centeredLine(context, font, "Spawn", sx, sy + SPAWN_SIZE / 2 + 1, MapStyle.WHITE);
    }

    private void drawReadouts(GuiGraphicsExtractor context, Font font) {
        boolean mouse = isHovered();
        int blockX = (int) Math.floor(mouse ? centerX + (context.mouseX() - getX() - width / 2.0) * blocksPerUnit() : centerX);
        int blockZ = (int) Math.floor(mouse ? centerZ + (context.mouseY() - getY() - height / 2.0) * blocksPerUnit() : centerZ);
        String biome = BiomeMapProvider.getInstance().getExactSurfaceBiomeName(blockX, blockZ);
        String place = "X: " + blockX + " Z: " + blockZ + (biome == null ? "" : "  " + biome);
        MapStyle.centeredLine(context, font, place, getX() + 6 + font.width(place) / 2, getBottom() - 12, MapStyle.WHITE);
        String seed = "Seed: " + world.seed;
        int right = getRight() - 6 - font.width(seed) / 2;
        if (right - font.width(seed) / 2 > getX() + font.width(place) + 14) {
            MapStyle.centeredLine(context, font, seed, right, getBottom() - 12, MapStyle.WHITE);
        }
        if (notice != null) MapStyle.centeredLine(context, font, notice, getX() + width / 2, getY() + 5, 0xFFFFD37A);
    }

    @Override
    protected void onDrag(MouseButtonEvent event, double deltaX, double deltaY) {
        atSpawn = false;
        centerX -= deltaX * blocksPerUnit();
        centerZ -= deltaY * blocksPerUnit();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (!isMouseOver(mouseX, mouseY) || vertical == 0.0) return false;
        double before = blocksPerUnit();
        zoom = Math.clamp(zoom * Math.pow(ZOOM_STEP, vertical), MIN_ZOOM, MAX_ZOOM);
        double change = before - blocksPerUnit();
        if (!atSpawn) {
            centerX += (mouseX - getX() - width / 2.0) * change;
            centerZ += (mouseY - getY() - height / 2.0) * change;
        }
        return true;
    }

    @Override
    public void playDownSound(net.minecraft.client.sounds.SoundManager sounds) {
        // Dragging a map does not click.
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }
}
