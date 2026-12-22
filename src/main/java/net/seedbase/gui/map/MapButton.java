package net.seedbase.gui.map;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * A borderless icon button on the edge of the map.
 *
 * @param on      whether the feature behind it is on; the icon turns dark when it is off
 * @param tooltip shown under the mouse
 * @param action  what a click does; the argument is true for a right click or a click with Shift held
 */
public record MapButton(int x, int y, int size, MapIcon icon, BooleanSupplier on, Supplier<Component> tooltip, Action action) {
    public static final int SIZE = 20;

    @FunctionalInterface
    public interface Action {
        void click(boolean reverse);
    }

    public boolean contains(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + size && mouseY >= y && mouseY < y + size;
    }

    public void draw(GuiGraphicsExtractor context, boolean hovered) {
        int inset = (size - 16) / 2;
        icon.draw(context, x + inset, y + inset, on.getAsBoolean(), hovered);
    }
}
