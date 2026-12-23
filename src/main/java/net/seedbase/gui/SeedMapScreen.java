package net.seedbase.gui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.seedbase.client.SeedBaseClient;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.BiomeLocator;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.SeedFinder;
import net.seedbase.core.SeedManager;
import net.seedbase.core.ServerRules;
import net.seedbase.core.SlimeChunkCalculator;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureCalculator.StructureLocation;
import net.seedbase.core.StructureType;
import net.seedbase.gui.map.FeatureSidebar;
import net.seedbase.gui.map.MapButton;
import net.seedbase.gui.map.MapIcon;
import net.seedbase.gui.map.MapMenu;
import net.seedbase.gui.map.MapSettingsScreen;
import net.seedbase.gui.map.MapStyle;
import net.seedbase.gui.scene.MapCamera;
import net.seedbase.gui.scene.MapScene;
import net.seedbase.waypoint.WaypointHudRenderer;
import net.seedbase.waypoint.WaypointManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Full-screen world map. The map fills the whole screen with icon buttons along its edges, coordinates on top and the
 * zoom at the bottom. Loaded chunks show their real blocks over the map drawn from the seed, and zoomed in far enough
 * the view turns into 3D.
 */
public class SeedMapScreen extends Screen {
    private double centerX = 0;
    private double centerZ = 0;
    /** GUI pixels per block. */
    private double zoom = SeedConfigManager.DEFAULT_MAP_ZOOM;
    private double targetZoom = SeedConfigManager.DEFAULT_MAP_ZOOM;
    private double zoomAnchorX;
    private double zoomAnchorY;
    private boolean following = false;
    private long lastFrameNanos;

    /** Camera of the 3D view, or null while the map is flat. */
    private MapCamera camera;
    private double yaw = 0.0;
    private double pitch = MapCamera.STRAIGHT_DOWN;
    private double lookAtY;
    private boolean flying = false;
    private double flyX;
    private double flyY;
    private double flyZ;
    private double flySpeed = 20.0;

    private boolean dragging = false;
    private boolean rotating = false;
    private boolean rightPressed = false;
    private double pressX;
    private double pressY;
    private final Set<Integer> heldKeys = new HashSet<>();

    private StructureType.Dimension currentDimension = StructureType.Dimension.OVERWORLD;
    private boolean showSlimeChunks = true;

    private final EnumSet<StructureType> enabledStructures = EnumSet.noneOf(StructureType.class);
    /** Biomes picked in the feature list (ids without namespace), across all dimensions. */
    private final java.util.LinkedHashSet<String> enabledBiomes = new java.util.LinkedHashSet<>();

    /** Whether the feature list is open. */
    private boolean filterDrawerOpen = false;
    private FeatureSidebar sidebar;
    private final List<MapButton> buttons = new ArrayList<>();
    private MapMenu menu;

    /** Screen to go back to when the map shows a world that does not exist yet, otherwise null. */
    private final Screen previewParent;
    private net.minecraft.core.BlockPos previewSpawn;

    private enum Panel { NONE, GO_TO, CAVE, SEED }

    private Panel panel = Panel.NONE;
    private EditBox seedInputField;
    private EditBox goToField;

    private boolean initialized = false;
    private boolean skipNextContextSync = false;
    /** Frames drawn without controls since an export was asked for, or -1 when none is running. */
    private int exportFrames = -1;
    private String statusNotification = "";
    private long notificationExpireTime = 0;

    /** The 3D view starts when no more than this many blocks fit across the screen. */
    private static final double SPAN_IN_3D = 336.0;
    private static final double SLIME_REACH_IN_3D = 130.0;
    private static final double ZOOM_STEP = 1.2;
    private static final double PAN_SPEED = 420.0;
    private static final double TURN_PER_PIXEL = 0.45;
    private static final double DRAG_THRESHOLD = 3.0;
    private static final double OFF_SCREEN = -1.0e6;
    private static final int UNEXPLORED = 0xFF000000;
    private static final int STRUCTURE_TITLE = 0xFF3A6EA5;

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

    private static final double MIN_ZOOM = SeedConfigManager.MIN_MAP_ZOOM;
    private static final double MAX_ZOOM = SeedConfigManager.MAX_MAP_ZOOM;
    /** Icons still on top of each other at this zoom belong to the same place. */
    private static final double MAX_CLUSTER_ZOOM = 4.0;
    private static final long MICRO_FEATURE_MAX_CHUNKS = 2_500L;
    private static final long DENSE_FEATURE_MAX_CHUNKS = 40_000L;
    private static final long REGIONAL_FEATURE_MAX_CHUNKS = 786_432L;
    /** About 6.3 million chunks: a view roughly 57 km x 28 km, wider than ChunkBase's default seed map view. */
    private static final long WIDE_FEATURE_MAX_CHUNKS = 6_291_456L;
    private static final long SCAN_BANNER_DELAY_MS = 80L;

    private static final AtomicBoolean STRUCTURE_UPDATE_PENDING = new AtomicBoolean(false);
    private static final AtomicBoolean WIDE_UPDATE_PENDING = new AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_WORKER_COUNT = new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile boolean structureComputing = false;
    private static volatile long structureComputeStartMs = 0L;
    /** What a click on the hint line does, or null while there is none. */
    private Runnable hintAction;
    private int hintX;
    private int hintY;
    private int hintWidth;
    private static final int HINT_HEIGHT = 11;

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

    public SeedMapScreen() {
        super(Component.translatable("seedbase.title"));
        this.previewParent = null;
    }

    private SeedMapScreen(Screen previewParent, StructureType.Dimension dimension, double x, double z) {
        super(Component.translatable("seedbase.title"));
        this.previewParent = previewParent;
        this.currentDimension = dimension;
        this.centerX = x;
        this.centerZ = z;
    }

    /** The map of a world that does not exist yet, looking at its spawn. */
    public static SeedMapScreen preview(Screen parent, long seed) {
        net.minecraft.core.BlockPos spawn = SeedFinder.approximateSpawn(seed);
        return preview(parent, seed, StructureType.Dimension.OVERWORLD, spawn.getX(), spawn.getZ());
    }

    /** The map of a world that does not exist yet. Closing it goes back to {@code parent}. */
    public static SeedMapScreen preview(Screen parent, long seed, StructureType.Dimension dimension, double x, double z) {
        SeedManager.getInstance().startPreview(seed);
        SeedMapScreen map = new SeedMapScreen(parent, dimension, x, z);
        map.previewSpawn = SeedFinder.approximateSpawn(seed);
        return map;
    }

    private boolean isPreview() {
        return previewParent != null;
    }

    // ---------------------------------------------------------------- setup

    @Override
    protected void init() {
        activeScreenInstance = this;
        Minecraft client = Minecraft.getInstance();
        if (!initialized) {
            initialized = true;
            zoom = SeedConfigManager.getMapZoom();
            targetZoom = zoom;
            if (client.player != null) {
                centerX = client.player.getX();
                centerZ = client.player.getZ();
                currentDimension = playerDimension(client);
            }
            lookAtY = groundLevel();
            loadPicks();
            enabledBiomes.clear();
            for (String id : SeedConfigManager.getEnabledBiomes()) {
                if (BiomeLocator.byId(id).isPresent()) enabledBiomes.add(id);
            }
            showSlimeChunks = enabledStructures.contains(StructureType.SLIME_CHUNK);
        }
        if (skipNextContextSync || isPreview()) {
            skipNextContextSync = false;
        } else {
            SeedManager.getInstance().updateWorldContext(client);
        }

        if (sidebar == null) sidebar = new FeatureSidebar(font, new Features());
        sidebar.place(width, height, List.of(
                new MapButton(sidebarButtonX(2), height - MapButton.SIZE, MapButton.SIZE, MapIcon.BIOMES,
                        () -> enabledStructures.contains(StructureType.BIOME), () -> state("Biome map", enabledStructures.contains(StructureType.BIOME)),
                        reverse -> toggleStructure(StructureType.BIOME))
        ));
        if (filterDrawerOpen) addWidget(sidebar.filter());
        placeButtons();
        seedInputField = null;
        goToField = null;
        switch (panel) {
            case GO_TO -> initGoToPanel();
            case CAVE -> initCavePanel();
            case SEED -> initSeedPanel(client);
            default -> {
            }
        }
    }

    private static Component named(String name, ServerRules.Feature feature) {
        return Component.literal(ServerRules.allows(feature) ? name : name + " (turned off by this server)");
    }

    private void unlessTurnedOff(ServerRules.Feature feature, Runnable action) {
        if (ServerRules.allows(feature)) {
            action.run();
        } else {
            showNotification("This server has turned off the " + feature.label());
        }
    }

    private int sidebarButtonX(int index) {
        return width - 174 + index * MapButton.SIZE;
    }

