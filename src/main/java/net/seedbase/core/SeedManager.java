package net.seedbase.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.waypoint.WaypointManager;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class SeedManager {
    private static final SeedManager INSTANCE = new SeedManager();

    private long activeSeed = 0L;
    private boolean hasSeed = false;
    private boolean singleplayer = false;
    private String currentServerAddress = null;
    private String currentWorldContextKey = null;
    private long queryPendingUntil = 0L;
    private final List<Consumer<Long>> listeners = new ArrayList<>();

    private SeedManager() {
        SeedConfigManager.load();
    }

    public static SeedManager getInstance() {
        return INSTANCE;
    }

    public void markQueryPending() {
        this.queryPendingUntil = System.currentTimeMillis() + 4000;
    }

    public boolean isQueryPending() {
        return System.currentTimeMillis() < queryPendingUntil;
    }

    public void clearQueryPending() {
        this.queryPendingUntil = 0L;
    }

    public void addListener(Consumer<Long> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<Long> listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        for (Consumer<Long> listener : listeners) {
            try {
                listener.accept(activeSeed);
            } catch (Exception ignored) {}
        }
    }

    /** The seed to work with, or 0 while there is none or the server has turned the seed map off. */
    public long getActiveSeed() {
        return ServerRules.allows(ServerRules.Feature.SEED_MAP) ? activeSeed : 0L;
    }

    public boolean hasActiveSeed() {
        return hasSeed && ServerRules.allows(ServerRules.Feature.SEED_MAP);
    }

    public boolean isSingleplayer() {
        return singleplayer;
    }

    private boolean applySeedState(long seed, boolean syncCompleted) {
        boolean changed = (this.activeSeed != seed) || (this.hasSeed != (seed != 0L));
        this.activeSeed = seed;
        this.hasSeed = (seed != 0L);

        boolean clearedCompleted = false;
        if (syncCompleted) {
            if (seed != 0L) {
                clearedCompleted = CompletedManager.getInstance().onSeedActive(seed);
            }
            WaypointManager.getInstance().onSeedActive(seed, currentWorldContextKey);
        }

        if (changed) {
            notifyListeners();
        }
        return clearedCompleted;
    }

    public void setActiveSeed(long seed, boolean persist) {
        switchActiveSeed(seed, persist);
    }

    /**
     * Applies an active seed (optionally persisting it for the current world/server context)
     * and notifies {@link CompletedManager} so completed markers reset if the seed changed.
     *
     * @return {@code true} if existing completed markers were cleared due to a seed change.
     */
    public boolean switchActiveSeed(long seed, boolean persist) {
        if (persist && seed != 0L) {
            if (currentWorldContextKey != null) {
                SeedConfigManager.setSeedForServer(currentWorldContextKey, seed);
            } else if (currentServerAddress != null) {
                SeedConfigManager.setSeedForServer(currentServerAddress, seed);
            } else {
                SeedConfigManager.setLastManualSeed(seed);
            }
        }

        return applySeedState(seed, true);
    }

    /** Uses a seed for looking at a world that does not exist yet. Nothing is saved and no markers are touched. */
    public void startPreview(long seed) {
        applySeedState(seed, false);
    }

    public void endPreview() {
        applySeedState(0L, false);
    }

    public void clearActiveSeed() {
        if (currentWorldContextKey != null) {
            SeedConfigManager.removeSeedForServer(currentWorldContextKey);
        } else if (currentServerAddress != null) {
            SeedConfigManager.removeSeedForServer(currentServerAddress);
        } else {
            SeedConfigManager.setLastManualSeed(0L);
        }
        WaypointManager.getInstance().onSeedActive(0L, null);
        applySeedState(0L, false);
    }

    public void onDisconnect() {
        this.singleplayer = false;
        this.currentServerAddress = null;
        this.currentWorldContextKey = null;
        this.queryPendingUntil = 0L;
        applySeedState(0L, false);
    }

    private static String buildSingleplayerContextKey(IntegratedServer server, long worldSeed) {
        try {
            Path root = server.getWorldPath(LevelResource.ROOT);
            if (root != null) {
                return "sp:" + root.toAbsolutePath().normalize() + ":" + worldSeed;
            }
        } catch (Exception ignored) {}
        String levelName = server.getWorldData().getLevelName();
        return "sp:" + (levelName != null ? levelName : "world") + ":" + worldSeed;
    }

    /**
     * Finds and applies the world seed directly from the integrated server (Singleplayer only),
     * clearing any manual Set Seed override saved for that singleplayer world.
     */
    public boolean scanSingleplayerSeed(Minecraft client) {
        return scanSingleplayerSeedInternal(client) >= 0;
    }

    /**
     * @return {@code 1} if scanned and completed markers reset due to seed change,
     *         {@code 0} if scanned with no completed reset, {@code -1} if unavailable.
     */
    public int scanSingleplayerSeedWithResult(Minecraft client) {
        return scanSingleplayerSeedInternal(client);
    }

    private int scanSingleplayerSeedInternal(Minecraft client) {
        IntegratedServer server = client.getSingleplayerServer();
        if (server != null) {
            try {
                long seed = server.getLevel(Level.OVERWORLD).getSeed();
                this.singleplayer = true;
                this.currentServerAddress = null;
                this.currentWorldContextKey = buildSingleplayerContextKey(server, seed);
                SeedConfigManager.removeSeedOverrideOnly(this.currentWorldContextKey);
                boolean cleared = applySeedState(seed, true);
                return cleared ? 1 : 0;
            } catch (Exception ignored) {}
        }
        return -1;
    }

    public void updateWorldContext(Minecraft client) {
        IntegratedServer server = client.getSingleplayerServer();
        if (server != null) {
            this.singleplayer = true;
            this.currentServerAddress = null;
            try {
                long worldSeed = server.getLevel(Level.OVERWORLD).getSeed();
                String spKey = buildSingleplayerContextKey(server, worldSeed);
                this.currentWorldContextKey = spKey;
                Long manualOverride = SeedConfigManager.getSeedForServer(spKey);
                long resolved = (manualOverride != null && manualOverride != 0L) ? manualOverride : worldSeed;
                applySeedState(resolved, true);
            } catch (Exception ignored) {}
            return;
        }

        this.singleplayer = false;
        ServerData serverData = client.getCurrentServer();
        if (serverData != null) {
            this.currentServerAddress = serverData.ip;
            this.currentWorldContextKey = serverData.ip;
            Long cached = SeedConfigManager.getSeedForServer(serverData.ip);
            if (cached != null && cached != 0L) {
                applySeedState(cached, true);
                return;
            }
        } else {
            this.currentServerAddress = null;
            this.currentWorldContextKey = null;
        }

        long fallback = SeedConfigManager.getLastManualSeed();
        if (fallback != 0L) {
            applySeedState(fallback, true);
        } else {
            WaypointManager.getInstance().onSeedActive(0L, currentWorldContextKey);
            applySeedState(0L, false);
        }
    }

    public String getCurrentServerAddress() {
        return currentServerAddress;
    }
}
