package net.seedbase.waypoint;

import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A place picked on the map is tracked without being a structure. */
class MarkerWaypointTest {
    @AfterEach
    void clear() {
        WaypointManager.getInstance().clearWaypoint();
    }

    @Test
    void markersHaveTheirOwnIconAndNoStructureType() {
        WaypointManager.getInstance().setWaypoint(null, WaypointManager.MARKER_NAME, 98, 66, -69, StructureType.Dimension.OVERWORLD);
        WaypointManager.Waypoint marker = WaypointManager.getInstance().getActiveWaypoint();
        assertTrue(marker.isMarker());
        assertEquals("textures/icons/marker-icon.png", WaypointHudRenderer.iconFor(marker).getPath());
        assertFalse(StructureCalculator.isSurfaceStructure(marker.type()));
    }

    @Test
    void structuresAreNoMarkers() {
        WaypointManager.getInstance().setWaypoint(StructureType.VILLAGE, "Village", 0, 64, 0, StructureType.Dimension.OVERWORLD);
        assertFalse(WaypointManager.getInstance().getActiveWaypoint().isMarker());
    }
}