    private void placeButtons() {
        buttons.clear();
        SeedConfigManager.MapOptions options = SeedConfigManager.mapOptions();
        buttons.add(new MapButton(0, 0, 30, MapIcon.SETTINGS, () -> true, () -> Component.literal("Open settings"), r -> openSettings()));

        if (!isPreview()) left(6, MapIcon.FOLLOW, () -> following, () -> Component.literal(
                following ? "Camera follows your character" : "Camera is not attached to your character"), r -> toggleFollow());
        left(5, MapIcon.GO_TO, () -> true, () -> Component.literal("Go to specified coordinates"), r -> togglePanel(Panel.GO_TO));
        left(4, MapIcon.CUBE, () -> options.view3d, this::view3dTooltip, r -> {
            if (camera == null && options.view3d && canShow3d()) {
                targetZoom = width / SPAN_IN_3D * 1.4;
                zoomAnchorX = width / 2.0;
                zoomAnchorY = height / 2.0;
            } else {
                options.view3d = !options.view3d;
                SeedConfigManager.save();
            }
        });
        left(3, MapIcon.DIMENSION, () -> true, () -> Component.literal("Toggle dimension (hold Shift to reverse)"), this::cycleDimension);
        left(2, MapIcon.CAVE, () -> options.caveMode && ServerRules.allows(ServerRules.Feature.CAVES), () -> named("Cave Mode", ServerRules.Feature.CAVES),
                r -> unlessTurnedOff(ServerRules.Feature.CAVES, () -> togglePanel(Panel.CAVE)));
        if (!isPreview()) left(1, MapIcon.SEED, () -> ServerRules.allows(ServerRules.Feature.SEED_MAP), () -> named("Seed Options", ServerRules.Feature.SEED_MAP),
                r -> unlessTurnedOff(ServerRules.Feature.SEED_MAP, () -> togglePanel(Panel.SEED)));

        right(9, MapIcon.ZOOM_IN, () -> true, () -> Component.literal("Zoom in (or mouse wheel)"), r -> zoomBy(ZOOM_STEP * ZOOM_STEP));
        right(8, MapIcon.ZOOM_OUT, () -> true, () -> Component.literal("Zoom out (or mouse wheel)"), r -> zoomBy(1.0 / (ZOOM_STEP * ZOOM_STEP)));
        right(7, MapIcon.CONTROLS, () -> true, this::controlsTooltip, r -> {
        });
        right(6, MapIcon.EXPORT, () -> true, () -> Component.literal("Export the map as a PNG file"), r -> startExport());
        right(5, MapIcon.SLIME, () -> showSlimeChunks, () -> state("Slime chunks", showSlimeChunks), r -> toggleStructure(StructureType.SLIME_CHUNK));
        if (!isPreview()) right(4, MapIcon.RADAR, () -> options.entityRadar && ServerRules.allows(ServerRules.Feature.RADAR),
                () -> ServerRules.allows(ServerRules.Feature.RADAR) ? state("Entity radar", options.entityRadar) : named("Entity radar", ServerRules.Feature.RADAR),
                r -> unlessTurnedOff(ServerRules.Feature.RADAR, () -> {
                    options.entityRadar = !options.entityRadar;
                    SeedConfigManager.save();
                }));
        if (!isPreview()) right(3, MapIcon.COMPLETED, () -> CompletedManager.getInstance().isShowCompleted(),
                () -> state("Completed structures", CompletedManager.getInstance().isShowCompleted()),
                r -> CompletedManager.getInstance().toggleShowCompleted());
        right(2, MapIcon.SHOW_STRUCTURES, SeedConfigManager::isStructureLocatorOn, () -> Component.literal(
                SeedConfigManager.isStructureLocatorOn() ? "Structure locator is on" : "Structure locator is off"), r -> toggleLocator());
        right(1, MapIcon.STRUCTURES, () -> true,
                () -> Component.literal(filterDrawerOpen ? "Close structure list" : "Open structure list"), r -> {
                    filterDrawerOpen = !filterDrawerOpen;
                    rebuildWidgets();
                });
    }

    private void left(int fromBottom, MapIcon icon, java.util.function.BooleanSupplier on, Supplier<Component> tooltip, MapButton.Action action) {
        buttons.add(new MapButton(0, height - fromBottom * MapButton.SIZE, MapButton.SIZE, icon, on, tooltip, action));
    }

    private void right(int fromBottom, MapIcon icon, java.util.function.BooleanSupplier on, Supplier<Component> tooltip, MapButton.Action action) {
        buttons.add(new MapButton(width - MapButton.SIZE, height - fromBottom * MapButton.SIZE, MapButton.SIZE, icon, on, tooltip, action));
    }

    private static Component state(String feature, boolean on) {
        return Component.literal(feature + (feature.endsWith("s") ? " are " : " is ") + (on ? "displayed" : "hidden"));
    }

    private static MutableComponent key(String name) {
        return Component.literal(name).withColor(0x00AA00);
    }

    private static String keyName(KeyMapping mapping) {
        return mapping == null ? "" : mapping.getTranslatedKeyMessage().getString();
    }

    private Component view3dTooltip() {
        if (!SeedConfigManager.mapOptions().view3d) return Component.literal("3D view is off");
        if (camera != null) return Component.literal("3D view is on");
        return Component.literal(canShow3d() ? "Zoom in to see the map in 3D, or click to go there" : "The 3D view needs a seed or loaded chunks");
    }

    private Component controlsTooltip() {
        return Component.literal("Controls\n\n")
                .append("Click and drag to scroll the map.\n")
                .append("Scroll the mouse wheel to zoom in and out.\n")
                .append("Right-click the map or a structure for options.\n")
                .append(key("W A S D")).append(" to scroll, ").append(key("C")).append(" to center on yourself.\n\n")
                .append("In 3D, hold right-click and drag to turn and tilt.\n")
                .append(key("N")).append(" to face north again.\n")
                .append(key("F")).append(" to fly.\n\n")
                .append(key(keyName(SeedBaseClient.openMapKey))).append(" opens this map, ")
                .append(key(keyName(SeedBaseClient.toggleMinimapKey))).append(" toggles the minimap.");
    }

    // ---------------------------------------------------------------- panels

    private void togglePanel(Panel wanted) {
        panel = panel == wanted ? Panel.NONE : wanted;
        rebuildWidgets();
        if (panel == Panel.GO_TO) setFocused(goToField);
    }

    private void initGoToPanel() {
        goToField = new EditBox(font, 20, height - 5 * MapButton.SIZE, 75, 20, Component.literal("Coordinates"));
        goToField.setMaxLength(32);
        addRenderableWidget(goToField);
    }

    private void goToEntered() {
        String[] parts = goToField.getValue().trim().split("[\\s,;]+");
        try {
            int x = Integer.parseInt(parts[0]);
            int z = Integer.parseInt(parts[parts.length - 1]);
            if (parts.length < 2) throw new NumberFormatException();
            following = false;
            flying = false;
            centerX = x + 0.5;
            centerZ = z + 0.5;
            togglePanel(Panel.GO_TO);
        } catch (NumberFormatException notCoordinates) {
            showNotification("Enter X and Z, for example: 120 -450");
        }
    }

    private void initCavePanel() {
        SeedConfigManager.MapOptions options = SeedConfigManager.mapOptions();
        int y = height - 2 * MapButton.SIZE;
        addRenderableWidget(Button.builder(caveLabel(options.caveMode), button -> {
            options.caveMode = !options.caveMode;
            SeedConfigManager.save();
            button.setMessage(caveLabel(options.caveMode));
        }).bounds(20, y - 22, 150, 20).build());
        addRenderableWidget(new CaveTopSlider(20, y, 150, 20));
    }

    private static Component caveLabel(boolean on) {
        return Component.literal("Cave Mode Type: " + (on ? "Layered" : "Off"));
    }

