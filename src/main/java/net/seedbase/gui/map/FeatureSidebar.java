package net.seedbase.gui.map;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.seedbase.gui.StructureIconRenderer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The list on the right edge of the map in which structures and biomes are switched on and off: names with icons, a
 * set to choose from, a filter, and a row of small buttons.
 */
public final class FeatureSidebar {
    /** One line of the list. */
    public record Entry(String name, Identifier icon, boolean on, Runnable toggle) {}

    /** What the list shows; the map decides what a set is and what switching does. */
    public interface Content {
        List<String> sets();

        List<Entry> entries(int set);

        void switchAll(int set, boolean on);
    }

    private static final int WIDTH = 152;
    private static final int ROW = 16;
    private static final int ICON = 12;
    private static final int ROW_HOVERED = 0xE0202020;
    private static final int NAME_BACKDROP = 0x99000000;

    private final Font font;
    private final Content content;
    private final EditBox filter;
    private final List<MapButton> buttons;
    private int set;
    private boolean choosingSet;
    private int scroll;
    private int width;
    private int height;

    public FeatureSidebar(Font font, Content content) {
        this.font = font;
        this.content = content;
        this.filter = new EditBox(font, 0, 0, WIDTH - 2, 20, Component.literal("Filter"));
        this.filter.setHint(Component.literal("Filter Structures...").withColor(0x555555));
        this.filter.setResponder(text -> scroll = 0);
        this.buttons = new ArrayList<>();
    }

    /** The text field, for the screen to handle like its own widgets. */
    public EditBox filter() {
        return filter;
    }

    public void place(int screenWidth, int screenHeight, List<MapButton> extraButtons) {
        width = screenWidth;
        height = screenHeight;
        filter.setX(left() + 1);
        filter.setY(height - 42);
        buttons.clear();
        buttons.add(new MapButton(left() - 1, height - 20, MapButton.SIZE, MapIcon.ALL_ON, () -> true,
                () -> Component.literal("Show everything in this list that is not slow to find"), reverse -> content.switchAll(set, true)));
        buttons.add(new MapButton(left() + 19, height - 20, MapButton.SIZE, MapIcon.ALL_OFF, () -> true,
                () -> Component.literal("Hide everything in this list"), reverse -> content.switchAll(set, false)));
        buttons.addAll(extraButtons);
    }

    public int left() {
        return width - 173;
    }

    private int right() {
        return left() + WIDTH;
    }

    private int listBottom() {
        return height - 60;
    }

    /** Rows for names between the two scroll rows. */
    private int visibleRows() {
        return Math.max(1, (listBottom() - 24) / ROW - 2);
    }

    private List<Entry> shown() {
        String wanted = filter.getValue().trim().toLowerCase(Locale.ROOT);
        List<Entry> all = content.entries(set);
        if (wanted.isEmpty()) return all;
        return all.stream().filter(e -> e.name().toLowerCase(Locale.ROOT).contains(wanted)).toList();
    }

    public boolean contains(double mouseX, double mouseY) {
        return mouseX >= left() - 1 && mouseX < width - MapButton.SIZE && mouseY >= listBottom() - (visibleRows() + 2) * ROW;
    }

    public void draw(GuiGraphicsExtractor context, int mouseX, int mouseY) {
        List<Entry> entries = shown();
        int rows = visibleRows();
        int maxScroll = Math.max(0, entries.size() - rows);
        scroll = Math.clamp(scroll, 0, maxScroll);
        int count = Math.min(rows, entries.size());
        int top = listBottom() - (count + 2) * ROW;

        if (!choosingSet) {
            drawRow(context, "[Go Up]", null, top, scroll > 0, rowHovered(mouseX, mouseY, top));
            for (int i = 0; i < count; i++) {
                Entry entry = entries.get(scroll + i);
                int y = top + (i + 1) * ROW;
                drawRow(context, entry.name(), entry, y, entry.on(), rowHovered(mouseX, mouseY, y));
            }
            int last = listBottom() - ROW;
            drawRow(context, "[Go Down]", null, last, scroll < maxScroll, rowHovered(mouseX, mouseY, last));
        }

        List<String> sets = content.sets();
        int setY = height - 56;
        if (choosingSet) {
            for (int i = 0; i < sets.size(); i++) {
                drawSet(context, sets.get(i), setY - (sets.size() - i) * 11, mouseX, mouseY);
            }
        }
        drawSet(context, sets.get(set), setY, mouseX, mouseY);
        filter.extractRenderState(context);
        MapButton hovered = buttonAt(mouseX, mouseY);
        for (MapButton button : buttons) button.draw(context, button == hovered);
        if (hovered != null) MapStyle.tooltip(context, font, hovered.tooltip().get(), mouseX, mouseY);
    }

