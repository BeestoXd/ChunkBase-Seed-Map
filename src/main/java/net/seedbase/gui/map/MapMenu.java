package net.seedbase.gui.map;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

/** The list of options that opens on a right click: a title, greyed out facts and clickable rows. */
public final class MapMenu {
    public static final int WIDTH = 151;
    private static final int ROW = 11;
    private static final int SEPARATOR = 0xFF323232;
    private static final int HOVERED = 0xFF323232;
    public static final int PLAIN_TITLE = 0xFF606060;

    /** @param action null for a row that only informs */
    private record Row(String text, Runnable action) {}

    private final String title;
    private final int titleColor;
    private final List<Row> rows = new ArrayList<>();
    private int x;
    private int y;

    public MapMenu(String title, int titleColor) {
        this.title = title;
        this.titleColor = titleColor;
    }

    public MapMenu info(String text) {
        rows.add(new Row(text, null));
        return this;
    }

    public MapMenu option(String text, Runnable action) {
        rows.add(new Row(text, action));
        return this;
    }

    public int height() {
        return (rows.size() + 1) * ROW + 1;
    }

    /** Opens with a corner at the mouse, on whichever side has room. */
    public void openAt(double mouseX, double mouseY, int screenWidth, int screenHeight) {
        x = (int) mouseX;
        y = (int) mouseY;
        if (x + WIDTH > screenWidth) x = Math.max(0, x - WIDTH);
        if (y + height() > screenHeight) y = Math.max(0, screenHeight - height());
    }

    public boolean contains(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + WIDTH && mouseY >= y && mouseY < y + height();
    }

    private int rowAt(double mouseX, double mouseY) {
        if (!contains(mouseX, mouseY)) return -1;
        return (int) (mouseY - y - 1) / ROW - 1;
    }

    /** Runs the option under the mouse. Returns false when there is none, so the menu can stay open. */
    public boolean click(double mouseX, double mouseY) {
        int row = rowAt(mouseX, mouseY);
        if (row < 0 || row >= rows.size() || rows.get(row).action == null) return false;
        rows.get(row).action.run();
        return true;
    }

    public void draw(GuiGraphicsExtractor context, Font font, int mouseX, int mouseY) {
        int inner = WIDTH - 2;
        MapStyle.frame(context, x, y, WIDTH, height(), 0, MapStyle.WHITE);
        context.fill(x + 1, y + 1, x + 1 + inner, y + ROW, titleColor);
        drawText(context, font, title, y + 2, MapStyle.WHITE);
        int hovered = rowAt(mouseX, mouseY);
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            int top = y + (i + 1) * ROW;
            context.fill(x + 1, top, x + 1 + inner, top + 1, SEPARATOR);
            context.fill(x + 1, top + 1, x + 1 + inner, top + ROW, i == hovered && row.action != null ? HOVERED : MapStyle.PANEL);
            drawText(context, font, row.text, top + 2, row.action != null ? MapStyle.WHITE : MapStyle.GREY);
        }
    }

    private void drawText(GuiGraphicsExtractor context, Font font, String text, int textY, int color) {
        String shown = MapStyle.fit(font, text, WIDTH - 4);
        context.text(font, shown, x + (WIDTH - font.width(shown)) / 2, textY, color, true);
    }
}
