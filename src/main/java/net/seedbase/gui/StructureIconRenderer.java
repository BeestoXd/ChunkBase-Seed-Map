package net.seedbase.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.resources.Identifier;
import net.seedbase.core.StructureType;

public final class StructureIconRenderer {
    public static final int ICON_SIZE = 22;
    public static final Identifier SPAWN_ICON = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/spawn-icon.png");
    private static final Identifier CHECKMARK_ICON = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/checkmark-icon.png");
    private static final Identifier CHECKMARK_MINI_ICON = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/checkmark-mini-icon.png");

    private StructureIconRenderer() {}

    public static void renderIcon(GuiGraphicsExtractor context, StructureType type, int screenX, int screenY, int width, int height, boolean hovered) {
        renderIcon(context, type.getIconTexture(), screenX, screenY, width, height, hovered, false);
    }

    public static void renderIcon(GuiGraphicsExtractor context, Identifier texture, int screenX, int screenY, int width, int height, boolean hovered) {
        renderIcon(context, texture, screenX, screenY, width, height, hovered, false);
    }

    public static void renderIcon(GuiGraphicsExtractor context, Identifier texture, int screenX, int screenY, int width, int height, boolean hovered, boolean completed) {
        if (hovered) {
            context.fill(screenX - 2, screenY - 2, screenX + width + 2, screenY + height + 2, 0x80FFFFFF);
        }

        int tintColor = completed ? 0x60FFFFFF : 0xFFFFFFFF;

        context.blit(
                GuiPipeline.TEXTURED,
                texture,
                screenX,
                screenY,
                0.0f,
                0.0f,
                width,
                height,
                ICON_SIZE,
                ICON_SIZE,
                ICON_SIZE,
                ICON_SIZE,
                tintColor
        );

        if (completed) {
            boolean mini = (width <= 12);
            Identifier checkTex = mini ? CHECKMARK_MINI_ICON : CHECKMARK_ICON;
            int badgeSize = mini ? 8 : 11;
            int bx = screenX + width - badgeSize + 2;
            int by = screenY + height - badgeSize + 2;
            context.blit(
                    GuiPipeline.TEXTURED,
                    checkTex,
                    bx,
                    by,
                    0.0f,
                    0.0f,
                    badgeSize,
                    badgeSize,
                    badgeSize,
                    badgeSize,
                    badgeSize,
                    badgeSize,
                    0xFFFFFFFF
            );
        }
    }
}
