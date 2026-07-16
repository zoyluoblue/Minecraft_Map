package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Deterministic geometry checks for the responsive settings workspace. */
public final class SettingsScreenLayoutVerification {
    private SettingsScreenLayoutVerification() {
    }

    public static int verify() {
        int checks = 0;
        verifyLayout(320, 180, false, 1);
        checks++;
        verifyLayout(320, 240, false, 2);
        checks++;
        verifyLayout(427, 240, false, 2);
        checks++;
        verifyLayout(512, 288, false, 3);
        checks++;
        verifyLayout(640, 360, false, 5);
        checks++;
        verifyLayout(700, 330, true, 4);
        checks++;
        verifyLayout(900, 480, true, 7);
        checks++;
        verifyNavigationAndTiers();
        checks++;
        verifyPageResetIsolation();
        checks++;
        return checks;
    }

    private static void verifyLayout(int width, int height, boolean previewVisible, int minimumRows) {
        SettingsScreen.Layout layout = SettingsScreen.Layout.calculate(width, height);
        double navigationCenterX = (layout.navigationLeft() + layout.navigationRight()) * 0.5D;
        double navigationCenterY = (layout.navigationTop() + layout.navigationBottom()) * 0.5D;

        boolean columnsAreOrdered = layout.navigationLeft() < layout.navigationRight()
                && layout.navigationRight() <= layout.contentLeft()
                && layout.contentLeft() < layout.contentRight()
                && (!previewVisible
                || layout.contentRight() <= layout.previewLeft()
                && layout.previewLeft() < layout.previewRight());
        boolean navigationFits = navigationFits(layout, false) && navigationFits(layout, true);
        boolean labelsDoNotOverlapControls = layout.settingLabelRight()
                <= layout.settingControlLeft() - 6;
        boolean navigationDoesNotScrollContent = !layout.contentContains(navigationCenterX, navigationCenterY);
        boolean compactSwitchKeepsHitTarget = ToggleSwitchWidget.VISUAL_WIDTH * 3 <= 52
                && ToggleSwitchWidget.VISUAL_HEIGHT * 3 <= MapUiTheme.CONTROL_HEIGHT
                && ToggleSwitchWidget.HIT_TARGET_WIDTH >= ToggleSwitchWidget.VISUAL_WIDTH
                && MapUiTheme.CONTROL_HEIGHT >= ToggleSwitchWidget.VISUAL_HEIGHT;
        boolean footerFits = footerWidgetsFit(layout, width, height);
        int visibleRows = layout.visibleSettingRows();
        int totalItems = 16;
        int maximumScroll = totalItems - visibleRows;
        SettingsScreen.ScrollbarGeometry scrollbarStart = SettingsScreen.scrollbarGeometry(
                layout, totalItems, visibleRows, 0
        );
        SettingsScreen.ScrollbarGeometry scrollbarEnd = SettingsScreen.scrollbarGeometry(
                layout, totalItems, visibleRows, maximumScroll
        );
        int middleScroll = maximumScroll / 2;
        SettingsScreen.ScrollbarGeometry scrollbarMiddle = SettingsScreen.scrollbarGeometry(
                layout, totalItems, visibleRows, middleScroll
        );
        SettingsScreen.ScrollbarGeometry hiddenScrollbar = SettingsScreen.scrollbarGeometry(
                layout, visibleRows, visibleRows, 0
        );
        boolean scrollbarFits = scrollbarStart.visible()
                && layout.settingControlLeft() + layout.settingControlWidth() <= scrollbarStart.trackLeft() - 4
                && scrollbarStart.trackRight() == layout.contentRight() - 6
                && scrollbarStart.thumbTop() == scrollbarStart.trackTop()
                && scrollbarEnd.thumbBottom() == scrollbarEnd.trackBottom()
                && !hiddenScrollbar.visible()
                && scrollbarStart.scrollForPointer(scrollbarStart.thumbTop() + 1, 1) == 0
                && scrollbarMiddle.scrollForPointer(scrollbarMiddle.thumbTop() + 1, 1) == middleScroll
                && scrollbarEnd.scrollForPointer(scrollbarEnd.thumbTop() + 1, 1) == maximumScroll
                && scrollbarStart.scrollForPointer(scrollbarStart.trackTop() - 100, 0) == 0
                && scrollbarEnd.scrollForPointer(scrollbarEnd.trackBottom() + 100, 0) == maximumScroll;

        if (layout.previewVisible() != previewVisible
                || !columnsAreOrdered
                || !navigationFits
                || visibleRows < minimumRows
                || !labelsDoNotOverlapControls
                || !navigationDoesNotScrollContent
                || !compactSwitchKeepsHitTarget
                || !footerFits
                || !scrollbarFits) {
            throw new AssertionError("Invalid settings layout at " + width + "x" + height);
        }
    }

