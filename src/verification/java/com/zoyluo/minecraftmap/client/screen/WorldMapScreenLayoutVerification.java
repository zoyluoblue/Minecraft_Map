package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.waypoint.CoordinateParser;

import java.util.Map;

/** Deterministic checks for the full-screen map's primary-canvas and drawer geometry. */
public final class WorldMapScreenLayoutVerification {
    private static final int[][] SUPPORTED_SIZES = {
            {320, 180},
            {320, 240},
            {427, 240},
            {512, 288},
            {640, 360},
            {900, 480}
    };

    private WorldMapScreenLayoutVerification() {
    }

    public static void main(String[] args) {
        verifyAdversarialLayout();
        System.out.println("World map adversarial UI verification: PASS");
    }

    public static void verify() {
        verifyDesktopDrawerBound();
        verifyCompactDrawerOverlaysMap();
        verifyClosedDrawerRestoresPrimaryCanvas();
        verifyVerticalZoomInteraction();
        verifyAdversarialLayout();
    }

    public static void verifyAdversarialLayout() {
        verifyEditorModalGeometry();
        verifyPickerGeometryAndPagination();
        verifyShortDrawerBandsDoNotCollide();
        verifyZoomRailSurvivesSupportedSizes();
        verifyStatusToastAvoidsDrawerFooter();
        verifyEscapeHierarchy();
        verifyCustomColorAndGroupLimits();
        verifyCoordinatePasteAndGroupSearch();
        verifyTextFocusOwnsEditingKeys();
        verifyOverlayFocusPolicies();
    }

    private static void verifyDesktopDrawerBound() {
        for (int[] size : new int[][]{{620, 330}, {800, 480}, {1_920, 540}}) {
            WorldMapScreen.Layout layout = WorldMapScreen.Layout.calculate(size[0], size[1], true);
            expect(!layout.compact(), "desktop fixture must use non-compact layout");
            expect(layout.drawerWidth() <= 220, "desktop drawer must not exceed 220 px");
            expect(layout.drawerWidth() <= size[0] * 3 / 10,
                    "desktop drawer must not exceed 30 percent of screen width");
            expect(layout.mapWidth() > layout.drawerWidth(),
                    "desktop map must remain the dominant surface");
        }
    }

    private static void verifyCompactDrawerOverlaysMap() {
        for (int[] size : new int[][]{{180, 160}, {320, 240}, {512, 288}, {800, 300}}) {
            WorldMapScreen.Layout closed = WorldMapScreen.Layout.calculate(size[0], size[1], false);
            WorldMapScreen.Layout open = WorldMapScreen.Layout.calculate(size[0], size[1], true);
            expect(open.compact(), "compact fixture must use overlay layout");
            expect(open.drawerWidth() <= 220, "compact drawer must remain bounded");
            expect(open.drawerRight() <= size[0] - 12, "compact drawer must remain on screen");
            expect(open.mapLeft() == closed.mapLeft() && open.mapRight() == closed.mapRight(),
                    "compact drawer must overlay instead of shrinking the map");
        }
    }

    private static void verifyClosedDrawerRestoresPrimaryCanvas() {
        WorldMapScreen.Layout closed = WorldMapScreen.Layout.calculate(1_024, 576, false);
        WorldMapScreen.Layout open = WorldMapScreen.Layout.calculate(1_024, 576, true);
        expect(closed.drawerWidth() == 0, "closed drawer must consume no width");
        expect(closed.mapWidth() > open.mapWidth(), "closing drawer must restore map width");
        expect(closed.mapHeight() == open.mapHeight(), "drawer state must not change map height");
    }

