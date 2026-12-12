package net.seedbase.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.network.chat.Component;
import net.seedbase.core.BiomeLocator;
import net.seedbase.core.SeedFinder;
import net.seedbase.core.StructureType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds seeds for a new world: the player lists conditions (a structure or a biome within some distance of
 * spawn, or a biome at spawn), and random seeds are checked on a background thread until enough match. A
 * found seed can be previewed on the map or used for the world being created.
 */
public final class SeedFinderScreen extends Screen {
    private static final int HEADER_HEIGHT = 44;
    private static final int FOOTER_HEIGHT = 24;
    private static final int ROW_HEIGHT = 24;
    private static final int MAX_CONDITIONS = 5;
    private static final int MAX_RESULTS = 50;
    private static final int BG_COLOR = 0xFF14171C;
    private static final int BAR_COLOR = 0xFF181B20;
    private static final int ROW_BG = 0xFF1D232C;
    private static final int BORDER_DEFAULT = 0xFF64748B;
    private static final int TEXT_PRIMARY = 0xFFF1F5F9;
    private static final int TEXT_SECONDARY = 0xFFCBD5E1;
    private static final int TEXT_MUTED = 0xFF94A3B8;
    private static final int TEXT_ACCENT = 0xFF93C5FD;
    private static final int TEXT_ERROR = 0xFFFECACA;

    /** Conditions stay while the game runs, so the finder opens the way it was left. */
    private static final List<SeedFinder.Condition> CONDITIONS = new ArrayList<>(List.of(
            SeedFinder.Condition.structure(StructureType.VILLAGE, 500)));

    private final CreateWorldScreen createScreen;
    private Runnable pendingNavigation = null;
    private int shownResults = -1;
    private boolean shownRunning = false;
    private int resultPage = 0;

    public SeedFinderScreen(CreateWorldScreen createScreen) {
        super(Component.literal("Seed Finder"));
        this.createScreen = createScreen;
    }

    private static boolean running() {
        SeedFinder.Search s = SeedFinder.current();
        return s != null && s.isRunning();
    }

