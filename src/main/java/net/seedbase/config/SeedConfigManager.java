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
    public static final double MAX_MAP_ZOOM = 4.0;
    public static final double DEFAULT_MAP_ZOOM = 0.8;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_DIR = resolveConfigDir();
    private static final Path CONFIG_FILE = CONFIG_DIR.resolve("seeds.json");

    private static Map<String, Long> serverSeeds = new HashMap<>();
    private static long lastManualSeed = 0L;
    private static Set<String> enabledFeatures = null;
    private static Set<String> enabledBiomes = new java.util.LinkedHashSet<>();
    private static volatile Set<StructureType> cachedEnabledSet = null;
    private static boolean minimapEnabled = true;
    private static volatile double mapZoom = DEFAULT_MAP_ZOOM;
    private static volatile double savedMapZoom = DEFAULT_MAP_ZOOM;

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

    static void loadFrom(Path configFile) {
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
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void save() {
        saveTo(CONFIG_FILE);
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
        if (enabledFeatures == null) {
            load();
        }
        Set<StructureType> result = EnumSet.noneOf(StructureType.class);
        if (enabledFeatures == null) {
            // First time default: all features enabled
            result.addAll(EnumSet.allOf(StructureType.class));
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
        save();
    }

    /** Biomes picked in the Features drawer's Biome dropdown, by id without the {@code minecraft:} prefix. */
    public static synchronized Set<String> getEnabledBiomes() {
        if (enabledFeatures == null) {
            load();
        }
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
        persistMapZoomTo(zoom, CONFIG_FILE);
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
    }
}
