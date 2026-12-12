package net.seedbase.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Picks the structure or biome of a seed finder condition from a searchable list with icons. A structure that
 * comes in kinds is a group that opens like a dropdown, listing "any" first and then each kind (#64).
 */
final class SeedFinderPickScreen extends Screen {
    /** A row: a leaf carries the value it picks; a group carries its children and no value. */
    record Option(String label, Identifier icon, Object value, List<Option> children, String subtitle) {
        static Option leaf(String label, Identifier icon, Object value) {
            return new Option(label, icon, value, List.of(), null);
        }

        static Option group(String label, Identifier icon, List<Option> children) {
            return new Option(label, icon, null, List.copyOf(children), null);
        }

        /** A second, dimmer line under the label, as the presets use for their description. */
        Option withSubtitle(String text) {
            return new Option(label, icon, value, children, text);
        }

        boolean isGroup() {
            return !children.isEmpty();
        }
    }

    private record Row(Option option, int depth) {}

    private static final int HEADER_HEIGHT = 36;
    private static final int ROW_H_PLAIN = 20;
    private static final int ROW_H_TWO_LINES = 30;
    private static final int ICON = 16;

    private final Screen parent;
    private final List<Option> options;
    private final Object current;
    private final Consumer<Object> onPick;
    private final Set<String> expanded = new HashSet<>();
    private EditBox search;
    private String query = "";
    private double scroll = 0;
    private final int rowH;

    SeedFinderPickScreen(Screen parent, String title, List<Option> options, Object current, Consumer<Object> onPick) {
        super(Component.literal(title));
        this.parent = parent;
        this.options = options;
        this.current = current;
        this.onPick = onPick;
        this.rowH = options.stream().anyMatch(o -> o.subtitle() != null) ? ROW_H_TWO_LINES : ROW_H_PLAIN;
        // Open the group holding the current pick, like a dropdown showing what is selected.
        for (Option o : options) {
            for (Option c : o.children()) {
                if (Objects.equals(c.value(), current)) expanded.add(o.label());
            }
        }
    }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose()).bounds(12, 8, 56, 20).build());
        int searchX = Math.min(width - 12 - 160, Math.max(78 + font.width("§l" + getTitle().getString()) + 12, width / 2 - 80));
        search = new EditBox(font, searchX, 8, Math.max(80, width - 12 - searchX), 20, Component.literal("Search"));
        search.setHint(Component.literal("Search..."));
        search.setValue(query);
        search.setResponder(value -> {
            query = value;
            scroll = 0;
        });
        addRenderableWidget(search);
        setInitialFocus(search);
    }

    private List<Row> rows() {
        String q = query.trim().toLowerCase(Locale.ROOT);
        List<Row> out = new ArrayList<>();
        for (Option o : options) {
            boolean selfMatch = q.isEmpty() || o.label().toLowerCase(Locale.ROOT).contains(q);
            if (!o.isGroup()) {
                if (selfMatch) out.add(new Row(o, 0));
                continue;
            }
            List<Option> kids = new ArrayList<>();
            for (Option c : o.children()) {
                if (selfMatch || c.label().toLowerCase(Locale.ROOT).contains(q)) kids.add(c);
            }
            if (kids.isEmpty()) continue;
            out.add(new Row(o, 0));
            // While searching, groups with a matching kind open by themselves.
            if (expanded.contains(o.label()) || !q.isEmpty()) {
                for (Option c : kids) out.add(new Row(c, 1));
            }
        }
        return out;
    }

    private int listLeft() {
        return Math.max(12, (width - listWidth()) / 2);
    }

    private int listWidth() {
        return Math.min(320, width - 24);
    }

    private int listTop() {
        return HEADER_HEIGHT + 6;
    }

    private int listBottom() {
        return height - 8;
    }

    private double maxScroll(int rowCount) {
        return Math.max(0, rowCount * rowH - (listBottom() - listTop()));
    }

    private Row rowAt(double mouseX, double mouseY, List<Row> rows) {
        if (mouseX < listLeft() || mouseX > listLeft() + listWidth() || mouseY < listTop() || mouseY >= listBottom()) return null;
        int index = (int) Math.floor((mouseY - listTop() + scroll) / rowH);
        return index >= 0 && index < rows.size() ? rows.get(index) : null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        Row row = rowAt(event.x(), event.y(), rows());
        if (row == null) return false;
        Option o = row.option();
        if (o.isGroup()) {
            if (!expanded.remove(o.label())) expanded.add(o.label());
            scroll = Math.min(scroll, maxScroll(rows().size()));
        } else {
            onPick.accept(o.value());
            onClose();
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll = Math.max(0, Math.min(maxScroll(rows().size()), scroll - scrollY * rowH * 2));
        return true;
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        int mouseX = context.mouseX();
        int mouseY = context.mouseY();
        context.fill(0, 0, width, height, 0xFF14171C);
        context.fill(0, 0, width, HEADER_HEIGHT, 0xFF181B20);
        context.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, 0xFF64748B);
        context.text(font, Component.literal("§l" + getTitle().getString()), 78, 14, 0xFFF1F5F9, true);

        List<Row> rows = rows();
        scroll = Math.min(scroll, maxScroll(rows.size()));
        int left = listLeft(), w = listWidth(), top = listTop(), bottom = listBottom();
        context.fill(left - 2, top - 2, left + w + 2, bottom + 2, 0xFF1D232C);
        if (rows.isEmpty()) {
            context.text(font, Component.literal("Nothing matches \"" + query + "\""), left + 8, top + 8, 0xFF94A3B8, true);
        }
        Row hovered = rowAt(mouseX, mouseY, rows);
        context.enableScissor(left, top, left + w, bottom);
        for (int i = 0; i < rows.size(); i++) {
            int y = top + i * rowH - (int) Math.round(scroll);
            if (y + rowH < top || y > bottom) continue;
            Row row = rows.get(i);
            Option o = row.option();
            boolean selected = !o.isGroup() && Objects.equals(o.value(), current);
            if (selected) {
                context.fill(left, y, left + w, y + rowH, 0xFF2B3A4F);
            } else if (row == hovered) {
                context.fill(left, y, left + w, y + rowH, 0xFF252D38);
            }
            int x = left + 6 + row.depth() * 16;
            if (o.icon() != null) {
                StructureIconRenderer.renderIcon(context, o.icon(), x, y + (rowH - ICON) / 2, ICON, ICON, false);
            }
            int textY = o.subtitle() != null ? y + 5 : y + (rowH - 8) / 2;
            context.text(font, Component.literal(o.label()), x + ICON + 6, textY, o.isGroup() || o.subtitle() != null ? 0xFFF1F5F9 : 0xFFCBD5E1, true);
            if (o.subtitle() != null) {
                int room = w - (x - left) - ICON - 12;
                String sub = o.subtitle();
                if (font.width(sub) > room) {
                    sub = font.plainSubstrByWidth(sub, room - font.width("...")).stripTrailing() + "...";
                }
                context.text(font, Component.literal(sub), x + ICON + 6, y + 17, 0xFF94A3B8, false);
            }
            if (o.isGroup()) {
                boolean open = expanded.contains(o.label()) || !query.isBlank();
                context.text(font, Component.literal(open ? "▲" : "▼"), left + w - 14, y + (rowH - 8) / 2, 0xFF94A3B8, true);
            } else if (selected) {
                context.text(font, Component.literal("§a✔"), left + w - 14, y + (rowH - 8) / 2, 0xFF22C55E, true);
            }
        }
        context.disableScissor();
        double max = maxScroll(rows.size());
        if (max > 0) {
            int trackH = bottom - top;
            int thumbH = Math.max(16, (int) (trackH * (trackH / (double) (rows.size() * rowH))));
            int thumbY = top + (int) ((trackH - thumbH) * (scroll / max));
            context.fill(left + w + 4, thumbY, left + w + 7, thumbY + thumbH, 0xFF64748B);
        }
        super.extractRenderState(context);
    }
}
