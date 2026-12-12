package net.seedbase.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.seedbase.config.CompletedManager;
import net.seedbase.core.BiomeLocator;
import net.seedbase.core.SeedManager;
import net.seedbase.core.SlimeChunkCalculator;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureCalculator.StructureLocation;
import net.seedbase.core.StructureType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class SeedMapScreen extends Screen {
    private double centerX = 0;
    private double centerZ = 0;
    private double zoom = net.seedbase.config.SeedConfigManager.DEFAULT_MAP_ZOOM;

    private boolean dragging = false;
    private double dragStartX = 0;
    private double dragStartZ = 0;

    private StructureLocation selectedStructure = null;
    private int selectedTargetY = 64;

    private StructureType.Dimension currentDimension = StructureType.Dimension.OVERWORLD;
    private boolean showSlimeChunks = true;

    private final EnumSet<StructureType> enabledStructures = EnumSet.noneOf(StructureType.class);
    /** Biomes picked in the drawer's Biome dropdown (ids without namespace), across all dimensions. */
    private final java.util.LinkedHashSet<String> enabledBiomes = new java.util.LinkedHashSet<>();
    private boolean structuresExpanded = true;
    private boolean biomesExpanded = true;
    private Button featuresButton;
    private Button untrackButton;
    private Button scannedSeedsButton;

    private boolean filterDrawerOpen = false;
    private int drawerScrollY = 0;

    private EditBox seedInputField;
    private boolean editingSeed = false;
    private boolean initialized = false;
    private boolean skipNextContextSync = false;
    private String statusNotification = "";
    private long notificationExpireTime = 0;

    private record StructureQuery(
            long seed,
            StructureType.Dimension dim,
            int minCX,
            int minCZ,
            int maxCX,
            int maxCZ,
            List<StructureType> features,
            boolean includeDungeonGapples
    ) {}

    private record ViewportSnapshot(
            long seed,
            StructureType.Dimension dimension,
            int featuresHash,
            boolean includeDungeonGapples,
            int minChunkX,
            int minChunkZ,
            int maxChunkX,
            int maxChunkZ,
            List<StructureLocation> structures
    ) {}

    private static final Map<StructureType.Dimension, ViewportSnapshot> SESSION_VIEWPORTS =
            Collections.synchronizedMap(new EnumMap<>(StructureType.Dimension.class));
    private static volatile long sessionCachedSeed = Long.MIN_VALUE;
    private static volatile SeedMapScreen activeScreenInstance = null;

    private volatile List<StructureLocation> cachedStructures = Collections.emptyList();
    private long lastComputedSeed = Long.MIN_VALUE;
    private StructureType.Dimension lastComputedDimension = null;
    private int lastComputedFeaturesHash = 0;
    private boolean lastComputedIncludeDungeonGapples = false;
    private int lastComputedMinChunkX = Integer.MAX_VALUE;
    private int lastComputedMaxChunkX = Integer.MIN_VALUE;
    private int lastComputedMinChunkZ = Integer.MAX_VALUE;
    private int lastComputedMaxChunkZ = Integer.MIN_VALUE;

    private static final double MIN_ZOOM = net.seedbase.config.SeedConfigManager.MIN_MAP_ZOOM;
    private static final double MAX_ZOOM = net.seedbase.config.SeedConfigManager.MAX_MAP_ZOOM;
    private static final long MICRO_FEATURE_MAX_CHUNKS = 2_500L;
    private static final long DENSE_FEATURE_MAX_CHUNKS = 40_000L;
    private static final long REGIONAL_FEATURE_MAX_CHUNKS = 786_432L;
    /** About 6.3 million chunks: a view roughly 57 km x 28 km, wider than ChunkBase's default seed map view. */
    private static final long WIDE_FEATURE_MAX_CHUNKS = 6_291_456L;
    private static final long SCAN_BANNER_DELAY_MS = 80L;
    private static final int[] SCALE_BAR_STEPS = {10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};

    private static final AtomicBoolean STRUCTURE_UPDATE_PENDING = new AtomicBoolean(false);
    private static final AtomicBoolean WIDE_UPDATE_PENDING = new AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_WORKER_COUNT = new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile boolean structureComputing = false;
    private static volatile long structureComputeStartMs = 0L;
    private volatile boolean zoomHintClickable = false;
    private int zoomBtnX, zoomBtnY, zoomBtnW, zoomBtnH;
    private long pendingZoomTargetLimit = MICRO_FEATURE_MAX_CHUNKS;

    private static final ExecutorService STRUCTURE_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-StructureWorker");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService WIDE_STRUCTURE_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-WideStructureWorker");
        t.setDaemon(true);
        return t;
    });
    private static volatile StructureQuery targetStructureQuery = null;
    private static final ExecutorService BIOME_LOCATE_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-BiomeLocate");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean BIOME_LOCATE_RUNNING = new AtomicBoolean(false);
    /**
     * Pins of the biomes picked in the Biome dropdown, one per patch on and around the screen, each where
     * /locate biome points from {@link #biomeLocateOrigin} (see BiomeLocator#locateAll).
     */
    private volatile List<StructureLocation> biomePins = Collections.emptyList();
    private volatile StructureType.Dimension biomePinsDimension = null;
    /** The block {@link #biomePins} were searched from. */
    private volatile net.minecraft.core.BlockPos biomePinsOrigin = null;
    /** Search the pins on screen came from, or the one running. */
    private volatile String biomePinsKey = null;
    /** Search the current view needs; a running search that no longer matches stops early. */
    private volatile String biomePinsWantedKey = null;
    private static volatile long biomeLocateStartMs = 0L;
    /** Biome pins cost one noise lookup per 32 blocks squared on screen, so they stop at a 14 km view. */
    private static final long BIOME_PIN_MAX_CHUNKS = REGIONAL_FEATURE_MAX_CHUNKS;
    /** Extra blocks searched around the screen, so a patch cut by the screen edge keeps its pin while panning. */
    private static final int BIOME_PIN_MARGIN = 1024;

    private static final int DRAWER_WIDTH = 340;

    /** Seed of a Create World preview (#60); 0 for the map of the world the player is in. */
    private final long previewSeed;
    /** Screen a preview returns to. */
    private final Screen previewParent;
    private net.minecraft.core.BlockPos previewSpawn = null;
    private static final net.minecraft.resources.Identifier SPAWN_ICON =
            net.minecraft.resources.Identifier.fromNamespaceAndPath("seedbase", "textures/icons/spawn-icon.png");

    public SeedMapScreen() {
        this(null, 0L);
    }

    private SeedMapScreen(Screen previewParent, long previewSeed) {
        super(Component.translatable("seedbase.title"));
        this.previewParent = previewParent;
        this.previewSeed = previewSeed;
    }

    /**
     * The map for a world that does not exist yet: shows {@code seed} without touching the active seed, the
     * saved per-world seeds or the completed markers, and returns to {@code parent} when closed.
     */
    public static SeedMapScreen preview(Screen parent, long seed) {
        return new SeedMapScreen(parent, seed);
    }

    public boolean isPreview() {
        return previewSeed != 0L;
    }

    /** The seed the map shows. */
    private long seed() {
        return isPreview() ? previewSeed : SeedManager.getInstance().getActiveSeed();
    }

    @Override
    protected void init() {
        activeScreenInstance = this;
        Minecraft client = Minecraft.getInstance();
        if (!initialized) {
            initialized = true;
            this.zoom = net.seedbase.config.SeedConfigManager.getMapZoom();
            if (client.player != null) {
                this.centerX = client.player.getX();
                this.centerZ = client.player.getZ();
                this.currentDimension = switch (client.player.level().dimension().identifier().getPath()) {
                    case "the_nether" -> StructureType.Dimension.NETHER;
                    case "the_end" -> StructureType.Dimension.END;
                    default -> StructureType.Dimension.OVERWORLD;
                };
            }
            if (isPreview()) {
                previewSpawn = net.seedbase.core.SeedFinder.approximateSpawn(previewSeed);
                this.centerX = previewSpawn.getX();
                this.centerZ = previewSpawn.getZ();
                this.currentDimension = StructureType.Dimension.OVERWORLD;
            }
            enabledStructures.clear();
            enabledStructures.addAll(net.seedbase.config.SeedConfigManager.getEnabledStructures());
            enabledBiomes.clear();
            for (String id : net.seedbase.config.SeedConfigManager.getEnabledBiomes()) {
                if (BiomeLocator.byId(id).isPresent()) enabledBiomes.add(id);
            }
            showSlimeChunks = enabledStructures.contains(StructureType.SLIME_CHUNK);
        }

        if (skipNextContextSync) {
            skipNextContextSync = false;
        } else if (!isPreview()) {
            SeedManager.getInstance().updateWorldContext(client);
        }

        int topY = 8;
        int btnHeight = 20;

        featuresButton = Button.builder(Component.literal("Features (" + featureCount() + ")"), btn -> {
            this.filterDrawerOpen = !this.filterDrawerOpen;
        }).bounds(10, topY, 100, btnHeight).build();
        addRenderableWidget(featuresButton);

        untrackButton = Button.builder(Component.literal("Untrack"), btn -> {
            net.seedbase.waypoint.WaypointManager.getInstance().clearWaypoint();
            showNotification("Waypoint cleared");
        }).bounds(10, 44, 100, btnHeight).build();
        boolean hasTracked = net.seedbase.waypoint.WaypointManager.getInstance().getActiveWaypoint() != null;
        boolean showUntrackInit = hasTracked && !filterDrawerOpen;
        untrackButton.setVisible(showUntrackInit);
        untrackButton.active = showUntrackInit;
        addRenderableWidget(untrackButton);

        scannedSeedsButton = Button.builder(Component.literal("Scanned Seeds"), btn -> {
            Minecraft.getInstance().setScreenAndShow(new ScannedSeedsScreen(this));
        }).bounds(width - 108, 44, 98, btnHeight).build();
        boolean showScannedSeeds = !isPreview() && !(filterDrawerOpen && width < DRAWER_WIDTH + 116);
        scannedSeedsButton.setVisible(showScannedSeeds);
        scannedSeedsButton.active = showScannedSeeds;
        addRenderableWidget(scannedSeedsButton);

        addRenderableWidget(Button.builder(Component.literal("Overworld"), btn -> {
            switchDimension(StructureType.Dimension.OVERWORLD);
        }).bounds(115, topY, 70, btnHeight).build());

        addRenderableWidget(Button.builder(Component.literal("Nether"), btn -> {
            switchDimension(StructureType.Dimension.NETHER);
        }).bounds(190, topY, 55, btnHeight).build());

        addRenderableWidget(Button.builder(Component.literal("End"), btn -> {
            switchDimension(StructureType.Dimension.END);
        }).bounds(250, topY, 45, btnHeight).build());

        addRenderableWidget(Button.builder(Component.literal(isPreview() ? "Center Spawn" : "Center Player"), btn -> {
            centerOnPlayer();
        }).bounds(300, topY, 85, btnHeight).build());

        if (isPreview()) {
            // A preview has no world to read or save a seed for: the seed is the one being created.
            return;
        }

        boolean isSingleplayer = (client.getSingleplayerServer() != null);
        boolean hasActiveSeed = SeedManager.getInstance().hasActiveSeed();

        int seedX = width - 335;
        seedInputField = new EditBox(font, seedX, topY, 135, btnHeight, Component.literal("Seed"));
        seedInputField.setMaxLength(32);
        long currentSeed = SeedManager.getInstance().getActiveSeed();
        seedInputField.setValue(currentSeed == 0L ? "" : String.valueOf(currentSeed));
        seedInputField.setVisible(false);
        addRenderableWidget(seedInputField);

        // Get seed button (Singleplayer only: finds and applies seed automatically)
        if (isSingleplayer) {
            addRenderableWidget(Button.builder(Component.literal("Get seed"), btn -> {
                int scanResult = SeedManager.getInstance().scanSingleplayerSeedWithResult(client);
                if (scanResult >= 0) {
                    long seed = SeedManager.getInstance().getActiveSeed();
                    seedInputField.setValue(String.valueOf(seed));
                    showNotification(scanResult > 0 ? "Seed applied: " + seed + " (Completed reset)" : "Seed applied: " + seed);
                    skipNextContextSync = true;
                    invalidateCache();
                    rebuildWidgets();
                } else {
                    showNotification("Could not read singleplayer seed");
                }
            }).bounds(width - 195, topY, 65, btnHeight).build());
        }

        // Clear button (Shown when seed is active)
        if (hasActiveSeed) {
            addRenderableWidget(Button.builder(Component.literal("Clear"), btn -> {
                SeedManager.getInstance().clearActiveSeed();
                seedInputField.setValue("");
                showNotification("Seed cleared");
                skipNextContextSync = true;
                invalidateCache();
                rebuildWidgets();
            }).bounds(width - 125, topY, 45, btnHeight).build());
        }

        // Set Seed button (Manual entry for Multiplayer & Singleplayer)
        addRenderableWidget(Button.builder(Component.literal("Set Seed"), btn -> {
            if (!editingSeed) {
                editingSeed = true;
                seedInputField.setVisible(true);
                seedInputField.setFocused(true);
                btn.setMessage(Component.literal("Save"));
            } else {
                editingSeed = false;
                seedInputField.setVisible(false);
                btn.setMessage(Component.literal("Set Seed"));
                try {
                    String text = seedInputField.getValue().trim();
                    if (!text.isEmpty()) {
                        long parsed;
                        try {
                            parsed = Long.parseLong(text);
                        } catch (NumberFormatException e) {
                            parsed = text.hashCode();
                        }
                        if (parsed == 0L) {
                            // 0 means "no seed" throughout SeedBase, so it can never be applied or saved (#47).
                            long current = SeedManager.getInstance().getActiveSeed();
                            seedInputField.setValue(current == 0L ? "" : String.valueOf(current));
                            showNotification("Seed 0 is not supported");
                            return;
                        }
                        boolean resetCompleted = SeedManager.getInstance().switchActiveSeed(parsed, true);
                        showNotification(resetCompleted ? "Seed saved: " + parsed + " (Completed reset)" : "Seed saved: " + parsed);
                        skipNextContextSync = true;
                        invalidateCache();
                        rebuildWidgets();
                    }
                } catch (Exception ignored) {}
            }
        }).bounds(width - 75, topY, 65, btnHeight).build());
    }

    @Override
    public void removed() {
        super.removed();
        if (activeScreenInstance == this) {
            activeScreenInstance = null;
        }
        net.seedbase.config.SeedConfigManager.persistMapZoom(this.zoom);
    }

    @Override
    public void onClose() {
        if (isPreview()) {
            if (previewParent instanceof net.minecraft.client.gui.screens.worldselection.CreateWorldScreen create) {
                SeedPreviewTab.returnTo(create);
            } else {
                Minecraft.getInstance().setScreenAndShow(previewParent);
            }
            return;
        }
        super.onClose();
    }

    public static void clearSessionCache() {
        sessionCachedSeed = Long.MIN_VALUE;
        SESSION_VIEWPORTS.clear();
        targetStructureQuery = null;
    }

    private void switchDimension(StructureType.Dimension targetDimension) {
        if (this.currentDimension == targetDimension) {
            return;
        }
        this.currentDimension = targetDimension;
        this.selectedStructure = null;
        this.lastComputedSeed = Long.MIN_VALUE;
        long seed = seed();
        ViewportSnapshot snap = getSessionViewport(seed, targetDimension);
        this.cachedStructures = snap != null ? snap.structures() : Collections.emptyList();
    }

    private static ViewportSnapshot getSessionViewport(long seed, StructureType.Dimension dim) {
        if (seed == 0L || dim == null) {
            return null;
        }
        if (sessionCachedSeed != seed) {
            SESSION_VIEWPORTS.clear();
            sessionCachedSeed = seed;
            return null;
        }
        ViewportSnapshot snap = SESSION_VIEWPORTS.get(dim);
        return (snap != null && snap.seed() == seed) ? snap : null;
    }

    private void invalidateCache() {
        selectedStructure = null;
        clearSessionCache();
        invalidateStructureCache();
        net.seedbase.core.BiomeMapProvider.getInstance().invalidate();
        net.seedbase.core.WorldTerrainProvider.getInstance().clearCache();
        BiomeTileManager.getInstance().invalidate();
    }

    private void invalidateStructureCache() {
        SESSION_VIEWPORTS.clear();
        lastComputedSeed = Long.MIN_VALUE;
        cachedStructures = Collections.emptyList();
    }

    void prepareForReturnFromSubScreen(boolean cacheModified, boolean activeSeedCacheDeleted) {
        this.skipNextContextSync = true;
        if (cacheModified) {
            this.selectedStructure = null;
            if (activeSeedCacheDeleted) {
                clearSessionCache();
                invalidateStructureCache();
                showNotification("Active seed disk cache removed");
            }
        }
    }

    private void saveFeatures() {
        net.seedbase.config.SeedConfigManager.saveEnabledStructures(enabledStructures);
        net.seedbase.config.SeedConfigManager.saveEnabledBiomes(enabledBiomes);
        if (featuresButton != null) {
            featuresButton.setMessage(Component.literal("Features (" + featureCount() + ")"));
        }
    }

    private int featureCount() {
        return enabledStructures.size() + enabledBiomes.size();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        int mouseX = context.mouseX();
        int mouseY = context.mouseY();
        context.fill(0, 0, width, height, 0xFF14171C);

        long seed = seed();

        renderBiomes(context, seed);

        if (currentDimension == StructureType.Dimension.OVERWORLD && showSlimeChunks && seed != 0L) {
            renderSlimeChunks(context, seed);
        }

        updateBiomePins(seed);
        renderStructures(context, mouseX, mouseY, seed);
        renderPlayerMarker(context, mouseX, mouseY);
        renderSpawnMarker(context, mouseX, mouseY);

        renderOverlays(context, mouseX, mouseY);

        if (untrackButton != null) {
            boolean showUntrack = net.seedbase.waypoint.WaypointManager.getInstance().getActiveWaypoint() != null && !filterDrawerOpen;
            untrackButton.setVisible(showUntrack);
            untrackButton.active = showUntrack;
        }
        if (scannedSeedsButton != null) {
            boolean showScanned = !isPreview() && !(filterDrawerOpen && width < DRAWER_WIDTH + 116);
            scannedSeedsButton.setVisible(showScanned);
            scannedSeedsButton.active = showScanned;
        }

        super.extractRenderState(context);

        if (filterDrawerOpen) {
            renderFilterDrawer(context, mouseX, mouseY);
        }

        renderStructurePopover(context, mouseX, mouseY, seed);

        if ((!filterDrawerOpen || mouseX > DRAWER_WIDTH) && selectedStructure == null) {
            renderStructureHoverTooltip(context, mouseX, mouseY);
        }

        renderScaleBar(context);
        renderMapStatusBanner(context, mouseX, mouseY, seed);
        renderNotification(context);
    }

    private void renderBiomes(GuiGraphicsExtractor context, long seed) {
        if (seed == 0L || !enabledStructures.contains(StructureType.BIOME)) return;
        BiomeTileManager.getInstance().renderRegion(
                context, seed, currentDimension, 0, 0, width, height, centerX, centerZ, zoom
        );
    }

    private void renderSlimeChunks(GuiGraphicsExtractor context, long seed) {
        int halfW = width / 2;
        int halfH = height / 2;

        int minChunkX = (int) Math.floor((centerX - halfW / zoom) / 16.0);
        int maxChunkX = (int) Math.ceil((centerX + halfW / zoom) / 16.0);
        int minChunkZ = (int) Math.floor((centerZ - halfH / zoom) / 16.0);
        int maxChunkZ = (int) Math.ceil((centerZ + halfH / zoom) / 16.0);

        long chunkArea = (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
        if (chunkArea > 32768L) {
            return;
        }

        boolean showBorder = (16.0 * zoom) >= 6.0;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (SlimeChunkCalculator.isSlimeChunk(seed, cx, cz)) {
                    int screenX1 = (int) Math.round(halfW + (cx * 16 - centerX) * zoom);
                    int screenZ1 = (int) Math.round(halfH + (cz * 16 - centerZ) * zoom);
                    int screenX2 = (int) Math.round(halfW + ((cx + 1) * 16 - centerX) * zoom);
                    int screenZ2 = (int) Math.round(halfH + ((cz + 1) * 16 - centerZ) * zoom);

                    context.fill(screenX1, screenZ1, screenX2, screenZ2, 0x4800FF66);
                    if (showBorder && screenX2 - screenX1 >= 3 && screenZ2 - screenZ1 >= 3) {
                        context.fill(screenX1, screenZ1, screenX2, screenZ1 + 1, 0x992ECC71);
                        context.fill(screenX1, screenZ2 - 1, screenX2, screenZ2, 0x992ECC71);
                        context.fill(screenX1, screenZ1, screenX1 + 1, screenZ2, 0x992ECC71);
                        context.fill(screenX2 - 1, screenZ1, screenX2, screenZ2, 0x992ECC71);
                    }
                }
            }
        }
    }

    /**
     * Where {@code /locate biome} would start from: the player's block when the map shows the player's
     * dimension, otherwise the player's X and Z at Y 64 in the dimension shown (0 64 0 without a player).
     * It stays put while the map pans, so the pins don't shift. While a biome pin is tracked in the dimension
     * shown, the search runs from where that pin was found instead, so the tracked pin and the patches around
     * it stay where they were however far the player has walked since.
     */
    private net.minecraft.core.BlockPos biomeLocateOrigin() {
        Minecraft client = Minecraft.getInstance();
        net.minecraft.core.BlockPos fromPlayer;
        if (client.player == null) {
            fromPlayer = new net.minecraft.core.BlockPos(0, 64, 0);
        } else {
            net.minecraft.core.BlockPos feet = net.minecraft.core.BlockPos.containing(client.player.position());
            fromPlayer = playerDimension(client) == currentDimension ? feet : new net.minecraft.core.BlockPos(feet.getX(), 64, feet.getZ());
        }
        return biomeSearchOrigin(net.seedbase.waypoint.WaypointManager.getInstance().getActiveWaypoint(), currentDimension, fromPlayer);
    }

    /** The tracked biome pin's search origin when one is tracked in {@code shown}, otherwise {@code fromPlayer}. */
    public static net.minecraft.core.BlockPos biomeSearchOrigin(net.seedbase.waypoint.WaypointManager.Waypoint tracked,
                                                                 StructureType.Dimension shown,
                                                                 net.minecraft.core.BlockPos fromPlayer) {
        if (tracked != null && tracked.type() == StructureType.BIOME && tracked.dimension() == shown
                && tracked.biomeSearchOrigin() != null) {
            return tracked.biomeSearchOrigin();
        }
        return fromPlayer;
    }

    private static StructureType.Dimension playerDimension(Minecraft client) {
        return switch (client.player.level().dimension().identifier().getPath()) {
            case "the_nether" -> StructureType.Dimension.NETHER;
            case "the_end" -> StructureType.Dimension.END;
            default -> StructureType.Dimension.OVERWORLD;
        };
    }

    private List<BiomeLocator.BiomeEntry> wantedBiomes() {
        List<BiomeLocator.BiomeEntry> wanted = new ArrayList<>();
        for (BiomeLocator.BiomeEntry b : BiomeLocator.biomes(currentDimension)) {
            if (enabledBiomes.contains(b.id())) wanted.add(b);
        }
        return wanted;
    }

    /**
     * Recomputes the biome pins off the render thread whenever seed, dimension, picked biomes, origin or the
     * searched area change. The searched area moves in 512-block steps so small pans reuse the last result.
     */
    private void updateBiomePins(long seed) {
        List<BiomeLocator.BiomeEntry> wanted = wantedBiomes();
        if (seed == 0L || wanted.isEmpty() || computeVisibleChunkArea() > BIOME_PIN_MAX_CHUNKS) {
            biomePins = Collections.emptyList();
            biomePinsKey = null;
            biomePinsWantedKey = null;
            return;
        }
        net.minecraft.core.BlockPos origin = biomeLocateOrigin();
        int step = BiomeLocator.TILE_BLOCKS;
        int minX = Math.floorDiv((int) Math.floor(centerX - (width / 2.0) / zoom) - BIOME_PIN_MARGIN, step) * step;
        int maxX = Math.floorDiv((int) Math.ceil(centerX + (width / 2.0) / zoom) + BIOME_PIN_MARGIN, step) * step + step - 1;
        int minZ = Math.floorDiv((int) Math.floor(centerZ - (height / 2.0) / zoom) - BIOME_PIN_MARGIN, step) * step;
        int maxZ = Math.floorDiv((int) Math.ceil(centerZ + (height / 2.0) / zoom) + BIOME_PIN_MARGIN, step) * step + step - 1;
        StringBuilder key = new StringBuilder().append(seed).append('|').append(currentDimension).append('|').append(origin.asLong())
                .append('|').append(minX).append(',').append(minZ).append(',').append(maxX).append(',').append(maxZ);
        for (BiomeLocator.BiomeEntry b : wanted) key.append('|').append(b.id());
        String newKey = key.toString();
        biomePinsWantedKey = newKey;
        if (newKey.equals(biomePinsKey) || !BIOME_LOCATE_RUNNING.compareAndSet(false, true)) {
            return;
        }
        biomePinsKey = newKey;
        biomeLocateStartMs = System.currentTimeMillis();
        StructureType.Dimension dimension = currentDimension;
        BIOME_LOCATE_WORKER.execute(() -> {
            boolean done = false;
            try {
                List<BiomeLocator.BiomePin> found = BiomeLocator.locateAll(seed, wanted, origin, minX, minZ, maxX, maxZ,
                        () -> !newKey.equals(biomePinsWantedKey));
                if (newKey.equals(biomePinsWantedKey)) {
                    List<StructureLocation> pins = new ArrayList<>(found.size());
                    for (BiomeLocator.BiomePin pin : found) {
                        net.minecraft.core.BlockPos p = pin.pos();
                        pins.add(new StructureLocation(StructureType.BIOME, p.getX(), p.getY(), p.getZ(), p.getX() >> 4, p.getZ() >> 4,
                                pin.biome().displayName(), pin.biome().icon()));
                    }
                    biomePins = List.copyOf(pins);
                    biomePinsDimension = dimension;
                    biomePinsOrigin = origin;
                    done = true;
                }
            } catch (Throwable ignored) {
            } finally {
                if (!done && newKey.equals(biomePinsKey)) {
                    biomePinsKey = null;
                }
                BIOME_LOCATE_RUNNING.set(false);
            }
        });
    }

    /** Biome pins are BIOME locations that carry their own biome icon; the plain BIOME toggle only tints the map. */
    private static boolean isBiomePin(StructureLocation loc) {
        return loc.type() == StructureType.BIOME && loc.customIcon() != null;
    }

    private void renderStructures(GuiGraphicsExtractor context, int mouseX, int mouseY, long seed) {
        if (seed == 0L) return;

        int halfW = width / 2;
        int halfH = height / 2;

        int edgePad = (currentDimension == StructureType.Dimension.END) ? 10 : 2;
        int minChunkX = (int) Math.floor((centerX - halfW / zoom) / 16.0) - edgePad;
        int maxChunkX = (int) Math.ceil((centerX + halfW / zoom) / 16.0) + edgePad;
        int minChunkZ = (int) Math.floor((centerZ - halfH / zoom) / 16.0) - edgePad;
        int maxChunkZ = (int) Math.ceil((centerZ + halfH / zoom) / 16.0) + edgePad;

        long chunkArea = (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
        boolean includeDungeonGapples = chunkArea <= MICRO_FEATURE_MAX_CHUNKS;
        List<StructureType> activeQueryFeatures = new ArrayList<>(enabledStructures.size());
        for (StructureType t : enabledStructures) {
            if (!isHiddenAtZoom(t, chunkArea)) {
                activeQueryFeatures.add(t);
            }
        }
        int effectiveHash = activeQueryFeatures.hashCode();

        if (lastComputedSeed == Long.MIN_VALUE) {
            ViewportSnapshot snap = getSessionViewport(seed, currentDimension);
            if (snap != null) {
                this.cachedStructures = snap.structures();
                if (snap.featuresHash() == effectiveHash && snap.includeDungeonGapples() == includeDungeonGapples) {
                    this.lastComputedSeed = snap.seed();
                    this.lastComputedDimension = snap.dimension();
                    this.lastComputedFeaturesHash = snap.featuresHash();
                    this.lastComputedIncludeDungeonGapples = snap.includeDungeonGapples();
                    this.lastComputedMinChunkX = snap.minChunkX();
                    this.lastComputedMaxChunkX = snap.maxChunkX();
                    this.lastComputedMinChunkZ = snap.minChunkZ();
                    this.lastComputedMaxChunkZ = snap.maxChunkZ();
                }
            }
        }

        if (lastComputedSeed != seed || lastComputedDimension != currentDimension
                || lastComputedFeaturesHash != effectiveHash
                || lastComputedIncludeDungeonGapples != includeDungeonGapples
                || minChunkX < lastComputedMinChunkX || maxChunkX > lastComputedMaxChunkX
                || minChunkZ < lastComputedMinChunkZ || maxChunkZ > lastComputedMaxChunkZ) {
            int queryPad = (chunkArea > REGIONAL_FEATURE_MAX_CHUNKS)
                    ? Math.min(512, Math.max(80, (int) Math.ceil(64.0 / (16.0 * zoom))))
                    : Math.min(80, Math.max(0, (int) Math.ceil(2.0 / zoom) - 2));
            int queryMinX = minChunkX - queryPad;
            int queryMaxX = maxChunkX + queryPad;
            int queryMinZ = minChunkZ - queryPad;
            int queryMaxZ = maxChunkZ + queryPad;
            lastComputedSeed = seed;
            lastComputedDimension = currentDimension;
            lastComputedFeaturesHash = effectiveHash;
            lastComputedIncludeDungeonGapples = includeDungeonGapples;
            lastComputedMinChunkX = queryMinX;
            lastComputedMaxChunkX = queryMaxX;
            lastComputedMinChunkZ = queryMinZ;
            lastComputedMaxChunkZ = queryMaxZ;
            requestStructuresUpdate(seed, currentDimension, queryMinX, queryMinZ, queryMaxX, queryMaxZ, activeQueryFeatures, includeDungeonGapples);
        }

        visibleMarkers = buildVisibleMarkers(seed, chunkArea);
        long nowMs = System.currentTimeMillis();
        MapMarker hoveredMarker = (!filterDrawerOpen || mouseX > DRAWER_WIDTH) ? markerAt(mouseX, mouseY) : null;
        for (MapMarker marker : visibleMarkers) {
            StructureLocation loc = marker.anchor();
            int screenX = marker.screenX();
            int screenY = marker.screenY();
            boolean isComp = marker.completed();

            if (marker.selected()) {
                int pulse = (int) (Math.sin(nowMs / 150.0) * 30 + 225);
                int selColor = (pulse << 24) | 0x3B82F6;
                context.fill(screenX - 11, screenY - 11, screenX + 11, screenY - 9, selColor);
                context.fill(screenX - 11, screenY + 9, screenX + 11, screenY + 11, selColor);
                context.fill(screenX - 11, screenY - 11, screenX - 9, screenY + 11, selColor);
                context.fill(screenX + 9, screenY - 11, screenX + 11, screenY + 11, selColor);
            }

            if (marker.tracked()) {
                int pulse = (int) (Math.sin(nowMs / 200.0) * 40 + 200);
                int ringColor = (pulse << 24) | 0x00FF88;
                context.fill(screenX - 11, screenY - 11, screenX + 11, screenY - 9, ringColor);
                context.fill(screenX - 11, screenY + 9, screenX + 11, screenY + 11, ringColor);
                context.fill(screenX - 11, screenY - 11, screenX - 9, screenY + 11, ringColor);
                context.fill(screenX + 9, screenY - 11, screenX + 11, screenY + 11, ringColor);
            }

            boolean hovered = marker == hoveredMarker;
            StructureIconRenderer.renderIcon(context, loc.getIcon(), screenX - 8, screenY - 8, 16, 16, hovered, isComp);
            if (marker.count() > 1) {
                renderMarkerCountBadge(context, screenX, screenY, marker.count());
            }
        }
    }

    /** One icon on the map: a single structure, or several whose icons would overlap at this zoom. */
    private record MapMarker(
            StructureLocation anchor, int screenX, int screenY, int count,
            boolean completed, boolean selected, boolean tracked
    ) {}

    private static final int MARKER_MERGE_PX = 10;
    private static final int MARKER_HIT_PX = 8;
    private List<MapMarker> visibleMarkers = Collections.emptyList();

    /**
     * Collects the structures drawn this frame and merges those whose icons would overlap into one marker with a
     * count, the way ChunkBase does at wide zoom. The selected and tracked structures go first so they always
     * stay the visible icon of their group.
     */
    private List<MapMarker> buildVisibleMarkers(long seed, long chunkArea) {
        List<StructureLocation> pins = biomePins;
        List<StructureLocation> source = cachedStructures;
        if (!pins.isEmpty() && biomePinsDimension == currentDimension) {
            // Until a new search lands, drop pins of biomes switched off since the last one.
            Set<String> shownBiomes = new HashSet<>();
            for (BiomeLocator.BiomeEntry b : wantedBiomes()) shownBiomes.add(b.displayName());
            List<StructureLocation> both = new ArrayList<>(source.size() + pins.size());
            both.addAll(source);
            for (StructureLocation pin : pins) {
                if (shownBiomes.contains(pin.customName())) both.add(pin);
            }
            source = both;
        }
        if (source.isEmpty()) {
            return withTrackedFallback(Collections.emptyList());
        }
        int halfW = width / 2;
        int halfH = height / 2;
        CompletedManager completedManager = CompletedManager.getInstance();
        boolean showCompleted = completedManager.isShowCompleted();
        var waypoints = net.seedbase.waypoint.WaypointManager.getInstance();

        int n = source.size();
        StructureLocation[] locs = new StructureLocation[n];
        int[] xs = new int[n];
        int[] ys = new int[n];
        boolean[] completed = new boolean[n];
        boolean[] tracked = new boolean[n];
        int count = 0;
        int firstNormal = 0;
        for (int pass = 0; pass < 3; pass++) {
            for (StructureLocation loc : source) {
                if (!isBiomePin(loc) && (!enabledStructures.contains(loc.type()) || isHiddenAtZoom(loc.type(), chunkArea))) continue;
                int screenX = (int) Math.round(halfW + (loc.blockX() - centerX) * zoom);
                int screenY = (int) Math.round(halfH + (loc.blockZ() - centerZ) * zoom);
                if (screenX < -10 || screenX > width + 10 || screenY < -10 || screenY > height + 10) continue;

                boolean isSelected = selectedStructure != null
                        && selectedStructure.blockX() == loc.blockX() && selectedStructure.blockZ() == loc.blockZ();
                boolean isWp = waypoints.isWaypointAt(loc.blockX(), loc.blockZ());
                int wantedPass = isSelected ? 0 : (isWp ? 1 : 2);
                if (wantedPass != pass) continue;

                boolean isComp = completedManager.isCompleted(seed, currentDimension, loc.blockX(), loc.blockZ());
                if (isComp && !showCompleted) continue;

                locs[count] = loc;
                xs[count] = screenX;
                ys[count] = screenY;
                completed[count] = isComp;
                tracked[count] = isWp;
                count++;
            }
            if (pass == 0) {
                firstNormal = count;
            }
        }
        if (count == 0) {
            return withTrackedFallback(Collections.emptyList());
        }

        int[] anchorOf = MarkerClusterer.cluster(xs, ys, count, MARKER_MERGE_PX);
        int[] members = new int[count];
        boolean[] groupTracked = new boolean[count];
        for (int i = 0; i < count; i++) {
            members[anchorOf[i]]++;
            if (tracked[i]) {
                groupTracked[anchorOf[i]] = true;
            }
        }
        List<MapMarker> markers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (anchorOf[i] != i) continue;
            markers.add(new MapMarker(
                    locs[i], xs[i], ys[i], members[i], completed[i], i < firstNormal, groupTracked[i]
            ));
        }
        // Draw the selected and tracked groups last so nothing covers their highlight.
        if (firstNormal > 0 || markers.stream().anyMatch(MapMarker::tracked)) {
            List<MapMarker> ordered = new ArrayList<>(markers.size());
            for (MapMarker m : markers) if (!m.selected() && !m.tracked()) ordered.add(m);
            for (MapMarker m : markers) if (!m.selected() && m.tracked()) ordered.add(m);
            for (MapMarker m : markers) if (m.selected()) ordered.add(m);
            markers = ordered;
        }
        return withTrackedFallback(markers);
    }

    /**
     * Adds the tracked waypoint as its own marker when it is in the dimension shown, on screen, and no marker
     * already carries it, for example while its biome pins are still being located or its toggle is off.
     */
    private List<MapMarker> withTrackedFallback(List<MapMarker> markers) {
        net.seedbase.waypoint.WaypointManager.Waypoint wp = net.seedbase.waypoint.WaypointManager.getInstance().getActiveWaypoint();
        if (wp == null || wp.dimension() != currentDimension) return markers;
        for (MapMarker m : markers) if (m.tracked()) return markers;
        int screenX = (int) Math.round(width / 2 + (wp.x() - centerX) * zoom);
        int screenY = (int) Math.round(height / 2 + (wp.z() - centerZ) * zoom);
        if (screenX < -10 || screenX > width + 10 || screenY < -10 || screenY > height + 10) return markers;
        net.minecraft.resources.Identifier icon = wp.type() == StructureType.BIOME
                ? BiomeLocator.byDisplayName(wp.name()).map(BiomeLocator.BiomeEntry::icon).orElse(null)
                : null;
        String name = wp.name() != null && !wp.name().equals(wp.type().getDisplayName()) ? wp.name() : null;
        StructureLocation loc = new StructureLocation(wp.type(), wp.x(), wp.y(), wp.z(), wp.x() >> 4, wp.z() >> 4, name, icon);
        boolean selected = selectedStructure != null
                && selectedStructure.blockX() == wp.x() && selectedStructure.blockZ() == wp.z();
        List<MapMarker> out = new ArrayList<>(markers.size() + 1);
        out.addAll(markers);
        out.add(new MapMarker(loc, screenX, screenY, 1, false, selected, true));
        return out;
    }

    /** The marker under the mouse, preferring the one drawn on top. */
    private MapMarker markerAt(double mouseX, double mouseY) {
        List<MapMarker> markers = visibleMarkers;
        for (int i = markers.size() - 1; i >= 0; i--) {
            MapMarker m = markers.get(i);
            if (Math.abs(mouseX - m.screenX()) <= MARKER_HIT_PX && Math.abs(mouseY - m.screenY()) <= MARKER_HIT_PX) {
                return m;
            }
        }
        return null;
    }

    private void renderMarkerCountBadge(GuiGraphicsExtractor context, int screenX, int screenY, int count) {
        String label = count > 99 ? "99+" : Integer.toString(count);
        int textW = font.width(label);
        int boxW = Math.max(10, textW + 4);
        int boxH = 10;
        int boxX = screenX + 9 - boxW / 2;
        int boxY = screenY - 13;
        drawBorderedBox(context, boxX, boxY, boxW, boxH, 0xEE1F2329, 0xFFE5E7EB);
        context.text(font, Component.literal(label), boxX + (boxW - textW) / 2 + 1, boxY + 1, 0xFFFFFFFF, false);
    }

    private void renderPlayerMarker(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;

        StructureType.Dimension playerDim = switch (client.player.level().dimension().identifier().getPath()) {
            case "the_nether" -> StructureType.Dimension.NETHER;
            case "the_end" -> StructureType.Dimension.END;
            default -> StructureType.Dimension.OVERWORLD;
        };
        if (playerDim != currentDimension) return;

        int halfW = width / 2;
        int halfH = height / 2;

        int px = (int) Math.round(halfW + (client.player.getX() - centerX) * zoom);
        int py = (int) Math.round(halfH + (client.player.getZ() - centerZ) * zoom);

        if (px >= -20 && px <= width + 20 && py >= -20 && py <= height + 20) {
            int headSize = 16;
            int headX = px - headSize / 2;
            int headY = py - headSize / 2;

            // Stylish drop shadow and double border
            context.fill(headX - 2, headY - 2, headX + headSize + 2, headY + headSize + 2, 0xCC000000);
            context.fill(headX - 1, headY - 1, headX + headSize + 1, headY + headSize + 1, 0xFFFFFFFF);

            // Render exact player skin head & hat layer
            net.minecraft.client.gui.components.PlayerFaceExtractor.extractRenderState(
                    context, client.player.getSkin(), headX, headY, headSize
            );

            // Direction triangle pointer pointing in player facing direction (yaw)
            float playerYaw = client.player.getYRot();
            DirectionPointerRenderer.renderPlayerDirectionTriangle(context, px, py, playerYaw, 9.5f, 19.5f, 4.5f);

            // Player hover tooltip
            if ((!filterDrawerOpen || mouseX > DRAWER_WIDTH) &&
                    Math.abs(mouseX - px) <= 10 && Math.abs(mouseY - py) <= 10) {
                float yaw = client.player.getYRot();
                List<Component> tooltip = List.of(
                        Component.literal("§b§l" + client.player.getName().getString() + " §7(You)"),
                        Component.literal(String.format("§fCoords: §e%d, %d, %d",
                                client.player.getBlockX(), client.player.getBlockY(), client.player.getBlockZ())),
                        Component.literal(String.format("§7Facing: §a%s", getDirectionName(yaw)))
                );
                context.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
            }
        }
    }

    /** The world spawn of a preview, where a new player will appear. */
    private void renderSpawnMarker(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        if (!isPreview() || previewSpawn == null || currentDimension != StructureType.Dimension.OVERWORLD) return;
        int sx = (int) Math.round(width / 2.0 + (previewSpawn.getX() - centerX) * zoom);
        int sy = (int) Math.round(height / 2.0 + (previewSpawn.getZ() - centerZ) * zoom);
        if (sx < -20 || sx > width + 20 || sy < -20 || sy > height + 20) return;
        int size = 18;
        // Drawn like every other map pin: the icon's own transparency, no backing square.
        StructureIconRenderer.renderIcon(context, SPAWN_ICON, sx - size / 2, sy - size / 2, size, size, false);
        if ((!filterDrawerOpen || mouseX > DRAWER_WIDTH) && Math.abs(mouseX - sx) <= 10 && Math.abs(mouseY - sy) <= 10) {
            context.setComponentTooltipForNextFrame(font, List.of(
                    Component.literal("§a§lWorld Spawn"),
                    Component.literal(String.format("§fX: §e%d§f, Z: §e%d", previewSpawn.getX(), previewSpawn.getZ())),
                    Component.literal("§7New players appear in this chunk")
            ), mouseX, mouseY);
        }
    }

    private static String getDirectionName(float yaw) {
        float normalized = (yaw % 360 + 360) % 360;
        if (normalized >= 315 || normalized < 45) return "South (+Z)";
        if (normalized >= 45 && normalized < 135) return "West (-X)";
        if (normalized >= 135 && normalized < 225) return "North (-Z)";
        return "East (+X)";
    }

    private void renderOverlays(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        context.fill(0, 0, width, 36, 0xDD181B20);
        context.fill(0, 36, width, 37, 0x40FFFFFF);

        int bottomY = height - 26;
        context.fill(0, bottomY, width, height, 0xDD181B20);
        context.fill(0, bottomY - 1, width, bottomY, 0x40FFFFFF);

        long seed = seed();
        Minecraft client = Minecraft.getInstance();
        boolean isSp = (client.getSingleplayerServer() != null);
        String seedDisplay = isPreview()
                ? ""
                : (seed == 0L)
                ? (isSp ? "Seed: None (Click 'Get seed' or 'Set Seed')" : "Seed: None (Click 'Set Seed' to enter)")
                : "Seed: " + seed;
        int seedColor = (seed == 0L ? 0xFFAAAAAA : 0xFFE0E0E0);
        context.text(font, Component.literal(seedDisplay), 395, 14, seedColor, true);

        int halfW = width / 2;
        int halfH = height / 2;
        int cursorWorldX = (int) Math.round(centerX + (mouseX - halfW) / zoom);
        int cursorWorldZ = (int) Math.round(centerZ + (mouseY - halfH) / zoom);

        String biomeName = (seed != 0L && enabledStructures.contains(StructureType.BIOME))
                ? net.seedbase.core.BiomeMapProvider.getInstance().getExactSurfaceBiomeName(cursorWorldX, cursorWorldZ)
                : null;

        String slimeSuffix = (seed != 0L && currentDimension == StructureType.Dimension.OVERWORLD && showSlimeChunks
                && SlimeChunkCalculator.isSlimeChunk(seed, cursorWorldX >> 4, cursorWorldZ >> 4))
                ? "  |  §a[Slime Chunk]"
                : "";

        String zoomText = formatZoomLabel(zoom);
        String coordText = (biomeName != null)
                ? String.format("Cursor: X: %d, Z: %d  |  Biome: %s  |  Zoom: %s%s", cursorWorldX, cursorWorldZ, biomeName, zoomText, slimeSuffix)
                : String.format("Cursor: X: %d, Z: %d  |  Zoom: %s%s", cursorWorldX, cursorWorldZ, zoomText, slimeSuffix);
        context.text(font, Component.literal(coordText), 12, bottomY + 8, 0xFFFFFFFF, true);

        if (isPreview()) {
            // No player in a preview: the bottom bar's right side shows which seed this is instead.
            // Keep clear of the cursor readout on narrow (high GUI scale) screens: shorten, then leave it out.
            int freeFrom = 12 + font.width(coordText) + 12;
            for (String previewText : new String[]{"Preview seed: " + seed, "Seed: " + seed}) {
                int pTextWidth = font.width(previewText);
                if (width - pTextWidth - 12 >= freeFrom) {
                    context.text(font, Component.literal(previewText), width - pTextWidth - 12, bottomY + 8, 0xFF64B5F6, true);
                    break;
                }
            }
        } else if (client.player != null) {
            String playerText = String.format("Player: X: %d, Y: %d, Z: %d",
                    client.player.getBlockX(), client.player.getBlockY(), client.player.getBlockZ());
            int pTextWidth = font.width(playerText);
            context.text(font, Component.literal(playerText), width - pTextWidth - 12, bottomY + 8, 0xFF64B5F6, true);
        }
    }

    private static String formatZoomLabel(double zoom) {
        if (zoom >= 0.099) {
            return String.format("%.1fx", zoom);
        }
        long blocksPerPx = Math.max(1L, Math.round(1.0 / zoom));
        return "1px = " + blocksPerPx + "m";
    }

    private static long maxAllowedChunks(StructureType type) {
        return switch (type) {
            case BIOME, MANSION, STRONGHOLD, GOLDEN_APPLE -> Long.MAX_VALUE;
            case SLIME_CHUNK -> 32_768L;
            case DUNGEON, IRON_VEIN, COPPER_VEIN -> MICRO_FEATURE_MAX_CHUNKS;
            case AMETHYST_GEODE, FOSSIL, NETHER_FOSSIL,
                 CAVE, RAVINE, LAVA_POOL -> DENSE_FEATURE_MAX_CHUNKS;
            // Desert wells cost far more per chunk than other structures, and mineshafts are too
            // numerous for a 50 km view, so these stop at a 14 km view.
            case DESERT_WELL, MINESHAFT -> REGIONAL_FEATURE_MAX_CHUNKS;
            default -> WIDE_FEATURE_MAX_CHUNKS;
        };
    }

    private static boolean isHiddenAtZoom(StructureType type, long chunkArea) {
        return chunkArea > maxAllowedChunks(type);
    }

    private long computeVisibleChunkArea() {
        int halfW = width / 2;
        int halfH = height / 2;
        int edgePad = (currentDimension == StructureType.Dimension.END) ? 10 : 2;
        int minChunkX = (int) Math.floor((centerX - halfW / zoom) / 16.0) - edgePad;
        int maxChunkX = (int) Math.ceil((centerX + halfW / zoom) / 16.0) + edgePad;
        int minChunkZ = (int) Math.floor((centerZ - halfH / zoom) / 16.0) - edgePad;
        int maxChunkZ = (int) Math.ceil((centerZ + halfH / zoom) / 16.0) + edgePad;
        return (long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
    }

    private double computeTargetZoomForChunkLimit(long chunkLimit) {
        int halfW = Math.max(1, width / 2);
        int halfH = Math.max(1, height / 2);
        double targetLimit = chunkLimit * 0.75;
        double startZoom = (chunkLimit <= MICRO_FEATURE_MAX_CHUNKS) ? 0.8 : MIN_ZOOM;
        for (double z = startZoom; z <= MAX_ZOOM; z += (z < 0.1 ? 0.01 : 0.05)) {
            long cxSpan = (long) Math.ceil(halfW / (8.0 * z)) + 5;
            long czSpan = (long) Math.ceil(halfH / (8.0 * z)) + 5;
            if (cxSpan * czSpan <= targetLimit) {
                return Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, z));
            }
        }
        return MAX_ZOOM;
    }

    private void renderScaleBar(GuiGraphicsExtractor context) {
        int chosenBlocks = SCALE_BAR_STEPS[0];
        for (int candidate : SCALE_BAR_STEPS) {
            int pxWidth = (int) Math.round(candidate * zoom);
            if (pxWidth <= 115) {
                chosenBlocks = candidate;
            }
        }
        int barPx = Math.max(24, (int) Math.round(chosenBlocks * zoom));
        String label = (chosenBlocks >= 1000) ? (chosenBlocks / 1000) + " km" : chosenBlocks + " m";

        int rightX = width - 14;
        int leftX = rightX - barPx;
        if (filterDrawerOpen && leftX < DRAWER_WIDTH + 10) return;
        int lineY = height - 35;

        // Crisp 1px shadow + white ruler bar (ChunkBase style)
        context.fill(leftX - 1, lineY - 4, leftX + 2, lineY + 2, 0xCC000000);
        context.fill(rightX - 1, lineY - 4, rightX + 2, lineY + 2, 0xCC000000);
        context.fill(leftX, lineY - 1, rightX + 1, lineY + 2, 0xCC000000);

        context.fill(leftX, lineY - 4, leftX + 1, lineY + 1, 0xFFFFFFFF);
        context.fill(rightX, lineY - 4, rightX + 1, lineY + 1, 0xFFFFFFFF);
        context.fill(leftX, lineY, rightX + 1, lineY + 1, 0xFFFFFFFF);

        int labelW = font.width(label);
        int labelX = leftX + (barPx - labelW) / 2;
        int labelY = lineY - 12;
        context.fill(labelX - 3, labelY - 2, labelX + labelW + 3, labelY + 9, 0xAA14171C);
        context.text(font, Component.literal(label), labelX, labelY, 0xFFFFFFFF, true);
    }

    private void renderMapStatusBanner(GuiGraphicsExtractor context, int mouseX, int mouseY, long seed) {
        zoomHintClickable = false;
        if (seed == 0L) return;

        long chunkArea = computeVisibleChunkArea();
        int hiddenCount = 0;
        long smallestHiddenLimit = Long.MAX_VALUE;
        String firstHiddenName = null;
        String secondHiddenName = null;

        for (StructureType t : enabledStructures) {
            if (t.getDimension() != currentDimension || t == StructureType.BIOME) continue;
            long limit = maxAllowedChunks(t);
            if (chunkArea > limit) {
                hiddenCount++;
                smallestHiddenLimit = Math.min(smallestHiddenLimit, limit);
                if (firstHiddenName == null) {
                    firstHiddenName = t.getDisplayName();
                } else if (secondHiddenName == null) {
                    secondHiddenName = t.getDisplayName();
                }
            }
        }
        List<BiomeLocator.BiomeEntry> pickedBiomes = wantedBiomes();
        if (!pickedBiomes.isEmpty() && chunkArea > BIOME_PIN_MAX_CHUNKS) {
            hiddenCount++;
            smallestHiddenLimit = Math.min(smallestHiddenLimit, BIOME_PIN_MAX_CHUNKS);
            String name = pickedBiomes.size() == 1 ? pickedBiomes.get(0).displayName() : "Biomes";
            if (firstHiddenName == null) {
                firstHiddenName = name;
            } else if (secondHiddenName == null) {
                secondHiddenName = name;
            }
        }

        int minLeft = (!filterDrawerOpen && untrackButton != null && untrackButton.isVisible())
                ? 118
                : (filterDrawerOpen ? DRAWER_WIDTH + 8 : 8);
        int maxRight = (scannedSeedsButton != null && scannedSeedsButton.isVisible())
                ? scannedSeedsButton.getX() - 8
                : width - 8;
        int availableW = maxRight - minLeft;
        if (availableW < 140) return;

        long now = System.currentTimeMillis();
        boolean showScanBanner = structureComputing && (now - structureComputeStartMs) >= SCAN_BANNER_DELAY_MS;
        boolean showBiomeBanner = !showScanBanner && BIOME_LOCATE_RUNNING.get() && !pickedBiomes.isEmpty()
                && (now - biomeLocateStartMs) >= SCAN_BANNER_DELAY_MS;
        if (showScanBanner || showBiomeBanner) {
            String msg = showScanBanner ? "Scanning structures..." : "Locating biomes...";
            int totalW = Math.min(availableW, font.width(msg) + 16);
            int barX = minLeft + Math.max(0, (availableW - totalW) / 2);
            int barY = 44;
            int barH = 18;
            drawBorderedBox(context, barX, barY, totalW, barH, 0xDD181B20, 0xFF3B82F6);
            context.text(font, Component.literal(msg), barX + 8, barY + 5, 0xFF93C5FD, true);
        } else if (hiddenCount > 0) {
            String subject = switch (hiddenCount) {
                case 1 -> firstHiddenName;
                case 2 -> firstHiddenName + " & " + secondHiddenName;
                default -> hiddenCount + " features";
            };
            String msg = subject + " hidden at " + formatZoomLabel(zoom);
            String shortMsg = "Zoom in for " + subject;
            String btnLabel = "Zoom In";
            int msgW = font.width(msg);
            int btnW = font.width(btnLabel) + 10;
            int padX = 8;
            int gap = 8;
            int totalW = padX + msgW + gap + btnW + padX;
            if (totalW > availableW) {
                msg = shortMsg;
                msgW = font.width(msg);
                totalW = Math.min(availableW, padX + msgW + gap + btnW + padX);
            }
            int barX = minLeft + Math.max(0, (availableW - totalW) / 2);
            int barY = 44;
            int barH = 20;

            drawBorderedBox(context, barX, barY, totalW, barH, 0xEE181B20, 0xFFF59E0B);
            context.text(font, Component.literal(msg), barX + padX, barY + 6, 0xFFFCD34D, true);

            zoomBtnX = barX + totalW - padX - btnW;
            zoomBtnY = barY + 3;
            zoomBtnW = btnW;
            zoomBtnH = 14;
            pendingZoomTargetLimit = smallestHiddenLimit;
            zoomHintClickable = true;

            boolean hovered = isInside(mouseX, mouseY, zoomBtnX, zoomBtnY, zoomBtnW, zoomBtnH);
            drawBorderedBox(context, zoomBtnX, zoomBtnY, zoomBtnW, zoomBtnH, hovered ? 0xFF2563EB : 0xFF1E3A8A, 0xFF60A5FA);
            context.text(font, Component.literal(btnLabel), zoomBtnX + 5, zoomBtnY + 3, 0xFFFFFFFF, true);
        }
    }

    private void renderFilterDrawer(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        int drawerTop = 37;
        int drawerBottom = height - 26;

        context.fill(0, drawerTop, DRAWER_WIDTH, drawerBottom, 0xF5181E26);
        context.fill(DRAWER_WIDTH, drawerTop, DRAWER_WIDTH + 1, drawerBottom, 0xFF2A3644);

        context.fill(0, drawerTop, DRAWER_WIDTH, drawerTop + 28, 0xFF202732);
        context.text(font, Component.literal("§lVisible Features"), 12, drawerTop + 10, 0xFFE2EDF7, true);

        boolean allOnHovered = mouseX >= 135 && mouseX <= 190 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22;
        context.fill(135, drawerTop + 5, 190, drawerTop + 22, allOnHovered ? 0xFF3B82F6 : 0xFF2C3E50);
        context.centeredText(font, Component.literal("All ON"), 162, drawerTop + 10, 0xFFFFFFFF);

        boolean allOffHovered = mouseX >= 196 && mouseX <= 251 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22;
        context.fill(196, drawerTop + 5, 251, drawerTop + 22, allOffHovered ? 0xFFEF4444 : 0xFF2C3E50);
        context.centeredText(font, Component.literal("All OFF"), 223, drawerTop + 10, 0xFFFFFFFF);

        boolean showDone = CompletedManager.getInstance().isShowCompleted();
        boolean doneHovered = mouseX >= 257 && mouseX <= 328 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22;
        int doneBg = showDone ? (doneHovered ? 0xFF166534 : 0xFF15803D) : (doneHovered ? 0xFF4B5563 : 0xFF374151);
        context.fill(257, drawerTop + 5, 328, drawerTop + 22, doneBg);
        context.centeredText(font, Component.literal(showDone ? "Done: ON" : "Done: OFF"), 292, drawerTop + 10, 0xFFFFFFFF);

        context.enableScissor(0, drawerTop + 28, DRAWER_WIDTH, drawerBottom);

        drawerScrollY = Math.max(0, Math.min(drawerScrollY, computeMaxDrawerScroll()));
        for (DrawerItem item : layoutDrawer(drawerTop + 34 - drawerScrollY)) {
            boolean hovered = mouseY >= drawerTop + 28 && mouseY <= drawerBottom
                    && mouseX >= item.x() && mouseX <= item.x() + item.w() && mouseY >= item.y() && mouseY <= item.y() + item.h();
            switch (item.kind()) {
                case DRAWER_HEADER_STRUCTURES, DRAWER_HEADER_BIOMES -> {
                    boolean open = item.kind() == DRAWER_HEADER_STRUCTURES ? structuresExpanded : biomesExpanded;
                    drawBorderedBox(context, item.x(), item.y(), item.w(), item.h(), hovered ? 0xFF2A3644 : 0xFF202A36, 0xFF3B4A5C);
                    context.text(font, Component.literal((open ? "▼ " : "▶ ") + "§l" + item.label()), item.x() + 6, item.y() + 6, 0xFFE2EDF7, true);
                }
                case DRAWER_CATEGORY -> context.text(font, Component.literal("§b§l" + item.label()), item.x(), item.y(), 0xFF90CAF9, true);
                case DRAWER_STRUCTURE, DRAWER_BIOME -> {
                    boolean active = item.kind() == DRAWER_STRUCTURE
                            ? enabledStructures.contains(item.type())
                            : enabledBiomes.contains(item.biome().id());
                    int bgColor = active ? (hovered ? 0xFF2563EB : 0xFF1E3A8A) : (hovered ? 0xFF2D3748 : 0xFF1F2937);
                    int borderColor = active ? 0xFF60A5FA : 0xFF374151;
                    int textColor = active ? 0xFFFFFFFF : 0xFF9CA3AF;
                    drawBorderedBox(context, item.x(), item.y(), item.w(), item.h(), bgColor, borderColor);
                    if (item.kind() == DRAWER_STRUCTURE) {
                        StructureIconRenderer.renderIcon(context, item.type(), item.x() + 3, item.y() + 3, 16, 16, false);
                    } else {
                        StructureIconRenderer.renderIcon(context, item.biome().icon(), item.x() + 3, item.y() + 3, 16, 16, false);
                    }
                    String name = item.label();
                    if (font.width(name) > item.w() - 26) {
                        name = name.substring(0, Math.min(name.length(), 10)) + "..";
                    }
                    context.text(font, Component.literal(name), item.x() + 22, item.y() + 7, textColor, true);
                }
                default -> {
                }
            }
        }

        context.disableScissor();
    }

    private static final int DRAWER_HEADER_STRUCTURES = 0;
    private static final int DRAWER_HEADER_BIOMES = 1;
    private static final int DRAWER_CATEGORY = 2;
    private static final int DRAWER_STRUCTURE = 3;
    private static final int DRAWER_BIOME = 4;
    private static final int PILL_WIDTH = 100;
    private static final int PILL_HEIGHT = 22;

    /** One thing in the Features drawer, at its on-screen position; rendering, clicks and scrolling share it. */
    private record DrawerItem(int kind, int x, int y, int w, int h, String label,
                              StructureType type, BiomeLocator.BiomeEntry biome) {}

    /**
     * Lays out the drawer below its title bar: a Structures dropdown with the structure and feature toggles,
     * then a Biomes dropdown listing the biomes {@code /locate biome} can find in the dimension on screen.
     */
    private List<DrawerItem> layoutDrawer(int startY) {
        List<DrawerItem> items = new ArrayList<>();
        int y = startY;
        items.add(new DrawerItem(DRAWER_HEADER_STRUCTURES, 10, y, 318, 20,
                "Structures (" + enabledStructures.size() + " on)", null, null));
        y += 26;
        if (structuresExpanded) {
            for (StructureType.Category category : StructureType.Category.values()) {
                items.add(new DrawerItem(DRAWER_CATEGORY, 12, y, 300, 12, category.getTitle(), null, null));
                y += 16;
                int col = 0;
                for (StructureType type : StructureType.values()) {
                    if (type.getCategory() != category) continue;
                    items.add(new DrawerItem(DRAWER_STRUCTURE, 10 + col * (PILL_WIDTH + 6), y, PILL_WIDTH, PILL_HEIGHT,
                            type.getDisplayName(), type, null));
                    if (++col >= 3) {
                        col = 0;
                        y += PILL_HEIGHT + 5;
                    }
                }
                if (col != 0) y += PILL_HEIGHT + 5;
                y += 10;
            }
        }
        List<BiomeLocator.BiomeEntry> biomes = BiomeLocator.biomes(currentDimension);
        int biomesOn = 0;
        for (BiomeLocator.BiomeEntry b : biomes) if (enabledBiomes.contains(b.id())) biomesOn++;
        items.add(new DrawerItem(DRAWER_HEADER_BIOMES, 10, y, 318, 20,
                "Biomes: " + currentDimension.getDisplayName() + " (" + biomesOn + " on)", null, null));
        y += 26;
        if (biomesExpanded) {
            int col = 0;
            for (BiomeLocator.BiomeEntry biome : biomes) {
                items.add(new DrawerItem(DRAWER_BIOME, 10 + col * (PILL_WIDTH + 6), y, PILL_WIDTH, PILL_HEIGHT,
                        biome.displayName(), null, biome));
                if (++col >= 3) {
                    col = 0;
                    y += PILL_HEIGHT + 5;
                }
            }
            if (col != 0) y += PILL_HEIGHT + 5;
        }
        items.add(new DrawerItem(-1, 0, y + 6, 0, 0, "", null, null));
        return items;
    }

    private int computeMaxDrawerScroll() {
        int drawerTop = 37;
        int drawerBottom = height - 26;
        int visibleH = Math.max(0, drawerBottom - (drawerTop + 28));
        List<DrawerItem> items = layoutDrawer(0);
        int contentH = items.get(items.size() - 1).y() + 6;
        return Math.max(0, contentH - visibleH);
    }

    private int getTargetYForStructure(StructureLocation loc) {
        int displayY = loc.blockY();
        Minecraft client = Minecraft.getInstance();
        if (client.level != null) {
            if (loc.type() == StructureType.WITCH_HUT) {
                double[] loadedRoof = StructureCalculator.findWitchHutRoofCenterInLoadedChunk(
                        client.level, loc.blockX(), loc.blockZ()
                );
                if (loadedRoof != null) {
                    return (int) Math.round(loadedRoof[1]);
                }
            }
            if (StructureCalculator.isSurfaceStructure(loc.type())) {
                int cx = loc.blockX() >> 4;
                int cz = loc.blockZ() >> 4;
                if (client.level.getChunkSource().hasChunk(cx, cz)) {
                    int ground = client.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, loc.blockX(), loc.blockZ());
                    if (ground > client.level.getMinY()) {
                        displayY = ground;
                    }
                }
            } else if (loc.type() == StructureType.RUINED_PORTAL) {
                int loadedY = StructureCalculator.findRuinedPortalYInLoadedChunk(client.level, loc.blockX(), loc.blockZ());
                if (loadedY != Integer.MIN_VALUE) {
                    displayY = loadedY;
                }
            } else if (loc.type() == StructureType.MINESHAFT) {
                net.minecraft.core.BlockPos exact = StructureCalculator.findNearestMineshaftPosInLoadedChunks(
                        client.level, loc.blockX(), loc.blockY(), loc.blockZ()
                );
                if (exact != null) {
                    displayY = exact.getY();
                }
            } else if (loc.type() == StructureType.DUNGEON) {
                int loadedY = StructureCalculator.findSpawnerYInLoadedChunk(client.level, loc.blockX(), loc.blockZ());
                if (loadedY != Integer.MIN_VALUE) {
                    displayY = loadedY;
                }
            } else if (loc.type() == StructureType.IGLOO) {
                int loadedY = StructureCalculator.findIglooRoofYInLoadedChunk(
                        client.level, loc.blockX(), loc.blockZ()
                );
                if (loadedY != Integer.MIN_VALUE) {
                    displayY = loadedY;
                }
            } else if (loc.type() == StructureType.BURIED_TREASURE || loc.type() == StructureType.GOLDEN_APPLE) {
                net.minecraft.core.BlockPos chestPos = StructureCalculator.findChestPosInLoadedChunk(
                        client.level, loc.type(), loc.blockX(), loc.blockY(), loc.blockZ()
                );
                if (chestPos != null) {
                    displayY = chestPos.getY();
                }
            }
        }
        return displayY;
    }

    private static String formatTeleportCommand(StructureLocation loc, int targetY) {
        if (loc.type() == StructureType.MINESHAFT) {
            Minecraft client = Minecraft.getInstance();
            if (client.level != null) {
                net.minecraft.core.BlockPos exact = StructureCalculator.findNearestMineshaftPosInLoadedChunks(
                        client.level, loc.blockX(), loc.blockY(), loc.blockZ()
                );
                if (exact != null) {
                    return String.format("/tp @s %d %d %d", exact.getX(), exact.getY(), exact.getZ());
                }
            }
        } else if (loc.type() == StructureType.BURIED_TREASURE || loc.type() == StructureType.GOLDEN_APPLE) {
            Minecraft client = Minecraft.getInstance();
            if (client.level != null) {
                net.minecraft.core.BlockPos chestPos = StructureCalculator.findChestPosInLoadedChunk(
                        client.level, loc.type(), loc.blockX(), loc.blockY(), loc.blockZ()
                );
                if (chestPos != null) {
                    return String.format("/tp @s %d %d %d", chestPos.getX(), chestPos.getY() + 1, chestPos.getZ());
                }
            }
            return String.format("/tp @s %d %d %d", loc.blockX(), targetY + 1, loc.blockZ());
        } else if (loc.type() == StructureType.WITCH_HUT) {
            Minecraft client = Minecraft.getInstance();
            if (client.level != null) {
                double[] loadedRoof = StructureCalculator.findWitchHutRoofCenterInLoadedChunk(
                        client.level, loc.blockX(), loc.blockZ()
                );
                if (loadedRoof != null) {
                    return String.format("/tp @s %d %d %d",
                            (int) Math.floor(loadedRoof[0]),
                            (int) Math.round(loadedRoof[1]),
                            (int) Math.floor(loadedRoof[2]));
                }
            }
        } else if (loc.type() == StructureType.END_CITY) {
            boolean hasShip = loc.displayName().toLowerCase(java.util.Locale.ROOT).contains("with ship");
            int safeY = hasShip ? (targetY - 1) : (targetY + 1);
            return String.format("/tp @s %d %d %d", loc.blockX(), safeY, loc.blockZ());
        }
        return String.format("/tp @s %d %d %d", loc.blockX(), targetY, loc.blockZ());
    }

    private void renderStructureHoverTooltip(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        if (mouseY < 38 || mouseY > height - 28) return;
        if (untrackButton != null && untrackButton.isVisible() && untrackButton.isMouseOver(mouseX, mouseY)) return;

        Minecraft client = Minecraft.getInstance();

        MapMarker marker = markerAt(mouseX, mouseY);
        if (marker == null) {
            return;
        }
        StructureLocation loc = marker.anchor();
        int dist = 0;
        if (client.player != null) {
            double dx = loc.blockX() - client.player.getX();
            double dz = loc.blockZ() - client.player.getZ();
            dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        }

        boolean isWp = net.seedbase.waypoint.WaypointManager.getInstance().isWaypointAt(loc.blockX(), loc.blockZ());
        int displayY = getTargetYForStructure(loc);

        List<Component> tooltip = new ArrayList<>();
        tooltip.add(Component.literal("§6§l" + loc.displayName() + (isWp ? " §a[TRACKED]" : "")));
        if (loc.type() == StructureType.DUNGEON) {
            tooltip.add(Component.literal("§6§l[POSSIBLE]"));
        }
        if (marker.completed()) {
            tooltip.add(Component.literal("§a✔ Completed"));
        }
        tooltip.add(Component.literal(String.format("§fCoords: §b%d, %d, %d", loc.blockX(), displayY, loc.blockZ())));
        tooltip.add(Component.literal("§7Distance: §e" + dist + " blocks"));
        if (marker.count() > 1) {
            int others = marker.count() - 1;
            tooltip.add(Component.literal("§d+" + others + " more structure" + (others == 1 ? "" : "s") + " here"));
        }
        if (zoomsInOnClick(marker)) {
            tooltip.add(Component.literal("§e[Click to zoom in]"));
        } else {
            tooltip.add(Component.literal("§e[Click icon for Menu & Completed]"));
        }
        tooltip.add(Component.literal("§8[Shift-Click to copy /tp]"));
        context.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
    }

    /** A grouped marker zooms in to split its icons apart, until the map cannot zoom in any further. */
    private boolean zoomsInOnClick(MapMarker marker) {
        return marker.count() > 1 && zoom < MAX_ZOOM;
    }

    private record PopoverLayout(
            int screenX, int screenY,
            int cardX, int cardY, int cardW, int cardH, boolean placeAbove, int padX,
            String title, String coordsText, String trackLabel, String copyLabel,
            boolean isWp, boolean isDungeon,
            int headerY, int trackBtnX, int trackBtnY, int trackBtnW, int trackBtnH,
            int closeBtnX, int closeBtnY, int closeBtnSize,
            int coordsRowY, int copyBtnX, int copyBtnY, int copyBtnW, int copyBtnH,
            int badgeY, int badgeW, int badgeH,
            int divY, int cbRowX, int cbRowY, int cbRowW, int cbRowH
    ) {}

    private PopoverLayout computePopoverLayout(StructureLocation loc, int targetY) {
        int halfW = width / 2;
        int halfH = height / 2;
        int screenX = (int) Math.round(halfW + (loc.blockX() - centerX) * zoom);
        int screenY = (int) Math.round(halfH + (loc.blockZ() - centerZ) * zoom);

        if (screenX < -30 || screenX > width + 30 || screenY < -30 || screenY > height + 30) {
            return null;
        }

        int padX = 10;
        int gapTitleToTrack = 10;
        int gapTrackToClose = 6;
        int gapCoordsToCopy = 10;
        boolean isDungeon = loc.type() == StructureType.DUNGEON;
        boolean isWp = net.seedbase.waypoint.WaypointManager.getInstance().isWaypointAt(loc.blockX(), loc.blockZ());

        String title = loc.displayName();
        if (font.width("§l" + title) > 160) {
            while (title.length() > 3 && font.width("§l" + title + "..") > 160) {
                title = title.substring(0, title.length() - 1);
            }
            title = title + "..";
        }
        int titleW = font.width("§l" + title);

        String trackLabel = isWp ? "Tracked" : "+ Track";
        int trackBtnW = font.width(trackLabel) + 10;
        int trackBtnH = 13;
        int closeBtnSize = 13;

        String coordsText = String.format("X: %d  Y: %d  Z: %d", loc.blockX(), targetY, loc.blockZ());
        int coordsW = font.width(coordsText);
        String copyLabel = "Copy";
        int copyBtnW = font.width(copyLabel) + 10;
        int copyBtnH = 13;

        int badgeW = isDungeon ? (font.width("§lPOSSIBLE") + 10) : 0;
        int badgeH = 13;

        int headerNeedW = padX + titleW + gapTitleToTrack + trackBtnW + gapTrackToClose + closeBtnSize + padX;
        int coordsNeedW = padX + coordsW + gapCoordsToCopy + copyBtnW + padX;
        int cardW = Math.min(Math.max(width - 20, 120), Math.max(186, Math.max(headerNeedW, coordsNeedW)));

        int cardH = isDungeon ? 95 : 78;
        int cardX = Math.max(10, Math.min(width - cardW - 10, screenX - cardW / 2));
        boolean placeAbove = (screenY - cardH - 12 >= 42);
        int rawCardY = placeAbove ? (screenY - cardH - 10) : (screenY + 14);
        int cardY = Math.max(42, Math.min(height - 26 - cardH - 6, rawCardY));

        int rightEdge = cardX + cardW - padX;
        int headerY = cardY + 8;
        int closeBtnX = rightEdge - closeBtnSize;
        int closeBtnY = headerY;
        int trackBtnX = closeBtnX - gapTrackToClose - trackBtnW;
        int trackBtnY = headerY;

        int coordsRowY = cardY + 26;
        int copyBtnX = rightEdge - copyBtnW;
        int copyBtnY = coordsRowY;

        int badgeY = cardY + 43;
        int divY = isDungeon ? (cardY + 62) : (cardY + 45);

        int cbRowX = cardX + padX;
        int cbRowY = divY + 7;
        int cbRowW = cardW - padX * 2;
        int cbRowH = 18;

        return new PopoverLayout(
                screenX, screenY,
                cardX, cardY, cardW, cardH, placeAbove, padX,
                title, coordsText, trackLabel, copyLabel,
                isWp, isDungeon,
                headerY, trackBtnX, trackBtnY, trackBtnW, trackBtnH,
                closeBtnX, closeBtnY, closeBtnSize,
                coordsRowY, copyBtnX, copyBtnY, copyBtnW, copyBtnH,
                badgeY, badgeW, badgeH,
                divY, cbRowX, cbRowY, cbRowW, cbRowH
        );
    }

    static void drawBorderedBox(GuiGraphicsExtractor context, int x, int y, int w, int h, int bgColor, int borderColor) {
        context.fill(x, y, x + w, y + h, bgColor);
        context.fill(x, y, x + w, y + 1, borderColor);
        context.fill(x, y + h - 1, x + w, y + h, borderColor);
        context.fill(x, y, x + 1, y + h, borderColor);
        context.fill(x + w - 1, y, x + w, y + h, borderColor);
    }

    private static void drawPixelCloseIcon(GuiGraphicsExtractor context, int cx, int cy, int color) {
        for (int i = -2; i <= 2; i++) {
            context.fill(cx + i, cy + i, cx + i + 1, cy + i + 1, color);
            context.fill(cx + i, cy - i, cx + i + 1, cy - i + 1, color);
        }
    }

    private static void drawPixelCheckmark(GuiGraphicsExtractor context, int boxX, int boxY, int color) {
        context.fill(boxX + 2, boxY + 5, boxX + 3, boxY + 7, color);
        context.fill(boxX + 3, boxY + 6, boxX + 4, boxY + 8, color);
        context.fill(boxX + 4, boxY + 7, boxX + 5, boxY + 9, color);
        context.fill(boxX + 5, boxY + 6, boxX + 6, boxY + 8, color);
        context.fill(boxX + 6, boxY + 5, boxX + 7, boxY + 7, color);
        context.fill(boxX + 7, boxY + 4, boxX + 8, boxY + 6, color);
        context.fill(boxX + 8, boxY + 3, boxX + 9, boxY + 5, color);
        context.fill(boxX + 9, boxY + 3, boxX + 10, boxY + 4, color);
    }

    private static boolean isInside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private void renderStructurePopover(GuiGraphicsExtractor context, int mouseX, int mouseY, long seed) {
        if (selectedStructure == null) return;

        PopoverLayout l = computePopoverLayout(selectedStructure, selectedTargetY);
        if (l == null) return;

        // 1. Subtle drop shadow
        context.fill(l.cardX - 1, l.cardY - 1, l.cardX + l.cardW + 1, l.cardY + l.cardH + 1, 0x38000000);
        context.fill(l.cardX - 2, l.cardY - 2, l.cardX + l.cardW + 2, l.cardY + l.cardH + 2, 0x18000000);

        // 2. Card surface & crisp border
        drawBorderedBox(context, l.cardX, l.cardY, l.cardW, l.cardH, 0xFFFFFFFF, 0xFFCBD5E1);
        context.fill(l.cardX, l.cardY, l.cardX + l.cardW, l.cardY + 1, 0xFFE2E8F0);

        // 3. Pointer triangle anchored toward structure icon when clear of clamping
        int triX = Math.max(l.cardX + 14, Math.min(l.cardX + l.cardW - 14, l.screenX));
        if (l.placeAbove && l.cardY + l.cardH < l.screenY - 2) {
            int tipY = l.cardY + l.cardH;
            context.fill(triX - 4, tipY, triX + 4, tipY + 1, 0xFFFFFFFF);
            context.fill(triX - 3, tipY + 1, triX + 3, tipY + 2, 0xFFFFFFFF);
            context.fill(triX - 2, tipY + 2, triX + 2, tipY + 3, 0xFFFFFFFF);
            context.fill(triX - 1, tipY + 3, triX + 1, tipY + 4, 0xFFCBD5E1);
        } else if (!l.placeAbove && l.cardY > l.screenY + 2) {
            int tipY = l.cardY;
            context.fill(triX - 4, tipY - 1, triX + 4, tipY, 0xFFFFFFFF);
            context.fill(triX - 3, tipY - 2, triX + 3, tipY - 1, 0xFFFFFFFF);
            context.fill(triX - 2, tipY - 3, triX + 2, tipY - 2, 0xFFFFFFFF);
            context.fill(triX - 1, tipY - 4, triX + 1, tipY - 3, 0xFFCBD5E1);
        }

        // 4. Header Row: Structure Title, Track Button, Close Button
        context.text(font, Component.literal("§l" + l.title), l.cardX + l.padX, l.headerY + 3, 0xFF111827, false);

        boolean trackHovered = isInside(mouseX, mouseY, l.trackBtnX, l.trackBtnY, l.trackBtnW, l.trackBtnH);
        int trackBg = l.isWp ? (trackHovered ? 0xFFBBF7D0 : 0xFFDCFCE7) : (trackHovered ? 0xFFDBEAFE : 0xFFEFF6FF);
        int trackBorder = l.isWp ? 0xFF86EFAC : 0xFF93C5FD;
        int trackTextColor = l.isWp ? 0xFF166534 : 0xFF1D4ED8;
        drawBorderedBox(context, l.trackBtnX, l.trackBtnY, l.trackBtnW, l.trackBtnH, trackBg, trackBorder);
        context.text(font, Component.literal(l.trackLabel), l.trackBtnX + 5, l.trackBtnY + 3, trackTextColor, false);

        boolean closeHovered = isInside(mouseX, mouseY, l.closeBtnX, l.closeBtnY, l.closeBtnSize, l.closeBtnSize);
        if (closeHovered) {
            drawBorderedBox(context, l.closeBtnX, l.closeBtnY, l.closeBtnSize, l.closeBtnSize, 0xFFFEE2E2, 0xFFFCA5A5);
        }
        drawPixelCloseIcon(context, l.closeBtnX + l.closeBtnSize / 2, l.closeBtnY + l.closeBtnSize / 2, closeHovered ? 0xFFB91C1C : 0xFF475569);

        // 5. Coordinates Row & Copy Button
        context.text(font, Component.literal(l.coordsText), l.cardX + l.padX, l.coordsRowY + 3, 0xFF4B5563, false);

        boolean copyHovered = isInside(mouseX, mouseY, l.copyBtnX, l.copyBtnY, l.copyBtnW, l.copyBtnH);
        drawBorderedBox(context, l.copyBtnX, l.copyBtnY, l.copyBtnW, l.copyBtnH, copyHovered ? 0xFFDBEAFE : 0xFFEFF6FF, 0xFF93C5FD);
        context.text(font, Component.literal(l.copyLabel), l.copyBtnX + 5, l.copyBtnY + 3, 0xFF1D4ED8, false);

        // 6. Optional Status Badge & Divider
        if (l.isDungeon) {
            context.fill(l.cardX + l.padX, l.badgeY, l.cardX + l.padX + l.badgeW, l.badgeY + l.badgeH, 0xFFEAB308);
            context.text(font, Component.literal("§lPOSSIBLE"), l.cardX + l.padX + 5, l.badgeY + 3, 0xFF111827, false);
        }

        context.fill(l.cardX + l.padX, l.divY, l.cardX + l.cardW - l.padX, l.divY + 1, 0xFFE5E7EB);

        // 7. Completed Checkbox Row
        boolean isComp = CompletedManager.getInstance().isCompleted(seed, currentDimension, selectedStructure.blockX(), selectedStructure.blockZ());
        boolean cbHovered = isInside(mouseX, mouseY, l.cbRowX, l.cbRowY, l.cbRowW, l.cbRowH);

        int rowBg = isComp ? (cbHovered ? 0xFFDCFCE7 : 0xFFECFDF5) : (cbHovered ? 0xFFF1F5F9 : 0xFFF8FAFC);
        int rowBorder = isComp ? 0xFF86EFAC : 0xFFE2E8F0;
        drawBorderedBox(context, l.cbRowX, l.cbRowY, l.cbRowW, l.cbRowH, rowBg, rowBorder);

        int cbSize = 12;
        int cbBoxX = l.cbRowX + 4;
        int cbBoxY = l.cbRowY + (l.cbRowH - cbSize) / 2;

        if (isComp) {
            drawBorderedBox(context, cbBoxX, cbBoxY, cbSize, cbSize, 0xFF15803D, 0xFF166534);
            drawPixelCheckmark(context, cbBoxX, cbBoxY, 0xFFFFFFFF);
            context.text(font, Component.literal("§lCompleted"), cbBoxX + cbSize + 6, l.cbRowY + 6, 0xFF15803D, false);
        } else {
            drawBorderedBox(context, cbBoxX, cbBoxY, cbSize, cbSize, 0xFFFFFFFF, 0xFF64748B);
            context.text(font, Component.literal("Completed"), cbBoxX + cbSize + 6, l.cbRowY + 6, 0xFF334155, false);
        }
    }

    private void renderNotification(GuiGraphicsExtractor context) {
        if (!statusNotification.isEmpty() && System.currentTimeMillis() < notificationExpireTime) {
            int textW = font.width(statusNotification);
            int notifX = (width - textW) / 2;
            int notifY = height - 48;
            context.fill(notifX - 8, notifY - 4, notifX + textW + 8, notifY + 14, 0xEE1E272E);
            context.fill(notifX - 8, notifY + 13, notifX + textW + 8, notifY + 14, 0xFF2ECC71);
            context.text(font, Component.literal(statusNotification), notifX, notifY, 0xFF2ECC71, true);
        }
    }

    public void showNotification(String message) {
        this.statusNotification = message;
        this.notificationExpireTime = System.currentTimeMillis() + 3000;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean wasHandled) {
        double mouseX = event.x();
        double mouseY = event.y();
        int button = event.button();

        if ((untrackButton != null && untrackButton.isVisible() && untrackButton.isMouseOver(mouseX, mouseY))
                || (scannedSeedsButton != null && scannedSeedsButton.isVisible() && scannedSeedsButton.isMouseOver(mouseX, mouseY))) {
            return super.mouseClicked(event, wasHandled);
        }

        if (filterDrawerOpen && mouseX <= DRAWER_WIDTH && mouseY >= 37 && mouseY <= height - 26) {
            int drawerTop = 37;

            if (mouseX >= 135 && mouseX <= 190 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22) {
                enabledStructures.addAll(EnumSet.allOf(StructureType.class));
                showSlimeChunks = true;
                invalidateStructureCache();
                saveFeatures();
                return true;
            }

            if (mouseX >= 196 && mouseX <= 251 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22) {
                enabledStructures.clear();
                enabledBiomes.clear();
                showSlimeChunks = false;
                invalidateStructureCache();
                saveFeatures();
                return true;
            }

            if (mouseX >= 257 && mouseX <= 328 && mouseY >= drawerTop + 5 && mouseY <= drawerTop + 22) {
                boolean show = CompletedManager.getInstance().toggleShowCompleted();
                if (!show && selectedStructure != null) {
                    long seed = seed();
                    if (CompletedManager.getInstance().isCompleted(seed, currentDimension, selectedStructure.blockX(), selectedStructure.blockZ())) {
                        selectedStructure = null;
                    }
                }
                showNotification("Show Completed: " + (show ? "ON" : "OFF"));
                return true;
            }

            if (mouseY < drawerTop + 28) {
                return true;
            }
            for (DrawerItem item : layoutDrawer(drawerTop + 34 - drawerScrollY)) {
                if (mouseX < item.x() || mouseX > item.x() + item.w() || mouseY < item.y() || mouseY > item.y() + item.h()) {
                    continue;
                }
                switch (item.kind()) {
                    case DRAWER_HEADER_STRUCTURES -> structuresExpanded = !structuresExpanded;
                    case DRAWER_HEADER_BIOMES -> biomesExpanded = !biomesExpanded;
                    case DRAWER_STRUCTURE -> {
                        StructureType type = item.type();
                        if (enabledStructures.contains(type)) {
                            enabledStructures.remove(type);
                            if (type == StructureType.SLIME_CHUNK) showSlimeChunks = false;
                        } else {
                            enabledStructures.add(type);
                            if (type == StructureType.SLIME_CHUNK) showSlimeChunks = true;
                        }
                        invalidateStructureCache();
                        saveFeatures();
                    }
                    case DRAWER_BIOME -> {
                        String id = item.biome().id();
                        if (!enabledBiomes.remove(id)) {
                            enabledBiomes.add(id);
                        }
                        saveFeatures();
                    }
                    default -> {
                        continue;
                    }
                }
                drawerScrollY = Math.max(0, Math.min(drawerScrollY, computeMaxDrawerScroll()));
                return true;
            }
            return true;
        }

        if (mouseY > 38 && mouseY < height - 28) {
            if (zoomHintClickable && isInside(mouseX, mouseY, zoomBtnX, zoomBtnY, zoomBtnW, zoomBtnH)) {
                setZoom(computeTargetZoomForChunkLimit(pendingZoomTargetLimit));
                this.selectedStructure = null;
                invalidateStructureCache();
                return true;
            }

            int halfW = width / 2;
            int halfH = height / 2;

            if (selectedStructure != null) {
                PopoverLayout l = computePopoverLayout(selectedStructure, selectedTargetY);
                if (l == null) {
                    selectedStructure = null;
                } else {
                    if (isInside(mouseX, mouseY, l.closeBtnX, l.closeBtnY, l.closeBtnSize, l.closeBtnSize)) {
                        selectedStructure = null;
                        return true;
                    }

                    if (isInside(mouseX, mouseY, l.trackBtnX, l.trackBtnY, l.trackBtnW, l.trackBtnH)) {
                        if (l.isWp) {
                            net.seedbase.waypoint.WaypointManager.getInstance().clearWaypoint();
                            showNotification("Waypoint cleared");
                        } else {
                            if (isPreview()) {
                                // Tie the waypoint to this seed: it carries into the world if it is created with
                                // this seed, and is dropped on joining any other world.
                                net.seedbase.waypoint.WaypointManager.getInstance().onSeedActive(0L, null);
                                net.seedbase.waypoint.WaypointManager.getInstance().onSeedActive(previewSeed, null);
                            }
                            net.seedbase.waypoint.WaypointManager.getInstance().setWaypoint(
                                    selectedStructure.type(),
                                    selectedStructure.displayName(),
                                    selectedStructure.blockX(),
                                    selectedTargetY,
                                    selectedStructure.blockZ(),
                                    currentDimension,
                                    isBiomePin(selectedStructure) && biomePinsDimension == currentDimension ? biomePinsOrigin : null
                            );
                            showNotification("Waypoint set: " + selectedStructure.displayName());
                        }
                        return true;
                    }

                    if (isInside(mouseX, mouseY, l.copyBtnX, l.copyBtnY, l.copyBtnW, l.copyBtnH)) {
                        String cmd = formatTeleportCommand(selectedStructure, selectedTargetY);
                        Minecraft.getInstance().keyboardHandler.setClipboard(cmd);
                        showNotification("Copied: " + cmd);
                        return true;
                    }

                    if (isInside(mouseX, mouseY, l.cbRowX, l.cbRowY, l.cbRowW, l.cbRowH)) {
                        if (isPreview()) {
                            // Completed markers belong to the world being played; changing seed here would wipe them.
                            showNotification("Completed markers are only kept in a world");
                            return true;
                        }
                        long seed = seed();
                        boolean nowComp = CompletedManager.getInstance().toggleCompleted(seed, currentDimension, selectedStructure.blockX(), selectedStructure.blockZ());
                        showNotification(nowComp ? "Marked as Completed" : "Marked as Uncompleted");
                        return true;
                    }

                    if (isInside(mouseX, mouseY, l.cardX, l.cardY, l.cardW, l.cardH)) {
                        return true;
                    }

                    selectedStructure = null;
                }
            }

            MapMarker marker = markerAt(mouseX, mouseY);
            if (marker != null) {
                StructureLocation loc = marker.anchor();
                int targetY = getTargetYForStructure(loc);

                if (event.hasShiftDown()) {
                    String cmd = formatTeleportCommand(loc, targetY);
                    Minecraft.getInstance().keyboardHandler.setClipboard(cmd);
                    showNotification("Copied: " + cmd);
                    return true;
                }

                if (zoomsInOnClick(marker)) {
                    zoomAround(marker.screenX(), marker.screenY(), zoom * 2.0);
                    return true;
                }

                selectedStructure = loc;
                selectedTargetY = targetY;
                return true;
            }

            // Dragging map with Left Click, Right Click, or Middle Click
            this.dragging = true;
            this.dragStartX = mouseX;
            this.dragStartZ = mouseY;
            return true;
        }

        return super.mouseClicked(event, wasHandled);
    }

    private void requestStructuresUpdate(
            long seed,
            StructureType.Dimension dim,
            int minCX,
            int minCZ,
            int maxCX,
            int maxCZ,
            List<StructureType> features,
            boolean includeDungeonGapples
    ) {
        if (seed == 0L || features.isEmpty()) {
            targetStructureQuery = null;
            cachedStructures = Collections.emptyList();
            return;
        }
        if (sessionCachedSeed != seed) {
            SESSION_VIEWPORTS.clear();
            sessionCachedSeed = seed;
        }
        int featuresHash = features.hashCode();
        targetStructureQuery = new StructureQuery(seed, dim, minCX, minCZ, maxCX, maxCZ, List.copyOf(features), includeDungeonGapples);
        if (!includeDungeonGapples) {
            if (WIDE_UPDATE_PENDING.compareAndSet(false, true)) {
                WIDE_STRUCTURE_WORKER.submit(() -> runQueryWorkerLoop(WIDE_UPDATE_PENDING, false));
            }
        } else {
            if (STRUCTURE_UPDATE_PENDING.compareAndSet(false, true)) {
                STRUCTURE_WORKER.submit(() -> runQueryWorkerLoop(STRUCTURE_UPDATE_PENDING, true));
            }
        }
        ViewportSnapshot existing = SESSION_VIEWPORTS.get(dim);
        if (existing != null && existing.seed() == seed && existing.featuresHash() == featuresHash && cachedStructures.isEmpty()) {
            cachedStructures = existing.structures();
        }
    }

    /** How long a query runs before its partial results are shown; cached views finish well within this. */
    private static final long PARTIAL_PUBLISH_DELAY_MS = 200L;

    /**
     * Shows what a wide query has found so far, from the center outwards. Structures from the previous view stay
     * visible in sectors the query has not reached yet, so panning never blanks the edges of the map.
     */
    private static StructureCalculator.RegionProgress progressPublisher(
            StructureQuery query,
            List<StructureLocation> fixed,
            List<StructureLocation> previous,
            java.util.function.BooleanSupplier cancelled
    ) {
        long startMs = System.currentTimeMillis();
        return (soFar, done) -> {
            if (cancelled.getAsBoolean() || System.currentTimeMillis() - startMs < PARTIAL_PUBLISH_DELAY_MS) {
                return;
            }
            publishIfCurrent(query, merged(fixed, soFar, previous, done, query));
        };
    }

    private static List<StructureLocation> merged(
            List<StructureLocation> fixed,
            List<StructureLocation> soFar,
            List<StructureLocation> previous,
            StructureCalculator.ChunkCoverage done,
            StructureQuery query
    ) {
        List<StructureLocation> out = new ArrayList<>(fixed.size() + soFar.size() + previous.size());
        out.addAll(fixed);
        out.addAll(soFar);
        for (StructureLocation loc : previous) {
            if (loc.chunkX() < query.minCX() || loc.chunkX() > query.maxCX()
                    || loc.chunkZ() < query.minCZ() || loc.chunkZ() > query.maxCZ()) {
                continue;
            }
            if (done != null && done.covers(loc.chunkX(), loc.chunkZ())) {
                continue;
            }
            out.add(loc);
        }
        return List.copyOf(out);
    }

    private static void publishIfCurrent(StructureQuery query, List<StructureLocation> structures) {
        SeedMapScreen screen = activeScreenInstance;
        if (screen != null && targetStructureQuery == query && screen.currentDimension == query.dim()) {
            screen.cachedStructures = structures;
        }
    }

    private static void runQueryWorkerLoop(AtomicBoolean pendingFlag, boolean closeZoomWorker) {
        if (ACTIVE_WORKER_COUNT.getAndIncrement() == 0) {
            structureComputeStartMs = System.currentTimeMillis();
        }
        structureComputing = true;
        try {
            while (pendingFlag.getAndSet(false)) {
                try {
                    StructureQuery query = targetStructureQuery;
                    if (query == null || query.seed() == 0L || query.features().isEmpty()) {
                        SeedMapScreen screen = activeScreenInstance;
                        if (screen != null) {
                            screen.cachedStructures = Collections.emptyList();
                        }
                        continue;
                    }
                    if (query.includeDungeonGapples() != closeZoomWorker) {
                        continue;
                    }
                    java.util.function.BooleanSupplier cancelled = () -> {
                        StructureQuery cur = targetStructureQuery;
                        return cur != null && cur != query;
                    };
                    SeedMapScreen startScreen = activeScreenInstance;
                    List<StructureLocation> previous = (startScreen != null && startScreen.currentDimension == query.dim())
                            ? startScreen.cachedStructures
                            : List.of();
                    List<StructureLocation> found;
                    if (query.dim() == StructureType.Dimension.OVERWORLD
                            && !query.includeDungeonGapples()
                            && query.features().contains(StructureType.GOLDEN_APPLE)) {
                        List<StructureType> baseFeatures = new ArrayList<>(query.features().size());
                        for (StructureType t : query.features()) {
                            if (t != StructureType.GOLDEN_APPLE) {
                                baseFeatures.add(t);
                            }
                        }
                        List<StructureLocation> gapples = StructureCalculator.findZoomedOutGoldenApplesInRegion(
                                query.seed(), query.minCX(), query.minCZ(), query.maxCX(), query.maxCZ(), cancelled
                        );
                        if (cancelled.getAsBoolean()) {
                            continue;
                        }
                        if (!baseFeatures.isEmpty()) {
                            List<StructureLocation> previousBase = new ArrayList<>(previous.size());
                            for (StructureLocation loc : previous) {
                                if (loc.type() != StructureType.GOLDEN_APPLE) {
                                    previousBase.add(loc);
                                }
                            }
                            publishIfCurrent(query, merged(gapples, List.of(), previousBase, null, query));
                            found = new ArrayList<>(gapples.size() + 64);
                            found.addAll(gapples);
                            found.addAll(StructureCalculator.findStructuresInRegion(
                                    query.seed(), query.dim(), query.minCX(), query.minCZ(), query.maxCX(), query.maxCZ(), baseFeatures, cancelled,
                                    progressPublisher(query, gapples, previousBase, cancelled)
                            ));
                        } else {
                            found = gapples;
                        }
                    } else {
                        found = StructureCalculator.findStructuresInRegion(
                                query.seed(), query.dim(), query.minCX(), query.minCZ(), query.maxCX(), query.maxCZ(), query.features(), cancelled,
                                progressPublisher(query, List.of(), previous, cancelled)
                        );
                    }
                    if (cancelled.getAsBoolean()) {
                        continue;
                    }
                    List<StructureLocation> immutableFound = List.copyOf(found);
                    if (sessionCachedSeed == query.seed()) {
                        SESSION_VIEWPORTS.put(query.dim(), new ViewportSnapshot(
                                query.seed(),
                                query.dim(),
                                query.features().hashCode(),
                                query.includeDungeonGapples(),
                                query.minCX(),
                                query.minCZ(),
                                query.maxCX(),
                                query.maxCZ(),
                                immutableFound
                        ));
                    }
                    StructureQuery latest = targetStructureQuery;
                    SeedMapScreen screen = activeScreenInstance;
                    if (screen != null && latest != null
                            && query.seed() == latest.seed()
                            && query.dim() == latest.dim()
                            && query.includeDungeonGapples() == latest.includeDungeonGapples()
                            && query.features().equals(latest.features())
                            && screen.currentDimension == query.dim()) {
                        screen.cachedStructures = immutableFound;
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        } finally {
            if (ACTIVE_WORKER_COUNT.decrementAndGet() <= 0) {
                ACTIVE_WORKER_COUNT.set(0);
                structureComputing = false;
            }
        }
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        this.dragging = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (dragging) {
            this.centerX -= deltaX / zoom;
            this.centerZ -= deltaY / zoom;
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        if (seedInputField != null && seedInputField.isFocused()) {
            return super.keyPressed(event);
        }

        int key = event.key();
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE && selectedStructure != null) {
            selectedStructure = null;
            return true;
        }
        // Escape closes the Features drawer first; the next Escape closes the map.
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE && filterDrawerOpen) {
            filterDrawerOpen = false;
            return true;
        }

        double panSpeed = 64.0 / zoom;

        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_W || key == com.mojang.blaze3d.platform.InputConstants.KEY_UP) {
            this.centerZ -= panSpeed;
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_S || key == com.mojang.blaze3d.platform.InputConstants.KEY_DOWN) {
            this.centerZ += panSpeed;
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_A || key == com.mojang.blaze3d.platform.InputConstants.KEY_LEFT) {
            this.centerX -= panSpeed;
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_D || key == com.mojang.blaze3d.platform.InputConstants.KEY_RIGHT) {
            this.centerX += panSpeed;
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_C || key == com.mojang.blaze3d.platform.InputConstants.KEY_SPACE) {
            centerOnPlayer();
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_EQUALS || key == com.mojang.blaze3d.platform.InputConstants.KEY_ADD) {
            setZoom(zoom * 1.25);
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_MINUS) {
            setZoom(zoom / 1.25);
            return true;
        }

        return super.keyPressed(event);
    }

    private void centerOnPlayer() {
        if (isPreview()) {
            if (previewSpawn != null) {
                this.centerX = previewSpawn.getX();
                this.centerZ = previewSpawn.getZ();
            }
            this.selectedStructure = null;
            if (this.currentDimension != StructureType.Dimension.OVERWORLD) {
                switchDimension(StructureType.Dimension.OVERWORLD);
            }
            showNotification("Centered on world spawn");
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) {
            this.centerX = client.player.getX();
            this.centerZ = client.player.getZ();
            StructureType.Dimension playerDim = switch (client.player.level().dimension().identifier().getPath()) {
                case "the_nether" -> StructureType.Dimension.NETHER;
                case "the_end" -> StructureType.Dimension.END;
                default -> StructureType.Dimension.OVERWORLD;
            };
            this.selectedStructure = null;
            if (this.currentDimension != playerDim) {
                switchDimension(playerDim);
            }
            showNotification("Centered on " + client.player.getName().getString());
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (filterDrawerOpen && mouseX <= DRAWER_WIDTH) {
            int maxScroll = computeMaxDrawerScroll();
            drawerScrollY = Math.max(0, Math.min(drawerScrollY - (int) (verticalAmount * 24), maxScroll));
            return true;
        }

        if (verticalAmount != 0) {
            zoomAround(mouseX, mouseY, verticalAmount > 0 ? zoom * 1.25 : zoom / 1.25);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    /** Changes the zoom while keeping the world point under {@code (screenX, screenY)} in place. */
    private void zoomAround(double screenX, double screenY, double targetZoom) {
        double oldZoom = zoom;
        setZoom(targetZoom);
        int halfW = width / 2;
        int halfH = height / 2;
        centerX += (screenX - halfW) * (1.0 / oldZoom - 1.0 / zoom);
        centerZ += (screenY - halfH) * (1.0 / oldZoom - 1.0 / zoom);
    }

    private void setZoom(double targetZoom) {
        this.zoom = net.seedbase.config.SeedConfigManager.setMapZoomMemory(targetZoom);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