    private void drawSet(GuiGraphicsExtractor context, String name, int y, int mouseX, int mouseY) {
        boolean hovered = mouseX >= left() && mouseX < right() && mouseY >= y && mouseY < y + 11;
        MapStyle.frame(context, left(), y, WIDTH, 12, hovered ? ROW_HOVERED : MapStyle.PANEL, MapStyle.BORDER);
        context.text(font, name, left() + (WIDTH - font.width(name)) / 2, y + 2, MapStyle.WHITE, true);
    }

    private boolean rowHovered(int mouseX, int mouseY, int y) {
        return !choosingSet && mouseX >= left() && mouseX < right() && mouseY >= y && mouseY < y + ROW;
    }

    private void drawRow(GuiGraphicsExtractor context, String name, Entry entry, int y, boolean on, boolean hovered) {
        int textRight = right() - ICON - 6;
        int textX = textRight - font.width(name);
        context.fill(textX - 4, y + 2, textRight + 3, y + ROW - 1, hovered ? ROW_HOVERED : NAME_BACKDROP);
        context.text(font, name, textX, y + 5, on ? MapStyle.WHITE : 0xFF808080, true);
        int iconX = right() - ICON;
        if (entry != null) {
            StructureIconRenderer.renderIcon(context, entry.icon(), iconX, y + 2, ICON, ICON, false, false);
            if (!entry.on()) context.fill(iconX, y + 2, iconX + ICON, y + 2 + ICON, 0xA0202020);
        } else {
            drawArrow(context, iconX + 6, y + 8, name.equals("[Go Up]"), on);
        }
    }

    private static void drawArrow(GuiGraphicsExtractor context, int x, int y, boolean up, boolean on) {
        for (int i = 0; i < 4; i++) {
            int row = up ? y - 2 + i : y + 1 - i;
            context.fill(x - i, row, x + i + 1, row + 1, on ? MapStyle.WHITE : MapStyle.DARK_GREY);
        }
    }

    private MapButton buttonAt(double mouseX, double mouseY) {
        for (MapButton button : buttons) {
            if (button.contains(mouseX, mouseY)) return button;
        }
        return null;
    }

    /** Handles a click anywhere on the map. Returns whether the list used it. */
    public boolean click(double mouseX, double mouseY, boolean reverse) {
        MapButton button = buttonAt(mouseX, mouseY);
        if (button != null) {
            button.action().click(reverse);
            return true;
        }
        int setY = height - 56;
        boolean inColumn = mouseX >= left() && mouseX < right();
        if (inColumn && mouseY >= setY && mouseY < setY + 12) {
            choosingSet = !choosingSet;
            return true;
        }
        if (choosingSet) {
            int count = content.sets().size();
            int row = Math.floorDiv((int) mouseY - (setY - count * 11), 11);
            choosingSet = false;
            if (inColumn && row >= 0 && row < count) {
                set = row;
                scroll = 0;
                return true;
            }
        }
        List<Entry> entries = shown();
        int count = Math.min(visibleRows(), entries.size());
        int top = listBottom() - (count + 2) * ROW;
        if (!inColumn || mouseY < top || mouseY >= listBottom()) return contains(mouseX, mouseY) && mouseY >= listBottom();
        int row = ((int) mouseY - top) / ROW;
        if (row == 0) {
            scroll -= visibleRows() - 1;
        } else if (row == count + 1) {
            scroll += visibleRows() - 1;
        } else {
            entries.get(Math.clamp(scroll, 0, Math.max(0, entries.size() - count)) + row - 1).toggle().run();
        }
        return true;
    }

    public boolean scroll(double mouseX, double mouseY, double amount) {
        if (!contains(mouseX, mouseY)) return false;
        scroll -= (int) Math.signum(amount) * 2;
        return true;
    }
}