    /** Height the cave layer and the 3D view are cut off at; all the way to the left it is chosen automatically. */
    private final class CaveTopSlider extends AbstractSliderButton {
        CaveTopSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), 0.0);
            Integer top = SeedConfigManager.mapOptions().caveTopY;
            value = top == null ? 0.0 : (double) (top - lowest() + 1) / (highest() - lowest() + 1);
            updateMessage();
        }

        private int lowest() {
            return currentDimension == StructureType.Dimension.OVERWORLD ? -63 : 1;
        }

        private int highest() {
            return switch (currentDimension) {
                case OVERWORLD -> 200;
                case NETHER -> 127;
                case END -> 160;
            };
        }

        private Integer chosen() {
            int step = (int) Math.round(value * (highest() - lowest() + 1));
            return step == 0 ? null : lowest() + step - 1;
        }

        @Override
        protected void updateMessage() {
            Integer top = chosen();
            setMessage(Component.literal("Cave Mode Top Y: " + (top == null ? "auto" : top)));
        }

        @Override
        protected void applyValue() {
            SeedConfigManager.mapOptions().caveTopY = chosen();
        }

        @Override
        public void onRelease(MouseButtonEvent event) {
            super.onRelease(event);
            SeedConfigManager.save();
        }
    }

    private void initSeedPanel(Minecraft client) {
        int middle = width / 2;
        boolean singleplayer = client.getSingleplayerServer() != null;
        long seed = SeedManager.getInstance().getActiveSeed();

        Button read = Button.builder(Component.literal(singleplayer ? "Read Seed From World" : "Enter The Server's Seed"), b -> readWorldSeed(client))
                .bounds(middle - 90, 24, 180, 20).build();
        read.active = singleplayer;
        addRenderableWidget(read);

        seedInputField = new EditBox(font, middle - 100, 62, 200, 20, Component.literal("Seed"));
        seedInputField.setMaxLength(32);
        seedInputField.setHint(Component.literal("Seed...").withColor(0x555555));
        seedInputField.setValue(seed == 0L ? "" : String.valueOf(seed));
        addRenderableWidget(seedInputField);

        Button clear = Button.builder(Component.literal("Clear"), b -> {
            SeedManager.getInstance().clearActiveSeed();
            seedChanged("Seed cleared");
        }).bounds(middle - 168, 62, 60, 20).build();
        clear.active = SeedManager.getInstance().hasActiveSeed();
        addRenderableWidget(clear);
        Button copy = Button.builder(Component.literal("Copy"), b -> {
            client.keyboardHandler.setClipboard(String.valueOf(seed));
            showNotification("Seed copied: " + seed);
        }).bounds(middle + 109, 62, 60, 20).build();
        copy.active = seed != 0L;
        addRenderableWidget(copy);
        addRenderableWidget(Button.builder(Component.literal("Scanned"), b -> client.setScreenAndShow(new ScannedSeedsScreen(this)))
                .bounds(middle + 109, 84, 60, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Confirm"), b -> confirmSeed())
                .bounds(middle - 50, 88, 100, 20).build());
    }

    private void readWorldSeed(Minecraft client) {
        int result = SeedManager.getInstance().scanSingleplayerSeedWithResult(client);
        if (result < 0) {
            showNotification("Could not read singleplayer seed");
            return;
        }
        seedChanged("Seed applied: " + SeedManager.getInstance().getActiveSeed() + (result > 0 ? " (Completed reset)" : ""));
    }

    private void confirmSeed() {
        String text = seedInputField.getValue().trim();
        if (text.isEmpty()) return;
        long seed;
        try {
            seed = Long.parseLong(text);
        } catch (NumberFormatException words) {
            seed = text.hashCode();
        }
        if (seed == 0L) {
            // 0 means "no seed" throughout SeedBase, so it can never be applied or saved (#47).
            long current = SeedManager.getInstance().getActiveSeed();
            seedInputField.setValue(current == 0L ? "" : String.valueOf(current));
            showNotification("Seed 0 is not supported");
            return;
        }
        boolean reset = SeedManager.getInstance().switchActiveSeed(seed, true);
        panel = Panel.NONE;
        seedChanged("Seed saved: " + seed + (reset ? " (Completed reset)" : ""));
    }

    private void seedChanged(String message) {
        showNotification(message);
        skipNextContextSync = true;
        invalidateCache();
        rebuildWidgets();
    }

    private void openSettings() {
        skipNextContextSync = true;
        minecraft.setScreenAndShow(new MapSettingsScreen(this, this::drawMap));
    }

    /** Structures of every dimension and the biomes of the one shown, as sets of the feature list. */
    private final class Features implements FeatureSidebar.Content {
        private final StructureType.Category[] categories = StructureType.Category.values();

        @Override
        public List<String> sets() {
            List<String> names = new ArrayList<>();
            for (StructureType.Category category : categories) names.add(category.getTitle());
            names.add("Biomes: " + currentDimension.getDisplayName());
            return names;
        }

        @Override
        public List<FeatureSidebar.Entry> entries(int set) {
            List<FeatureSidebar.Entry> entries = new ArrayList<>();
            if (set < categories.length) {
                for (StructureType type : StructureType.values()) {
                    if (type.getCategory() != categories[set]) continue;
                    boolean shown = enabledStructures.contains(type) && (type.isMapLayer() || SeedConfigManager.isStructureLocatorOn());
                    entries.add(new FeatureSidebar.Entry(
                            type.isSlowToFind() ? type.getDisplayName() + " (slow)" : type.getDisplayName(), type.getIconTexture(), shown,
                            () -> pickStructure(type, !shown)
                    ));
                }
            } else {
                for (BiomeLocator.BiomeEntry biome : BiomeLocator.biomes(currentDimension)) {
                    entries.add(new FeatureSidebar.Entry(biome.displayName(), biome.icon(), enabledBiomes.contains(biome.id()), () -> {
                        if (!enabledBiomes.remove(biome.id())) enabledBiomes.add(biome.id());
                        saveFeatures();
                        if (enabledBiomes.contains(biome.id())) turnLocatorOn();
                    }));
                }
            }
            return entries;
        }

        @Override
        public void switchAll(int set, boolean on) {
            if (set < categories.length) {
                for (StructureType type : StructureType.values()) {
                    if (type.getCategory() != categories[set]) continue;
                    SeedConfigManager.mapOptions().startedDimensions.add(type.getDimension());
                    if (on) {
                        if (!type.isSlowToFind()) enabledStructures.add(type);
                    } else {
                        enabledStructures.remove(type);
                    }
                }
                showSlimeChunks = enabledStructures.contains(StructureType.SLIME_CHUNK);
                invalidateStructureCache();
            } else {
                for (BiomeLocator.BiomeEntry biome : BiomeLocator.biomes(currentDimension)) {
                    if (on) {
                        enabledBiomes.add(biome.id());
                    } else {
                        enabledBiomes.remove(biome.id());
                    }
                }
            }
            saveFeatures();
            if (on) turnLocatorOn();
        }
    }

    /** Picks or drops one entry of the list. Picking something while the locator is off turns it on for just that. */
    private void pickStructure(StructureType type, boolean on) {
        if (on && !type.isMapLayer() && !SeedConfigManager.isStructureLocatorOn()) {
            enabledStructures.removeIf(other -> !other.isMapLayer());
        }
        if (enabledStructures.contains(type) != on) toggleStructure(type);
        if (on && !type.isMapLayer()) turnLocatorOn();
    }

    /** Reads the picked structures, after giving the dimension shown its main ones if it was never looked at before. */
    private void loadPicks() {
        SeedConfigManager.startDimension(currentDimension);
        enabledStructures.clear();
        enabledStructures.addAll(SeedConfigManager.getEnabledStructures());
    }

    private void turnLocatorOn() {
        if (!SeedConfigManager.isStructureLocatorOn()) toggleLocator();
    }

    private void toggleLocator() {
        SeedConfigManager.setStructureLocatorOn(!SeedConfigManager.isStructureLocatorOn());
        loadPicks();
        stopSearch();
        invalidateStructureCache();
    }

    /** Drops the running structure search; the next frame asks again for what is needed then. */
    private void stopSearch() {
        targetStructureQuery = null;
        lastComputedSeed = Long.MIN_VALUE;
    }

    private void toggleStructure(StructureType type) {
        if (!enabledStructures.remove(type)) enabledStructures.add(type);
        // Whoever changes the picks of a dimension has made their choice there.
        if (!type.isMapLayer()) SeedConfigManager.mapOptions().startedDimensions.add(type.getDimension());
        if (type == StructureType.SLIME_CHUNK) showSlimeChunks = enabledStructures.contains(type);
        invalidateStructureCache();
        saveFeatures();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void removed() {
        super.removed();
        if (activeScreenInstance == this) {
            activeScreenInstance = null;
        }
        stopSearch();
        biomePinsWantedKey = null;
        heldKeys.clear();
        SeedConfigManager.persistMapZoom(targetZoom);
    }

    @Override
    public void onClose() {
        if (isPreview()) {
            SeedManager.getInstance().endPreview();
            minecraft.setScreenAndShow(previewParent);
        } else {
            super.onClose();
        }
    }

    public static void clearSessionCache() {
        sessionCachedSeed = Long.MIN_VALUE;
        SESSION_VIEWPORTS.clear();
        targetStructureQuery = null;
    }

    private void cycleDimension(boolean reverse) {
        StructureType.Dimension[] all = StructureType.Dimension.values();
        switchDimension(all[Math.floorMod(currentDimension.ordinal() + (reverse ? -1 : 1), all.length)]);
    }

    private void switchDimension(StructureType.Dimension targetDimension) {
        if (this.currentDimension == targetDimension) {
            return;
        }
        // The Nether is eight times smaller, so the map stays over the same place.
        if (targetDimension == StructureType.Dimension.NETHER && currentDimension == StructureType.Dimension.OVERWORLD) {
            centerX /= 8.0;
            centerZ /= 8.0;
        } else if (targetDimension == StructureType.Dimension.OVERWORLD && currentDimension == StructureType.Dimension.NETHER) {
            centerX *= 8.0;
            centerZ *= 8.0;
        }
        this.currentDimension = targetDimension;
        loadPicks();
        this.following = false;
        this.flying = false;
        this.lookAtY = groundLevel();
        this.lastComputedSeed = Long.MIN_VALUE;
        long seed = SeedManager.getInstance().getActiveSeed();
        ViewportSnapshot snap = getSessionViewport(seed, targetDimension);
        this.cachedStructures = snap != null ? snap.structures() : Collections.emptyList();
        if (panel == Panel.CAVE) rebuildWidgets();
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
        clearSessionCache();
        invalidateStructureCache();
        BiomeMapProvider.getInstance().invalidate();
        net.seedbase.core.WorldTerrainProvider.getInstance().clearCache();
        BiomeTileManager.getInstance().invalidate();
        MapScene.getInstance().release();
    }

    private void invalidateStructureCache() {
        SESSION_VIEWPORTS.clear();
        lastComputedSeed = Long.MIN_VALUE;
        cachedStructures = Collections.emptyList();
    }

    void prepareForReturnFromSubScreen(boolean cacheModified, boolean activeSeedCacheDeleted) {
        this.skipNextContextSync = true;
        if (cacheModified && activeSeedCacheDeleted) {
            clearSessionCache();
            invalidateStructureCache();
            showNotification("Active seed disk cache removed");
        }
    }

    private void saveFeatures() {
        SeedConfigManager.saveEnabledStructures(enabledStructures);
        SeedConfigManager.saveEnabledBiomes(enabledBiomes);
    }

    // ---------------------------------------------------------------- view

    /** The level the client is in, when the map shows that dimension. */
    private ClientLevel shownLevel() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null && client.player != null && playerDimension(client) == currentDimension ? client.level : null;
    }

    private static ResourceKey<Level> levelKey(StructureType.Dimension dimension) {
        return switch (dimension) {
            case NETHER -> Level.NETHER;
            case END -> Level.END;
            default -> Level.OVERWORLD;
        };
    }

    /** Height the flat map stands for in 3D. */
    private int groundLevel() {
        return switch (currentDimension) {
            case NETHER -> 40;
            case END -> 60;
            default -> 63;
        };
    }

    private boolean canShow3d() {
        if (!ServerRules.allowsCaves(true) && currentDimension == StructureType.Dimension.NETHER) return false;
        return !MapScene.getInstance().isBroken() && (SeedManager.getInstance().getActiveSeed() != 0L || shownLevel() != null);
    }

    /** Whether the player is in a cave, or somewhere with a ceiling, in the dimension shown. */
    private boolean inCave(ClientLevel level) {
        return level != null && SurfaceMapManager.getInstance().track(level, minecraft.player, 1.0f);
    }

    private int cutOffHeight(boolean cave) {
        SeedConfigManager.MapOptions options = SeedConfigManager.mapOptions();
        Integer fixedTop = fixedCaveTop(currentDimension);
        if (fixedTop != null) return fixedTop;
        if (cave && options.caveMode) return minecraft.player.getBlockY() + SurfaceMapManager.CAVE_ABOVE;
        return currentDimension == StructureType.Dimension.NETHER ? 90 : MapScene.NO_CUT_OFF;
    }

    /**
     * The cave height the player fixed, or null while there is none. One that lies below a dimension does not count
     * there: a height for Overworld caves such as -16 would hide all of the Nether and The End, which start at 0.
     */
    static Integer fixedCaveTop(StructureType.Dimension dimension) {
        SeedConfigManager.MapOptions options = SeedConfigManager.mapOptions();
        int bottom = dimension == StructureType.Dimension.OVERWORLD ? -64 : 0;
        boolean allowed = ServerRules.allowsCaves(dimension == StructureType.Dimension.NETHER);
        return allowed && options.caveMode && options.caveTopY != null && options.caveTopY > bottom ? options.caveTopY : null;
    }

    /** Moves the view by the time since the last frame: zoom easing, held keys, following and the 3D camera. */
    private void updateView() {
        long now = System.nanoTime();
        double seconds = lastFrameNanos == 0L ? 0.0 : Math.min(0.1, (now - lastFrameNanos) / 1.0e9);
        lastFrameNanos = now;

        if (flying) {
            fly(seconds);
            return;
        }
        if (zoom != targetZoom) {
            double[] before = groundUnder(zoomAnchorX, zoomAnchorY);
            double next = zoom * Math.pow(targetZoom / zoom, 1.0 - Math.exp(-seconds * 16.0));
            zoom = Math.abs(next / targetZoom - 1.0) < 0.002 ? targetZoom : next;
            SeedConfigManager.setMapZoomMemory(zoom);
            updateCamera(0.0);
            double[] after = groundUnder(zoomAnchorX, zoomAnchorY);
            if (!following) {
                centerX += before[0] - after[0];
                centerZ += before[1] - after[1];
            }
        }
        pan(seconds);
        Minecraft client = Minecraft.getInstance();
        if (following && client.player != null) {
            Vec3 at = client.player.getPosition(client.getDeltaTracker().getGameTimeDeltaPartialTick(true));
            centerX = at.x;
            centerZ = at.z;
        }
        updateCamera(seconds);
    }

    private void updateCamera(double seconds) {
        boolean wanted = SeedConfigManager.mapOptions().view3d && width / zoom <= SPAN_IN_3D && canShow3d();
        if (!wanted) {
            // Turn back to the flat view before leaving 3D, so nothing jumps.
            double ease = 1.0 - Math.exp(-seconds * 12.0);
            yaw += (Math.round(yaw / 360.0) * 360.0 - yaw) * ease;
            pitch += (MapCamera.STRAIGHT_DOWN - pitch) * ease;
            lookAtY += (groundLevel() - lookAtY) * ease;
            boolean settled = camera == null || Math.abs(yaw - Math.round(yaw / 360.0) * 360.0) < 0.5 && MapCamera.STRAIGHT_DOWN - pitch < 0.5;
            if (settled || !SeedConfigManager.mapOptions().view3d) {
                yaw = 0.0;
                pitch = MapCamera.STRAIGHT_DOWN;
                lookAtY = groundLevel();
                camera = null;
                return;
            }
        } else {
            // Closer up the camera aims at the terrain itself, so it never ends up inside a mountain.
            double closeness = Math.clamp((SPAN_IN_3D - width / zoom) / (SPAN_IN_3D * 0.5), 0.0, 1.0);
            double terrain = groundLevel() + (terrainAround(centerX, centerZ) - groundLevel()) * closeness;
            lookAtY += (terrain - lookAtY) * (1.0 - Math.exp(-seconds * 5.0));
        }
        camera = new MapCamera(centerX, lookAtY, centerZ, groundLevel(), zoom, yaw, pitch, viewWidth(), viewHeight());
    }

    private double terrainAround(double x, double z) {
        double sum = 0.0;
        int count = 0;
        for (int dz = -8; dz <= 8; dz += 8) {
            for (int dx = -8; dx <= 8; dx += 8) {
                Integer surface = MapScene.getInstance().surfaceY((int) Math.floor(x) + dx, (int) Math.floor(z) + dz);
                if (surface == null || surface < -60) continue;
                sum += surface;
                count++;
            }
        }
        return count == 0 ? groundLevel() : sum / count;
    }

    private int held(int first, int second) {
        return heldKeys.contains(first) || heldKeys.contains(second) ? 1 : 0;
    }

    private void pan(double seconds) {
        double right = held(InputConstants.KEY_D, InputConstants.KEY_RIGHT) - held(InputConstants.KEY_A, InputConstants.KEY_LEFT);
        double up = held(InputConstants.KEY_W, InputConstants.KEY_UP) - held(InputConstants.KEY_S, InputConstants.KEY_DOWN);
        if (right == 0.0 && up == 0.0) return;
        following = false;
        double blocks = PAN_SPEED * seconds / zoom;
        double sin = Math.sin(Math.toRadians(yaw));
        double cos = Math.cos(Math.toRadians(yaw));
        centerX += (right * cos + up * sin) * blocks;
        centerZ += (right * sin - up * cos) * blocks;
    }

    private void startFlying() {
        flying = true;
        following = false;
        flyX = camera.eyeX();
        flyY = camera.eyeY();
        flyZ = camera.eyeZ();
        pitch = Math.min(pitch, 40.0);
        dragging = false;
        rotating = false;
    }

    private void stopFlying() {
        flying = false;
        double ahead = Math.max(0.0, flyY - groundLevel()) / Math.tan(Math.toRadians(Math.max(20.0, pitch)));
        centerX = flyX + Math.sin(Math.toRadians(yaw)) * ahead;
        centerZ = flyZ - Math.cos(Math.toRadians(yaw)) * ahead;
        pitch = Math.max(pitch, 45.0);
        lookAtY = terrainAround(centerX, centerZ);
        zoom = Math.max(zoom, width / SPAN_IN_3D * 1.2);
        targetZoom = zoom;
    }

    private void fly(double seconds) {
        double right = held(InputConstants.KEY_D, InputConstants.KEY_RIGHT) - held(InputConstants.KEY_A, InputConstants.KEY_LEFT);
        double ahead = held(InputConstants.KEY_W, InputConstants.KEY_UP) - held(InputConstants.KEY_S, InputConstants.KEY_DOWN);
        double up = held(InputConstants.KEY_SPACE, InputConstants.KEY_SPACE) - held(InputConstants.KEY_LSHIFT, InputConstants.KEY_RSHIFT);
        double step = flySpeed * seconds;
        double sin = Math.sin(Math.toRadians(yaw));
        double cos = Math.cos(Math.toRadians(yaw));
        flyX += (right * cos + ahead * sin) * step;
        flyZ += (right * sin - ahead * cos) * step;
        flyY = Math.clamp(flyY + up * step, -60.0, 400.0);
        centerX = flyX;
        centerZ = flyZ;
        camera = MapCamera.at(flyX, flyY, flyZ, groundLevel(), yaw, pitch, viewWidth(), viewHeight());
    }

    /** The window in GUI pixels. Unlike {@link #width} it is not rounded up when the window does not divide evenly. */
    private double viewWidth() {
        return (double) minecraft.getWindow().getWidth() / minecraft.getWindow().getGuiScale();
    }

    private double viewHeight() {
        return (double) minecraft.getWindow().getHeight() / minecraft.getWindow().getGuiScale();
    }

    /** Center of the flat map, on a whole screen pixel so blocks keep sharp edges. */
    private double middleX() {
        return minecraft == null ? width / 2 : (double) Math.round(minecraft.getWindow().getWidth() / 2.0) / minecraft.getWindow().getGuiScale();
    }

    private double middleY() {
        return minecraft == null ? height / 2 : (double) Math.round(minecraft.getWindow().getHeight() / 2.0) / minecraft.getWindow().getGuiScale();
    }

    /** Screen position of a block. Far outside the screen when it is behind the 3D camera. */
    private double[] project(double x, double z) {
        if (camera == null) {
            return new double[]{middleX() + (x - centerX) * zoom, middleY() + (z - centerZ) * zoom};
        }
        Integer surface = MapScene.getInstance().surfaceY((int) Math.floor(x), (int) Math.floor(z));
        double[] at = camera.toScreen(x + 0.5, surface == null ? groundLevel() : surface, z + 0.5);
        return at == null ? new double[]{OFF_SCREEN, OFF_SCREEN} : at;
    }

    /** World X and Z under a screen position, on the plane the camera turns around. */
    private double[] groundUnder(double screenX, double screenY) {
        if (camera == null) {
            return new double[]{centerX + (screenX - middleX()) / zoom, centerZ + (screenY - middleY()) / zoom};
        }
        return camera.toGround(screenX, screenY, lookAtY);
    }

    /** The block under a screen position; in 3D the first one the line of sight meets. */
    private double[] blockUnder(double screenX, double screenY) {
        if (camera == null) return groundUnder(screenX, screenY);
        for (int y = 200; y >= groundLevel(); y--) {
            if (y >= camera.eyeY()) continue;
            double[] at = camera.toGround(screenX, screenY, y);
            Integer surface = MapScene.getInstance().surfaceY((int) Math.floor(at[0]), (int) Math.floor(at[1]));
            if (surface != null && surface >= y) return at;
        }
        return camera.toGround(screenX, screenY, groundLevel());
    }

    /** Area in blocks the screen shows: min X, min Z, max X, max Z. */
    private double[] viewBounds() {
        if (camera != null) {
            double[] box = camera.groundBounds();
            double reach = SPAN_IN_3D * 1.5;
            return new double[]{
                    Math.max(box[0], centerX - reach), Math.max(box[1], centerZ - reach),
                    Math.min(box[2], centerX + reach), Math.min(box[3], centerZ + reach)
            };
        }
        double halfX = width / 2 / zoom;
        double halfZ = height / 2 / zoom;
        return new double[]{centerX - halfX, centerZ - halfZ, centerX + halfX, centerZ + halfZ};
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void extractBackground(GuiGraphicsExtractor context) {
        // The map covers the whole screen.
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        int mouseX = context.mouseX();
        int mouseY = context.mouseY();
        long seed = SeedManager.getInstance().getActiveSeed();
        updateView();
        drawMap(context);

        boolean exporting = exportFrames >= 0;
        boolean overMap = !exporting && !overControls(mouseX, mouseY);
        if (camera == null && overMap) drawChunkHighlight(context, mouseX, mouseY);
        updateBiomePins(seed);
        MapMarker hovered = null;
        if (SeedConfigManager.isStructureLocatorOn()) {
            hovered = renderStructures(context, overMap ? mouseX : -100, overMap ? mouseY : -100, seed);
        } else {
            visibleMarkers = withTrackedFallback(Collections.emptyList());
            drawMarkers(context, null);
        }
        drawEntities(context);
        drawPlayer(context);
        drawSpawn(context);
        if (exporting) {
            exportFrames++;
            return;
        }

        if (hovered != null) drawMarkerName(context, hovered);
        drawReadouts(context, mouseX, mouseY, seed);
        drawCompass(context);
        MapButton hoveredButton = menu == null ? buttonAt(mouseX, mouseY) : null;
        for (MapButton button : buttons) button.draw(context, button == hoveredButton);
        if (filterDrawerOpen) sidebar.draw(context, mouseX, mouseY);
        super.extractRenderState(context);
        if (panel == Panel.GO_TO && hoveredButton == null) {
            MapStyle.tooltip(context, font, Component.literal("Enter space-separated X and Z coordinates and press ENTER"), 9, height - 5 * MapButton.SIZE + 9);
        }
        if (hoveredButton != null) {
            int widest = hoveredButton.icon() == MapIcon.CONTROLS ? 280 : 200;
            MapStyle.tooltip(context, font, hoveredButton.tooltip().get(), mouseX, mouseY, widest);
        }
        if (menu != null) menu.draw(context, font, mouseX, mouseY);
        renderNotification(context);
    }

    private void drawMap(GuiGraphicsExtractor context) {
        context.fill(0, 0, width, height, UNEXPLORED);
        long seed = SeedManager.getInstance().getActiveSeed();
        SeedConfigManager.MapOptions options = SeedConfigManager.mapOptions();
        boolean biomes = seed != 0L && enabledStructures.contains(StructureType.BIOME);
        ClientLevel level = shownLevel();
        boolean cave = inCave(level);
        SurfaceMapManager blocks = SurfaceMapManager.getInstance();
        if (level != null && options.realBlocks) {
            Integer fixedTop = fixedCaveTop(currentDimension);
            boolean ceiling = level.dimensionType().hasCeiling();
            boolean showCave = ServerRules.allowsCaves(ceiling) && (options.caveMode && cave || fixedTop != null || ceiling);
            blocks.showCaves(showCave, fixedTop);
            int reach = minecraft.options.getEffectiveRenderDistance() * 16 + 16;
            blocks.scan(minecraft.player.getBlockX(), minecraft.player.getBlockZ(), reach);
        }

        if (camera != null) {
            GpuTextureView view = MapScene.getInstance().render(
                    camera, seed, currentDimension, level, cutOffHeight(cave), (minX, minZ, maxX, maxZ, pixels, out) -> {
                        double physical = pixels * minecraft.getWindow().getGuiScale();
                        if (biomes) BiomeTileManager.getInstance().collectTiles(seed, currentDimension, minX, minZ, maxX, maxZ, physical * 0.4, out);
                        if (options.realBlocks) blocks.collectTiles(levelKey(currentDimension), minX, minZ, maxX, maxZ, out);
                    }
            );
            if (view == null) {
                camera = null;
                drawFlatMap(context, seed, biomes, options.realBlocks);
                return;
            }
            float pixel = 1.0f / minecraft.getWindow().getGuiScale();
            context.pose().pushMatrix();
            context.pose().scale(pixel, pixel);
            context.blit(view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST),
                    0, 0, minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight(), 0.0f, 1.0f, 1.0f, 0.0f);
            context.pose().popMatrix();
        } else {
            drawFlatMap(context, seed, biomes, options.realBlocks);
        }
        if (currentDimension == StructureType.Dimension.OVERWORLD && showSlimeChunks && seed != 0L) {
            renderSlimeChunks(context, seed);
        }
    }

    private void drawFlatMap(GuiGraphicsExtractor context, long seed, boolean biomes, boolean realBlocks) {
        double physical = zoom * minecraft.getWindow().getGuiScale();
        FilterMode filter = physical >= 1.0 ? FilterMode.NEAREST : FilterMode.LINEAR;
        int originX = (int) Math.floor(centerX);
        int originZ = (int) Math.floor(centerZ);
        int radiusX = (int) Math.ceil(width / 2.0 / zoom) + 2;
        int radiusZ = (int) Math.ceil(height / 2.0 / zoom) + 2;
        context.pose().pushMatrix();
        context.pose().translate((float) middleX(), (float) middleY());
        context.pose().scale((float) zoom, (float) zoom);
        context.pose().translate((float) (originX - centerX), (float) (originZ - centerZ));
        if (biomes) {
            BiomeTileManager.getInstance().renderArea(context, seed, currentDimension, originX, originZ, radiusX, radiusZ, physical, filter);
        }
        if (realBlocks) {
            SurfaceMapManager.getInstance().renderExplored(context, levelKey(currentDimension), originX, originZ, radiusX, radiusZ, filter);
        }
        context.pose().popMatrix();
    }

    private void renderSlimeChunks(GuiGraphicsExtractor context, long seed) {
        double[] box = viewBounds();
        int minChunkX = (int) Math.floor(box[0] / 16.0);
        int minChunkZ = (int) Math.floor(box[1] / 16.0);
        int maxChunkX = (int) Math.ceil(box[2] / 16.0);
        int maxChunkZ = (int) Math.ceil(box[3] / 16.0);
        if ((long) (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1) > 32768L) return;

        boolean showBorder = 16.0 * zoom >= 6.0;
        for (int cx = minChunkX; cx <= maxChunkX; cx++) {
            for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
                if (!SlimeChunkCalculator.isSlimeChunk(seed, cx, cz)) continue;
                if (camera != null) {
                    if (Math.hypot(cx * 16 + 8 - centerX, cz * 16 + 8 - centerZ) > SLIME_REACH_IN_3D) continue;
                    double[] at = project(cx * 16 + 8, cz * 16 + 8);
                    StructureIconRenderer.renderIcon(context, StructureType.SLIME_CHUNK, (int) at[0] - 5, (int) at[1] - 5, 10, 10, false);
                    continue;
                }
                int x1 = (int) Math.round(middleX() + (cx * 16 - centerX) * zoom);
                int y1 = (int) Math.round(middleY() + (cz * 16 - centerZ) * zoom);
                int x2 = (int) Math.round(middleX() + ((cx + 1) * 16 - centerX) * zoom);
                int y2 = (int) Math.round(middleY() + ((cz + 1) * 16 - centerZ) * zoom);
                context.fill(x1, y1, x2, y2, 0x4800FF66);
                if (showBorder && x2 - x1 >= 3 && y2 - y1 >= 3) {
                    context.fill(x1, y1, x2, y1 + 1, 0x992ECC71);
                    context.fill(x1, y2 - 1, x2, y2, 0x992ECC71);
                    context.fill(x1, y1, x1 + 1, y2, 0x992ECC71);
                    context.fill(x2 - 1, y1, x2, y2, 0x992ECC71);
                }
            }
        }
    }

    /** Lightens the chunk under the mouse. */
    private void drawChunkHighlight(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        if (16.0 * zoom < 4.0) return;
        double[] at = groundUnder(mouseX, mouseY);
        int cx = (int) Math.floor(at[0]) >> 4;
        int cz = (int) Math.floor(at[1]) >> 4;
        int x1 = (int) Math.round(middleX() + (cx * 16 - centerX) * zoom);
        int y1 = (int) Math.round(middleY() + (cz * 16 - centerZ) * zoom);
        int x2 = (int) Math.round(middleX() + (cx * 16 + 16 - centerX) * zoom);
        int y2 = (int) Math.round(middleY() + (cz * 16 + 16 - centerZ) * zoom);
        MapStyle.frame(context, x1 - 1, y1 - 1, x2 - x1 + 2, y2 - y1 + 2, 0x28FFFFFF, 0x33000000);
    }

    private void drawEntities(GuiGraphicsExtractor context) {
        Minecraft client = Minecraft.getInstance();
        ClientLevel level = shownLevel();
        if (level == null || !SeedConfigManager.mapOptions().entityRadar) return;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        for (EntityRadar.Dot dot : EntityRadar.scan(level, client.player, partial)) {
            double[] at = camera == null ? project(dot.x(), dot.z()) : camera.toScreen(dot.x(), dot.y() + 0.5, dot.z());
            if (at == null || at[0] < -10 || at[1] < -10 || at[0] > width + 10 || at[1] > height + 10) continue;
            drawPixelSized(context, at, () -> EntityRadar.draw(context, dot.color()));
        }
    }

    /** Runs a drawing whose units are screen pixels, moved to a whole pixel. */
    private void drawPixelSized(GuiGraphicsExtractor context, double[] at, Runnable drawing) {
        float scale = (float) minecraft.getWindow().getGuiScale();
        drawPixelSized(context, Math.round(at[0] * scale) / scale, Math.round(at[1] * scale) / scale, scale, drawing);
    }

    private static void drawPixelSized(GuiGraphicsExtractor context, float x, float y, float scale, Runnable drawing) {
        float size = Math.max(1.0f, Math.round(scale / 4.0f)) / scale;
        context.pose().pushMatrix();
        context.pose().translate(x, y);
        context.pose().scale(size, size);
        drawing.run();
        context.pose().popMatrix();
    }

    private void drawPlayer(GuiGraphicsExtractor context) {
        Minecraft client = Minecraft.getInstance();
        if (shownLevel() == null) return;
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 player = client.player.getPosition(partial);
        double[] at = camera == null ? project(player.x, player.z) : camera.toScreen(player.x, player.y + 1.0, player.z);
        if (at == null || at[0] < -20 || at[1] < -20 || at[0] > width + 20 || at[1] > height + 20) return;
        // The map has north up, where the player's yaw is 180.
        double turn = client.player.getViewYRot(partial) + 180.0 - yaw;
        float scale = (float) minecraft.getWindow().getGuiScale();
        // The arrow has smooth edges, so it can move by less than a pixel, like the map under it does while zooming.
        drawPixelSized(context, (float) at[0], (float) at[1], scale, () -> PlayerArrow.draw(context, turn));
    }

    /** The world spawn of a preview, where a new player will appear. */
    private void drawSpawn(GuiGraphicsExtractor context) {
        if (!isPreview() || currentDimension != StructureType.Dimension.OVERWORLD) return;
        double[] at = project(previewSpawn.getX(), previewSpawn.getZ());
        int x = (int) Math.round(at[0]);
        int y = (int) Math.round(at[1]);
        if (x < -20 || x > width + 20 || y < -20 || y > height + 20) return;
        StructureIconRenderer.renderIcon(context, StructureIconRenderer.SPAWN_ICON, x - 9, y - 9, 18, 18, false);
        MapStyle.centeredLine(context, font, "Spawn", x, y + 10, MapStyle.WHITE);
    }

    private void drawReadouts(GuiGraphicsExtractor context, int mouseX, int mouseY, long seed) {
        int middle = width / 2;
        if (SeedConfigManager.mapOptions().cursorCoordinates) {
            double[] at = blockUnder(mouseX, mouseY);
            int x = (int) Math.floor(at[0]);
            int z = (int) Math.floor(at[1]);
            Integer y = surfaceHeight(x, z, seed);
            Integer floor = y == null ? null : floorBelowWater(x, y, z);
            String height = y == null ? "" : floor == null ? " Y: " + y : " Y: " + floor + " (" + y + ")";
            MapStyle.centeredLine(context, font, "X: " + x + height + " Z: " + z, middle, 2, MapStyle.WHITE);
            String biome = biomeName(x, z, seed);
            boolean slime = seed != 0L && currentDimension == StructureType.Dimension.OVERWORLD && showSlimeChunks
                    && SlimeChunkCalculator.isSlimeChunk(seed, x >> 4, z >> 4);
            if (slime) biome = biome == null ? "Slime Chunk" : biome + " (Slime Chunk)";
            if (biome != null) MapStyle.centeredLineBelow(context, font, biome, middle, 12, MapStyle.WHITE);
        }
        drawStatus(context, seed, mouseX, mouseY);
        if (flying) {
            MapStyle.centeredLine(context, font, "WASD move, Space up, Shift down, drag to look, wheel changes speed, F to land", middle, height - 24, MapStyle.WHITE);
            MapStyle.centeredLine(context, font, Math.round(flySpeed) + " blocks/s", middle, height - 12, MapStyle.WHITE);
        } else {
            MapStyle.centeredLine(context, font, formatZoomLabel(zoom * minecraft.getWindow().getGuiScale()), middle, height - 12, MapStyle.WHITE);
        }
    }

    /** Height of the ground, from the loaded chunk or the 3D view, or from the seed in the Overworld. */
    private Integer surfaceHeight(int x, int z, long seed) {
        ClientLevel level = shownLevel();
        if (level != null && !level.dimensionType().hasCeiling() && level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
            return level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
        }
        Integer shown = camera == null ? null : MapScene.getInstance().surfaceY(x, z);
        if (shown != null) return shown - 1;
        if (seed == 0L || currentDimension != StructureType.Dimension.OVERWORLD || width / zoom > 40_000.0) return null;
        return BiomeMapProvider.getInstance().getProceduralSurfaceHeight(x, z);
    }

    /** Height of the ground below water in a loaded chunk, or null where there is no water. */
    private Integer floorBelowWater(int x, int surface, int z) {
        ClientLevel level = shownLevel();
        if (level == null || !level.getChunkSource().hasChunk(x >> 4, z >> 4)) return null;
        net.minecraft.core.BlockPos.MutableBlockPos at = new net.minecraft.core.BlockPos.MutableBlockPos(x, surface, z);
        while (at.getY() > level.getMinY() && !level.getFluidState(at).isEmpty()) at.move(0, -1, 0);
        return at.getY() == surface ? null : at.getY();
    }

    private String biomeName(int x, int z, long seed) {
        ClientLevel level = shownLevel();
        if (level != null && level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
            int y = level.dimensionType().hasCeiling() ? minecraft.player.getBlockY() : level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            return BiomeMapProvider.getInstance().formatBiomeName(level.getBiome(new net.minecraft.core.BlockPos(x, y, z))
                    .unwrapKey().map(k -> k.identifier().getPath()).orElse(null));
        }
        return seed == 0L ? null : BiomeMapProvider.getInstance().getExactSurfaceBiomeName(x, z);
    }

    /** The zoom in screen pixels per block, with as many decimals as it needs up to three. */
    static String formatZoomLabel(double pixelsPerBlock) {
        String text = String.format(Locale.ROOT, "%.3f", pixelsPerBlock);
        while (text.endsWith("0") && !text.endsWith(".0")) text = text.substring(0, text.length() - 1);
        return text + "x";
    }

    /** One line under the biome that says what is being worked on or what the zoom hides. */
    private void drawStatus(GuiGraphicsExtractor context, long seed, int mouseX, int mouseY) {
        hintAction = null;
        long now = System.currentTimeMillis();
        int y = 26;
        int building = camera == null ? 0 : MapScene.getInstance().waiting();
        if (building > 0) {
            MapStyle.centeredLine(context, font, "Building 3D view: " + building + " chunks left", width / 2, y, 0xFFFFD37A);
            return;
        }
        if (!ServerRules.allows(ServerRules.Feature.SEED_MAP)) {
            MapStyle.centeredLine(context, font, "This server has turned off the seed map", width / 2, y, 0xFFFFD37A);
            return;
        }
        if (seed == 0L) {
            MapStyle.centeredLine(context, font, "No seed set: open Seed Options to see unexplored areas", width / 2, y, 0xFFFFD37A);
            return;
        }
        if (structureComputing && now - structureComputeStartMs >= SCAN_BANNER_DELAY_MS) {
            MapStyle.centeredLine(context, font, "Scanning structures...", width / 2, y, 0xFF9CC9FF);
            return;
        }
        if (BIOME_LOCATE_RUNNING.get() && now - biomeLocateStartMs >= SCAN_BANNER_DELAY_MS) {
            MapStyle.centeredLine(context, font, "Locating biomes...", width / 2, y, 0xFF9CC9FF);
            return;
        }
        if (!SeedConfigManager.isStructureLocatorOn()) {
            // Only until something has been picked once: after that the player knows where the switch is.
            if (enabledStructures.stream().allMatch(StructureType::isMapLayer) && !filterDrawerOpen) {
                drawHint(context, "Structures are off: click to choose what to show", y, mouseX, mouseY, () -> {
                    filterDrawerOpen = true;
                    rebuildWidgets();
                });
            }
            return;
        }

        long chunkArea = computeVisibleChunkArea();
        int hidden = 0;
        String name = null;
        long limit = Long.MAX_VALUE;
        for (StructureType type : enabledStructures) {
            if (type.getDimension() != currentDimension || type == StructureType.BIOME || !isHiddenAtZoom(type, chunkArea)) continue;
            hidden++;
            name = type.getDisplayName();
            limit = Math.min(limit, maxAllowedChunks(type));
        }
        if (!wantedBiomes().isEmpty() && chunkArea > BIOME_PIN_MAX_CHUNKS) {
            hidden++;
            name = "Biomes";
            limit = Math.min(limit, BIOME_PIN_MAX_CHUNKS);
        }
        if (hidden == 0) return;
        String text = "Zoom in to see " + (hidden == 1 ? name : hidden + " more structure types");
        long wantedLimit = limit;
        drawHint(context, text, y, mouseX, mouseY, () -> zoomTo(computeTargetZoomForChunkLimit(wantedLimit), width / 2.0, height / 2.0));
    }

    /** A line of text that does something when clicked. */
    private void drawHint(GuiGraphicsExtractor context, String text, int y, int mouseX, int mouseY, Runnable action) {
        int half = font.width(text) / 2 + 2;
        hintX = width / 2 - half;
        hintY = y - 2;
        hintWidth = half * 2;
        hintAction = action;
        boolean hovered = isInside(mouseX, mouseY, hintX, hintY, hintWidth, HINT_HEIGHT);
        MapStyle.centeredLine(context, font, text, width / 2, y, hovered ? MapStyle.WHITE : 0xFFFFD37A);
    }

    /** Cross with the four directions in the corner; it turns with the 3D view. */
    private void drawCompass(GuiGraphicsExtractor context) {
        float middleX = width - 17.5f;
        float middleY = 18.5f;
        context.pose().pushMatrix();
        context.pose().translate(middleX, middleY);
        context.pose().rotate((float) Math.toRadians(-yaw));
        context.pose().translate(-0.5f, -0.5f);
        for (int pass = 0; pass < 2; pass++) {
            int drop = 1 - pass;
            int color = pass == 0 ? 0xFF3F3F3F : MapStyle.WHITE;
            for (int i = -12; i <= 11; i++) {
                context.fill(i, i + drop, i + 1, i + drop + 1, color);
                context.fill(i, -i - 1 + drop, i + 1, -i + drop, color);
            }
        }
        context.pose().popMatrix();
        String[] names = {"N", "E", "S", "W"};
        for (int i = 0; i < 4; i++) {
            double angle = Math.toRadians(i * 90.0 - yaw);
            float x = middleX - 1.0f + (float) Math.sin(angle) * 12.5f - 2.5f;
            float y = middleY + (float) -Math.cos(angle) * 12.0f - 3.5f;
            context.pose().pushMatrix();
            context.pose().translate(Math.round(x), Math.round(y));
            context.text(font, names[i], 0, 0, MapStyle.WHITE, true);
            context.pose().popMatrix();
        }
    }

    private void drawMarkerName(GuiGraphicsExtractor context, MapMarker marker) {
        String name = marker.anchor().displayName() + (marker.count() > 1 ? " +" + (marker.count() - 1) : "");
        int textWidth = font.width(name);
        int x = Math.clamp(marker.screenX() - textWidth / 2, 3, Math.max(3, width - textWidth - 3));
        int y = Math.max(3, marker.screenY() - 20);
        context.fill(x - 2, y - 2, x + textWidth + 2, y + 9, 0xE0301830);
        context.fill(x - 2, y + 9, x + textWidth + 2, y + 10, STRUCTURE_TITLE);
        context.text(font, name, x, y, MapStyle.WHITE, true);
    }

    private void renderNotification(GuiGraphicsExtractor context) {
        if (!statusNotification.isEmpty() && System.currentTimeMillis() < notificationExpireTime) {
            MapStyle.centeredLine(context, font, statusNotification, width / 2, height - 36, 0xFF8CFF9A);
        }
    }

    public void showNotification(String message) {
        this.statusNotification = message;
        this.notificationExpireTime = System.currentTimeMillis() + 3000;
    }

    // ---------------------------------------------------------------- export

    /** Hides the controls until {@link #tick} has saved what is on screen. */
    private void startExport() {
        exportFrames = 0;
    }

    @Override
    public void tick() {
        super.tick();
        // Pictures can only be taken between frames, and the last one must have been drawn without controls.
        if (exportFrames < 2) return;
        exportFrames = -1;
        Screenshot.grab(minecraft.gameDirectory, minecraft.gameRenderer.mainRenderTarget(),
                message -> minecraft.execute(() -> showNotification(message.getString())));
    }

    // ---------------------------------------------------------------- menus

    private MapButton buttonAt(double mouseX, double mouseY) {
        for (MapButton button : buttons) {
            if (button.contains(mouseX, mouseY)) return button;
        }
        return null;
    }

    private boolean overControls(double mouseX, double mouseY) {
        return menu != null || buttonAt(mouseX, mouseY) != null || filterDrawerOpen && sidebar.contains(mouseX, mouseY)
                || getChildAt(mouseX, mouseY).isPresent();
    }

    private String distanceTo(int x, int z) {
        if (minecraft.player == null) return "";
        double scale = shownLevel() != null ? 1.0 : Double.NaN;
        double distance = Math.hypot(x + 0.5 - minecraft.player.getX(), z + 0.5 - minecraft.player.getZ()) * scale;
        return Double.isNaN(distance) ? "In another dimension" : String.format("%.1fm", distance);
    }

    private void openMapMenu(double mouseX, double mouseY) {
        double[] at = blockUnder(mouseX, mouseY);
        int x = (int) Math.floor(at[0]);
        int z = (int) Math.floor(at[1]);
        Integer surface = surfaceHeight(x, z, SeedManager.getInstance().getActiveSeed());
        int y = surface == null ? groundLevel() : surface + 1;
        WaypointManager waypoints = WaypointManager.getInstance();
        WaypointManager.Waypoint tracked = waypoints.getActiveWaypoint();
        MapMenu options = new MapMenu("Choose an Option", MapMenu.PLAIN_TITLE)
                .info("C: (" + (x >> 4) + ";" + (z >> 4) + ")")
                .info("X: " + x + (surface == null ? "" : ", Y: " + surface) + ", Z: " + z);
        if (!isPreview()) {
            options.option("Track This Location", () -> {
                waypoints.setWaypoint(null, WaypointManager.MARKER_NAME, x, y, z, currentDimension);
                showNotification("Tracking X " + x + ", Z " + z);
            });
            if (tracked != null) options.option("Stop Tracking " + tracked.name(), waypoints::clearWaypoint);
            options.option("Teleport Here", () -> teleport(x + " " + y + " " + z));
        }
        options.option("Copy Teleport Command", () -> copy(teleportCommand(x + " " + y + " " + z)));
        if (!isPreview()) {
            options.option("Share Location In Chat", () -> minecraft.setScreenAndShow(
                    new ChatScreen("X: " + x + " Y: " + y + " Z: " + z + " (" + currentDimension.getDisplayName() + ")", false)));
        }
        options.option("Open Structure List", () -> {
                    filterDrawerOpen = true;
                    rebuildWidgets();
                })
                .option("Export Map as PNG", this::startExport)
                .option("Open Settings", this::openSettings);
        if (!isPreview()) options.info(distanceTo(x, z));
        menu = options;
        menu.openAt(mouseX, mouseY, width, height);
    }

    private void openStructureMenu(MapMarker clicked, double mouseX, double mouseY) {
        StructureLocation loc = clicked.anchor();
        long seed = SeedManager.getInstance().getActiveSeed();
        int y = getTargetYForStructure(loc);
        WaypointManager waypoints = WaypointManager.getInstance();
        boolean tracked = waypoints.isWaypointAt(loc.blockX(), loc.blockZ());
        // A place picked on the map is shown like a structure while it is tracked, but there is nothing to complete.
        boolean marker = tracked && waypoints.getActiveWaypoint().isMarker();
        boolean completed = CompletedManager.getInstance().isCompleted(seed, currentDimension, loc.blockX(), loc.blockZ());
        MapMenu options = new MapMenu(loc.displayName(), STRUCTURE_TITLE)
                .info("X: " + loc.blockX() + ", Y: " + y + ", Z: " + loc.blockZ());
        if (loc.type() == StructureType.DUNGEON) options.info("Possible location");
        String command = formatTeleportCommand(loc, y);
        String coordinates = command.substring("/tp @s ".length());
        options.option(tracked ? "Stop Tracking" : "Track", () -> {
            if (tracked) {
                waypoints.clearWaypoint();
            } else {
                if (isPreview()) {
                    // Tie the waypoint to this seed: it carries into the world if it is created with this seed, and
                    // is dropped on joining any other world.
                    waypoints.onSeedActive(0L, null);
                    waypoints.onSeedActive(seed, null);
                }
                waypoints.setWaypoint(loc.type(), loc.displayName(), loc.blockX(), y, loc.blockZ(), currentDimension,
                        isBiomePin(loc) && biomePinsDimension == currentDimension ? biomePinsOrigin : null);
                showNotification("Tracking " + loc.displayName());
            }
        });
        if (isPreview()) {
            // There is no player to teleport, and completed markers belong to the world being played.
            menu = options.option("Copy Teleport Command", () -> copy(teleportCommand(coordinates)));
            menu.openAt(mouseX, mouseY, width, height);
            return;
        }
        options.option(marker ? "Teleport Here" : "Teleport to Structure", () -> teleport(coordinates))
                .option("Copy Teleport Command", () -> copy(teleportCommand(coordinates)));
        if (!marker) {
            options.option(completed ? "Mark as Not Completed" : "Mark as Completed", () -> {
                boolean now = CompletedManager.getInstance().toggleCompleted(seed, currentDimension, loc.blockX(), loc.blockZ());
                showNotification(now ? "Marked as Completed" : "Marked as Not Completed");
            });
        }
        options.info(distanceTo(loc.blockX(), loc.blockZ()));
        menu = options;
        menu.openAt(mouseX, mouseY, width, height);
    }

    private String teleportCommand(String coordinates) {
        return shownLevel() != null ? "/tp @s " + coordinates
                : "/execute in " + levelKey(currentDimension).identifier() + " run tp @s " + coordinates;
    }

    private void teleport(String coordinates) {
        if (minecraft.player == null) return;
        minecraft.player.connection.sendCommand(teleportCommand(coordinates).substring(1));
        onClose();
    }

    private void copy(String command) {
        minecraft.keyboardHandler.setClipboard(command);
        showNotification("Copied: " + command);
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean wasHandled) {
        double mouseX = event.x();
        double mouseY = event.y();
        boolean rightClick = event.isRightMouse();
        if (menu != null) {
            MapMenu open = menu;
            if (open.contains(mouseX, mouseY)) {
                menu = null;
                if (!open.click(mouseX, mouseY)) menu = open;
                return true;
            }
            menu = null;
        }
        if (super.mouseClicked(event, wasHandled)) return true;
        setFocused(null);
        if (filterDrawerOpen && sidebar.click(mouseX, mouseY, rightClick || event.hasShiftDown())) return true;
        MapButton button = buttonAt(mouseX, mouseY);
        if (button != null) {
            button.action().click(rightClick || event.hasShiftDown());
            return true;
        }
        if (hintAction != null && isInside(mouseX, mouseY, hintX, hintY, hintWidth, HINT_HEIGHT)) {
            hintAction.run();
            return true;
        }
        pressX = mouseX;
        pressY = mouseY;
        if (rightClick) {
            rightPressed = true;
            return true;
        }
        MapMarker marker = flying ? null : markerAt(mouseX, mouseY);
        if (marker != null) {
            if (event.hasShiftDown()) {
                copy(formatTeleportCommand(marker.anchor(), getTargetYForStructure(marker.anchor())));
            } else if (zoomsInOnClick(marker)) {
                zoomTo(zoom * 2.0, marker.screenX(), marker.screenY());
            } else {
                openStructureMenu(marker, mouseX, mouseY);
            }
            return true;
        }
        dragging = true;
        rotating = flying || camera != null && event.hasShiftDown();
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (rightPressed && event.isRightMouse()) {
            rightPressed = false;
            if (!rotating && !flying) {
                MapMarker marker = markerAt(event.x(), event.y());
                if (marker != null) {
                    openStructureMenu(marker, event.x(), event.y());
                } else {
                    openMapMenu(event.x(), event.y());
                }
            }
        }
        dragging = false;
        rotating = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (rightPressed && camera != null && Math.hypot(event.x() - pressX, event.y() - pressY) > DRAG_THRESHOLD) rotating = true;
        if (rotating) {
            yaw += deltaX * TURN_PER_PIXEL * (flying ? -1.0 : 1.0);
            pitch = Math.clamp(pitch + deltaY * TURN_PER_PIXEL * (flying ? -1.0 : 1.0), flying ? -85.0 : MapCamera.MIN_PITCH, flying ? 85.0 : MapCamera.STRAIGHT_DOWN);
            return true;
        }
        if (dragging) {
            following = false;
            double[] from = groundUnder(event.x() - deltaX, event.y() - deltaY);
            double[] to = groundUnder(event.x(), event.y());
            centerX += from[0] - to[0];
            centerZ += from[1] - to[1];
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (filterDrawerOpen && sidebar.scroll(mouseX, mouseY, verticalAmount)) return true;
        if (verticalAmount == 0.0) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        menu = null;
        if (flying) {
            flySpeed = Math.clamp(flySpeed * Math.pow(ZOOM_STEP, verticalAmount), 2.0, 200.0);
        } else {
            zoomTo(targetZoom * Math.pow(ZOOM_STEP, verticalAmount), mouseX, mouseY);
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == InputConstants.KEY_ESCAPE) {
            // Escape closes what is open on the map first; the next Escape closes the map.
            if (menu != null) {
                menu = null;
                return true;
            }
            if (flying) {
                stopFlying();
                return true;
            }
            if (panel != null && panel != Panel.NONE) {
                togglePanel(panel);
                return true;
            }
            if (filterDrawerOpen) {
                filterDrawerOpen = false;
                if (sidebar != null) rebuildWidgets();
                return true;
            }
            return super.keyPressed(event);
        }
        if (getFocused() instanceof EditBox field && field.isFocused()) {
            boolean enter = key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER;
            if (enter && field == goToField) {
                goToEntered();
                return true;
            }
            if (enter && field == seedInputField) {
                confirmSeed();
                return true;
            }
            return super.keyPressed(event);
        }
        heldKeys.add(key);
        switch (key) {
            case InputConstants.KEY_C -> centerOnPlayer();
            case InputConstants.KEY_N -> {
                yaw = 0.0;
                if (!flying) pitch = MapCamera.STRAIGHT_DOWN;
            }
            case InputConstants.KEY_F -> {
                if (flying) {
                    stopFlying();
                } else if (camera != null) {
                    startFlying();
                } else {
                    showNotification("Zoom in to the 3D view first, then press F to fly");
                }
            }
            case InputConstants.KEY_EQUALS, InputConstants.KEY_ADD -> zoomBy(ZOOM_STEP);
            case InputConstants.KEY_MINUS -> zoomBy(1.0 / ZOOM_STEP);
            default -> {
                if (SeedBaseClient.openMapKey != null && SeedBaseClient.openMapKey.matches(event)) {
                    onClose();
                    return true;
                }
                boolean moves = key == InputConstants.KEY_W || key == InputConstants.KEY_A || key == InputConstants.KEY_S || key == InputConstants.KEY_D
                        || key == InputConstants.KEY_UP || key == InputConstants.KEY_DOWN || key == InputConstants.KEY_LEFT || key == InputConstants.KEY_RIGHT
                        || flying;
                return moves || super.keyPressed(event);
            }
        }
        return true;
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        heldKeys.remove(event.key());
        return super.keyReleased(event);
    }

    private void toggleFollow() {
        if (!following) centerOnPlayer();
        following = !following;
    }

    private void centerOnPlayer() {
        if (isPreview()) {
            flying = false;
            if (currentDimension != StructureType.Dimension.OVERWORLD) switchDimension(StructureType.Dimension.OVERWORLD);
            centerX = previewSpawn.getX();
            centerZ = previewSpawn.getZ();
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;
        flying = false;
        StructureType.Dimension playerDim = playerDimension(client);
        if (currentDimension != playerDim) switchDimension(playerDim);
        centerX = client.player.getX();
        centerZ = client.player.getZ();
    }

    private void zoomBy(double factor) {
        zoomTo(targetZoom * factor, width / 2.0, height / 2.0);
    }

    /** Eases to another zoom while the point at (screenX, screenY) stays in place. */
    private void zoomTo(double wanted, double screenX, double screenY) {
        double scale = minecraft.getWindow().getGuiScale();
        targetZoom = Math.clamp(wanted, SeedConfigManager.MIN_MAP_ZOOM, SeedConfigManager.MAX_MAP_ZOOM / scale);
        zoomAnchorX = screenX;
        zoomAnchorY = screenY;
    }

    // ---------------------------------------------------------------- biome pins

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
        return biomeSearchOrigin(WaypointManager.getInstance().getActiveWaypoint(), currentDimension, fromPlayer);
    }

    /** The tracked biome pin's search origin when one is tracked in {@code shown}, otherwise {@code fromPlayer}. */
    public static net.minecraft.core.BlockPos biomeSearchOrigin(WaypointManager.Waypoint tracked,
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
        if (seed == 0L || wanted.isEmpty() || !SeedConfigManager.isStructureLocatorOn() || computeVisibleChunkArea() > BIOME_PIN_MAX_CHUNKS) {
            biomePins = Collections.emptyList();
            biomePinsKey = null;
            biomePinsWantedKey = null;
            return;
        }
        net.minecraft.core.BlockPos origin = biomeLocateOrigin();
        int step = BiomeLocator.TILE_BLOCKS;
        double[] box = viewBounds();
        int minX = Math.floorDiv((int) Math.floor(box[0]) - BIOME_PIN_MARGIN, step) * step;
        int maxX = Math.floorDiv((int) Math.ceil(box[2]) + BIOME_PIN_MARGIN, step) * step + step - 1;
        int minZ = Math.floorDiv((int) Math.floor(box[1]) - BIOME_PIN_MARGIN, step) * step;
        int maxZ = Math.floorDiv((int) Math.ceil(box[3]) + BIOME_PIN_MARGIN, step) * step + step - 1;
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

    // ---------------------------------------------------------------- structures

    /** Draws the structure icons and returns the one under the mouse. */
    private MapMarker renderStructures(GuiGraphicsExtractor context, int mouseX, int mouseY, long seed) {
        if (seed == 0L) return null;

        int edgePad = (currentDimension == StructureType.Dimension.END) ? 10 : 2;
        double[] box = viewBounds();
        int minChunkX = (int) Math.floor(box[0] / 16.0) - edgePad;
        int maxChunkX = (int) Math.ceil(box[2] / 16.0) + edgePad;
        int minChunkZ = (int) Math.floor(box[1] / 16.0) - edgePad;
        int maxChunkZ = (int) Math.ceil(box[3] / 16.0) + edgePad;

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
        MapMarker hovered = markerAt(mouseX, mouseY);
        drawMarkers(context, hovered);
        return hovered;
    }

    private void drawMarkers(GuiGraphicsExtractor context, MapMarker hovered) {
        long nowMs = System.currentTimeMillis();
        for (MapMarker marker : visibleMarkers) {
            int screenX = marker.screenX();
            int screenY = marker.screenY();
            if (marker.tracked()) {
                int pulse = (int) (Math.sin(nowMs / 200.0) * 40 + 200);
                int ring = pulse << 24 | 0x00FF88;
                context.fill(screenX - 11, screenY - 11, screenX + 11, screenY - 9, ring);
                context.fill(screenX - 11, screenY + 9, screenX + 11, screenY + 11, ring);
                context.fill(screenX - 11, screenY - 9, screenX - 9, screenY + 9, ring);
                context.fill(screenX + 9, screenY - 9, screenX + 11, screenY + 9, ring);
            }
            StructureIconRenderer.renderIcon(context, marker.anchor().getIcon(), screenX - 8, screenY - 8, 16, 16, marker == hovered, marker.completed());
            if (marker.count() > 1) {
                renderMarkerCountBadge(context, screenX, screenY, marker.count());
            }
        }
    }

    /** One icon on the map: a single structure, or several whose icons would overlap at this zoom. */
    private record MapMarker(
            StructureLocation anchor, int screenX, int screenY, int count,
            boolean completed, boolean tracked
    ) {}

    private static final int MARKER_MERGE_PX = 10;
    private static final int MARKER_HIT_PX = 8;
    private List<MapMarker> visibleMarkers = Collections.emptyList();

    /**
     * Collects the structures drawn this frame and merges those whose icons would overlap into one marker with a
     * count, the way ChunkBase does at wide zoom. The tracked structure goes first so it always stays the visible
     * icon of its group.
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
        CompletedManager completedManager = CompletedManager.getInstance();
        boolean showCompleted = completedManager.isShowCompleted();
        WaypointManager waypoints = WaypointManager.getInstance();

        int n = source.size();
        StructureLocation[] locs = new StructureLocation[n];
        int[] xs = new int[n];
        int[] ys = new int[n];
        boolean[] completed = new boolean[n];
        boolean[] tracked = new boolean[n];
        int count = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (StructureLocation loc : source) {
                if (!isBiomePin(loc) && (!enabledStructures.contains(loc.type()) || isHiddenAtZoom(loc.type(), chunkArea))) continue;
                boolean isWp = waypoints.isWaypointAt(loc.blockX(), loc.blockZ());
                if (isWp != (pass == 0)) continue;
                double[] at = project(loc.blockX(), loc.blockZ());
                int screenX = (int) Math.round(at[0]);
                int screenY = (int) Math.round(at[1]);
                if (screenX < -10 || screenX > width + 10 || screenY < -10 || screenY > height + 10) continue;

                boolean isComp = completedManager.isCompleted(seed, currentDimension, loc.blockX(), loc.blockZ());
                if (isComp && !showCompleted) continue;

                locs[count] = loc;
                xs[count] = screenX;
                ys[count] = screenY;
                completed[count] = isComp;
                tracked[count] = isWp;
                count++;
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
                    locs[i], xs[i], ys[i], members[i], completed[i], groupTracked[i]
            ));
        }
        // Draw the tracked group last so nothing covers its highlight.
        markers.sort(java.util.Comparator.comparing(MapMarker::tracked));
        return withTrackedFallback(markers);
    }

    /**
     * Adds the tracked waypoint as its own marker when it is in the dimension shown, on screen, and no marker
     * already carries it, for example while its biome pins are still being located or its toggle is off.
     */
    private List<MapMarker> withTrackedFallback(List<MapMarker> markers) {
        WaypointManager.Waypoint wp = WaypointManager.getInstance().getActiveWaypoint();
        if (wp == null || wp.dimension() != currentDimension) return markers;
        for (MapMarker m : markers) if (m.tracked()) return markers;
        double[] at = project(wp.x(), wp.z());
        int screenX = (int) Math.round(at[0]);
        int screenY = (int) Math.round(at[1]);
        if (screenX < -10 || screenX > width + 10 || screenY < -10 || screenY > height + 10) return markers;
        // A marker is no structure; it borrows the type of one and keeps its own name and icon.
        StructureType type = wp.isMarker() ? StructureType.VILLAGE : wp.type();
        if (type == null) return markers;
        net.minecraft.resources.Identifier icon = wp.isMarker() ? WaypointHudRenderer.iconFor(wp) : type == StructureType.BIOME
                ? BiomeLocator.byDisplayName(wp.name()).map(BiomeLocator.BiomeEntry::icon).orElse(null)
                : null;
        String name = wp.name() != null && !wp.name().equals(type.getDisplayName()) ? wp.name() : null;
        StructureLocation loc = new StructureLocation(type, wp.x(), wp.y(), wp.z(), wp.x() >> 4, wp.z() >> 4, name, icon);
        List<MapMarker> out = new ArrayList<>(markers.size() + 1);
        out.addAll(markers);
        out.add(new MapMarker(loc, screenX, screenY, 1, false, true));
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

    /** Whether a structure is too numerous or too slow to find to show it in a view of this many chunks. */
    public static boolean isHiddenAtZoom(StructureType type, long chunkArea) {
        return chunkArea > maxAllowedChunks(type);
    }

    private long computeVisibleChunkArea() {
        int edgePad = (currentDimension == StructureType.Dimension.END) ? 10 : 2;
        double[] box = viewBounds();
        int minChunkX = (int) Math.floor(box[0] / 16.0) - edgePad;
        int maxChunkX = (int) Math.ceil(box[2] / 16.0) + edgePad;
        int minChunkZ = (int) Math.floor(box[1] / 16.0) - edgePad;
        int maxChunkZ = (int) Math.ceil(box[3] / 16.0) + edgePad;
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

    /** A grouped marker zooms in to split its icons apart, until the map cannot zoom in any further. */
    private boolean zoomsInOnClick(MapMarker marker) {
        return marker.count() > 1 && zoom < MAX_CLUSTER_ZOOM;
    }

    static void drawBorderedBox(GuiGraphicsExtractor context, int x, int y, int w, int h, int bgColor, int borderColor) {
        context.fill(x, y, x + w, y + h, bgColor);
        context.fill(x, y, x + w, y + 1, borderColor);
        context.fill(x, y + h - 1, x + w, y + h, borderColor);
        context.fill(x, y, x + 1, y + h, borderColor);
        context.fill(x + w - 1, y, x + w, y + h, borderColor);
    }

    private static boolean isInside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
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
                    java.util.function.BooleanSupplier cancelled = () -> targetStructureQuery != query;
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
                        // Slow structures come second, so they don't hold up the others.
                        List<StructureType> quick = query.features().stream().filter(t -> !t.isSlowToFind()).toList();
                        List<StructureType> slow = query.features().stream().filter(StructureType::isSlowToFind).toList();
                        List<StructureLocation> previousSlow = previous.stream().filter(l -> l.type().isSlowToFind()).toList();
                        found = quick.isEmpty() ? new ArrayList<>() : StructureCalculator.findStructuresInRegion(
                                query.seed(), query.dim(), query.minCX(), query.minCZ(), query.maxCX(), query.maxCZ(), quick, cancelled,
                                progressPublisher(query, List.of(), previous, cancelled)
                        );
                        if (!slow.isEmpty() && !cancelled.getAsBoolean()) {
                            List<StructureLocation> quickFound = List.copyOf(found);
                            publishIfCurrent(query, merged(quickFound, List.of(), previousSlow, null, query));
                            found.addAll(StructureCalculator.findStructuresInRegion(
                                    query.seed(), query.dim(), query.minCX(), query.minCZ(), query.maxCX(), query.maxCZ(), slow, cancelled,
                                    progressPublisher(query, quickFound, previousSlow, cancelled)
                            ));
                        }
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
    public boolean isPauseScreen() {
        return false;
    }
}