    private static boolean footerWidgetsFit(SettingsScreen.Layout layout, int width, int height) {
        int y = layout.footerTop() + MapUiTheme.SPACE_6;
        int gap = MapUiTheme.SPACE_4;
        int resetWidth = layout.compact() ? (width < 300 ? 34 : width < 400 ? 48 : 62) : 88;
        int actionWidth = layout.compact() ? (width < 300 ? 40 : width < 400 ? 48 : 54) : 72;
        int resetPageLeft = MapUiTheme.SPACE_12;
        int resetAllLeft = resetPageLeft + resetWidth + gap;
        int doneRight = width - MapUiTheme.SPACE_12;
        int doneLeft = doneRight - actionWidth;
        int applyRight = doneLeft - gap;
        int applyLeft = applyRight - actionWidth;
        int cancelRight = applyLeft - gap;
        int cancelLeft = cancelRight - actionWidth;
        int buttonBottom = y + MapUiTheme.CONTROL_HEIGHT;
        return layout.footerTop() >= layout.contentBottom()
                && y >= layout.footerTop()
                && buttonBottom <= height - MapUiTheme.SPACE_8
                && resetPageLeft >= MapUiTheme.SPACE_8
                && resetAllLeft >= resetPageLeft + resetWidth + gap
                && resetAllLeft + resetWidth <= cancelLeft - gap
                && cancelLeft >= MapUiTheme.SPACE_8
                && cancelRight <= applyLeft - gap
                && applyRight <= doneLeft - gap
                && doneRight <= width - MapUiTheme.SPACE_8;
    }

    private static boolean navigationFits(SettingsScreen.Layout layout, boolean advanced) {
        int categoryCount = SettingsScreen.navigationCategories(advanced).size() + 1;
        int finalIndex = categoryCount - 1;
        int finalButtonBottom = layout.navigationButtonTop(finalIndex, categoryCount)
                + layout.navigationButtonHeight(categoryCount);
        int finalButtonRight = layout.navigationButtonLeft(finalIndex, categoryCount)
                + layout.navigationButtonWidth(categoryCount);
        return finalButtonBottom <= layout.navigationBottom() - 4
                && finalButtonRight <= layout.navigationRight() - MapUiTheme.SPACE_6;
    }

