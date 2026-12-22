package net.seedbase.gui.map;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Shared look of the map's text, tooltips and boxes. */
public final class MapStyle {
    /** Behind text that lies on the map. */
    public static final int TEXT_BACKDROP = 0x66000000;
    /** Behind tooltips, menus and lists. */
    public static final int PANEL = 0xC8000000;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int GREY = 0xFFA0A0A0;
    public static final int DARK_GREY = 0xFF555555;
    public static final int BORDER = 0xFFA0A0A0;

    private static final int TOOLTIP_PAD_X = 10;
    private static final int TOOLTIP_PAD_TOP = 6;
    private static final int TOOLTIP_LINE = 10;
    private static final int TOOLTIP_OFFSET_X = 12;
    private static final int TOOLTIP_OFFSET_Y = 10;
    private static final int TOOLTIP_MAX_WIDTH = 200;

    private MapStyle() {}

    /** White text centered on x, on a dark strip that reaches from one pixel above to two below it. */
    public static void centeredLine(GuiGraphicsExtractor context, Font font, String text, int centerX, int y, int color) {
        int left = centerX - font.width(text) / 2;
        context.fill(left - 2, y - 2, left + font.width(text) + 2, y + font.lineHeight, TEXT_BACKDROP);
        context.text(font, text, left, y, color, true);
    }

    /** A further line right under another one, so their strips touch without overlapping. */
    public static void centeredLineBelow(GuiGraphicsExtractor context, Font font, String text, int centerX, int y, int color) {
        int left = centerX - font.width(text) / 2;
        context.fill(left - 2, y - 1, left + font.width(text) + 2, y + font.lineHeight, TEXT_BACKDROP);
        context.text(font, text, left, y, color, true);
    }

    /** Tooltip beside the mouse, kept on screen. */
    public static void tooltip(GuiGraphicsExtractor context, Font font, Component text, int mouseX, int mouseY) {
        tooltip(context, font, text, mouseX, mouseY, TOOLTIP_MAX_WIDTH);
    }

    public static void tooltip(GuiGraphicsExtractor context, Font font, Component text, int mouseX, int mouseY, int maxWidth) {
        List<FormattedCharSequence> lines = font.split(text, maxWidth);
        int width = 0;
        for (FormattedCharSequence line : lines) width = Math.max(width, font.width(line));
        width += TOOLTIP_PAD_X * 2;
        int height = lines.size() * TOOLTIP_LINE + TOOLTIP_LINE;
        int x = mouseX + TOOLTIP_OFFSET_X;
        if (x + width > context.guiWidth()) x = Math.max(0, mouseX - TOOLTIP_OFFSET_X - width);
        int y = mouseY + TOOLTIP_OFFSET_Y;
        if (y + height > context.guiHeight()) y = Math.max(0, Math.min(mouseY - 8, context.guiHeight()) - height);
        context.fill(x, y, x + width, y + height, PANEL);
        for (int i = 0; i < lines.size(); i++) {
            context.text(font, lines.get(i), x + TOOLTIP_PAD_X, y + TOOLTIP_PAD_TOP + i * TOOLTIP_LINE, WHITE, true);
        }
    }

    /** Dark box with a thin border. */
    public static void box(GuiGraphicsExtractor context, int x, int y, int width, int height, int fill, int border) {
        context.fill(x, y, x + width, y + height, border);
        context.fill(x + 1, y + 1, x + width - 1, y + height - 1, fill);
    }

    /** Border only, for boxes the map shows through. */
    public static void frame(GuiGraphicsExtractor context, int x, int y, int width, int height, int fill, int border) {
        context.fill(x, y, x + width, y + 1, border);
        context.fill(x, y + height - 1, x + width, y + height, border);
        context.fill(x, y + 1, x + 1, y + height - 1, border);
        context.fill(x + width - 1, y + 1, x + width, y + height - 1, border);
        context.fill(x + 1, y + 1, x + width - 1, y + height - 1, fill);
    }

    public static String fit(Font font, String text, int width) {
        if (font.width(text) <= width) return text;
        String shortened = text;
        while (!shortened.isEmpty() && font.width(shortened + "..") > width) {
            shortened = shortened.substring(0, shortened.length() - 1);
        }
        return shortened + "..";
    }
}
