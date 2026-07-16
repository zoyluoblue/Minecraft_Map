package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.widget.PressableWidget;
import net.minecraft.text.Text;

import java.util.Objects;

/** Keyboard-accessible color choice that never communicates selection through color alone. */
final class ColorSwatchButton extends PressableWidget {
    private static final int SWATCH_SIZE = 12;

    private final int colorArgb;
    private final boolean selected;
    private final Runnable action;

    ColorSwatchButton(
            int x,
            int y,
            int width,
            int height,
            Text label,
            int colorArgb,
            boolean selected,
            Runnable action
    ) {
        super(x, y, width, height, Objects.requireNonNull(label, "label"));
        this.colorArgb = colorArgb | 0xFF000000;
        this.selected = selected;
        this.action = Objects.requireNonNull(action, "action");
    }

    @Override
    public void onPress() {
        if (active) {
            action.run();
        }
    }

    @Override
    protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
        int left = getX();
        int top = getY();
        int right = getRight();
        int bottom = getBottom();
        int border = selected
                ? MapUiTheme.ACCENT
                : (isFocused() || isHovered() ? MapUiTheme.TEXT_PRIMARY : MapUiTheme.BORDER_STRONG);
        context.fill(left, top, right, bottom, border);
        context.fill(left + 1, top + 1, right - 1, bottom - 1,
                active ? MapUiTheme.PANEL_RAISED : 0xFF343941);

        int swatchTop = top + Math.max(2, (getHeight() - SWATCH_SIZE) / 2);
        int swatchLeft = left + 5;
        context.fill(swatchLeft - 1, swatchTop - 1, swatchLeft + SWATCH_SIZE + 1,
                swatchTop + SWATCH_SIZE + 1, 0xFF000000);
        context.fill(swatchLeft, swatchTop, swatchLeft + SWATCH_SIZE,
                swatchTop + SWATCH_SIZE, colorArgb);

        TextRenderer renderer = MinecraftClient.getInstance().textRenderer;
        int textLeft = swatchLeft + SWATCH_SIZE + 5;
        int textRight = right - (selected ? 15 : 5);
        Text label = getMessage();
        String rendered = trim(renderer, label.getString(), Math.max(0, textRight - textLeft));
        context.drawText(renderer, rendered, textLeft, top + (getHeight() - renderer.fontHeight) / 2,
                active ? MapUiTheme.TEXT_PRIMARY : MapUiTheme.TEXT_MUTED, false);
        if (selected) {
            context.drawText(renderer, "\u2713", right - 12,
                    top + (getHeight() - renderer.fontHeight) / 2, MapUiTheme.TEXT_PRIMARY, false);
        }
    }

    @Override
    protected void appendClickableNarrations(NarrationMessageBuilder builder) {
        appendDefaultNarrations(builder);
    }

    private static String trim(TextRenderer renderer, String value, int maximumWidth) {
        if (maximumWidth <= 0 || renderer.getWidth(value) <= maximumWidth) {
            return maximumWidth <= 0 ? "" : value;
        }
        String ellipsis = "\u2026";
        int ellipsisWidth = renderer.getWidth(ellipsis);
        if (ellipsisWidth >= maximumWidth) {
            return ellipsis;
        }
        int end = value.length();
        while (end > 0 && renderer.getWidth(value.substring(0, end)) + ellipsisWidth > maximumWidth) {
            end--;
        }
        return value.substring(0, end) + ellipsis;
    }
}
