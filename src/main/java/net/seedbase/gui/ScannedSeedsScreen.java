package net.seedbase.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.seedbase.core.SeedManager;
import net.seedbase.core.StructureDiskCache;
import net.seedbase.core.StructureType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Storage management screen listing world seeds currently cached on disk, showing total
 * region breakdown, disk usage size, and per-seed removal controls.
 */
public class ScannedSeedsScreen extends Screen {
    private enum LoadState {
        LOADING,
        READY,
        ERROR
    }

    private static final int HEADER_HEIGHT = 54;
    private static final int FOOTER_HEIGHT = 28;
    private static final int BG_COLOR = 0xFF14171C;
    private static final int BAR_COLOR = 0xFF181B20;
    private static final int ROW_BG = 0xFF1D232C;
    private static final int ROW_HOVER_BG = 0xFF252D38;
    private static final int BORDER_DEFAULT = 0xFF64748B;
    private static final int BORDER_FOCUS = 0xFF60A5FA;
    private static final int BORDER_ACTIVE = 0xFF22C55E;
    private static final int BORDER_ERROR = 0xFFF87171;
    private static final int TEXT_PRIMARY = 0xFFF1F5F9;
    private static final int TEXT_SECONDARY = 0xFFCBD5E1;
    private static final int TEXT_STRUCTURES = 0xFF93C5FD;
    private static final int TEXT_MUTED = 0xFF94A3B8;
    private static final int TEXT_ERROR = 0xFFFECACA;

