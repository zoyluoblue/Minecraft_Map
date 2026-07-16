package com.zoyluo.minecraftmap.client.ui;

import net.minecraft.client.gui.DrawContext;

/** Shared visual tokens for the restrained Minecraft/tool-style screens. */
public final class MapUiTheme {
    public static final int SPACE_2 = 2;
    public static final int SPACE_4 = 4;
    public static final int SPACE_6 = 6;
    public static final int SPACE_8 = 8;
    public static final int SPACE_12 = 12;
    public static final int SPACE_16 = 16;

    public static final int CONTROL_HEIGHT = 20;
    public static final int ROW_HEIGHT = 28;
    public static final int HEADER_HEIGHT = 36;
    public static final int FOOTER_HEIGHT = 32;

    public static final int BACKDROP = 0xF10A0D12;
    public static final int PANEL = 0xF21A1F27;
    public static final int PANEL_OPAQUE = 0xFF1A1F27;
    public static final int PANEL_RAISED = 0xF2242A34;
    public static final int PANEL_INSET = 0xF011151B;
    public static final int PANEL_HOVER = 0xF2303844;
    public static final int BORDER = 0xFF39424F;
    public static final int BORDER_STRONG = 0xFF566273;
    public static final int ACCENT = 0xFF5B8DEF;
    public static final int ACCENT_MUTED = 0xFF315A9E;
    public static final int TEXT_PRIMARY = 0xFFF4F7FB;
    public static final int TEXT_SECONDARY = 0xFFAFB9C7;
    public static final int TEXT_MUTED = 0xFF7F8997;
    public static final int SUCCESS = 0xFF58B77A;
    public static final int WARNING = 0xFFE2B04A;
    public static final int ERROR = 0xFFE26767;
    public static final int MAP_UNKNOWN = 0xFF000000;

    private MapUiTheme() {
    }

    public static void panel(DrawContext context, int left, int top, int right, int bottom) {
        context.fill(left, top, right, bottom, BORDER);
        context.fill(left + 1, top + 1, right - 1, bottom - 1, PANEL);
    }

    /** Fully opaque elevated surface used by modal editors and popovers. */
    public static void modal(DrawContext context, int left, int top, int right, int bottom) {
        context.fill(left, top, right, bottom, BORDER_STRONG);
        context.fill(left + 1, top + 1, right - 1, bottom - 1, PANEL_OPAQUE);
    }

    public static void inset(DrawContext context, int left, int top, int right, int bottom) {
        context.fill(left, top, right, bottom, BORDER);
        context.fill(left + 1, top + 1, right - 1, bottom - 1, PANEL_INSET);
    }

    public static int statusColor(MapUiModel.Status status) {
        return switch (status) {
            case ERROR -> ERROR;
            case DISABLED, STALE -> WARNING;
            case SUCCESS -> SUCCESS;
            case LOADING -> ACCENT;
            case READY, EMPTY -> TEXT_SECONDARY;
        };
    }
}
