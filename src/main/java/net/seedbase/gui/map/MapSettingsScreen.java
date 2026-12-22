package net.seedbase.gui.map;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.config.SeedConfigManager.MapOptions;
import net.seedbase.core.ServerRules;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Switches of the map in two columns, over the darkened map. */
public final class MapSettingsScreen extends Screen {
    private static final int BUTTON_WIDTH = 200;
    private static final int ROW = 24;

    private final Screen parent;
    private final Consumer<GuiGraphicsExtractor> backdrop;
    private int placed;

    /** @param backdrop draws the map this screen lies on */
    public MapSettingsScreen(Screen parent, Consumer<GuiGraphicsExtractor> backdrop) {
        super(Component.literal("SeedBase World Map Settings"));
        this.parent = parent;
        this.backdrop = backdrop;
    }

    @Override
    protected void init() {
        placed = 0;
        MapOptions options = SeedConfigManager.mapOptions();
        toggle("Real Blocks", () -> options.realBlocks, on -> options.realBlocks = on);
        toggle("3D View When Zoomed In", () -> options.view3d, on -> options.view3d = on);
        toggle("Structure Locator", SeedConfigManager::isStructureLocatorOn, SeedConfigManager::setStructureLocatorOn, ServerRules.Feature.SEED_MAP);
        toggle("Structures On Minimap", () -> options.minimapStructures, on -> options.minimapStructures = on);
        toggle("Completed Structures", () -> CompletedManager.getInstance().isShowCompleted(), on -> {
            if (CompletedManager.getInstance().isShowCompleted() != on) CompletedManager.getInstance().toggleShowCompleted();
        });
        toggle("Entity Radar", () -> options.entityRadar, on -> options.entityRadar = on, ServerRules.Feature.RADAR);
        toggle("Cave Mode", () -> options.caveMode, on -> options.caveMode = on, ServerRules.Feature.CAVES);
        toggle("Cursor Coordinates", () -> options.cursorCoordinates, on -> options.cursorCoordinates = on);
        toggle("Minimap", SeedConfigManager::isMinimapEnabled, SeedConfigManager::setMinimapEnabled, ServerRules.Feature.MINIMAP);
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                .bounds((width - BUTTON_WIDTH) / 2, height - 48, BUTTON_WIDTH, 20).build());
    }

    private void toggle(String name, BooleanSupplier value, Consumer<Boolean> set) {
        toggle(name, value, set, null);
    }

    /** @param feature what a server can turn off here, or null */
    private void toggle(String name, BooleanSupplier value, Consumer<Boolean> set, ServerRules.Feature feature) {
        boolean allowed = feature == null || ServerRules.allows(feature);
        int x = width / 2 + (placed % 2 == 0 ? -BUTTON_WIDTH - 5 : 5);
        int y = 48 + placed / 2 * ROW;
        placed++;
        Component text = allowed ? label(name, value.getAsBoolean()) : Component.literal(name + ": OFF (server)");
        Button toggle = Button.builder(text, button -> {
            set.accept(!value.getAsBoolean());
            SeedConfigManager.save();
            button.setMessage(label(name, value.getAsBoolean()));
        }).bounds(x, y, BUTTON_WIDTH, 20).build();
        toggle.active = allowed;
        addRenderableWidget(toggle);
    }

    private static Component label(String name, boolean on) {
        return Component.literal(name + ": " + (on ? "ON" : "OFF"));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor context) {
        backdrop.accept(context);
        context.fill(0, 0, width, height, 0xB0000000);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        super.extractRenderState(context);
        context.centeredText(font, title, width / 2, 28, MapStyle.WHITE);
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
