package net.seedbase.gui.preview;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.Layout;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.StructureType;
import net.seedbase.gui.SeedFinderScreen;
import net.seedbase.gui.SeedMapScreen;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/** "Preview" tab of the Create New World screen: a map of the world its settings would create. */
public final class SeedPreviewTab implements Tab {
    public static final Component TITLE = Component.literal("Preview");
    private static final int MARGIN = 10;
    private static final int GAP = 4;
    private static final int BUTTON_HEIGHT = 20;
    private static final int MAX_BUTTON_WIDTH = 110;
    private static final List<String> LONGEST_LABELS = List.of("Overworld", "Structures: OFF", "Random Seed", "Seed Finder", "Spawn", "Full Map");

    private final WorldCreationUiState state;
    private final CreateWorldScreen screen;
    private final GridLayout layout = new GridLayout();
    private final PreviewMap map = new LiveMap();
    private final Button dimensionButton;
    private final Button structuresButton;
    private final List<Button> buttons;
    private StructureType.Dimension dimension = StructureType.Dimension.OVERWORLD;

    public SeedPreviewTab(CreateWorldScreen screen) {
        this.state = screen.getUiState();
        this.screen = screen;
        this.dimensionButton = Button.builder(Component.empty(), b -> {
            StructureType.Dimension[] all = StructureType.Dimension.values();
            dimension = all[(dimension.ordinal() + 1) % all.length];
            map.goToSpawn();
            refresh();
        }).build();
        this.structuresButton = Button.builder(Component.empty(), b -> {
            SeedConfigManager.setStructureLocatorOn(!SeedConfigManager.isStructureLocatorOn());
            refresh();
        }).tooltip(Tooltip.create(Component.literal("Show structures. Choose which ones in Full Map."))).build();
        Button randomSeed = Button.builder(Component.literal("Random Seed"), b -> {
            state.setSeed(Long.toString(randomSeed()));
            map.goToSpawn();
            refresh();
        }).build();
        Button finder = Button.builder(Component.literal("Seed Finder"), b -> openFinder())
                .tooltip(Tooltip.create(Component.literal("Search for a seed with the structures and biomes you want near spawn."))).build();
        Button spawn = Button.builder(Component.literal("Spawn"), b -> map.goToSpawn())
                .tooltip(Tooltip.create(Component.literal("Go back to the world spawn."))).build();
        Button fullMap = Button.builder(Component.literal("Full Map"), b -> openFullMap())
                .tooltip(Tooltip.create(Component.literal("The whole screen, with the structure list and the 3D view."))).build();
        this.buttons = List.of(dimensionButton, structuresButton, randomSeed, finder, spawn, fullMap);
        refresh();
    }

    /** Reads the world's settings again before every frame, whichever tab they were changed in. */
    private final class LiveMap extends PreviewMap {
        @Override
        protected void extractWidgetRenderState(net.minecraft.client.gui.GuiGraphicsExtractor context) {
            refresh();
            super.extractWidgetRenderState(context);
        }
    }

    private long seed() {
        return state.getSettings().options().seed();
    }

    private void refresh() {
        SeedConfigManager.startDimension(dimension);
        map.show(seed(), dimension);
        map.setNotice(notice());
        dimensionButton.setMessage(Component.literal(dimension.getDisplayName()));
        structuresButton.setMessage(Component.literal("Structures: " + (SeedConfigManager.isStructureLocatorOn() ? "ON" : "OFF")));
    }

    private String notice() {
        var preset = state.getWorldType().preset();
        if (preset != null && !preset.is(WorldPresets.NORMAL)) {
            return "This is the Default world type. A " + state.getWorldType().describePreset().getString() + " world looks different.";
        }
        if (SeedConfigManager.isStructureLocatorOn() && !state.isGenerateStructures()) {
            return "Generate Structures is off, so villages and other buildings will be missing.";
        }
        return null;
    }

    /** A random seed other than 0, which stands for "no seed" throughout the mod. */
    private static long randomSeed() {
        long seed;
        do {
            seed = WorldOptions.randomSeed();
        } while (seed == 0L);
        return seed;
    }

    /** Goes back to the Create New World screen, which is still on this tab. */
    public static void returnTo(CreateWorldScreen screen) {
        Minecraft.getInstance().setScreenAndShow(screen);
    }

    private void openFinder() {
        map.stop();
        Minecraft.getInstance().setScreenAndShow(new SeedFinderScreen(screen));
    }

    private void openFullMap() {
        if (seed() == 0L) return;
        Minecraft.getInstance().setScreenAndShow(SeedMapScreen.preview(screen, seed(), dimension, map.centerX(), map.centerZ()));
    }

    @Override
    public void visitChildren(Consumer<AbstractWidget> visitor) {
        buttons.forEach(visitor);
        visitor.accept(map);
    }

    @Override
    public void doLayout(ScreenRectangle area) {
        int left = area.left() + MARGIN;
        int available = area.width() - 2 * MARGIN;
        int gaps = GAP * (buttons.size() - 1);
        var font = Minecraft.getInstance().font;
        int[] labels = LONGEST_LABELS.stream().mapToInt(label -> font.width(label) + 8).toArray();
        int[] widths = buttonWidths(labels, available - gaps);
        int x = area.left() + (area.width() - IntStream.of(widths).sum() - gaps) / 2;
        int y = area.top() + 6;
        for (int i = 0; i < widths.length; i++) {
            buttons.get(i).setRectangle(widths[i], BUTTON_HEIGHT, x, y);
            x += widths[i] + GAP;
        }
        int mapTop = y + BUTTON_HEIGHT + 6;
        map.setRectangle(available, Math.max(40, area.bottom() - 6 - mapTop), left, mapTop);
    }

    /** Equal widths, unless a label would not fit: then every button gets its label's width plus the same share of the rest. */
    static int[] buttonWidths(int[] labels, int available) {
        int equal = Math.min(MAX_BUTTON_WIDTH, available / labels.length);
        if (IntStream.of(labels).allMatch(label -> label <= equal)) {
            return IntStream.of(labels).map(label -> equal).toArray();
        }
        int share = Math.floorDiv(available - IntStream.of(labels).sum(), labels.length);
        return IntStream.of(labels).map(label -> Math.max(20, label + share)).toArray();
    }

    @Override
    public Layout getLayout() {
        return layout;
    }
}