    private static void verifyVerticalZoomInteraction() {
        double[] dispatched = {Double.NaN};
        WorldMapScreen.VerticalZoomWidget widget = new WorldMapScreen.VerticalZoomWidget(
                100, 40, 120, 1.0D, 0.125D, 10.0D, value -> dispatched[0] = value
        );

        expect(widget.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_UP, 0, 0),
                "focused zoom rail must consume Up");
        expectClose(widget.valueForVerification(), 0.8D, "Up zooms in by one step");
        expect(widget.keyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN, 0, 0),
                "focused zoom rail must consume Down");
        expectClose(widget.valueForVerification(), 1.0D, "Down zooms out by one step");

        double midpoint = (widget.trackTop() + widget.trackBottom()) * 0.5D;
        widget.onClick(widget.getX() + widget.getWidth() * 0.5D, midpoint);
        expectClose(widget.valueForVerification(), Math.sqrt(0.125D * 10.0D),
                "track click uses logarithmic midpoint");
        expectClose(dispatched[0], widget.valueForVerification(), "track click dispatches immediately");

        widget.onDrag(widget.getX() + widget.getWidth() * 0.5D, widget.trackBottom(), 0.0D, 20.0D);
        widget.onRelease(widget.getX() + widget.getWidth() * 0.5D, widget.trackBottom());
        expectClose(widget.valueForVerification(), 10.0D, "thumb drag reaches zoom-out endpoint");
        expectClose(dispatched[0], 10.0D, "release flushes a throttled drag endpoint");
    }

    private static void verifyEditorModalGeometry() {
        for (int[] size : SUPPORTED_SIZES) {
            WorldMapScreen.ModalRect modal = WorldMapScreen.ModalRect.editor(size[0], size[1]);
            WorldMapScreen.EditorLayout editor = WorldMapScreen.EditorLayout.calculate(modal);
            expect(modal.left() >= 0 && modal.top() >= 0,
                    label(size, "editor modal must start on screen"));
            expect(modal.right() <= size[0] && modal.bottom() <= size[1],
                    label(size, "editor modal must end on screen"));
            expect(editor.contentLeft() >= modal.left() && editor.contentLeft() + editor.contentWidth() <= modal.right(),
                    label(size, "editor content must stay inside the modal"));
            expect(editor.nameY() >= modal.top() + 20,
                    label(size, "editor heading must not collide with name input"));
            expect(editor.nameY() + 20 <= editor.coordinatesY(),
                    label(size, "name and coordinate inputs must not overlap"));
            expect(editor.coordinatesY() + 20 <= editor.primaryOptionsY(),
                    label(size, "coordinate and primary option rows must not overlap"));
            expect(editor.primaryOptionsY() + 20 <= editor.secondaryOptionsY(),
                    label(size, "option rows must not overlap"));
            expect(editor.secondaryOptionsY() + 20 <= editor.footerY(),
                    label(size, "editor options must not overlap the fixed footer"));
            expect(editor.footerY() + 20 <= modal.bottom(),
                    label(size, "editor footer must stay inside the modal"));

            int thirdRight = editor.contentLeft() + (editor.coordinateWidth() + 4) * 2
                    + editor.coordinateWidth();
            expect(thirdRight + 4 <= editor.pasteX(),
                    label(size, "XYZ inputs must not collide with Paste XYZ"));
            expect(editor.pasteWidth() >= 54
                            && editor.pasteX() + editor.pasteWidth() <= editor.contentLeft() + editor.contentWidth(),
                    label(size, "Paste XYZ must remain a visible bounded target"));
            for (int index = 0; index < 3; index++) {
                int cellLeft = editor.coordinateCellX(index);
                int fieldLeft = editor.coordinateFieldX(index);
                expect(fieldLeft - cellLeft >= 10,
                        label(size, "each coordinate input must retain a visible axis-label gutter"));
                expect(editor.coordinateFieldWidth() >= 40,
                        label(size, "each labeled coordinate input must retain usable text width"));
                expect(fieldLeft + editor.coordinateFieldWidth() <= cellLeft + editor.coordinateWidth(),
                        label(size, "axis label and coordinate input must stay inside their cell"));
            }
        }
    }

    private static void verifyPickerGeometryAndPagination() {
        for (int[] size : SUPPORTED_SIZES) {
            verifyPicker(size, WorldMapScreen.PickerLayout.color(size[0], size[1]), "color");
            WorldMapScreen.PickerLayout group = WorldMapScreen.PickerLayout.group(size[0], size[1]);
            verifyPicker(size, group, "group");
            expect(pageCount(128, group.pageSize()) >= 1,
                    label(size, "128 groups must have a finite page count"));
            expect(pageCount(0, group.pageSize()) == 1,
                    label(size, "empty group picker must still expose one stable page"));
            if (size[0] < 420) {
                expect(group.columns() == 1,
                        label(size, "narrow group picker must preserve label width"));
            } else {
                expect(group.columns() == 2,
                        label(size, "wide group picker should use two columns"));
            }
            expect(group.searchY() + 20 <= group.contentTop(),
                    label(size, "group search must not overlap group choices"));
        }
    }

    private static void verifyPicker(int[] size, WorldMapScreen.PickerLayout picker, String kind) {
        WorldMapScreen.ModalRect modal = picker.modal();
        expect(modal.left() >= 0 && modal.top() >= 0 && modal.right() <= size[0] && modal.bottom() <= size[1],
                label(size, kind + " picker must stay on screen"));
        expect(picker.contentTop() >= modal.top() + 20,
                label(size, kind + " picker heading must not overlap choices"));
        expect(picker.rows() >= 1 && picker.columns() >= 1 && picker.cellWidth() >= 54,
                label(size, kind + " picker must retain usable targets"));
        int lastRowBottom = picker.contentTop() + (picker.rows() - 1) * picker.rowStride() + 20;
        expect(lastRowBottom <= picker.footerY(),
                label(size, kind + " choices must not collide with navigation"));
        expect(picker.footerY() + 20 <= modal.bottom(),
                label(size, kind + " navigation must stay inside the modal"));
    }

    private static void verifyShortDrawerBandsDoNotCollide() {
        for (int[] size : SUPPORTED_SIZES) {
            WorldMapScreen.Layout layout = WorldMapScreen.Layout.calculate(size[0], size[1], true);
            WorldMapScreen.DrawerControlsLayout controls = WorldMapScreen.DrawerControlsLayout.calculate(layout);
            expect(controls.actionY() >= layout.drawerTop(), label(size, "drawer actions must start inside drawer"));
            expect(controls.searchY() + 20 <= layout.drawerListTop(),
                    label(size, "drawer search must not overlap waypoint rows"));
            if (controls.shortHeight()) {
                expect(controls.secondaryY() == -1 && controls.filterY() == -1,
                        label(size, "short drawer must collapse nonessential toolbar rows"));
            } else {
                expect(controls.actionY() + 20 <= controls.secondaryY(),
                        label(size, "drawer primary and secondary actions must not overlap"));
                expect(controls.secondaryY() + 20 <= controls.searchY(),
                        label(size, "drawer actions and search must not overlap"));
                expect(controls.searchY() + 20 <= controls.filterY(),
                        label(size, "drawer search and filters must not overlap"));
                expect(controls.filterY() + 20 <= layout.drawerListTop(),
                        label(size, "drawer filters and rows must not overlap"));
            }
            expect(layout.drawerListTop() + 20 <= layout.drawerBottom(),
                    label(size, "drawer must retain at least one bounded row"));
        }
    }

    private static void verifyZoomRailSurvivesSupportedSizes() {
        for (int[] size : SUPPORTED_SIZES) {
            for (boolean drawerOpen : new boolean[]{false, true}) {
                WorldMapScreen.Layout layout = WorldMapScreen.Layout.calculate(size[0], size[1], drawerOpen);
                expect(layout.mapWidth() >= 72,
                        label(size, "map must retain enough width for the vertical zoom rail"));
                expect(WorldMapScreen.zoomControlHeight(layout)
                                >= WorldMapScreen.VerticalZoomWidget.MINIMUM_HEIGHT,
                        label(size, "vertical zoom rail must remain available with drawer=" + drawerOpen));
            }
        }
    }

    private static void verifyStatusToastAvoidsDrawerFooter() {
        for (int[] size : SUPPORTED_SIZES) {
            WorldMapScreen.Layout layout = WorldMapScreen.Layout.calculate(size[0], size[1], true);
            int footerTop = layout.drawerBottom() - 20 - 6;
            int toastTop = WorldMapScreen.statusToastTop(size[1], layout, true);
            expect(toastTop >= 40, label(size, "status toast must stay below the global header"));
            expect(toastTop + 18 + 4 <= footerTop,
                    label(size, "status toast must not collide with selected-waypoint footer actions"));
        }
    }

    private static void verifyEscapeHierarchy() {
        expect(WorldMapScreen.Overlay.COLOR_PICKER.escapeTarget() == WorldMapScreen.Overlay.EDITOR,
                "Esc from color choices returns to the editor draft");
        expect(WorldMapScreen.Overlay.GROUP_PICKER.escapeTarget() == WorldMapScreen.Overlay.EDITOR,
                "Esc from group choices returns to the editor draft");
        expect(WorldMapScreen.Overlay.GROUP_CREATE.escapeTarget() == WorldMapScreen.Overlay.GROUP_PICKER,
                "Esc from group creation returns to group choices");
        expect(WorldMapScreen.Overlay.COLOR_CUSTOM.escapeTarget() == WorldMapScreen.Overlay.COLOR_PICKER,
                "Esc from RGB customization returns to color choices");
        expect(WorldMapScreen.Overlay.EDITOR.escapeTarget() == WorldMapScreen.Overlay.NONE,
                "Esc from the editor closes only the editor layer");
        expect(WorldMapScreen.Overlay.COLOR_CUSTOM.editorFlow()
                        && WorldMapScreen.Overlay.GROUP_CREATE.editorFlow(),
                "nested pickers must be recognized as one editor flow during status changes");
        expect(!WorldMapScreen.Overlay.DELETE_CONFIRM.editorFlow(),
                "destructive confirmations must not survive a lost-interaction transition");
    }

    private static void verifyCustomColorAndGroupLimits() {
        expect(WorldMapScreen.composeColor(0, 0, 0) == 0xFF000000,
                "RGB lower bounds compose an opaque black swatch");
        expect(WorldMapScreen.composeColor(255, 255, 255) == 0xFFFFFFFF,
                "RGB upper bounds compose an opaque white swatch");
        expect(WorldMapScreen.composeColor(-1, 256, 127) == 0xFF00FF7F,
                "RGB values are clamped before composing the visible swatch");
        expect(WorldMapScreen.canResolveGroupName(false, 127),
                "a new group is accepted below the 128-group limit");
        expect(!WorldMapScreen.canResolveGroupName(false, 128),
                "a new group is rejected at the 128-group limit");
        expect(WorldMapScreen.canResolveGroupName(true, 128),
                "an existing group name remains reusable at the 128-group limit");

        WorldMapScreen.PickerLayout customColor = WorldMapScreen.PickerLayout.color(320, 180);
        expect(customColor.contentTop() + 48 + 20 <= customColor.footerY(),
                "320x180 RGB sliders must not collide with Apply/Cancel");
        WorldMapScreen.ModalRect preview = WorldMapScreen.customColorPreviewRect(customColor);
        expect(preview.left() >= customColor.modal().left()
                        && preview.right() <= customColor.modal().right()
                        && preview.top() >= customColor.modal().top()
                        && preview.bottom() <= customColor.modal().bottom(),
                "320x180 RGB live preview swatch must stay inside its modal");
        expect(preview.width() >= 32 && preview.bottom() - preview.top() >= 10,
                "RGB live preview must remain visually observable");
        expect(WorldMapScreen.composeColor(12, 34, 56) != WorldMapScreen.composeColor(13, 34, 56),
                "RGB preview color must change immediately when a channel changes");
    }

    private static void verifyCoordinatePasteAndGroupSearch() {
        CoordinateParser.Coordinates pasted = CoordinateParser.parse("-5.5, 85.625, -0.001");
        expect(pasted.equals(new CoordinateParser.Coordinates(-5.5D, 85.625D, -0.001D)),
                "Paste XYZ must accept one complete bounded coordinate triple");

        Map<String, String> groups = Map.of("minecraft_map:farm", "牧场 / Ranch");
        expect(WorldMapScreen.waypointGroupName(groups, "minecraft_map:farm").equals("牧场 / Ranch"),
                "drawer group labels must resolve visible display names");
        expect(WorldMapScreen.waypointGroupName(groups, "minecraft_map:unknown").equals("minecraft_map:unknown"),
                "unknown group labels must fall back to their stable IDs");
        expect(WorldMapScreen.matchesWaypointSearch(
                        "Home", "minecraft:overworld", "minecraft_map:farm", "牧场 / Ranch", "ranch"),
                "drawer search must match a visible group display name");
        expect(WorldMapScreen.matchesWaypointSearch(
                        "Home", "minecraft:overworld", "minecraft_map:farm", "牧场 / Ranch", "minecraft_map:farm"),
                "drawer search must continue to match stable group IDs");
    }

    private static void verifyTextFocusOwnsEditingKeys() {
        expect(!WorldMapScreen.shouldHandleMapShortcut(WorldMapScreen.Overlay.NONE, true),
                "focused text input must own Home/Delete instead of the map");
        expect(WorldMapScreen.shouldHandleMapShortcut(WorldMapScreen.Overlay.NONE, false),
                "map Home/Delete remain available when no text field is focused");
        expect(!WorldMapScreen.shouldHandleMapShortcut(WorldMapScreen.Overlay.EDITOR, false),
                "map Home/Delete must stay disabled throughout modal editing");
    }

    private static void verifyOverlayFocusPolicies() {
        expect(WorldMapScreen.Overlay.GROUP_PICKER.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.GROUP_SEARCH,
                "group picker must focus its search field on open");
        expect(WorldMapScreen.Overlay.COLOR_PICKER.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.FIRST_OPTION,
                "color picker must focus its first visible option");
        expect(WorldMapScreen.Overlay.COLOR_CUSTOM.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.FIRST_SLIDER,
                "custom RGB must focus its first slider");
        expect(WorldMapScreen.Overlay.DELETE_CONFIRM.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.CANCEL,
                "destructive confirmation must default keyboard focus to Cancel");
        expect(WorldMapScreen.Overlay.CONTEXT_MENU.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.FIRST_ACTION,
                "context menu must expose an immediate keyboard target");
        expect(WorldMapScreen.Overlay.LAYER_MENU.initialFocusTarget()
                        == WorldMapScreen.OverlayFocusTarget.FIRST_OPTION,
                "layer menu must focus the first enabled option");
    }

    private static String label(int[] size, String message) {
        return size[0] + "x" + size[1] + ": " + message;
    }

    private static int pageCount(int itemCount, int pageSize) {
        return Math.max(1, (itemCount + pageSize - 1) / pageSize);
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectClose(double actual, double expected, String message) {
        if (Math.abs(actual - expected) > 1.0E-9D) {
            throw new AssertionError(message + ": expected " + expected + ", got " + actual);
        }
    }
}
