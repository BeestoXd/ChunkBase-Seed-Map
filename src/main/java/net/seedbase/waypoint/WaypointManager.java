package net.seedbase.waypoint;

import net.minecraft.core.BlockPos;
import net.seedbase.core.StructureType;

public final class WaypointManager {
    private static final WaypointManager INSTANCE = new WaypointManager();

    public record Waypoint(
            StructureType type,
            String name,
            int x,
            int y,
            int z,
            StructureType.Dimension dimension,
            long createdTime,
            /** For a biome pin: the block its /locate biome search ran from, so the map can pin the same patches again. */
            BlockPos biomeSearchOrigin
    ) {
        /** Whether this marks a place picked on the map rather than a structure or biome. */
        public boolean isMarker() {
            return type == null && MARKER_NAME.equals(name);
        }
    }

    public static final String MARKER_NAME = "Marker";

    private Waypoint activeWaypoint = null;
    private long trackedSeed = 0L;
    private String trackedContextKey = null;
    private boolean hasTrackedSeed = false;

    private WaypointManager() {}

    public static WaypointManager getInstance() {
        return INSTANCE;
    }

    public synchronized Waypoint getActiveWaypoint() {
        return activeWaypoint;
    }

    public synchronized void setWaypoint(StructureType type, String name, int x, int y, int z, StructureType.Dimension dimension) {
        setWaypoint(type, name, x, y, z, dimension, null);
    }

    public synchronized void setWaypoint(StructureType type, String name, int x, int y, int z, StructureType.Dimension dimension,
                                         BlockPos biomeSearchOrigin) {
        this.activeWaypoint = new Waypoint(type, name, x, y, z, dimension, System.currentTimeMillis(),
                biomeSearchOrigin == null ? null : biomeSearchOrigin.immutable());
        trySyncXaero(name, x, y, z);
    }

    public synchronized void clearWaypoint() {
        this.activeWaypoint = null;
    }

    /**
     * Clears any active tracked waypoint when switching to a new seed or a different world/server
     * context, while preserving the waypoint when disconnecting and rejoining the same world & seed.
     *
     * @return {@code true} if an active waypoint was cleared.
     */
    public synchronized boolean onSeedActive(long seed, String worldContextKey) {
        if (seed == 0L) {
            boolean hadWaypoint = (this.activeWaypoint != null);
            this.activeWaypoint = null;
            this.trackedSeed = 0L;
            this.trackedContextKey = null;
            this.hasTrackedSeed = false;
            return hadWaypoint;
        }
        if (!hasTrackedSeed) {
            this.trackedSeed = seed;
            this.trackedContextKey = worldContextKey;
            this.hasTrackedSeed = true;
            return false;
        }
        boolean contextChanged = this.trackedContextKey != null
                && worldContextKey != null
                && !this.trackedContextKey.equalsIgnoreCase(worldContextKey);
        if (this.trackedSeed == seed && !contextChanged) {
            if (this.trackedContextKey == null && worldContextKey != null) {
                this.trackedContextKey = worldContextKey;
            }
            return false;
        }
        boolean hadWaypoint = (this.activeWaypoint != null);
        this.activeWaypoint = null;
        this.trackedSeed = seed;
        this.trackedContextKey = worldContextKey;
        this.hasTrackedSeed = true;
        return hadWaypoint;
    }

    public synchronized boolean isWaypointAt(int x, int z) {
        return activeWaypoint != null && activeWaypoint.x() == x && activeWaypoint.z() == z;
    }

    /**
     * Integrates with Xaero Minimap if loaded on the client.
     */
    private void trySyncXaero(String name, int x, int y, int z) {
        try {
            Class<?> supportMods = Class.forName("xaero.map.mods.SupportMods");
            java.lang.reflect.Method minimapMethod = supportMods.getMethod("minimap");
            boolean hasMinimap = (boolean) minimapMethod.invoke(null);
            if (hasMinimap) {
                Object xaeroMinimap = supportMods.getField("xaeroMinimap").get(null);
                if (xaeroMinimap != null) {
                    java.lang.reflect.Method createTemp = xaeroMinimap.getClass().getMethod("createTempWaypoint", int.class, int.class, int.class, double.class, boolean.class);
                    createTemp.invoke(xaeroMinimap, x, y, z, 1.0, false);
                }
            }
        } catch (Throwable ignored) {
            // Xaero not present or different version; SeedBase's native HUD handles it independently
        }
    }
}
