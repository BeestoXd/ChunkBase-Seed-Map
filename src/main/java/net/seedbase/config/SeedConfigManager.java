package net.seedbase.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.seedbase.core.StructureType;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

public final class SeedConfigManager {
    public static final double MIN_MAP_ZOOM = 1.0 / 128.0;
    public static final double MAX_MAP_ZOOM = 50.0;
    public static final double DEFAULT_MAP_ZOOM = 0.8;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_DIR = resolveConfigDir();
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("seeds.json");
    /** The file the settings came from and go back to. */
    private static Path currentFile = CONFIG_FILE;

    /** The structures most players look for. All of them are quick to find. */
    public static final Set<StructureType> MAIN_STRUCTURES = Collections.unmodifiableSet(EnumSet.of(
            StructureType.VILLAGE, StructureType.PILLAGER_OUTPOST, StructureType.MANSION, StructureType.STRONGHOLD,
            StructureType.ANCIENT_CITY, StructureType.TRIAL_CHAMBER, StructureType.MONUMENT, StructureType.RUINED_PORTAL,
            StructureType.DESERT_TEMPLE, StructureType.JUNGLE_TEMPLE, StructureType.WITCH_HUT, StructureType.IGLOO,
            StructureType.SHIPWRECK, StructureType.NETHER_FORTRESS, StructureType.BASTION, StructureType.END_CITY
    ));

    private static Map<String, Long> serverSeeds = new HashMap<>();
    private static long lastManualSeed = 0L;
    private static boolean loaded = false;
    private static Set<String> enabledFeatures = null;
    private static Set<String> enabledBiomes = new java.util.LinkedHashSet<>();
    private static volatile Set<StructureType> cachedEnabledSet = null;
    private static volatile Set<StructureType> cachedLayers = null;
    private static boolean minimapEnabled = true;
    private static volatile double mapZoom = DEFAULT_MAP_ZOOM;
    private static volatile double savedMapZoom = DEFAULT_MAP_ZOOM;
    private static MapOptions mapOptions = new MapOptions();

    /** Switches of the world map and the minimap. Change a field, then call {@link #save}. */
    public static final class MapOptions {
        /** Dots for mobs, items and other entities. */
        public boolean entityRadar = true;
        /** Show blocks in 3D when the world map is zoomed in far enough. */
        public boolean view3d = true;
        /** Draw loaded chunks from their real blocks on the world map. */
        public boolean realBlocks = true;
        /** Search for structures and show them. Null in configs from before there was a switch. */
        public Boolean structureLocator = null;
        /** Dimensions whose picks are the player's own by now, so {@link #startDimension} leaves them alone. */
        public Set<StructureType.Dimension> startedDimensions = EnumSet.noneOf(StructureType.Dimension.class);
        /** Show the structures that were found on the minimap too. */
        public boolean minimapStructures = true;
        /** Show the layer around the player while underground. */
        public boolean caveMode = true;
        /** Fixed top of the cave layer, or null to follow the player. */
        public Integer caveTopY = null;
        public boolean cursorCoordinates = true;
    }

    public static MapOptions mapOptions() {
        return mapOptions;
    }

    /** Whether structures are searched for at all. Off until the player turns it on or picks a structure. */
    public static boolean isStructureLocatorOn() {
        return Boolean.TRUE.equals(mapOptions.structureLocator);
    }

    /** Turns the locator on or off. Turned on with nothing picked, it starts with {@link #MAIN_STRUCTURES}. */
    public static void setStructureLocatorOn(boolean on) {
        mapOptions.structureLocator = on;
        if (on && getEnabledStructures().stream().allMatch(StructureType::isMapLayer)) {
            Set<StructureType> picked = EnumSet.copyOf(MAIN_STRUCTURES);
            picked.addAll(getEnabledStructures());
            saveEnabledStructures(picked);
        } else {
            save();
        }
    }

