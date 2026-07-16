package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import org.lwjgl.glfw.GLFW;

import java.util.LinkedHashSet;
import java.util.Set;

/** Adversarial geometry checks for the responsive radar-type selector. */
public final class RadarFilterScreenLayoutVerification {
    private RadarFilterScreenLayoutVerification() {
    }

    public static int verify() {
        int checks = 0;
        checks += verifyLayout(320, 180, true, 2);
        checks += verifyLayout(320, 240, true, 4);
        checks += verifyLayout(427, 240, true, 4);
        checks += verifyLayout(512, 288, false, 6);
        checks += verifyLayout(640, 360, false, 9);
        checks += verifyLayout(900, 480, false, 14);
        verifyScrollbar();
        checks++;
        expect(RadarFilterScreen.Group.values().length == 6,
                "Radar groups must remain complete and keyboard-reachable");
        checks++;
        expect(!RadarFilterScreen.shouldHandleListNavigation(GLFW.GLFW_KEY_HOME, true)
                        && !RadarFilterScreen.shouldHandleListNavigation(GLFW.GLFW_KEY_END, true)
                        && RadarFilterScreen.shouldHandleListNavigation(GLFW.GLFW_KEY_PAGE_UP, true)
                        && RadarFilterScreen.shouldHandleListNavigation(GLFW.GLFW_KEY_HOME, false),
                "Focused radar search must own caret Home/End while page navigation remains available");
        checks++;
        LinkedHashSet<String> exclusions = new LinkedHashSet<>();
        for (int index = 0; index < 512; index++) {
            exclusions.add("missing_mod:type_" + index);
        }
        int pruned = RadarFilterScreen.pruneMissingExclusions(
                exclusions,
                Set.of("minecraft:cow"),
                1
        );
        expect(pruned == 1 && exclusions.size() == 511,
                "A stale absent-Mod exclusion must not lock out a current entity choice at capacity");
        checks++;
        return checks;
    }

    private static int verifyLayout(int width, int height, boolean compact, int minimumRows) {
        RadarFilterScreen.Layout layout = RadarFilterScreen.Layout.calculate(width, height);
        expect(layout.compact() == compact, "Unexpected radar layout mode at " + width + "x" + height);
        expect(layout.searchLeft() >= MapUiTheme.SPACE_4
                        && layout.searchTop() >= 0
                        && layout.searchLeft() + layout.searchWidth() <= width - MapUiTheme.SPACE_4,
                "Radar search field must fit at " + width + "x" + height);
        expect(layout.listTop() < layout.listRowsBottom()
                        && layout.listRowsBottom() <= layout.listBottom()
                        && layout.listBottom() < layout.footerTop()
                        && layout.footerButtonTop() + MapUiTheme.CONTROL_HEIGHT <= height - MapUiTheme.SPACE_4,
                "Radar list/footer must not overlap at " + width + "x" + height);
        expect(layout.visibleRows() >= minimumRows && layout.rowWidth() >= 40,
                "Radar list must retain usable rows at " + width + "x" + height);
        if (compact) {
            int toolbarRight = layout.groupToolbarLeft()
                    + layout.groupToolbarSmallWidth() * 4
                    + layout.groupToolbarMainWidth()
                    + MapUiTheme.SPACE_2 * 4;
            expect(toolbarRight <= layout.listRight(),
                    "Compact radar group toolbar must fit at " + width + "x" + height);
        } else {
            int groupsBottom = layout.groupTop()
                    + RadarFilterScreen.Group.values().length * MapUiTheme.CONTROL_HEIGHT
                    + (RadarFilterScreen.Group.values().length - 1) * MapUiTheme.SPACE_2;
            expect(groupsBottom <= layout.listBottom(),
                    "Wide radar sidebar must fit at " + width + "x" + height);
            expect(layout.searchLeft() + layout.searchWidth() + MapUiTheme.SPACE_4 <= layout.bulkLeft(),
                    "Wide radar search and bulk actions must not overlap at " + width + "x" + height);
        }
        return 5;
    }

    private static void verifyScrollbar() {
        RadarFilterScreen.Layout layout = RadarFilterScreen.Layout.calculate(320, 180);
        int total = 100;
        int maximum = total - layout.visibleRows();
        RadarFilterScreen.Scrollbar start = RadarFilterScreen.Scrollbar.calculate(layout, total, 0);
        RadarFilterScreen.Scrollbar middle = RadarFilterScreen.Scrollbar.calculate(layout, total, maximum / 2);
        RadarFilterScreen.Scrollbar end = RadarFilterScreen.Scrollbar.calculate(layout, total, maximum);
        RadarFilterScreen.Scrollbar hidden = RadarFilterScreen.Scrollbar.calculate(
                layout, layout.visibleRows(), 0
        );
        expect(start.visible() && !hidden.visible(), "Radar scrollbar visibility must match overflow");
        expect(start.thumbTop() == start.top() && end.thumbBottom() == end.bottom(),
                "Radar scrollbar endpoints must map exactly");
        expect(middle.scrollForPointer(middle.thumbTop() + 1, 1) == maximum / 2,
                "Radar scrollbar dragging must preserve the middle position");
        expect(start.scrollForPointer(start.top() - 100, 0) == 0
                        && end.scrollForPointer(end.bottom() + 100, 0) == maximum,
                "Radar scrollbar dragging must clamp beyond the track");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
