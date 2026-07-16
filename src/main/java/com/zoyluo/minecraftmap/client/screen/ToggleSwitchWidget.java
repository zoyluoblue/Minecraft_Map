package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.widget.PressableWidget;
import net.minecraft.text.Text;

import java.util.Objects;

/** Accessible two-state switch used by every boolean map setting. */
final class ToggleSwitchWidget extends PressableWidget {
    static final long ANIMATION_NANOS = 150_000_000L;
    static final int HIT_TARGET_WIDTH = 28;
    static final int VISUAL_WIDTH = 17;
    static final int VISUAL_HEIGHT = 6;
    private static final int OFF_TRACK = 0xFF9D3F45;
    private static final int ON_TRACK = 0xFF2E8B57;
    private static final int DISABLED_TRACK = 0xFF4B515B;
    private static final int KNOB = 0xFFF4F7FB;
    private static final int DISABLED_KNOB = 0xFF9AA2AD;

    private final boolean enabledValue;
    private final boolean reducedMotion;
    private final double animationFrom;
    private final long animationStartedNanos;
    private final Runnable pressAction;

    ToggleSwitchWidget(
            int x,
            int y,
            int width,
            int height,
            boolean enabledValue,
            boolean reducedMotion,
            double animationFrom,
            long animationStartedNanos,
            Runnable pressAction
    ) {
        super(x, y, width, height, stateText(enabledValue));
        this.enabledValue = enabledValue;
        this.reducedMotion = reducedMotion;
        this.animationFrom = clamp(animationFrom);
        this.animationStartedNanos = animationStartedNanos;
        this.pressAction = Objects.requireNonNull(pressAction, "pressAction");
    }

    @Override
    public void onPress() {
        if (active) {
            pressAction.run();
        }
    }

    @Override
    protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
        int visualWidth = Math.min(VISUAL_WIDTH, getWidth());
        int visualHeight = Math.min(VISUAL_HEIGHT, getHeight());
        int right = getX() + getWidth();
        int left = right - visualWidth;
        int top = getY() + (getHeight() - visualHeight) / 2;
        int bottom = top + visualHeight;
        int border = isFocused() || isHovered() ? MapUiTheme.TEXT_PRIMARY : MapUiTheme.BORDER_STRONG;
        context.fill(left, top, right, bottom, border);
        int trackColor = active ? (enabledValue ? ON_TRACK : OFF_TRACK) : DISABLED_TRACK;
        context.fill(left + 1, top + 1, right - 1, bottom - 1, trackColor);

        int inset = Math.min(2, Math.max(1, visualWidth / 4));
        int knobSize = Math.max(2, visualHeight - 2);
        int travel = Math.max(0, visualWidth - knobSize - inset * 2);
        double progress = animationProgress(System.nanoTime());
        int knobLeft = left + inset + (int) Math.round(travel * progress);
        int knobTop = top + (visualHeight - knobSize) / 2;
        context.fill(
                knobLeft,
                knobTop,
                knobLeft + knobSize,
                knobTop + knobSize,
                active ? KNOB : DISABLED_KNOB
        );
    }

    double animationProgress(long nowNanos) {
        double target = enabledValue ? 1.0D : 0.0D;
        if (reducedMotion || animationStartedNanos <= 0L) {
            return target;
        }
        double elapsed = Math.max(0.0D, nowNanos - animationStartedNanos);
        double linear = Math.min(1.0D, elapsed / ANIMATION_NANOS);
        // Smoothstep is monotonic, cheap, and avoids abrupt starts/stops.
        double eased = linear * linear * (3.0D - 2.0D * linear);
        return animationFrom + (target - animationFrom) * eased;
    }

    @Override
    protected void appendClickableNarrations(NarrationMessageBuilder builder) {
        appendDefaultNarrations(builder);
    }

    private static Text stateText(boolean enabled) {
        return Text.translatable(enabled
                ? "screen.minecraft_map.value.enabled"
                : "screen.minecraft_map.value.disabled");
    }

    private static double clamp(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }
}