    /**
     * Picks the main structures of the Nether or The End when the player looks at it for the first time with the locator
     * on and has nothing picked there. Without this, picking only Overworld structures would leave the other maps empty.
     * It happens once per dimension, so dropping those picks lasts.
     *
     * @return whether the picks changed
     */
    public static boolean startDimension(StructureType.Dimension dimension) {
        if (dimension == StructureType.Dimension.OVERWORLD || !isStructureLocatorOn() || !mapOptions.startedDimensions.add(dimension)) {
            return false;
        }
        Set<StructureType> picked = EnumSet.noneOf(StructureType.class);
        picked.addAll(getEnabledStructures());
        boolean empty = picked.stream().noneMatch(type -> type.getDimension() == dimension && !type.isMapLayer());
        if (empty) {
            for (StructureType type : MAIN_STRUCTURES) {
                if (type.getDimension() == dimension) picked.add(type);
            }
        }
        saveEnabledStructures(picked);
        return empty;
    }

    /** What the minimap shows: the picked structures while the locator is on, and always the biome map and slime chunks. */
    public static Set<StructureType> getMinimapStructures() {
        Set<StructureType> picked = getEnabledStructures();
        if (isStructureLocatorOn() && mapOptions.minimapStructures) return picked;
        Set<StructureType> layers = cachedLayers;
        if (layers == null) {
            layers = EnumSet.noneOf(StructureType.class);
            for (StructureType type : picked) {
                if (type.isMapLayer()) layers.add(type);
            }
            cachedLayers = layers;
        }
        return layers;
    }