    private final Screen parentScreen;
    private final ExecutorService diskWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-DiskCacheList");
        t.setDaemon(true);
        return t;
    });

    private LoadState loadState = LoadState.LOADING;
    private List<StructureDiskCache.ScannedSeedEntry> entries = Collections.emptyList();
    private String errorMessage = "";
    private final Set<Long> deletingSeeds = new HashSet<>();

    private boolean hasTriggeredInitialLoad = false;
    private boolean deletedAny = false;
    private boolean deletedActiveSeed = false;

    private Button backButton;
    private Button refreshButton;
    private Button emptyBackButton;
    private Button retryButton;
    private SeedListWidget seedList;

    private String statusNotification = "";
    private long notificationExpireTime = 0L;

    public ScannedSeedsScreen(Screen parentScreen) {
        super(Component.literal("Scanned Seeds Cache"));
        this.parentScreen = parentScreen;
    }

    @Override
    protected void init() {
        clearWidgets();

        int topY = 8;
        backButton = Button.builder(Component.literal("Back"), btn -> onClose())
                .bounds(12, topY, 56, 20)
                .build();
        addRenderableWidget(backButton);

        refreshButton = Button.builder(
                        Component.literal(loadState == LoadState.LOADING ? "Scanning" : "Refresh"),
                        btn -> triggerReload()
                )
                .bounds(width - 78, topY, 66, 20)
                .build();
        refreshButton.active = (loadState != LoadState.LOADING);
        addRenderableWidget(refreshButton);

        if (loadState == LoadState.READY && !entries.isEmpty()) {
            int listTop = HEADER_HEIGHT;
            int listHeight = Math.max(48, height - HEADER_HEIGHT - FOOTER_HEIGHT);
            double prevScroll = seedList != null ? seedList.scrollAmount() : 0.0;
            seedList = new SeedListWidget(minecraft, width, listHeight, listTop, 60);
            long activeSeed = SeedManager.getInstance().getActiveSeed();
            for (int i = 0; i < entries.size(); i++) {
                seedList.addSeedEntry(new SeedRowEntry(entries.get(i), activeSeed));
            }
            seedList.setScrollAmount(Math.min(prevScroll, seedList.maxScrollAmount()));
            addRenderableWidget(seedList);
        } else {
            seedList = null;
            if (loadState == LoadState.READY && entries.isEmpty()) {
                int cardY = computeStatusCardY();
                int btnW = 132;
                emptyBackButton = Button.builder(Component.literal("Back to Seed Map"), btn -> onClose())
                        .bounds((width - btnW) / 2, cardY + 72, btnW, 20)
                        .build();
                addRenderableWidget(emptyBackButton);
                retryButton = null;
            } else if (loadState == LoadState.ERROR) {
                int cardY = computeStatusCardY();
                int btnW = 86;
                retryButton = Button.builder(Component.literal("Retry"), btn -> triggerReload())
                        .bounds((width - btnW) / 2, cardY + 72, btnW, 20)
                        .build();
                addRenderableWidget(retryButton);
                emptyBackButton = null;
            } else {
                emptyBackButton = null;
                retryButton = null;
            }
        }

        if (!hasTriggeredInitialLoad) {
            hasTriggeredInitialLoad = true;
            triggerReload();
        }
    }

    private int computeStatusCardY() {
        int bodyH = Math.max(100, height - HEADER_HEIGHT - FOOTER_HEIGHT);
        return HEADER_HEIGHT + Math.max(12, (bodyH - 104) / 2);
    }

    private void triggerReload() {
        loadState = LoadState.LOADING;
        errorMessage = "";
        if (refreshButton != null) {
            refreshButton.active = false;
            refreshButton.setMessage(Component.literal("Scanning"));
        }
        if (seedList == null) {
            rebuildWidgets();
        }

        diskWorker.submit(() -> {
            try {
                List<StructureDiskCache.ScannedSeedEntry> scanned = StructureDiskCache.getInstance().listScannedSeeds();
                Minecraft.getInstance().execute(() -> {
                    this.entries = scanned;
                    this.loadState = LoadState.READY;
                    this.errorMessage = "";
                    rebuildWidgets();
                });
            } catch (Exception e) {
                String msg = (e.getMessage() != null && !e.getMessage().isBlank())
                        ? e.getMessage()
                        : e.getClass().getSimpleName();
                Minecraft.getInstance().execute(() -> {
                    this.loadState = LoadState.ERROR;
                    this.errorMessage = msg;
                    rebuildWidgets();
                });
            }
        });
    }

    private void requestDeleteSeed(long seed, Button rowBtn) {
        if (deletingSeeds.contains(seed)) {
            return;
        }
        deletingSeeds.add(seed);
        rowBtn.active = false;
        rowBtn.setMessage(Component.literal("Removing"));

        diskWorker.submit(() -> {
            StructureDiskCache.DeleteResult result = StructureDiskCache.getInstance().deleteSeedCache(seed);
            Minecraft.getInstance().execute(() -> {
                deletingSeeds.remove(seed);
                if (result.deleted()) {
                    deletedAny = true;
                    if (seed == SeedManager.getInstance().getActiveSeed()) {
                        deletedActiveSeed = true;
                    }
                    showNotification("Removed seed " + seed + " (" + StructureDiskCache.formatByteSize(result.bytesFreed()) + " freed)");
                    triggerReload();
                } else {
                    showNotification("Failed to remove seed " + seed + ": " + result.errorMessage());
                    rowBtn.active = true;
                    rowBtn.setMessage(Component.literal("Remove"));
                    triggerReload();
                }
            });
        });
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, BG_COLOR);

        renderHeaderBar(context);

        super.extractRenderState(context, mouseX, mouseY, delta);

        if (loadState == LoadState.LOADING) {
            renderCenteredStateCard(
                    context,
                    BORDER_FOCUS,
                    "Loading scanned seeds from disk...",
                    "Directory: " + StructureDiskCache.getInstance().getRootDir(),
                    TEXT_PRIMARY,
                    TEXT_SECONDARY,
                    false
            );
        } else if (loadState == LoadState.ERROR) {
            renderCenteredStateCard(
                    context,
                    BORDER_ERROR,
                    "Could not read disk cache",
                    errorMessage,
                    TEXT_ERROR,
                    TEXT_PRIMARY,
                    true
            );
        } else if (entries.isEmpty()) {
            renderCenteredStateCard(
                    context,
                    BORDER_DEFAULT,
                    "No scanned seeds saved on disk yet",
                    "Explore chunks on the Seed Map to save scanned structures to disk.",
                    TEXT_PRIMARY,
                    TEXT_SECONDARY,
                    true
            );
        }

        renderFooterBar(context);
        renderNotification(context);
    }

    private void renderHeaderBar(GuiGraphicsExtractor context) {
        context.fill(0, 0, width, HEADER_HEIGHT, BAR_COLOR);
        context.fill(0, HEADER_HEIGHT - 1, width, HEADER_HEIGHT, BORDER_DEFAULT);

        context.text(font, Component.literal("§lScanned Seeds Cache"), 78, 14, TEXT_PRIMARY, true);

        String summary;
        int summaryColor = TEXT_SECONDARY;
        if (loadState == LoadState.LOADING) {
            summary = "Scanning disk cache directory...";
        } else if (loadState == LoadState.ERROR) {
            summary = "Error reading disk cache";
            summaryColor = TEXT_ERROR;
        } else {
            long totalBytes = 0L;
            int totalRegions = 0;
            int totalStructures = 0;
            for (int i = 0; i < entries.size(); i++) {
                StructureDiskCache.ScannedSeedEntry e = entries.get(i);
                totalBytes += e.totalBytes();
                totalRegions += e.regionFileCount();
                totalStructures += e.totalStructures();
            }
            String seedWord = entries.size() == 1 ? "1 cached seed" : entries.size() + " cached seeds";
            String structWord = totalStructures == 1 ? "1 structure" : totalStructures + " structures";
            String regionWord = totalRegions == 1 ? "1 sector" : totalRegions + " sectors";
            summary = seedWord + "  |  " + structWord + "  |  " + StructureDiskCache.formatByteSize(totalBytes) + " (" + regionWord + ")";
        }
        context.text(font, Component.literal(summary), 12, 37, summaryColor, true);

        if (width >= 540) {
            String pathText = "Path: " + StructureDiskCache.getInstance().getRootDir();
            int maxPathW = Math.max(60, width - font.width(summary) - 36);
            if (font.width(pathText) > maxPathW) {
                pathText = font.plainSubstrByWidth(pathText, Math.max(20, maxPathW - 10)) + "...";
            }
            int pathW = font.width(pathText);
            context.text(font, Component.literal(pathText), width - pathW - 12, 37, TEXT_MUTED, true);
        }
    }

    private void renderCenteredStateCard(
            GuiGraphicsExtractor context,
            int borderColor,
            String heading,
            String body,
            int headingColor,
            int bodyColor,
            boolean hasButtonBelow
    ) {
        int cardW = Math.min(440, width - 28);
        int cardX = (width - cardW) / 2;
        int cardY = computeStatusCardY();
        int cardH = hasButtonBelow ? 104 : 64;

        SeedMapScreen.drawBorderedBox(context, cardX, cardY, cardW, cardH, ROW_BG, borderColor);
        context.centeredText(font, Component.literal("§l" + heading), width / 2, cardY + 14, headingColor);

        List<FormattedCharSequence> wrapped = font.split(Component.literal(body), cardW - 24);
        int maxLines = Math.min(2, wrapped.size());
        for (int i = 0; i < maxLines; i++) {
            int lineW = font.width(wrapped.get(i));
            context.text(font, wrapped.get(i), width / 2 - lineW / 2, cardY + 32 + i * 11, bodyColor, false);
        }
    }

    private void renderFooterBar(GuiGraphicsExtractor context) {
        int footerY = height - FOOTER_HEIGHT;
        context.fill(0, footerY, width, height, BAR_COLOR);
        context.fill(0, footerY, width, footerY + 1, BORDER_DEFAULT);

        String hint = width >= 460
                ? "Tab: focus button  |  Enter/Space: activate  |  Esc: back to map"
                : "Tab: focus  |  Enter: activate  |  Esc: back";
        context.text(font, Component.literal(hint), 12, footerY + 10, TEXT_SECONDARY, true);
    }

    private void renderNotification(GuiGraphicsExtractor context) {
        if (!statusNotification.isEmpty() && System.currentTimeMillis() < notificationExpireTime) {
            int textW = font.width(statusNotification);
            int notifX = (width - textW) / 2;
            int notifY = height - FOOTER_HEIGHT - 22;
            context.fill(notifX - 8, notifY - 4, notifX + textW + 8, notifY + 14, 0xEE1E272E);
            context.fill(notifX - 8, notifY + 13, notifX + textW + 8, notifY + 14, 0xFF2ECC71);
            context.text(font, Component.literal(statusNotification), notifX, notifY, 0xFF2ECC71, true);
        }
    }

    private void showNotification(String message) {
        this.statusNotification = message;
        this.notificationExpireTime = System.currentTimeMillis() + 3000L;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_ESCAPE) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        diskWorker.shutdown();
        if (parentScreen instanceof SeedMapScreen mapScreen) {
            boolean modified = deletedAny || !deletingSeeds.isEmpty();
            mapScreen.prepareForReturnFromSubScreen(modified, deletedActiveSeed);
        }
        Minecraft.getInstance().setScreenAndShow(parentScreen);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static String formatRegionsSummary(StructureDiskCache.ScannedSeedEntry entry) {
        StringBuilder sb = new StringBuilder();
        for (StructureType.Dimension dim : StructureType.Dimension.values()) {
            Integer sectorCount = entry.regionsByDimension().get(dim);
            if (sectorCount != null && sectorCount > 0) {
                if (sb.length() > 0) {
                    sb.append("  |  ");
                }
                int structCount = entry.structuresByDimension().getOrDefault(dim, 0);
                sb.append(dim.getDisplayName()).append(": ")
                        .append(structCount).append(structCount == 1 ? " structure (" : " structures (")
                        .append(sectorCount).append(sectorCount == 1 ? " sector)" : " sectors)");
            }
        }
        return sb.length() > 0 ? sb.toString() : entry.regionFileCount() + " sectors";
    }

    private static String formatStructuresSummary(StructureDiskCache.ScannedSeedEntry entry) {
        var counts = entry.structureCounts();
        if (counts.isEmpty()) {
            return "Structures: 0 found in scanned sectors";
        }
        List<java.util.Map.Entry<StructureType, Integer>> nonZero = new ArrayList<>();
        List<String> scannedEmptyNames = new ArrayList<>();
        for (var e : counts.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                nonZero.add(e);
            } else {
                scannedEmptyNames.add(e.getKey().getDisplayName());
            }
        }
        if (nonZero.isEmpty()) {
            int showEmpty = Math.min(4, scannedEmptyNames.size());
            String joined = String.join(", ", scannedEmptyNames.subList(0, showEmpty));
            if (scannedEmptyNames.size() > showEmpty) {
                joined += " +" + (scannedEmptyNames.size() - showEmpty) + " more";
            }
            return "Scanned: " + joined + " (0 found in area)";
        }
        nonZero.sort((a, b) -> {
            int cmp = Integer.compare(b.getValue(), a.getValue());
            return cmp != 0 ? cmp : Integer.compare(a.getKey().ordinal(), b.getKey().ordinal());
        });
        StringBuilder sb = new StringBuilder("Structures: ");
        int limit = Math.min(5, nonZero.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            var item = nonZero.get(i);
            sb.append(item.getKey().getDisplayName()).append(" (").append(item.getValue()).append(")");
        }
        if (nonZero.size() > limit) {
            sb.append(" +").append(nonZero.size() - limit).append(" more");
        }
        return sb.toString();
    }

    private static List<Component> buildSeedTooltip(StructureDiskCache.ScannedSeedEntry entry) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal("§f§lSeed " + entry.seed()));
        for (StructureType.Dimension dim : StructureType.Dimension.values()) {
            Integer sectors = entry.regionsByDimension().get(dim);
            if (sectors == null || sectors <= 0) {
                continue;
            }
            int dimStructs = entry.structuresByDimension().getOrDefault(dim, 0);
            lines.add(Component.literal("§b" + dim.getDisplayName() + ": §f" + dimStructs
                    + (dimStructs == 1 ? " structure" : " structures")
                    + " §7(" + sectors + (sectors == 1 ? " sector)" : " sectors)")));

            StringBuilder dimItems = new StringBuilder();
            int shownInLine = 0;
            for (var e : entry.structureCounts().entrySet()) {
                if (e.getKey().getDimension() != dim) continue;
                int c = e.getValue() != null ? e.getValue() : 0;
                if (c <= 0) continue;
                if (shownInLine > 0) {
                    dimItems.append(", ");
                }
                dimItems.append(e.getKey().getDisplayName()).append(" (").append(c).append(")");
                shownInLine++;
                if (shownInLine >= 4) {
                    lines.add(Component.literal("  §7" + dimItems));
                    dimItems.setLength(0);
                    shownInLine = 0;
                }
            }
            if (dimItems.length() > 0) {
                lines.add(Component.literal("  §7" + dimItems));
            }
        }
        return lines;
    }

    private final class SeedListWidget extends ContainerObjectSelectionList<SeedRowEntry> {
        private SeedListWidget(Minecraft client, int width, int height, int y, int itemHeight) {
            super(client, width, height, y, itemHeight);
        }

        private void addSeedEntry(SeedRowEntry entry) {
            addEntry(entry);
        }

        @Override
        public int getRowWidth() {
            return Math.min(580, width - 36);
        }

        @Override
        protected int scrollBarX() {
            return getRowRight() + 6;
        }

        @Override
        protected boolean entriesCanBeSelected() {
            return false;
        }

        @Override
        protected void extractListBackground(GuiGraphicsExtractor context) {
            // Keep parent screen background ground plane for clean contrast.
        }

        @Override
        protected void extractListSeparators(GuiGraphicsExtractor context) {
            // Header and footer bars render crisp dividers directly.
        }

        @Override
        public void setFocused(GuiEventListener focused) {
            super.setFocused(focused);
            if (focused instanceof SeedRowEntry row) {
                scrollToEntry(row);
            }
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean wasHandled) {
            if (event.y() < getY() || event.y() > getBottom()) {
                return false;
            }
            return super.mouseClicked(event, wasHandled);
        }
    }

    private final class SeedRowEntry extends ContainerObjectSelectionList.Entry<SeedRowEntry> {
        private final StructureDiskCache.ScannedSeedEntry entry;
        private final boolean isActiveSeed;
        private final CrimsonButton removeButton;
        private final String sizeText;
        private final String regionsText;
        private final String structuresText;
        private final List<Component> detailTooltip;

        private SeedRowEntry(StructureDiskCache.ScannedSeedEntry entry, long activeSeed) {
            this.entry = entry;
            this.isActiveSeed = (activeSeed != 0L && entry.seed() == activeSeed);
            this.sizeText = StructureDiskCache.formatByteSize(entry.totalBytes());
            this.regionsText = formatRegionsSummary(entry);
            this.structuresText = formatStructuresSummary(entry);
            this.detailTooltip = buildSeedTooltip(entry);
            boolean currentlyDeleting = deletingSeeds.contains(entry.seed());
            this.removeButton = new CrimsonButton(
                    0, 0, 62, 20,
                    Component.literal(currentlyDeleting ? "Removing" : "Remove"),
                    btn -> requestDeleteSeed(entry.seed(), btn)
            );
            this.removeButton.active = !currentlyDeleting;
        }

        @Override
        public void extractContent(GuiGraphicsExtractor context, int mouseX, int mouseY, boolean hovered, float delta) {
            int cardX = getContentX();
            int cardY = getContentY();
            int cardW = getContentWidth();
            int cardH = getContentHeight();

            boolean rowFocusedOrHovered = hovered || removeButton.isFocused() || removeButton.isHovered();
            int bg = rowFocusedOrHovered ? ROW_HOVER_BG : ROW_BG;
            int border = isActiveSeed ? BORDER_ACTIVE : (rowFocusedOrHovered ? BORDER_FOCUS : BORDER_DEFAULT);
            SeedMapScreen.drawBorderedBox(context, cardX, cardY, cardW, cardH, bg, border);

            int btnW = removeButton.getWidth();
            int btnX = cardX + cardW - btnW - 8;
            int btnY = cardY + (cardH - removeButton.getHeight()) / 2;
            removeButton.setX(btnX);
            removeButton.setY(btnY);
            removeButton.extractRenderState(context, mouseX, mouseY, delta);

            Component sizeComponent = Component.literal("§l" + sizeText);
            int sizeW = font.width(sizeComponent);
            int sizeX = btnX - 12 - sizeW;
            context.text(font, sizeComponent, sizeX, cardY + 6, TEXT_PRIMARY, false);

            int textLeft = cardX + 10;
            String rawSeed = Long.toString(entry.seed());
            String activeLabel = "Active";
            int badgeW = font.width(activeLabel) + 8;
            boolean showActiveBadge = isActiveSeed && cardW >= 290;
            int badgeReserve = showActiveBadge ? (badgeW + 10) : 0;
            int maxSeedW = Math.max(48, sizeX - textLeft - badgeReserve - 8);

            Component seedComponent = Component.literal("§l" + rawSeed);
            if (font.width(seedComponent) > maxSeedW) {
                String trimmed = rawSeed;
                while (trimmed.length() > 4 && font.width(Component.literal("§l" + trimmed + "...")) > maxSeedW) {
                    trimmed = trimmed.substring(0, trimmed.length() - 1);
                }
                seedComponent = Component.literal("§l" + trimmed + "...");
            }
            int seedW = font.width(seedComponent);
            context.text(font, seedComponent, textLeft, cardY + 6, TEXT_PRIMARY, false);

            if (showActiveBadge) {
                int badgeX = textLeft + seedW + 8;
                if (badgeX + badgeW < sizeX - 6) {
                    SeedMapScreen.drawBorderedBox(context, badgeX, cardY + 4, badgeW, 12, 0xFF166534, BORDER_ACTIVE);
                    context.text(font, Component.literal(activeLabel), badgeX + 4, cardY + 6, 0xFFFFFFFF, false);
                }
            }

            int maxMetaW = Math.max(40, btnX - textLeft - 12);
            String visibleMeta = regionsText;
            if (font.width(visibleMeta) > maxMetaW) {
                visibleMeta = font.plainSubstrByWidth(visibleMeta, Math.max(12, maxMetaW - 10)) + "...";
            }
            context.text(font, Component.literal(visibleMeta), textLeft, cardY + 22, TEXT_SECONDARY, false);

            String visibleStructs = structuresText;
            if (font.width(visibleStructs) > maxMetaW) {
                visibleStructs = font.plainSubstrByWidth(visibleStructs, Math.max(12, maxMetaW - 10)) + "...";
            }
            context.text(font, Component.literal(visibleStructs), textLeft, cardY + 36, TEXT_STRUCTURES, false);

            if ((hovered && !removeButton.isHovered()) || (removeButton.isFocused() && !hovered)) {
                int tipX = hovered ? mouseX : cardX + 24;
                int tipY = hovered ? mouseY : cardY + cardH;
                context.setComponentTooltipForNextFrame(font, detailTooltip, tipX, tipY);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return List.of(removeButton);
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return List.of(removeButton);
        }
    }

    private final class CrimsonButton extends Button {
        private CrimsonButton(int x, int y, int width, int height, Component message, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
            int bg;
            int border;
            int textColor;
            if (!active) {
                bg = 0xFF374151;
                border = TEXT_MUTED;
                textColor = TEXT_PRIMARY;
            } else {
                bg = isHovered() ? 0xFFB91C1C : 0xFF991B1B;
                border = isFocused() ? 0xFFFACC15 : BORDER_ERROR;
                textColor = 0xFFFFFFFF;
            }
            SeedMapScreen.drawBorderedBox(context, getX(), getY(), getWidth(), getHeight(), bg, border);
            if (active && isFocused()) {
                // High-contrast 1px outer focus outline (R-32 keyboard visibility)
                context.fill(getX() - 1, getY() - 1, getX() + getWidth() + 1, getY(), 0xFFFACC15);
                context.fill(getX() - 1, getY() + getHeight(), getX() + getWidth() + 1, getY() + getHeight() + 1, 0xFFFACC15);
                context.fill(getX() - 1, getY(), getX(), getY() + getHeight(), 0xFFFACC15);
                context.fill(getX() + getWidth(), getY(), getX() + getWidth() + 1, getY() + getHeight(), 0xFFFACC15);
            }
            context.centeredText(font, getMessage(), getX() + getWidth() / 2, getY() + (getHeight() - 8) / 2, textColor);
        }
    }
}
