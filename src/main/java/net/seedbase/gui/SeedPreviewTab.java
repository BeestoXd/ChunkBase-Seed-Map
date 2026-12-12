package net.seedbase.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.tabs.GridLayoutTab;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.seedbase.core.SeedFinder;

import java.util.OptionalLong;

/**
 * The Preview tab of the Create New World screen: opens the seed map for the seed typed in the World tab,
 * rolls a random seed, or opens the seed finder. Whatever seed is previewed is written back into the World
 * tab, so the world that gets created is the one that was looked at.
 */
public final class SeedPreviewTab extends GridLayoutTab {
    public static final Component TITLE = Component.literal("Preview");
    /** Index of this tab in the Create World tab bar (Game, World, More, Preview). */
    public static final int TAB_INDEX = 3;

    private static boolean reselectOnInit = false;

    private final CreateWorldScreen screen;
    private final StringWidget seedLine;
    private final MultiLineTextWidget notes;

    public SeedPreviewTab(CreateWorldScreen screen) {
        this.screen = screen;
        Font font = Minecraft.getInstance().font;
        GridLayout.RowHelper helper = this.layout.columnSpacing(10).rowSpacing(8).createRowHelper(2);
        this.seedLine = helper.addChild(new StringWidget(308, 9, Component.empty(), font), 2);
        helper.addChild(Button.builder(Component.literal("Open Map Preview"), b -> openPreview()).width(308).build(), 2);
        helper.addChild(Button.builder(Component.literal("Random Seed"), b -> randomSeed()).width(149).build());
        helper.addChild(Button.builder(Component.literal("Seed Finder..."), b -> openFinder()).width(149).build());
        this.notes = helper.addChild(new MultiLineTextWidget(Component.empty(), font).setMaxWidth(308), 2);
        WorldCreationUiState uiState = screen.getUiState();
        uiState.addListener(state -> refresh());
        refresh();
    }

    /**
     * Shows the Create World screen again on its Preview tab, rebuilt so the World tab's seed box shows the
     * current seed: a screen that was shown before is not initialised again when it is shown anew.
     */
    public static void returnTo(CreateWorldScreen screen) {
        Minecraft.getInstance().setScreenAndShow(screen);
        reselectOnInit = true;
        ((net.seedbase.mixin.ScreenInvoker) screen).seedbase$rebuildWidgets();
    }

    /** True once, right after {@link #returnTo} rebuilt the Create World screen. */
    public static boolean consumeReselect() {
        boolean r = reselectOnInit;
        reselectOnInit = false;
        return r;
    }

    private void refresh() {
        WorldCreationUiState uiState = screen.getUiState();
        String typed = uiState.getSeed();
        OptionalLong seed = WorldOptions.parseSeed(typed);
        seedLine.setMessage(Component.literal(seed.isPresent()
                ? "Seed: " + seed.getAsLong()
                : "Seed: Random (a seed is picked when you open the preview)"));
        StringBuilder note = new StringBuilder();
        Holder<WorldPreset> preset = uiState.getWorldType().preset();
        if (preset == null || !preset.is(WorldPresets.NORMAL)) {
            note.append("The preview always shows the Default world type.");
        }
        if (!uiState.isGenerateStructures()) {
            if (!note.isEmpty()) note.append(' ');
            note.append("Generate Structures is off, so the structures on the map won't be in this world.");
        }
        if (seed.isPresent() && seed.getAsLong() == 0L) {
            if (!note.isEmpty()) note.append(' ');
            note.append("Seed 0 can't be previewed.");
        }
        notes.setMessage(Component.literal(note.toString()));
    }

    /** The seed the world will get, picking and filling in a random one when the seed box is empty. */
    private long seedForPreview() {
        WorldCreationUiState uiState = screen.getUiState();
        OptionalLong seed = WorldOptions.parseSeed(uiState.getSeed());
        if (seed.isPresent()) {
            return seed.getAsLong();
        }
        long random = randomNonZeroSeed();
        uiState.setSeed(Long.toString(random));
        return random;
    }

    static long randomNonZeroSeed() {
        long seed;
        do {
            seed = WorldOptions.randomSeed();
        } while (seed == 0L);
        return seed;
    }

    private void openPreview() {
        long seed = seedForPreview();
        if (seed == 0L) {
            refresh();
            return;
        }
        SeedFinder.stop();
        Minecraft.getInstance().setScreenAndShow(SeedMapScreen.preview(screen, seed));
    }

    private void randomSeed() {
        screen.getUiState().setSeed(Long.toString(randomNonZeroSeed()));
        // Rebuild the screen so the World tab's seed box shows the new seed too.
        returnTo(screen);
    }

    private void openFinder() {
        Minecraft.getInstance().setScreenAndShow(new SeedFinderScreen(screen));
    }
}
