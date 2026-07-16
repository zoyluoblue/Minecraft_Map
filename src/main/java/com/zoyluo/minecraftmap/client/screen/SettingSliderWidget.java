package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.Objects;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/** Full-width settings slider with click, drag, keyboard, snapping, and a live numeric label. */
final class SettingSliderWidget extends SliderWidget {
    private static final int TRACK_INSET = 6;
    private static final int TRACK_HEIGHT = 2;
    private static final int THUMB_WIDTH = 6;
    private static final int THUMB_HEIGHT = 8;

    private final double minimum;
    private final double maximum;
    private final double step;
    private final DoubleFunction<Text> labelFactory;
    private final DoubleConsumer changeHandler;
    private final Runnable releaseHandler;
    private double actualValue;

    SettingSliderWidget(
            int x,
            int y,
            int width,
            int height,
            double initialValue,
            double minimum,
            double maximum,
            double step,
            DoubleFunction<Text> labelFactory,
            DoubleConsumer changeHandler,
            Runnable releaseHandler
    ) {
        super(x, y, width, height, Text.empty(), normalize(initialValue, minimum, maximum));
        if (!Double.isFinite(minimum) || !Double.isFinite(maximum) || maximum <= minimum) {
            throw new IllegalArgumentException("Slider range must be finite and increasing");
        }
        if (!Double.isFinite(step) || step <= 0.0D) {
            throw new IllegalArgumentException("Slider step must be finite and positive");
        }
        this.minimum = minimum;
        this.maximum = maximum;
        this.step = step;
        this.labelFactory = Objects.requireNonNull(labelFactory, "labelFactory");
        this.changeHandler = Objects.requireNonNull(changeHandler, "changeHandler");
        this.releaseHandler = Objects.requireNonNull(releaseHandler, "releaseHandler");
        this.actualValue = snap(initialValue);
        this.value = normalize(actualValue, minimum, maximum);
        updateMessage();
    }

    @Override
    protected void updateMessage() {
        if (labelFactory != null) {
            setMessage(labelFactory.apply(actualValue));
        }
    }

    @Override
    protected void applyValue() {
        if (changeHandler == null) {
            return;
        }
        double next = snap(minimum + value * (maximum - minimum));
        value = normalize(next, minimum, maximum);
        if (Math.abs(next - actualValue) <= Math.max(1.0E-9D, step * 1.0E-6D)) {
            updateMessage();
            return;
        }
        actualValue = next;
        updateMessage();
        changeHandler.accept(next);
    }

    @Override
    public void onRelease(double mouseX, double mouseY) {
        super.onRelease(mouseX, mouseY);
        releaseHandler.run();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return switch (keyCode) {
            case GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_DOWN -> {
                setActualValue(actualValue - step);
                yield true;
            }
            case GLFW.GLFW_KEY_RIGHT, GLFW.GLFW_KEY_UP -> {
                setActualValue(actualValue + step);
                yield true;
            }
            case GLFW.GLFW_KEY_PAGE_DOWN -> {
                setActualValue(actualValue - step * 10.0D);
                yield true;
            }
            case GLFW.GLFW_KEY_PAGE_UP -> {
                setActualValue(actualValue + step * 10.0D);
                yield true;
            }
            case GLFW.GLFW_KEY_HOME -> {
                setActualValue(minimum);
                yield true;
            }
            case GLFW.GLFW_KEY_END -> {
                setActualValue(maximum);
                yield true;
            }
            default -> false;
        };
    }

    @Override
    public void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
        int left = getX();
        int top = getY();
        int right = getRight();
        int bottom = getBottom();
        int border = isFocused() || isHovered() ? MapUiTheme.ACCENT : MapUiTheme.BORDER_STRONG;
        context.fill(left, top, right, bottom, border);
        context.fill(left + 1, top + 1, right - 1, bottom - 1,
                active ? MapUiTheme.PANEL_INSET : 0xFF343941);

        int trackLeft = left + TRACK_INSET;
        int trackRight = right - TRACK_INSET;
        int trackY = bottom - 5;
        int thumbCenter = trackLeft + (int) Math.round(value * Math.max(0, trackRight - trackLeft));
        context.fill(trackLeft, trackY, trackRight, trackY + TRACK_HEIGHT, MapUiTheme.BORDER_STRONG);
        context.fill(trackLeft, trackY, thumbCenter, trackY + TRACK_HEIGHT,
                active ? MapUiTheme.ACCENT : MapUiTheme.TEXT_MUTED);
        context.fill(
                thumbCenter - THUMB_WIDTH / 2,
                trackY - (THUMB_HEIGHT - TRACK_HEIGHT) / 2,
                thumbCenter + (THUMB_WIDTH + 1) / 2,
                trackY + TRACK_HEIGHT + (THUMB_HEIGHT - TRACK_HEIGHT) / 2,
                active ? (isFocused() || isHovered() ? 0xFFFFFFFF : MapUiTheme.TEXT_SECONDARY)
                        : MapUiTheme.TEXT_MUTED
        );

        TextRenderer renderer = MinecraftClient.getInstance().textRenderer;
        Text label = getMessage();
        int labelX = left + (getWidth() - renderer.getWidth(label)) / 2;
        context.drawText(renderer, label, labelX, top + 3,
                active ? MapUiTheme.TEXT_PRIMARY : MapUiTheme.TEXT_MUTED, false);
    }

    private double snap(double rawValue) {
        double bounded = Math.max(minimum, Math.min(maximum, rawValue));
        double steps = Math.round((bounded - minimum) / step);
        return Math.max(minimum, Math.min(maximum, minimum + steps * step));
    }

    private void setActualValue(double requested) {
        double next = snap(requested);
        if (Math.abs(next - actualValue) <= Math.max(1.0E-9D, step * 1.0E-6D)) {
            return;
        }
        actualValue = next;
        value = normalize(next, minimum, maximum);
        updateMessage();
        changeHandler.accept(next);
    }

    private static double normalize(double value, double minimum, double maximum) {
        if (!Double.isFinite(value) || !Double.isFinite(minimum) || !Double.isFinite(maximum)
                || maximum <= minimum) {
            return 0.0D;
        }
        return Math.max(0.0D, Math.min(1.0D, (value - minimum) / (maximum - minimum)));
    }
}
