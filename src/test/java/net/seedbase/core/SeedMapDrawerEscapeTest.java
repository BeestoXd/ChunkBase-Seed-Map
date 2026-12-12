package net.seedbase.core;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.KeyEvent;
import net.seedbase.gui.SeedMapScreen;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Escape closes the Features drawer before the Seed Map itself (issue #31). */
class SeedMapDrawerEscapeTest {
    static boolean screenClosed;

    /** Records onClose() instead of switching screens. */
    static class ProbeScreen extends SeedMapScreen {
        @Override
        public void onClose() {
            screenClosed = true;
        }
    }

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    /** Screen's constructor needs a running client; the Escape path only reads plain fields. */
    private static SeedMapScreen newScreen() throws Exception {
        Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
        SeedMapScreen screen = (SeedMapScreen) unsafe.allocateInstance(ProbeScreen.class);
        Field zoom = SeedMapScreen.class.getDeclaredField("zoom");
        zoom.setAccessible(true);
        zoom.setDouble(screen, 0.8);
        return screen;
    }

    @Test
    void escapeClosesFeaturesDrawerBeforeTheMap() throws Exception {
        SeedMapScreen screen = newScreen();
        Field drawer = SeedMapScreen.class.getDeclaredField("filterDrawerOpen");
        drawer.setAccessible(true);
        drawer.setBoolean(screen, true);

        KeyEvent esc = new KeyEvent(InputConstants.KEY_ESCAPE, 0, 0, false);

        screenClosed = false;
        assertTrue(screen.keyPressed(esc));
        assertFalse(screenClosed, "Escape closed the map while the Features drawer was open");
        assertFalse(drawer.getBoolean(screen), "Features drawer is still open after Escape");

        screen.keyPressed(esc);
        assertTrue(screenClosed, "second Escape should close the map");
    }
}
