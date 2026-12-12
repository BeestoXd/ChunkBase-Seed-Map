package net.seedbase.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.IntConsumer;

/** A page of buttons to pick one structure or biome for a seed finder condition. */
final class SeedFinderPickScreen extends Screen {
    private static final int HEADER_HEIGHT = 36;
    private static final int BUTTON_W = 140;
    private static final int BUTTON_H = 20;
    private static final int GAP = 4;

    private final Screen parent;
    private final List<String> labels;
    private final IntConsumer onPick;
    private int page = 0;

    SeedFinderPickScreen(Screen parent, String title, List<String> labels, IntConsumer onPick) {
        super(Component.literal(title));
        this.parent = parent;
        this.labels = labels;
        this.onPick = onPick;
    }

    private int columns() {
        return Math.max(1, (width - 24 + GAP) / (BUTTON_W + GAP));
    }

    private int rowsPerPage() {
        return Math.max(1, (height - HEADER_HEIGHT - 40) / (BUTTON_H + GAP));
    }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose()).bounds(12, 8, 56, 20).build());
        int cols = columns();
        int perPage = cols * rowsPerPage();
        int pages = Math.max(1, (labels.size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        int gridW = cols * BUTTON_W + (cols - 1) * GAP;
        int x0 = (width - gridW) / 2;
        int from = page * perPage;
        for (int i = from; i < Math.min(labels.size(), from + perPage); i++) {
            final int index = i;
            int col = (i - from) % cols, row = (i - from) / cols;
            addRenderableWidget(Button.builder(Component.literal(labels.get(i)), b -> {
                onPick.accept(index);
                onClose();
            }).bounds(x0 + col * (BUTTON_W + GAP), HEADER_HEIGHT + 8 + row * (BUTTON_H + GAP), BUTTON_W, BUTTON_H).build());
        }
        if (pages > 1) {
            Button prev = Button.builder(Component.literal("< Prev"), b -> {
                page--;
                rebuildWidgets();
            }).bounds(width / 2 - 64, height - 28, 60, 20).build();
            Button next = Button.builder(Component.literal("Next >"), b -> {
                page++;
                rebuildWidgets();
            }).bounds(width / 2 + 4, height - 28, 60, 20).build();
            prev.active = page > 0;
            next.active = page < pages - 1;
            addRenderableWidget(prev);
            addRenderableWidget(next);
        }
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        context.fill(0, 0, width, height, 0xFF14171C);
        context.fill(0, 0, width, HEADER_HEIGHT, 0xFF181B20);
        context.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, 0xFF64748B);
        context.text(font, Component.literal("§l" + getTitle().getString()), 78, 14, 0xFFF1F5F9, true);
        super.extractRenderState(context);
    }
}