    private static Path resolveConfigDir() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve("seedbase");
        } catch (Throwable ignored) {
            return Path.of("config", "seedbase");
        }
    }

    public static void load() {
        loadFrom(CONFIG_FILE);
    }

    /** Reading the file again would undo changes that are not saved yet. */
    private static synchronized void loadOnce() {
        if (!loaded) load();
    }

    static void loadFrom(Path configFile) {
        loaded = true;
        currentFile = configFile;
        cachedEnabledSet = null;
        if (!Files.exists(configFile)) {
            return;
        }

        try (BufferedReader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            Type type = new TypeToken<ConfigData>() {}.getType();
            ConfigData data = GSON.fromJson(reader, type);
            if (data != null) {
                if (data.serverSeeds != null) {
                    serverSeeds = data.serverSeeds;
                }
                lastManualSeed = data.lastManualSeed;
                if (data.enabledFeatures != null) {
                    enabledFeatures = new HashSet<>(data.enabledFeatures);
                }
                enabledBiomes = data.enabledBiomes != null ? new java.util.LinkedHashSet<>(data.enabledBiomes) : new java.util.LinkedHashSet<>();
                minimapEnabled = data.minimapEnabled;
                mapZoom = clampMapZoom(data.mapZoom);
                savedMapZoom = mapZoom;
                mapOptions = data.mapOptions != null ? data.mapOptions : new MapOptions();
                if (mapOptions.structureLocator == null) {
                    // Whoever had picked structures before there was a switch wants to keep seeing them.
                    mapOptions.structureLocator = data.enabledFeatures != null;
                    if (data.enabledFeatures != null) Collections.addAll(mapOptions.startedDimensions, StructureType.Dimension.values());
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void save() {
        saveTo(currentFile);
    }

    static void saveTo(Path configFile) {
        try {
            Path dir = configFile.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }

            ConfigData data = new ConfigData();
            data.serverSeeds = serverSeeds;
            data.lastManualSeed = lastManualSeed;
            data.enabledFeatures = enabledFeatures;
            data.enabledBiomes = enabledBiomes;
            data.minimapEnabled = minimapEnabled;
            data.mapZoom = mapZoom;
            data.mapOptions = mapOptions;

            Path tempFile = configFile.resolveSibling(configFile.getFileName() + ".tmp");
            try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            try {
                Files.move(tempFile, configFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, configFile, StandardCopyOption.REPLACE_EXISTING);
            }
            savedMapZoom = mapZoom;
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static Long getSeedForServer(String serverAddress) {
        if (serverAddress == null) {
            return null;
        }
        return serverSeeds.get(serverAddress.toLowerCase(Locale.ROOT));
    }

    public static void setSeedForServer(String serverAddress, long seed) {
        if (serverAddress != null) {
            serverSeeds.put(serverAddress.toLowerCase(Locale.ROOT), seed);
        }
        lastManualSeed = seed;
        save();
    }

    public static void removeSeedForServer(String serverAddress) {
        if (serverAddress != null) {
            serverSeeds.remove(serverAddress.toLowerCase(Locale.ROOT));
        }
        lastManualSeed = 0L;
        save();
    }

    public static void removeSeedOverrideOnly(String contextKey) {
        if (contextKey != null && serverSeeds.remove(contextKey.toLowerCase(Locale.ROOT)) != null) {
            save();
        }
    }

    public static long getLastManualSeed() {
        return lastManualSeed;
    }

    public static void setLastManualSeed(long seed) {
        lastManualSeed = seed;
        save();
    }

    public static Set<StructureType> getEnabledStructures() {
        Set<StructureType> cached = cachedEnabledSet;
        if (cached != null) {
            return cached;
        }
        loadOnce();
        Set<StructureType> result = EnumSet.noneOf(StructureType.class);
        if (enabledFeatures == null) {
            // Until the player picks something, only the biome map is drawn and nothing is searched for.
            result.add(StructureType.BIOME);
        } else {
            for (String id : enabledFeatures) {
                if ("ore_vein".equalsIgnoreCase(id) || "ore-vein".equalsIgnoreCase(id)) {
                    result.add(StructureType.IRON_VEIN);
                    result.add(StructureType.COPPER_VEIN);
                    continue;
                }
                StructureType type = StructureType.fromId(id);
                if (type != null) {
                    result.add(type);
                }
            }
        }
        Set<StructureType> immutable = Collections.unmodifiableSet(result);
        cachedEnabledSet = immutable;
        cachedLayers = null;
        return immutable;
    }

    public static void saveEnabledStructures(Set<StructureType> structures) {
        if (enabledFeatures == null) {
            enabledFeatures = new HashSet<>();
        } else {
            enabledFeatures.clear();
        }
        for (StructureType type : structures) {
            enabledFeatures.add(type.getId());
        }
        cachedEnabledSet = Collections.unmodifiableSet(EnumSet.copyOf(structures));
        cachedLayers = null;
        save();
    }

    /** Biomes picked in the Features drawer's Biome dropdown, by id without the {@code minecraft:} prefix. */
    public static synchronized Set<String> getEnabledBiomes() {
        loadOnce();
        return Collections.unmodifiableSet(new java.util.LinkedHashSet<>(enabledBiomes));
    }

    public static synchronized void saveEnabledBiomes(Set<String> biomes) {
        enabledBiomes = new java.util.LinkedHashSet<>(biomes);
        save();
    }

    public static boolean isMinimapEnabled() {
        return minimapEnabled;
    }

    public static void setMinimapEnabled(boolean enabled) {
        minimapEnabled = enabled;
        save();
    }

    public static boolean toggleMinimap() {
        minimapEnabled = !minimapEnabled;
        save();
        return minimapEnabled;
    }

    public static double clampMapZoom(double zoom) {
        if (!Double.isFinite(zoom) || zoom <= 0.0) {
            return DEFAULT_MAP_ZOOM;
        }
        return Math.max(MIN_MAP_ZOOM, Math.min(MAX_MAP_ZOOM, zoom));
    }

    public static double getMapZoom() {
        return mapZoom;
    }

    public static double setMapZoomMemory(double zoom) {
        double clamped = clampMapZoom(zoom);
        mapZoom = clamped;
        return clamped;
    }

    public static void persistMapZoom(double zoom) {
        persistMapZoomTo(zoom, currentFile);
    }

    static void persistMapZoomTo(double zoom, Path configFile) {
        double clamped = setMapZoomMemory(zoom);
        if (Double.compare(clamped, savedMapZoom) != 0) {
            saveTo(configFile);
        }
    }

    private static class ConfigData {
        Map<String, Long> serverSeeds = new HashMap<>();
        long lastManualSeed = 0L;
        Set<String> enabledFeatures = null;
        /** Biome ids (without namespace) picked in the Biome dropdown; absent in configs written before #33. */
        Set<String> enabledBiomes = null;
        boolean minimapEnabled = true;
        double mapZoom = DEFAULT_MAP_ZOOM;
        MapOptions mapOptions = new MapOptions();
    }
}