    @Override
    protected void init() {
        boolean busy = running() || pendingNavigation != null;
        shownRunning = running();
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose()).bounds(12, 8, 56, 20).build());

        int y = HEADER_HEIGHT + 20;
        int x = 12;
        int targetW = Math.max(100, Math.min(170, width - 24 - 70 - 104 - 24 - 12));
        for (int i = 0; i < CONDITIONS.size(); i++) {
            final int index = i;
            SeedFinder.Condition c = CONDITIONS.get(i);
            Button kind = Button.builder(Component.literal(c.kind() == SeedFinder.Kind.STRUCTURE ? "Structure" : "Biome"),
                    b -> toggleKind(index)).bounds(x, y, 70, 20).build();
            Button target = Button.builder(Component.literal(c.targetName()), b -> pickTarget(index))
                    .bounds(x + 74, y, targetW, 20).build();
            Button radius = Button.builder(Component.literal(radiusLabel(c.radius())), b -> cycleRadius(index))
                    .bounds(x + 78 + targetW, y, 100, 20).build();
            Button remove = Button.builder(Component.literal("x"), b -> {
                CONDITIONS.remove(index);
                rebuildWidgets();
            }).bounds(x + 182 + targetW, y, 20, 20).build();
            for (Button b : List.of(kind, target, radius, remove)) {
                b.active = !busy;
                addRenderableWidget(b);
            }
            y += ROW_HEIGHT;
        }

        Button add = Button.builder(Component.literal("+ Add Condition"), b -> {
            CONDITIONS.add(SeedFinder.Condition.biome(BiomeLocator.byId("plains").orElseThrow(), 500));
            rebuildWidgets();
        }).bounds(x, y + 2, 110, 20).build();
        add.active = !busy && CONDITIONS.size() < MAX_CONDITIONS;
        addRenderableWidget(add);

        Button search = Button.builder(Component.literal(shownRunning ? "Stop" : "Find Seeds"), b -> {
            if (running()) {
                SeedFinder.stop();
            } else if (!CONDITIONS.isEmpty()) {
                resultPage = 0;
                SeedFinder.start(CONDITIONS, MAX_RESULTS);
            }
            rebuildWidgets();
        }).bounds(x + 114, y + 2, 90, 20).build();
        search.active = pendingNavigation == null && (shownRunning || !CONDITIONS.isEmpty());
        addRenderableWidget(search);

        // Found seeds, newest last, a page at a time.
        List<SeedFinder.Result> results = results();
        shownResults = results.size();
        int listTop = resultsTop();
        int perPage = resultsPerPage();
        int pages = Math.max(1, (results.size() + perPage - 1) / perPage);
        resultPage = Math.min(resultPage, pages - 1);
        int from = resultPage * perPage;
        for (int i = from; i < Math.min(results.size(), from + perPage); i++) {
            SeedFinder.Result r = results.get(i);
            int rowY = listTop + (i - from) * ROW_HEIGHT;
            Button use = Button.builder(Component.literal("Use"), b -> useSeed(r.seed()))
                    .bounds(width - 12 - 40 - 4 - 60, rowY + 2, 40, 18).build();
            Button preview = Button.builder(Component.literal("Preview"), b -> previewSeed(r.seed()))
                    .bounds(width - 12 - 60, rowY + 2, 60, 18).build();
            use.active = pendingNavigation == null;
            preview.active = pendingNavigation == null;
            addRenderableWidget(use);
            addRenderableWidget(preview);
        }
        if (pages > 1) {
            Button prev = Button.builder(Component.literal("<"), b -> {
                resultPage--;
                rebuildWidgets();
            }).bounds(width - 12 - 44, height - FOOTER_HEIGHT + 2, 20, 20).build();
            Button next = Button.builder(Component.literal(">"), b -> {
                resultPage++;
                rebuildWidgets();
            }).bounds(width - 12 - 20, height - FOOTER_HEIGHT + 2, 20, 20).build();
            prev.active = resultPage > 0;
            next.active = resultPage < pages - 1;
            addRenderableWidget(prev);
            addRenderableWidget(next);
        }
    }

    private int resultsTop() {
        return HEADER_HEIGHT + 20 + CONDITIONS.size() * ROW_HEIGHT + 2 + 20 + 18;
    }

    private int resultsPerPage() {
        return Math.max(1, (height - FOOTER_HEIGHT - resultsTop() - 4) / ROW_HEIGHT);
    }

    private static List<SeedFinder.Result> results() {
        SeedFinder.Search s = SeedFinder.current();
        return s == null ? List.of() : s.results();
    }

    private static String radiusLabel(int radius) {
        return radius == 0 ? "At spawn" : "Within " + radius;
    }

    private void toggleKind(int index) {
        SeedFinder.Condition c = CONDITIONS.get(index);
        CONDITIONS.set(index, c.kind() == SeedFinder.Kind.STRUCTURE
                ? SeedFinder.Condition.biome(BiomeLocator.byId("plains").orElseThrow(), c.radius())
                : SeedFinder.Condition.structure(StructureType.VILLAGE, c.radius()));
        rebuildWidgets();
    }

    private void cycleRadius(int index) {
        SeedFinder.Condition c = CONDITIONS.get(index);
        int[] radii = SeedFinder.RADII;
        int at = 0;
        for (int i = 0; i < radii.length; i++) {
            if (radii[i] == c.radius()) at = i;
        }
        int next = radii[(at + 1) % radii.length];
        if (c.kind() == SeedFinder.Kind.STRUCTURE && next == 0) next = radii[1];
        CONDITIONS.set(index, c.kind() == SeedFinder.Kind.STRUCTURE
                ? SeedFinder.Condition.structure(c.structure(), c.variant(), next)
                : SeedFinder.Condition.biome(c.biome(), next));
        rebuildWidgets();
    }

    /** A structure pick: the type and, for structures with kinds, the kind (null for any). */
    private record StructurePick(StructureType type, String variant) {}

    private void pickTarget(int index) {
        SeedFinder.Condition c = CONDITIONS.get(index);
        if (c.kind() == SeedFinder.Kind.STRUCTURE) {
            List<SeedFinderPickScreen.Option> options = new ArrayList<>();
            for (StructureType t : SeedFinder.searchableStructures()) {
                List<SeedFinder.Variant> variants = SeedFinder.variantsOf(t);
                // Slow features take seconds per seed (see SeedFinder#isSlow); say so where they are picked.
                String slow = SeedFinder.isSlow(t) ? " §7(slow)" : "";
                if (variants.isEmpty()) {
                    options.add(SeedFinderPickScreen.Option.leaf(t.getDisplayName() + slow, t.getIconTexture(), new StructurePick(t, null)));
                    continue;
                }
                List<SeedFinderPickScreen.Option> kinds = new ArrayList<>();
                kinds.add(SeedFinderPickScreen.Option.leaf(t.getDisplayName() + " (any)" + slow, t.getIconTexture(), new StructurePick(t, null)));
                for (SeedFinder.Variant v : variants) {
                    kinds.add(SeedFinderPickScreen.Option.leaf(v.label() + slow, v.icon(), new StructurePick(t, v.id())));
                }
                options.add(SeedFinderPickScreen.Option.group(t.getDisplayName() + slow, t.getIconTexture(), kinds));
            }
            minecraft.setScreenAndShow(new SeedFinderPickScreen(this, "Pick a structure", options,
                    new StructurePick(c.structure(), c.variant()), picked -> {
                        StructurePick pick = (StructurePick) picked;
                        CONDITIONS.set(index, SeedFinder.Condition.structure(pick.type(), pick.variant(), c.radius()));
                    }));
        } else {
            List<SeedFinderPickScreen.Option> options = new ArrayList<>();
            for (BiomeLocator.BiomeEntry b : BiomeLocator.biomes(StructureType.Dimension.OVERWORLD)) {
                options.add(SeedFinderPickScreen.Option.leaf(b.displayName(), b.icon(), b));
            }
            minecraft.setScreenAndShow(new SeedFinderPickScreen(this, "Pick a biome", options, c.biome(), picked ->
                    CONDITIONS.set(index, SeedFinder.Condition.biome((BiomeLocator.BiomeEntry) picked, c.radius()))));
        }
    }

    /** Leaves once the search thread has stopped: the map and the finder share the biome provider's state. */
    private void navigateWhenIdle(Runnable navigation) {
        SeedFinder.stop();
        if (SeedFinder.isIdle()) {
            navigation.run();
        } else {
            pendingNavigation = navigation;
            rebuildWidgets();
        }
    }

    private void useSeed(long seed) {
        navigateWhenIdle(() -> {
            createScreen.getUiState().setSeed(Long.toString(seed));
            SeedPreviewTab.returnTo(createScreen);
        });
    }

    private void previewSeed(long seed) {
        navigateWhenIdle(() -> minecraft.setScreenAndShow(SeedMapScreen.preview(this, seed)));
    }

    @Override
    public void onClose() {
        navigateWhenIdle(() -> SeedPreviewTab.returnTo(createScreen));
    }

    @Override
    public void tick() {
        super.tick();
        if (pendingNavigation != null && SeedFinder.isIdle()) {
            Runnable nav = pendingNavigation;
            pendingNavigation = null;
            nav.run();
            return;
        }
        if (results().size() != shownResults || running() != shownRunning) {
            rebuildWidgets();
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context) {
        context.fill(0, 0, width, height, BG_COLOR);
        context.fill(0, 0, width, HEADER_HEIGHT, BAR_COLOR);
        context.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, BORDER_DEFAULT);
        context.text(font, Component.literal("§lSeed Finder"), 78, 14, TEXT_PRIMARY, true);
        context.text(font, Component.literal(statusLine()), 12, 30, statusColor(), true);

        context.text(font, Component.literal("§lConditions §7(distances from world spawn)"), 12, HEADER_HEIGHT + 7, TEXT_SECONDARY, true);
        if (CONDITIONS.isEmpty()) {
            context.text(font, Component.literal("No conditions: add at least one."), 12, HEADER_HEIGHT + 26, TEXT_MUTED, true);
        }

        List<SeedFinder.Result> results = results();
        int listTop = resultsTop();
        context.text(font, Component.literal("§lFound seeds"), 12, listTop - 12, TEXT_SECONDARY, true);
        int perPage = resultsPerPage();
        int from = resultPage * perPage;
        if (results.isEmpty()) {
            context.text(font, Component.literal(running() ? "Searching..." : "No seeds found yet."), 12, listTop + 6, TEXT_MUTED, true);
        }
        for (int i = from; i < Math.min(results.size(), from + perPage); i++) {
            SeedFinder.Result r = results.get(i);
            int rowY = listTop + (i - from) * ROW_HEIGHT;
            context.fill(8, rowY, width - 8, rowY + ROW_HEIGHT - 2, ROW_BG);
            context.text(font, Component.literal("§l" + r.seed()), 14, rowY + 3, TEXT_PRIMARY, true);
            StringBuilder hits = new StringBuilder();
            for (SeedFinder.Hit h : r.hits()) {
                if (!hits.isEmpty()) hits.append("  ·  ");
                hits.append(h.label()).append(h.distance() == 0 ? " at spawn" : " " + h.distance() + " m");
            }
            String line = font.plainSubstrByWidth(hits.toString(), Math.max(40, width - 12 - 108 - 22));
            context.text(font, Component.literal(line), 14, rowY + 13, TEXT_ACCENT, false);
        }

        context.fill(0, height - FOOTER_HEIGHT, width, height, BAR_COLOR);
        context.fill(0, height - FOOTER_HEIGHT, width, height - FOOTER_HEIGHT + 1, BORDER_DEFAULT);
        String footer = "Spawn is the vanilla spawn chunk; Default world type only.";
        context.text(font, Component.literal(font.plainSubstrByWidth(footer, width - 80)), 12, height - FOOTER_HEIGHT + 8, TEXT_MUTED, true);

        super.extractRenderState(context);
    }

    private String statusLine() {
        if (pendingNavigation != null) return "Stopping the search...";
        SeedFinder.Search s = SeedFinder.current();
        if (s == null) return "Add conditions, then press Find Seeds.";
        if (s.error() != null) return "Search failed: " + s.error();
        String counts = String.format(Locale.ROOT, "%,d seeds checked  ·  %.1f seeds/s  ·  %d found",
                s.checked(), s.seedsPerSecond(), s.results().size());
        return (s.isRunning() ? "Searching...  " : "Stopped.  ") + counts;
    }

    private int statusColor() {
        SeedFinder.Search s = SeedFinder.current();
        return s != null && s.error() != null ? TEXT_ERROR : TEXT_SECONDARY;
    }
}