    private static void verifyNavigationAndTiers() {
        List<MapUiModel.SettingsCategory> basic = SettingsScreen.navigationCategories(false);
        List<MapUiModel.SettingsCategory> advanced = SettingsScreen.navigationCategories(true);
        expect(basic.equals(List.of(
                        MapUiModel.SettingsCategory.GENERAL,
                        MapUiModel.SettingsCategory.MINIMAP,
                        MapUiModel.SettingsCategory.ENTITY_RADAR,
                        MapUiModel.SettingsCategory.CONTROLS
                )),
                "Common settings must expose exactly four primary categories");
        expect(advanced.contains(MapUiModel.SettingsCategory.WORLD_MAP)
                        && advanced.contains(MapUiModel.SettingsCategory.WAYPOINTS)
                        && advanced.contains(MapUiModel.SettingsCategory.PERFORMANCE_STORAGE)
                        && advanced.contains(MapUiModel.SettingsCategory.DIAGNOSTICS)
                        && !advanced.contains(MapUiModel.SettingsCategory.ENTITY_RADAR),
                "Advanced navigation must contain secondary categories and diagnostics only");

        List<String> basicIds = List.of(
                "general.fair_play", "general.privacy",
                "minimap.enabled", "minimap.shape", "minimap.corner", "minimap.size",
                "minimap.zoom", "minimap.orientation",
                "radar.enabled", "radar.range", "radar.entity_types",
                "controls.map_key", "controls.settings_key", "controls.coordinate_manager_key"
        );
        List<String> advancedIds = List.of(
                "general.reduced_motion", "general.language", "general.profiles",
                "minimap.border", "minimap.opacity", "minimap.coordinates", "minimap.cardinals",
                "minimap.biome", "minimap.height", "minimap.chunk_boundaries", "minimap.waypoint_distance",
                "world_map.rendering_mode",
                "waypoints.beacon", "waypoints.edge_indicator", "waypoints.default_group",
                "waypoints.default_color", "waypoints.default_icon", "waypoints.teleport_confirmation",
                "performance.preset", "performance.disk_cache_mib",
                "controls.minimap_zoom_in", "controls.minimap_zoom_out",
                "controls.minimap_frame_grow", "controls.minimap_frame_shrink"
        );
        List<String> hiddenIds = List.of(
                "general.server_name", "general.server_address",
                "minimap.margin", "minimap.gui_scale",
                "world_map.default_zoom", "world_map.cave_mode", "world_map.slice_follows",
                "world_map.slice_layer", "performance.active_cache_mib"
        );
        expect(basicIds.size() == 14 && basicIds.stream().allMatch(id ->
                        MapUiModel.SettingTier.forSettingId(id) == MapUiModel.SettingTier.BASIC),
                "Common settings must contain the approved 14 entries");
        expect(advancedIds.size() == 24 && advancedIds.stream().allMatch(id ->
                        MapUiModel.SettingTier.forSettingId(id) == MapUiModel.SettingTier.ADVANCED),
                "Advanced settings must contain the approved 24 entries");
        expect(hiddenIds.size() == 9 && hiddenIds.stream().allMatch(id ->
                        MapUiModel.SettingTier.forSettingId(id) == MapUiModel.SettingTier.HIDDEN),
                "The approved nine internal settings must remain hidden");
        expect(MapUiModel.SettingTier.forSettingId("general.recovery") == MapUiModel.SettingTier.BASIC,
                "Conditional recovery must stay at the top of Common / General");
    }

    private static void verifyPageResetIsolation() {
        MapUiModel.SettingsDraft current = new MapUiModel.SettingsDraft(Map.of(
                "general.fair_play", new MapUiModel.ToggleValue(true),
                "general.reduced_motion", new MapUiModel.ToggleValue(true),
                "general.server_name", new MapUiModel.DisplayValue("private")
        ));
        MapUiModel.SettingsDraft defaults = new MapUiModel.SettingsDraft(Map.of(
                "general.fair_play", new MapUiModel.ToggleValue(false),
                "general.reduced_motion", new MapUiModel.ToggleValue(false),
                "general.server_name", new MapUiModel.DisplayValue("hidden")
        ));
        MapUiModel.SettingEntry visible = new MapUiModel.SettingEntry(
                "general.fair_play",
                MapUiModel.SettingsCategory.GENERAL,
                "screen.minecraft_map.setting.general.fair_play.label",
                "screen.minecraft_map.setting.general.fair_play.description",
                MapUiModel.SettingKind.TOGGLE,
                new MapUiModel.ToggleValue(true),
                List.of(),
                0.0D,
                0.0D,
                1.0D,
                true,
                Optional.empty()
        );
        MapUiModel.SettingsDraft reset = SettingsScreen.resetVisibleSettings(current, defaults, List.of(visible));
        expect(reset.values().get("general.fair_play").equals(new MapUiModel.ToggleValue(false)),
                "Reset Page must reset the visible common setting");
        expect(reset.values().get("general.reduced_motion").equals(new MapUiModel.ToggleValue(true)),
                "Reset Page must preserve advanced settings on the same category");
        expect(reset.values().get("general.server_name").equals(new MapUiModel.DisplayValue("private")),
                "Reset Page must preserve hidden compatibility values");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
