package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiTheme;

/** Adversarial geometry checks for profile states, rows, modals, and scrolling. */
public final class ProfileManagerScreenLayoutVerification {
    private ProfileManagerScreenLayoutVerification() {
    }

    public static int verify() {
        int checks = 0;
        checks += verifyLayout(320, 180, true, 1);
        checks += verifyLayout(320, 240, true, 3);
        checks += verifyLayout(427, 240, true, 3);
        checks += verifyLayout(512, 288, true, 5);
        checks += verifyLayout(640, 360, false, 8);
        checks += verifyLayout(900, 480, false, 13);
        verifyModals();
        checks++;
        verifyScrollbar();
        checks++;
        return checks;
    }

    private static int verifyLayout(int width, int height, boolean compact, int minimumRows) {
        ProfileManagerScreen.Layout layout = ProfileManagerScreen.Layout.calculate(width, height);
        expect(layout.compact() == compact, "Unexpected profile layout mode at " + width + "x" + height);
        expect(layout.tabsTop() >= MapUiTheme.HEADER_HEIGHT
                        && layout.tabsBottom() <= layout.listTop()
                        && layout.listTop() < layout.listRowsTop()
                        && layout.listRowsTop() + 24 <= layout.listBottom()
                        && layout.listBottom() < layout.footerTop(),
                "Profile vertical regions must not overlap at " + width + "x" + height);
        int visibleRows = Math.max(1,
                (layout.listRowsBottom() - layout.listRowsTop() + MapUiTheme.SPACE_2) / 26);
        expect(visibleRows >= minimumRows, "Profile rows must remain usable at " + width + "x" + height);
        expect(layout.listRowRight() > layout.listLeft() + MapUiTheme.SPACE_16
                        && layout.scrollbarRight() <= layout.listRight(),
                "Profile row and scrollbar must fit at " + width + "x" + height);
        int footerBottom = compact
                ? layout.footerTop() + MapUiTheme.SPACE_4
                + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_2 + MapUiTheme.CONTROL_HEIGHT
                : layout.footerTop() + MapUiTheme.SPACE_6 + MapUiTheme.CONTROL_HEIGHT;
        expect(footerBottom <= height - MapUiTheme.SPACE_8,
                "Profile footer actions must fit at " + width + "x" + height);
        if (!compact) {
            expect(layout.listRight() <= layout.detailsLeft()
                            && layout.detailsLeft() < layout.detailsRight()
                            && layout.detailsRight() <= width - MapUiTheme.SPACE_8,
                    "Profile detail panel must not overlap the list at " + width + "x" + height);
        }
        return 5;
    }

    private static void verifyModals() {
        for (int[] size : new int[][]{{320, 180}, {320, 240}, {427, 240}, {900, 480}}) {
            ProfileManagerScreen.ModalRect editor = ProfileManagerScreen.ModalRect.editor(size[0], size[1]);
            ProfileManagerScreen.ModalRect confirm = ProfileManagerScreen.ModalRect.confirm(size[0], size[1]);
            expect(editor.left() >= 8 && editor.top() >= 8
                            && editor.right() <= size[0] - 8 && editor.bottom() <= size[1] - 8,
                    "Profile editor modal must fit at " + size[0] + "x" + size[1]);
            expect(confirm.left() >= 8 && confirm.top() >= 8
                            && confirm.right() <= size[0] - 8 && confirm.bottom() <= size[1] - 8,
                    "Profile confirmation modal must fit at " + size[0] + "x" + size[1]);
            expect(editor.editorFieldTop() >= editor.top() + 64
                            && editor.editorFieldTop() + MapUiTheme.CONTROL_HEIGHT
                            <= editor.bottom() - 36,
                    "Profile description, field, and actions must remain separated");
        }
    }

    private static void verifyScrollbar() {
        ProfileManagerScreen.Layout layout = ProfileManagerScreen.Layout.calculate(320, 180);
        int visible = 1;
        int total = 100;
        int maximum = total - visible;
        ProfileManagerScreen.ScrollbarGeometry start = ProfileManagerScreen.ScrollbarGeometry.calculate(
                layout, total, visible, 0
        );
        ProfileManagerScreen.ScrollbarGeometry end = ProfileManagerScreen.ScrollbarGeometry.calculate(
                layout, total, visible, maximum
        );
        ProfileManagerScreen.ScrollbarGeometry hidden = ProfileManagerScreen.ScrollbarGeometry.calculate(
                layout, visible, visible, 0
        );
        expect(start.visible() && !hidden.visible(), "Profile scrollbar visibility must match overflow");
        expect(start.thumbTop() == start.trackTop() && end.thumbBottom() == end.trackBottom(),
                "Profile scrollbar endpoints must map exactly");
        expect(start.scrollForPointer(start.trackTop() - 100, 0) == 0
                        && end.scrollForPointer(end.trackBottom() + 100, 0) == maximum,
                "Profile scrollbar must clamp pointer dragging");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
