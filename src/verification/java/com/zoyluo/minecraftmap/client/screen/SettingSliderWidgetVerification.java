package com.zoyluo.minecraftmap.client.screen;

import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/** Headless interaction checks for the full-width settings slider. */
public final class SettingSliderWidgetVerification {
    private static final double EPSILON = 1.0E-9D;

    private SettingSliderWidgetVerification() {
    }

    public static int verify() {
        int[] checks = {0};
        double[] changed = {Double.NaN};
        SettingSliderWidget slider = new SettingSliderWidget(
                10,
                5,
                100,
                20,
                0.0D,
                0.0D,
                2.0D,
                0.25D,
                value -> Text.literal(String.format(java.util.Locale.ROOT, "%.2f", value)),
                value -> changed[0] = value,
                () -> { }
        );

        expect(slider.getMessage().getString().equals("0.00"),
                "The initial snapped value must be visible", checks);

        slider.onClick(60.0D, 15.0D);
        expectClose(changed[0], 1.0D, "A track midpoint click must update the value", checks);
        expect(slider.getMessage().getString().equals("1.00"),
                "A track click must update the live numeric label", checks);

        slider.onClick(106.0D, 15.0D);
        expectClose(changed[0], 2.0D, "A right-endpoint click must reach maximum", checks);

        expect(slider.keyPressed(GLFW.GLFW_KEY_LEFT, 0, 0),
                "Left must be consumed by the focused slider", checks);
        expectClose(changed[0], 1.75D, "Left must subtract exactly one configured step", checks);
        expect(slider.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0),
                "Page Down must be consumed by the focused slider", checks);
        expectClose(changed[0], 0.0D, "Page Down must clamp at the minimum", checks);
        expect(slider.keyPressed(GLFW.GLFW_KEY_END, 0, 0),
                "End must be consumed by the focused slider", checks);
        expectClose(changed[0], 2.0D, "End must jump to the maximum", checks);
        expect(!slider.keyPressed(GLFW.GLFW_KEY_A, 0, 0),
                "Unrelated keys must remain available to the screen", checks);

        expectThrows(
                () -> new SettingSliderWidget(
                        0, 0, 80, 20, 0.0D, 1.0D, 1.0D, 0.25D,
                        value -> Text.literal(Double.toString(value)), ignored -> { }, () -> { }
                ),
                "A non-increasing range must be rejected",
                checks
        );
        expectThrows(
                () -> new SettingSliderWidget(
                        0, 0, 80, 20, 0.0D, 0.0D, 1.0D, 0.0D,
                        value -> Text.literal(Double.toString(value)), ignored -> { }, () -> { }
                ),
                "A non-positive step must be rejected",
                checks
        );
        return checks[0];
    }

    private static void expect(boolean condition, String message, int[] checks) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks[0]++;
    }

    private static void expectClose(double actual, double expected, String message, int[] checks) {
        expect(Math.abs(actual - expected) <= EPSILON,
                message + ": expected " + expected + ", got " + actual,
                checks);
    }

    private static void expectThrows(Runnable action, String message, int[] checks) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks[0]++;
            return;
        }
        throw new AssertionError(message);
    }
}
