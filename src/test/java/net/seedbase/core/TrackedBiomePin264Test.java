package net.seedbase.core;

import net.minecraft.core.BlockPos;
import net.seedbase.gui.SeedMapScreen;
import net.seedbase.waypoint.WaypointManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A tracked biome pin keeps its place on the map after the player moves (issue #44). */
class TrackedBiomePin264Test {
    private static final long SEED = -5932460175600377930L;
    private static final BiomeLocator.BiomeEntry PLAINS = BiomeLocator.byId("plains").orElseThrow();
    private static final BlockPos TRACKED_FROM = new BlockPos(402, 96, -669);
    private static final BlockPos WALKED_TO = new BlockPos(408, 96, -672);

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    @AfterEach
    void clearWaypoint() {
        WaypointManager.getInstance().clearWaypoint();
    }

    private static List<BlockPos> plainsPins(BlockPos origin, int centerX, int centerZ) {
        int r = 1536;
        return BiomeLocator.locateAll(SEED, List.of(PLAINS), origin, centerX - r, centerZ - r, centerX + r, centerZ + r, () -> false)
                .stream().map(BiomeLocator.BiomePin::pos).toList();
    }

    private static BlockPos nearestTo(List<BlockPos> pins, BlockPos origin) {
        return pins.stream().min(Comparator.comparingLong(p -> BiomeLocator.spiralOrder(
                Math.floorDiv(p.getX() - origin.getX(), 32), Math.floorDiv(p.getZ() - origin.getZ(), 32)))).orElseThrow();
    }

    @Test
    void trackedPinIsPinnedAgainAfterThePlayerMoves() {
        BlockPos tracked = nearestTo(plainsPins(TRACKED_FROM, 512, -512), TRACKED_FROM);
        assertEquals(new BlockPos(370, 96, -669), tracked, "nearest plains pin is what /locate biome prints");

        // Searching from where the player stands now pins every patch somewhere else, so the old pin is gone.
        assertFalse(plainsPins(WALKED_TO, 512, -512).contains(tracked));

        WaypointManager.getInstance().setWaypoint(StructureType.BIOME, PLAINS.displayName(),
                tracked.getX(), tracked.getY(), tracked.getZ(), StructureType.Dimension.OVERWORLD, TRACKED_FROM);
        WaypointManager.Waypoint wp = WaypointManager.getInstance().getActiveWaypoint();
        BlockPos origin = SeedMapScreen.biomeSearchOrigin(wp, StructureType.Dimension.OVERWORLD, WALKED_TO);
        assertEquals(TRACKED_FROM, origin);
        // The map has been panned since, so the search box differs too.
        assertTrue(plainsPins(origin, 1024, -1024).contains(tracked), "tracked pin moved");
        assertTrue(plainsPins(origin, 0, 0).contains(tracked), "tracked pin moved");
    }

    @Test
    void searchFollowsThePlayerWhenNoBiomePinIsTrackedThere() {
        assertSame(WALKED_TO, SeedMapScreen.biomeSearchOrigin(null, StructureType.Dimension.OVERWORLD, WALKED_TO));

        WaypointManager.getInstance().setWaypoint(StructureType.BIOME, PLAINS.displayName(), 370, 96, -669,
                StructureType.Dimension.OVERWORLD, TRACKED_FROM);
        WaypointManager.Waypoint biomeWp = WaypointManager.getInstance().getActiveWaypoint();
        assertSame(WALKED_TO, SeedMapScreen.biomeSearchOrigin(biomeWp, StructureType.Dimension.NETHER, WALKED_TO));

        WaypointManager.getInstance().setWaypoint(StructureType.VILLAGE, "Village", 100, 70, 100, StructureType.Dimension.OVERWORLD);
        WaypointManager.Waypoint villageWp = WaypointManager.getInstance().getActiveWaypoint();
        assertSame(WALKED_TO, SeedMapScreen.biomeSearchOrigin(villageWp, StructureType.Dimension.OVERWORLD, WALKED_TO));
    }

    @Test
    void trackedWaypointIsDrawnWhenNoPinCarriesIt() throws Exception {
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        SeedMapScreen screen = (SeedMapScreen) unsafe.allocateInstance(SeedMapScreen.class);
        set(screen, SeedMapScreen.class, "zoom", 1.0);
        set(screen, SeedMapScreen.class, "centerX", 400.0);
        set(screen, SeedMapScreen.class, "centerZ", -700.0);
        set(screen, SeedMapScreen.class, "currentDimension", StructureType.Dimension.OVERWORLD);
        set(screen, net.minecraft.client.gui.screens.Screen.class, "width", 800);
        set(screen, net.minecraft.client.gui.screens.Screen.class, "height", 600);
        Method fallback = SeedMapScreen.class.getDeclaredMethod("withTrackedFallback", List.class);
        fallback.setAccessible(true);

        assertTrue(((List<?>) fallback.invoke(screen, List.of())).isEmpty(), "nothing tracked, nothing drawn");

        WaypointManager.getInstance().setWaypoint(StructureType.BIOME, PLAINS.displayName(), 370, 96, -669,
                StructureType.Dimension.OVERWORLD, TRACKED_FROM);
        List<?> markers = (List<?>) fallback.invoke(screen, List.of());
        assertEquals(1, markers.size());
        Object marker = markers.get(0);
        assertEquals(true, accessor(marker, "tracked"));
        assertEquals(400 + (370 - 400), accessor(marker, "screenX"));
        assertEquals(300 + (-669 + 700), accessor(marker, "screenY"));
        StructureCalculator.StructureLocation loc = (StructureCalculator.StructureLocation) accessor(marker, "anchor");
        assertEquals(PLAINS.icon(), loc.getIcon());
        assertEquals("Plains", loc.displayName());

        // Not drawn from another dimension's map.
        set(screen, SeedMapScreen.class, "currentDimension", StructureType.Dimension.NETHER);
        assertTrue(((List<?>) fallback.invoke(screen, List.of())).isEmpty());
    }

    private static void set(Object target, Class<?> owner, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Object accessor(Object record, String name) throws Exception {
        Method m = record.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(record);
    }
}
