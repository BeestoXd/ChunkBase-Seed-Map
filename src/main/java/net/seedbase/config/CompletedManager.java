package net.seedbase.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.seedbase.core.StructureType;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;

/**
 * Persists completed structure markers to {@code config/seedbase/completed.json}.
 * Markers survive exiting/rejoining worlds and game restarts as long as the active seed
 * remains the same, and are cleared automatically when switching to a different seed.
 */
public final class CompletedManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final class InstanceHolder {
        private static final CompletedManager INSTANCE = new CompletedManager(resolveDefaultConfigFile());
    }

    private record CompletedKey(long seed, StructureType.Dimension dimension, int blockX, int blockZ) {}

    private final Path configFile;
    private final Set<String> completedLocations = new HashSet<>();
    private volatile Set<CompletedKey> fastKeysSnapshot = Set.of();
    private volatile boolean hasUnparsedKeys = false;
    private volatile boolean showCompleted = true;
    private long trackedSeed = 0L;
    private boolean hasTrackedSeed = false;

    CompletedManager(Path configFile) {
        this.configFile = configFile;
        load();
    }

    private static Path resolveDefaultConfigFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("seedbase").resolve("completed.json");
    }

    public static CompletedManager getInstance() {
        return InstanceHolder.INSTANCE;
    }

    private static String makeKey(long seed, StructureType.Dimension dimension, int blockX, int blockZ) {
        return seed + ":" + (dimension != null ? dimension.name() : "OVERWORLD") + ":" + blockX + ":" + blockZ;
    }

    private static CompletedKey parseKey(String raw) {
        if (raw == null) return null;
        int c1 = raw.indexOf(':');
        if (c1 <= 0) return null;
        int c2 = raw.indexOf(':', c1 + 1);
        if (c2 <= c1 + 1) return null;
        int c3 = raw.indexOf(':', c2 + 1);
        if (c3 <= c2 + 1 || raw.indexOf(':', c3 + 1) != -1) return null;
        try {
            long seed = Long.parseLong(raw, 0, c1, 10);
            StructureType.Dimension dim = StructureType.Dimension.valueOf(raw.substring(c1 + 1, c2));
            int x = Integer.parseInt(raw, c2 + 1, c3, 10);
            int z = Integer.parseInt(raw, c3 + 1, raw.length(), 10);
            return new CompletedKey(seed, dim, x, z);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void rebuildFastSnapshotLocked() {
        if (completedLocations.isEmpty()) {
            fastKeysSnapshot = Set.of();
            hasUnparsedKeys = false;
            return;
        }
        Set<CompletedKey> parsed = new HashSet<>(completedLocations.size());
        boolean unparsed = false;
        for (String raw : completedLocations) {
            CompletedKey ck = parseKey(raw);
            if (ck != null) {
                parsed.add(ck);
            } else {
                unparsed = true;
            }
        }
        fastKeysSnapshot = parsed.isEmpty() ? Set.of() : Set.copyOf(parsed);
        hasUnparsedKeys = unparsed;
    }

    /**
     * Synchronizes completed state with the newly active world seed.
     *
     * @return {@code true} if existing completed markers were cleared because the seed changed.
     */
    public synchronized boolean onSeedActive(long seed) {
        if (seed == 0L) {
            return false;
        }
        return syncActiveSeedLocked(seed);
    }

    private boolean syncActiveSeedLocked(long seed) {
        if (!hasTrackedSeed) {
            this.trackedSeed = seed;
            this.hasTrackedSeed = true;
            if (pruneForSeedLocked(seed)) {
                rebuildFastSnapshotLocked();
            }
            save();
            return false;
        }
        if (this.trackedSeed == seed) {
            return false;
        }
        boolean hadCompleted = !completedLocations.isEmpty();
        completedLocations.clear();
        rebuildFastSnapshotLocked();
        this.trackedSeed = seed;
        this.hasTrackedSeed = true;
        save();
        return hadCompleted;
    }

    private boolean pruneForSeedLocked(long seed) {
        String prefix = seed + ":";
        return completedLocations.removeIf(key -> key == null || !key.startsWith(prefix));
    }

    public boolean isCompleted(long seed, StructureType.Dimension dimension, int blockX, int blockZ) {
        if (seed == 0L) {
            return false;
        }
        Set<CompletedKey> snap = fastKeysSnapshot;
        if (!snap.isEmpty()) {
            StructureType.Dimension dim = (dimension != null) ? dimension : StructureType.Dimension.OVERWORLD;
            if (snap.contains(new CompletedKey(seed, dim, blockX, blockZ))) {
                return true;
            }
        }
        if (hasUnparsedKeys) {
            synchronized (this) {
                return completedLocations.contains(makeKey(seed, dimension, blockX, blockZ));
            }
        }
        return false;
    }

    public synchronized void setCompleted(long seed, StructureType.Dimension dimension, int blockX, int blockZ, boolean completed) {
        if (seed == 0L) {
            return;
        }
        syncActiveSeedLocked(seed);
        String key = makeKey(seed, dimension, blockX, blockZ);
        if (completed) {
            completedLocations.add(key);
        } else {
            completedLocations.remove(key);
        }
        rebuildFastSnapshotLocked();
        save();
    }

    public synchronized boolean toggleCompleted(long seed, StructureType.Dimension dimension, int blockX, int blockZ) {
        if (seed == 0L) {
            return false;
        }
        syncActiveSeedLocked(seed);
        String key = makeKey(seed, dimension, blockX, blockZ);
        boolean newState;
        if (completedLocations.contains(key)) {
            completedLocations.remove(key);
            newState = false;
        } else {
            completedLocations.add(key);
            newState = true;
        }
        rebuildFastSnapshotLocked();
        save();
        return newState;
    }

    public synchronized long getTrackedSeed() {
        return trackedSeed;
    }

    public synchronized boolean hasTrackedSeed() {
        return hasTrackedSeed;
    }

    public synchronized int getCompletedCount() {
        return completedLocations.size();
    }

    public boolean isShowCompleted() {
        return showCompleted;
    }

    public synchronized void setShowCompleted(boolean show) {
        this.showCompleted = show;
        save();
    }

    public synchronized boolean toggleShowCompleted() {
        this.showCompleted = !this.showCompleted;
        save();
        return this.showCompleted;
    }

    public synchronized void load() {
        if (!Files.exists(configFile)) {
            return;
        }
        try (BufferedReader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            SaveData data = GSON.fromJson(reader, SaveData.class);
            if (data != null) {
                completedLocations.clear();
                if (data.completedLocations != null) {
                    completedLocations.addAll(data.completedLocations);
                }
                showCompleted = data.showCompleted;
                trackedSeed = data.trackedSeed;
                hasTrackedSeed = data.hasTrackedSeed || data.trackedSeed != 0L;
                rebuildFastSnapshotLocked();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized void save() {
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            SaveData data = new SaveData();
            data.completedLocations = new HashSet<>(completedLocations);
            data.showCompleted = showCompleted;
            data.trackedSeed = trackedSeed;
            data.hasTrackedSeed = hasTrackedSeed;

            Path tempFile = (parent != null)
                    ? parent.resolve(configFile.getFileName() + ".tmp")
                    : Path.of(configFile + ".tmp");
            try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            moveAtomically(tempFile, configFile);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static class SaveData {
        Set<String> completedLocations = new HashSet<>();
        boolean showCompleted = true;
        long trackedSeed = 0L;
        boolean hasTrackedSeed = false;
    }
}
