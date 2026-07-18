package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.render.MapRenderMath;
import com.zoyluo.minecraftmap.client.render.MapTextureCanvas;
import com.zoyluo.minecraftmap.client.render.PlayerMarkerRenderer;
import com.zoyluo.minecraftmap.client.render.RadarMarkerRenderer;
import com.zoyluo.minecraftmap.client.ui.MapUiController;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTexts;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import com.zoyluo.minecraftmap.input.ShortcutAction;
import com.zoyluo.minecraftmap.input.ShortcutBinding;
import com.zoyluo.minecraftmap.input.ShortcutBindings;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.radar.RadarCategory;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Responsive settings workspace backed by a non-persistent preview draft. */
public final class SettingsScreen extends Screen {
    private static final int SETTING_ROW_HEIGHT = 46;
    private static final int PREVIEW_CANVAS_SIZE = 160;
    private static final int CONTENT_SCROLLBAR_WIDTH = 6;
    private static final int CONTENT_SCROLLBAR_HIT_PADDING = 2;
    private static final int CONTENT_SCROLLBAR_MIN_THUMB_HEIGHT = 18;
    private static final String MINIMAP_CORNER_SETTING_ID = "minimap.corner";
    private static final String REDUCED_MOTION_SETTING_ID = "general.reduced_motion";
    private static final List<MapUiModel.SettingsCategory> BASIC_CATEGORIES = List.of(
            MapUiModel.SettingsCategory.GENERAL,
            MapUiModel.SettingsCategory.MINIMAP,
            MapUiModel.SettingsCategory.ENTITY_RADAR,
            MapUiModel.SettingsCategory.CONTROLS
    );
    private static final List<MapUiModel.SettingsCategory> ADVANCED_CATEGORIES = List.of(
            MapUiModel.SettingsCategory.GENERAL,
            MapUiModel.SettingsCategory.MINIMAP,
            MapUiModel.SettingsCategory.WORLD_MAP,
            MapUiModel.SettingsCategory.WAYPOINTS,
            MapUiModel.SettingsCategory.PERFORMANCE_STORAGE,
            MapUiModel.SettingsCategory.CONTROLS,
            MapUiModel.SettingsCategory.DIAGNOSTICS
    );
    private static final Map<String, ShortcutAction> SHORTCUT_ACTIONS = Map.of(
            "controls.map_key", ShortcutAction.OPEN_WORLD_MAP,
            "controls.settings_key", ShortcutAction.OPEN_SETTINGS,
            "controls.coordinate_manager_key", ShortcutAction.OPEN_COORDINATE_MANAGER,
            "controls.minimap_zoom_in", ShortcutAction.MINIMAP_ZOOM_IN,
            "controls.minimap_zoom_out", ShortcutAction.MINIMAP_ZOOM_OUT,
            "controls.minimap_frame_grow", ShortcutAction.MINIMAP_FRAME_GROW,
            "controls.minimap_frame_shrink", ShortcutAction.MINIMAP_FRAME_SHRINK
    );
    private static final List<ModifierKey> MODIFIER_KEYS = List.of(
            new ModifierKey(GLFW.GLFW_KEY_LEFT_CONTROL, ShortcutBinding.LEFT_CONTROL),
            new ModifierKey(GLFW.GLFW_KEY_RIGHT_CONTROL, ShortcutBinding.RIGHT_CONTROL),
            new ModifierKey(GLFW.GLFW_KEY_LEFT_ALT, ShortcutBinding.LEFT_ALT),
            new ModifierKey(GLFW.GLFW_KEY_RIGHT_ALT, ShortcutBinding.RIGHT_ALT),
            new ModifierKey(GLFW.GLFW_KEY_LEFT_SHIFT, ShortcutBinding.LEFT_SHIFT),
            new ModifierKey(GLFW.GLFW_KEY_RIGHT_SHIFT, ShortcutBinding.RIGHT_SHIFT),
            new ModifierKey(GLFW.GLFW_KEY_LEFT_SUPER, ShortcutBinding.LEFT_SUPER),
            new ModifierKey(GLFW.GLFW_KEY_RIGHT_SUPER, ShortcutBinding.RIGHT_SUPER)
    );

    private final Screen parent;
    private final MapUiController controller;

    private MapUiModel.SettingsView view;
    private MapUiModel.SettingsDraft baseline;
    private MapUiModel.SettingsDraft draft;
    private MapUiModel.SettingsCategory category = MapUiModel.SettingsCategory.GENERAL;
    private MapUiModel.SettingsCategory basicCategory = MapUiModel.SettingsCategory.GENERAL;
    private MapUiModel.SettingsCategory advancedCategory = MapUiModel.SettingsCategory.GENERAL;
    private boolean advancedSettings;
    private Layout layout = Layout.empty();
    private MapTextureCanvas previewCanvas;
    private boolean previewDirty = true;
    private int contentScroll;
    private int tickCounter;
    private int structureHash;
    private Overlay overlay = Overlay.NONE;
    private MapUiModel.ActionResult localResult;
    private int localResultTicks;
    private MapUiModel.SettingsSaveOperation activeSaveOperation;
    private long closeAfterSaveOperationId;
    private boolean preservePreviewOnRemoval;
    private boolean draggingContentScrollbar;
    private double contentScrollbarDragOffset;
    private String draftProfileId;
    private final Map<String, SwitchAnimation> switchAnimations = new HashMap<>();
    private final IdentityHashMap<Element, String> widgetFocusKeys = new IdentityHashMap<>();
    private final Map<String, Element> focusTargets = new HashMap<>();
    private MapUiModel.SettingEntry shortcutCaptureEntry;
    private ShortcutAction shortcutCaptureAction;
    private boolean shortcutModifierOnly;

    public SettingsScreen(Screen parent, MapUiController controller) {
        super(Text.translatable("screen.minecraft_map.settings.title"));
        this.parent = parent;
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    @Override
    protected void init() {
        boolean freshScreen = baseline == null && draft == null;
        refreshView(false);
        layout = Layout.calculate(width, height);
        consumeOwnedSettingsSaveResult();
        claimCompletedSettingsSaveOnReopen(freshScreen);
        rebuildWidgets();
    }

    @Override
    public void tick() {
        tickCounter++;
        consumeOwnedSettingsSaveResult();
        if (localResultTicks > 0 && --localResultTicks == 0) {
            localResult = null;
        }
        if (tickCounter % 10 == 0) {
            refreshView(true);
            previewDirty = true;
        }
        super.tick();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, MapUiTheme.BACKDROP);
        renderHeader(context);
        renderNavigation(context);
        renderContent(context, mouseX, mouseY);
        if (layout.previewVisible()) {
            renderPreview(context);
        }
        renderFooter(context);
        renderStatus(context);
        renderOverlayBackdrop(context);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (overlay != Overlay.NONE) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        if (!layout.contentContains(mouseX, mouseY)) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        int maximum = maximumContentScroll();
        int nextScroll = clamp(contentScroll - (int) Math.signum(verticalAmount), 0, maximum);
        if (nextScroll != contentScroll) {
            contentScroll = nextScroll;
            rebuildWidgets();
        }
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (overlay == Overlay.NONE && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            ScrollbarGeometry scrollbar = contentScrollbarGeometry();
            if (scrollbar.visible() && scrollbar.trackContains(mouseX, mouseY)) {
                blur();
                if (scrollbar.thumbContains(mouseX, mouseY)) {
                    draggingContentScrollbar = true;
                    contentScrollbarDragOffset = mouseY - scrollbar.thumbTop();
                } else {
                    int direction = mouseY < scrollbar.thumbTop() ? -1 : 1;
                    int nextScroll = clamp(
                            contentScroll + direction * Math.max(1, visibleSettingRows()),
                            0,
                            scrollbar.maximumScroll()
                    );
                    if (nextScroll != contentScroll) {
                        contentScroll = nextScroll;
                        rebuildWidgets();
                    }
                }
                return true;
            }
        }
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        if (handled && getFocused() != null && !children().contains(getFocused())) {
            blur();
        }
        return handled;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingContentScrollbar && overlay == Overlay.NONE) {
            ScrollbarGeometry scrollbar = contentScrollbarGeometry();
            if (!scrollbar.visible()) {
                draggingContentScrollbar = false;
                return true;
            }
            int nextScroll = scrollbar.scrollForPointer(mouseY, contentScrollbarDragOffset);
            if (nextScroll != contentScroll) {
                contentScroll = nextScroll;
                rebuildWidgets();
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingContentScrollbar) {
            draggingContentScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (overlay == Overlay.SHORTCUT_CAPTURE) {
            return captureShortcutKey(keyCode, scanCode);
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && overlay != Overlay.NONE) {
            overlay = Overlay.NONE;
            rebuildWidgets();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && advancedSettings) {
            setAdvancedSettings(false);
            return true;
        }
        if (overlay == Overlay.NONE
                && getFocused() instanceof SettingSliderWidget slider
                && slider.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (overlay == Overlay.NONE && maximumContentScroll() > 0) {
            int nextScroll = switch (keyCode) {
                case GLFW.GLFW_KEY_PAGE_UP -> contentScroll - visibleSettingRows();
                case GLFW.GLFW_KEY_PAGE_DOWN -> contentScroll + visibleSettingRows();
                case GLFW.GLFW_KEY_HOME -> 0;
                case GLFW.GLFW_KEY_END -> maximumContentScroll();
                default -> Integer.MIN_VALUE;
            };
            if (nextScroll != Integer.MIN_VALUE) {
                int clampedScroll = clamp(nextScroll, 0, maximumContentScroll());
                if (clampedScroll != contentScroll) {
                    contentScroll = clampedScroll;
                    rebuildWidgets();
                }
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        controller.discardSettingsPreview();
        if (client != null) {
            client.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        closePreviewCanvas();
        boolean preservePreview = preservePreviewOnRemoval;
        preservePreviewOnRemoval = false;
        if (!preservePreview) {
            controller.discardSettingsPreview();
        }
        super.removed();
    }

    /** Releases preview textures/LOD after a client resource reload; the next frame rebuilds them. */
    public void invalidateMapTexture() {
        closePreviewCanvas();
        previewDirty = true;
    }

    /** Prevents the global input router from dispatching keys while a new chord is being captured. */
    public boolean isCapturingShortcut() {
        return overlay == Overlay.SHORTCUT_CAPTURE;
    }

    private void rebuildWidgets() {
        String focusKey = getFocused() == null ? null : widgetFocusKeys.get(getFocused());
        clearChildren();
        blur();
        widgetFocusKeys.clear();
        focusTargets.clear();
        layout = Layout.calculate(width, height);
        ensurePreviewCanvas();
        if (overlay != Overlay.NONE) {
            addOverlayWidgets();
            if (!restoreFocus(focusKey)) {
                restoreFocus(overlay == Overlay.SHORTCUT_CAPTURE ? "overlay:cancel" : "overlay:confirm");
            }
            return;
        }
        addNavigationWidgets();
        addSettingWidgets();
        addFooterWidgets();
        if (!restoreFocus(focusKey)) {
            restoreFocus("navigation:mode");
        }
    }

    private void addNavigationWidgets() {
        List<MapUiModel.SettingsCategory> categories = navigationCategories(advancedSettings);
        int categoryCount = categories.size() + 1;
        int buttonHeight = layout.navigationButtonHeight(categoryCount);
        int index = 0;
        for (MapUiModel.SettingsCategory option : categories) {
            Text label = Text.translatable(option.translationKey());
            int buttonWidth = layout.navigationButtonWidth(categoryCount);
            ButtonWidget button = ButtonWidget.builder(fitText(label, buttonWidth - 10), ignored -> selectCategory(option))
                    .dimensions(layout.navigationButtonLeft(index, categoryCount),
                            layout.navigationButtonTop(index, categoryCount), buttonWidth, buttonHeight)
                    .build();
            button.active = option != category;
            button.setTooltip(Tooltip.of(label));
            track("navigation:" + option.name(), button);
            index++;
        }

        String modeKey = advancedSettings
                ? "screen.minecraft_map.action.basic_settings"
                : "screen.minecraft_map.action.advanced_settings";
        String tooltipKey = advancedSettings
                ? "screen.minecraft_map.settings.basic.description"
                : "screen.minecraft_map.settings.advanced.description";
        Text modeLabel = Text.translatable(modeKey);
        int modeWidth = layout.navigationButtonWidth(categoryCount);
        ButtonWidget modeButton = ButtonWidget.builder(
                        fitText(modeLabel, modeWidth - 10),
                        ignored -> setAdvancedSettings(!advancedSettings))
                .dimensions(
                        layout.navigationButtonLeft(index, categoryCount),
                        layout.navigationButtonTop(index, categoryCount),
                        modeWidth,
                        buttonHeight
                )
                .build();
        modeButton.setTooltip(Tooltip.of(Text.translatable(tooltipKey)));
        track("navigation:mode", modeButton);
    }

    private void addSettingWidgets() {
        if (category == MapUiModel.SettingsCategory.DIAGNOSTICS) {
            return;
        }
        List<MapUiModel.SettingEntry> entries = currentSettingEntries();
        int visibleRows = visibleSettingRows();
        contentScroll = clamp(contentScroll, 0, Math.max(0, entries.size() - visibleRows));
        int end = Math.min(entries.size(), contentScroll + visibleRows);
        int rowY = layout.settingListTop();
        for (int index = contentScroll; index < end; index++) {
            MapUiModel.SettingEntry entry = entries.get(index);
            addSettingControl(entry, rowY);
            rowY += SETTING_ROW_HEIGHT;
        }
    }

    private void addSettingControl(MapUiModel.SettingEntry entry, int rowY) {
        int controlWidth = layout.settingControlWidth();
        int controlX = layout.settingControlLeft();
        MapUiModel.SettingValue value = draft.value(entry.id(), entry.committedValue());

        switch (entry.kind()) {
            case TOGGLE -> {
                boolean enabled = value instanceof MapUiModel.ToggleValue toggle && toggle.enabled();
                int switchWidth = Math.min(ToggleSwitchWidget.HIT_TARGET_WIDTH, controlWidth);
                int switchX = controlX + controlWidth - switchWidth;
                SwitchAnimation animation = switchAnimations.get(entry.id());
                double animationFrom = animation == null ? (enabled ? 1.0D : 0.0D) : animation.from();
                long animationStarted = animation == null ? 0L : animation.startedNanos();
                boolean reducedMotion = toggleDraftValue(REDUCED_MOTION_SETTING_ID, false);
                ToggleSwitchWidget[] widget = new ToggleSwitchWidget[1];
                ToggleSwitchWidget toggle = new ToggleSwitchWidget(
                        switchX,
                        rowY + 12,
                        switchWidth,
                        MapUiTheme.CONTROL_HEIGHT,
                        enabled,
                        reducedMotion,
                        animationFrom,
                        animationStarted,
                        () -> {
                            switchAnimations.put(entry.id(), new SwitchAnimation(
                                    widget[0].animationProgress(System.nanoTime()),
                                    System.nanoTime()
                            ));
                            updateSetting(entry, new MapUiModel.ToggleValue(!enabled));
                        }
                );
                widget[0] = toggle;
                toggle.setMessage(Text.translatable(entry.labelKey())
                        .append(Text.literal(": "))
                        .append(Text.translatable(enabled
                                ? "screen.minecraft_map.value.enabled"
                                : "screen.minecraft_map.value.disabled")));
                configureSettingWidget(toggle, entry);
                track("setting:" + entry.id(), toggle);
            }
            case CHOICE -> {
                String current = value instanceof MapUiModel.ChoiceValue choice
                        ? choice.id()
                        : entry.choices().isEmpty() ? "unavailable" : entry.choices().getFirst().id();
                if (MINIMAP_CORNER_SETTING_ID.equals(entry.id())) {
                    addMinimapPositionControls(entry, current, controlX, rowY, controlWidth);
                } else {
                    ButtonWidget button = ButtonWidget.builder(choiceText(entry, current), ignored -> cycleChoice(entry, current))
                            .dimensions(controlX, rowY + 12, controlWidth, MapUiTheme.CONTROL_HEIGHT)
                            .build();
                    configureSettingButton(button, entry);
                    track("setting:" + entry.id(), button);
                }
            }
            case RANGE -> {
                double current = value instanceof MapUiModel.RangeValue range
                        ? range.value()
                        : entry.minimum();
                addRangeControls(entry, current, controlX, rowY, controlWidth);
            }
            case SHORTCUT -> {
                MapUiModel.ShortcutValue shortcut = value instanceof MapUiModel.ShortcutValue current
                        ? current
                        : shortcutValue(ShortcutBindings.defaults().binding(shortcutAction(entry)));
                addShortcutControls(entry, shortcut, controlX, rowY, controlWidth);
            }
            case RADAR_FILTER -> {
                MapUiModel.RadarFilterValue filter = value instanceof MapUiModel.RadarFilterValue current
                        ? current
                        : new MapUiModel.RadarFilterValue(java.util.Set.of());
                ButtonWidget button = ButtonWidget.builder(
                                Text.translatable("screen.minecraft_map.radar_filter.configure",
                                        filter.excludedEntityTypeIds().size()),
                                ignored -> openRadarFilter(entry, filter))
                        .dimensions(controlX, rowY + 12, controlWidth, MapUiTheme.CONTROL_HEIGHT)
                        .build();
                configureSettingButton(button, entry);
                track("setting:" + entry.id(), button);
            }
            case ACTION -> {
                ButtonWidget button = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.open"), ignored ->
                                activateSetting(entry.id()))
                        .dimensions(controlX, rowY + 12, controlWidth, MapUiTheme.CONTROL_HEIGHT).build();
                configureSettingButton(button, entry);
                track("setting:" + entry.id(), button);
            }
            case READ_ONLY -> {
            }
        }
    }

    private void configureSettingButton(ButtonWidget button, MapUiModel.SettingEntry entry) {
        configureSettingWidget(button, entry);
    }

    private void configureSettingWidget(net.minecraft.client.gui.widget.ClickableWidget widget,
                                        MapUiModel.SettingEntry entry) {
        widget.active = entry.enabled() && !settingsSavePending();
        Text tooltip = entry.disabledReasonKey()
                .<Text>map(Text::translatable)
                .orElseGet(() -> Text.translatable(entry.descriptionKey()));
        widget.setTooltip(Tooltip.of(tooltip));
    }

    private void addShortcutControls(
            MapUiModel.SettingEntry entry,
            MapUiModel.ShortcutValue value,
            int controlX,
            int rowY,
            int controlWidth
    ) {
        int gap = MapUiTheme.SPACE_2;
        int actionWidth = Math.min(52, Math.max(28, (controlWidth - 32 - gap * 2) / 2));
        int chordWidth = Math.max(30, controlWidth - actionWidth * 2 - gap * 2);
        int controlY = rowY + 12;

        ButtonWidget chord = ButtonWidget.builder(shortcutText(value), ignored -> { })
                .dimensions(controlX, controlY, chordWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        chord.active = false;
        chord.setTooltip(Tooltip.of(shortcutText(value)));
        track("setting:" + entry.id() + ":value", chord);

        ButtonWidget reset = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.default"),
                        ignored -> resetShortcut(entry))
                .dimensions(controlX + chordWidth + gap, controlY, actionWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        configureSettingButton(reset, entry);
        ShortcutAction action = shortcutAction(entry);
        reset.active = reset.active && !value.equals(shortcutValue(ShortcutBindings.defaults().binding(action)));
        track("setting:" + entry.id() + ":reset", reset);

        ButtonWidget modify = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.modify"),
                        ignored -> beginShortcutCapture(entry))
                .dimensions(controlX + chordWidth + gap + actionWidth + gap, controlY,
                        actionWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        configureSettingButton(modify, entry);
        track("setting:" + entry.id() + ":modify", modify);
    }

    private void addRangeControls(
            MapUiModel.SettingEntry entry,
            double current,
            int controlX,
            int rowY,
            int controlWidth
    ) {
        int controlY = rowY + 12;
        SettingSliderWidget slider = new SettingSliderWidget(
                controlX,
                controlY,
                controlWidth,
                MapUiTheme.CONTROL_HEIGHT,
                current,
                entry.minimum(),
                entry.maximum(),
                entry.step(),
                this::rangeText,
                next -> previewRangeSetting(entry, next),
                this::finishRangeInteraction
        );
        configureSettingWidget(slider, entry);
        track("setting:" + entry.id(), slider);
    }

    private void addMinimapPositionControls(
            MapUiModel.SettingEntry entry,
            String current,
            int controlX,
            int rowY,
            int controlWidth
    ) {
        List<String> positions = List.of(
                "top_left", "top_center", "top_right",
                "bottom_left", "bottom_center", "bottom_right"
        );
        int gap = 2;
        int buttonWidth = Math.max(20, (controlWidth - gap * 2) / 3);
        int buttonHeight = 19;
        for (int index = 0; index < positions.size(); index++) {
            String position = positions.get(index);
            int column = index % 3;
            int row = index / 3;
            boolean selected = position.equals(current);
            ButtonWidget button = ButtonWidget.builder(
                            Text.literal(selected ? "●" + minimapPositionGlyph(position) : minimapPositionGlyph(position)),
                            ignored -> updateSetting(entry, new MapUiModel.ChoiceValue(position)))
                    .dimensions(controlX + column * (buttonWidth + gap), rowY + 3 + row * (buttonHeight + 2),
                            buttonWidth, buttonHeight)
                    .build();
            configureSettingButton(button, entry);
            button.setTooltip(Tooltip.of(choiceText(entry, position)));
            track("setting:" + entry.id() + ":" + position, button);
        }
    }

    private static String minimapPositionGlyph(String position) {
        return switch (position) {
            case "top_left" -> "↖";
            case "top_center" -> "↑";
            case "top_right" -> "↗";
            case "bottom_left" -> "↙";
            case "bottom_center" -> "↓";
            case "bottom_right" -> "↘";
            default -> "?";
        };
    }

    private void addFooterWidgets() {
        int y = layout.footerTop() + MapUiTheme.SPACE_6;
        int gap = MapUiTheme.SPACE_4;
        int resetWidth = layout.compact() ? (width < 300 ? 34 : width < 400 ? 48 : 62) : 88;
        ButtonWidget resetPage = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.reset_page"), ignored -> {
                    overlay = Overlay.RESET_PAGE;
                    rebuildWidgets();
                })
                .dimensions(MapUiTheme.SPACE_12, y, resetWidth, MapUiTheme.CONTROL_HEIGHT).build();
        resetPage.active = view.status() == MapUiModel.Status.READY
                && settingsWritesEnabled()
                && category != MapUiModel.SettingsCategory.DIAGNOSTICS
                && currentSettingEntries().stream().anyMatch(SettingsScreen::isWritableSetting)
                && !controller.recoveryRequired() && !settingsSavePending();
        fitButton(resetPage, Text.translatable("screen.minecraft_map.action.reset_page"));
        track("footer:reset_page", resetPage);
        ButtonWidget resetAll = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.reset_all"), ignored -> {
                    overlay = Overlay.RESET_ALL;
                    rebuildWidgets();
                })
                .dimensions(MapUiTheme.SPACE_12 + resetWidth + gap, y, resetWidth, MapUiTheme.CONTROL_HEIGHT).build();
        resetAll.active = view.status() == MapUiModel.Status.READY
                && settingsWritesEnabled()
                && !controller.recoveryRequired() && !settingsSavePending();
        fitButton(resetAll, Text.translatable("screen.minecraft_map.action.reset_all"));
        track("footer:reset_all", resetAll);

        int buttonWidth = layout.compact() ? (width < 300 ? 40 : width < 400 ? 48 : 54) : 72;
        int right = width - MapUiTheme.SPACE_12;
        ButtonWidget done = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.done"), ignored -> done())
                .dimensions(right - buttonWidth, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        done.active = !settingsSavePending();
        fitButton(done, Text.translatable("screen.minecraft_map.action.done"));
        track("footer:done", done);
        right -= buttonWidth + gap;
        ButtonWidget apply = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.apply"), ignored -> apply())
                .dimensions(right - buttonWidth, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        apply.active = isDirty() && view.status() == MapUiModel.Status.READY
                && settingsWritesEnabled()
                && !controller.recoveryRequired() && !settingsSavePending();
        fitButton(apply, Text.translatable("screen.minecraft_map.action.apply"));
        track("footer:apply", apply);
        right -= buttonWidth + gap;
        String closeKey = settingsSavePending()
                ? "screen.minecraft_map.action.close"
                : "screen.minecraft_map.action.cancel";
        ButtonWidget cancel = ButtonWidget.builder(Text.translatable(closeKey), ignored -> close())
                .dimensions(right - buttonWidth, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        cancel.active = true;
        fitButton(cancel, Text.translatable(closeKey));
        track("footer:cancel", cancel);
    }

    private void addOverlayWidgets() {
        if (overlay == Overlay.NONE) {
            return;
        }
        ModalRect modal = ModalRect.reset(width, height);
        if (overlay == Overlay.SHORTCUT_CAPTURE) {
            int buttonWidth = Math.min(128, modal.width() - 36);
            ButtonWidget cancel = ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.action.cancel"),
                            ignored -> cancelShortcutCapture())
                    .dimensions((width - buttonWidth) / 2, modal.bottom() - 30,
                            buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build();
            track("overlay:cancel", cancel);
            return;
        }
        int buttonWidth = (modal.width() - 40) / 2;
        int buttonY = modal.bottom() - 30;
        ButtonWidget confirm = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.confirm"), ignored -> confirmReset())
                .dimensions(modal.left() + 18, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        track("overlay:confirm", confirm);
        ButtonWidget cancel = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"), ignored -> {
                    overlay = Overlay.NONE;
                    rebuildWidgets();
                })
                .dimensions(modal.left() + 22 + buttonWidth, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        track("overlay:cancel", cancel);
    }

    private <T extends ClickableWidget> T track(String key, T widget) {
        addDrawableChild(widget);
        widgetFocusKeys.put(widget, key);
        focusTargets.put(key, widget);
        return widget;
    }

    private boolean restoreFocus(String key) {
        if (key == null) {
            return false;
        }
        Element target = focusTargets.get(key);
        if (target != null) {
            setFocused(target);
            return true;
        }
        return false;
    }

    private void fitButton(ButtonWidget button, Text fullLabel) {
        Text fitted = fitText(fullLabel, Math.max(1, button.getWidth() - 10));
        button.setMessage(fitted);
        if (!fitted.getString().equals(fullLabel.getString())) {
            button.setTooltip(Tooltip.of(fullLabel));
        }
    }

    private Text fitText(Text value, int maximumWidth) {
        if (maximumWidth <= 0 || textRenderer.getWidth(value) <= maximumWidth) {
            return value;
        }
        String ellipsis = "\u2026";
        int available = Math.max(0, maximumWidth - textRenderer.getWidth(ellipsis));
        return Text.literal(textRenderer.trimToWidth(value.getString(), available) + ellipsis);
    }

    private void renderHeader(DrawContext context) {
        MapUiTheme.panel(context, MapUiTheme.SPACE_8, MapUiTheme.SPACE_8, width - MapUiTheme.SPACE_8, MapUiTheme.HEADER_HEIGHT);
        int titleRight = isDirty() && width >= 360 ? width - 132 : width - MapUiTheme.SPACE_16;
        context.drawText(textRenderer, fitText(title, Math.max(1, titleRight - MapUiTheme.SPACE_16)),
                MapUiTheme.SPACE_16, 16, MapUiTheme.TEXT_PRIMARY, true);
        if (isDirty() && width >= 360) {
            Text dirty = Text.translatable("screen.minecraft_map.settings.unsaved");
            context.drawText(textRenderer, dirty, width - MapUiTheme.SPACE_16 - textRenderer.getWidth(dirty), 16,
                    MapUiTheme.WARNING, false);
        }
    }

    private void renderNavigation(DrawContext context) {
        MapUiTheme.panel(context,
                layout.navigationLeft(), layout.navigationTop(), layout.navigationRight(), layout.navigationBottom());
        if (layout.navigationTitleVisible()) {
            Text navigationTitle = Text.translatable(advancedSettings
                            ? "screen.minecraft_map.settings.navigation.advanced"
                            : "screen.minecraft_map.settings.navigation.basic");
            context.drawText(textRenderer, fitText(navigationTitle, layout.navigationWidth() - MapUiTheme.SPACE_16),
                    layout.navigationLeft() + MapUiTheme.SPACE_8,
                    layout.navigationTop() + MapUiTheme.SPACE_8,
                    MapUiTheme.TEXT_MUTED,
                    false);
        }
    }

    private void renderContent(DrawContext context, int mouseX, int mouseY) {
        MapUiTheme.panel(context, layout.contentLeft(), layout.contentTop(), layout.contentRight(), layout.contentBottom());
        List<MapUiModel.SettingEntry> entries = category == MapUiModel.SettingsCategory.DIAGNOSTICS
                ? List.of()
                : currentSettingEntries();
        int visibleRows = visibleSettingRows();
        boolean rangeVisible = entries.size() > visibleRows;
        int titleLeft = layout.contentLeft() + MapUiTheme.SPACE_12;
        int titleRight = rangeVisible
                ? Math.max(titleLeft + 1, layout.contentRight() - 108)
                : layout.contentRight() - MapUiTheme.SPACE_8;
        int titleWidth = Math.max(1, titleRight - titleLeft);
        context.drawText(textRenderer, fitText(categoryTitle(), titleWidth),
                titleLeft,
                layout.contentTop() + MapUiTheme.SPACE_12,
                MapUiTheme.TEXT_PRIMARY,
                true);

        if (category == MapUiModel.SettingsCategory.DIAGNOSTICS) {
            renderDiagnostics(context);
            renderContentScrollbar(context, mouseX, mouseY);
            return;
        }

        if (entries.isEmpty()) {
            context.drawTextWrapped(textRenderer, Text.translatable("screen.minecraft_map.settings.empty"),
                    layout.contentLeft() + MapUiTheme.SPACE_16,
                    layout.settingListTop() + MapUiTheme.SPACE_8,
                    layout.contentWidth() - MapUiTheme.SPACE_16 * 2,
                    MapUiTheme.TEXT_SECONDARY);
            return;
        }
        int end = Math.min(entries.size(), contentScroll + visibleRows);
        int rowY = layout.settingListTop();
        for (int index = contentScroll; index < end; index++) {
            MapUiModel.SettingEntry entry = entries.get(index);
            int background = index % 2 == 0 ? MapUiTheme.PANEL_INSET : MapUiTheme.PANEL;
            context.fill(layout.contentLeft() + MapUiTheme.SPACE_6, rowY,
                    layout.settingRowRight(), rowY + SETTING_ROW_HEIGHT - 2, background);
            int labelLeft = layout.contentLeft() + MapUiTheme.SPACE_12;
            int labelWidth = Math.max(1, layout.settingLabelRight() - labelLeft);
            context.drawText(textRenderer, fitText(Text.translatable(entry.labelKey()), labelWidth),
                    layout.contentLeft() + MapUiTheme.SPACE_12, rowY + 8, MapUiTheme.TEXT_PRIMARY, false);
            context.drawText(textRenderer, fitText(Text.translatable(entry.descriptionKey()), labelWidth),
                    layout.contentLeft() + MapUiTheme.SPACE_12, rowY + 24, MapUiTheme.TEXT_MUTED, false);
            if (entry.kind() == MapUiModel.SettingKind.READ_ONLY) {
                MapUiModel.SettingValue value = draft.value(entry.id(), entry.committedValue());
                Text rendered = fitText(settingValueText(entry, value), layout.settingControlWidth());
                context.drawText(textRenderer, rendered,
                        layout.settingRowRight() - MapUiTheme.SPACE_6 - textRenderer.getWidth(rendered),
                        rowY + 17, MapUiTheme.TEXT_SECONDARY, false);
            }
            rowY += SETTING_ROW_HEIGHT;
        }
        if (rangeVisible) {
            Text range = Text.translatable("screen.minecraft_map.settings.range", contentScroll + 1, end, entries.size());
            context.drawText(textRenderer, range,
                    layout.contentRight() - MapUiTheme.SPACE_12 - textRenderer.getWidth(range),
                    layout.contentTop() + MapUiTheme.SPACE_12,
                    MapUiTheme.TEXT_MUTED,
                    false);
        }
        renderContentScrollbar(context, mouseX, mouseY);
    }

    private void renderDiagnostics(DrawContext context) {
        List<MapUiModel.DiagnosticMetric> metrics = view.diagnostics();
        if (metrics.isEmpty()) {
            context.drawTextWrapped(textRenderer, Text.translatable("screen.minecraft_map.diagnostics.empty"),
                    layout.contentLeft() + MapUiTheme.SPACE_16,
                    layout.settingListTop() + MapUiTheme.SPACE_8,
                    layout.contentWidth() - MapUiTheme.SPACE_16 * 2,
                    MapUiTheme.TEXT_SECONDARY);
            return;
        }
        int visibleRows = visibleSettingRows();
        contentScroll = clamp(contentScroll, 0, Math.max(0, metrics.size() - visibleRows));
        int end = Math.min(metrics.size(), contentScroll + visibleRows);
        int rowY = layout.settingListTop();
        for (int index = contentScroll; index < end; index++) {
            MapUiModel.DiagnosticMetric metric = metrics.get(index);
            context.fill(layout.contentLeft() + MapUiTheme.SPACE_6, rowY,
                    layout.settingRowRight(), rowY + 30, MapUiTheme.PANEL_INSET);
            int labelLeft = layout.contentLeft() + MapUiTheme.SPACE_12;
            int labelWidth = Math.max(1, layout.settingLabelRight() - labelLeft);
            context.drawText(textRenderer, fitText(Text.translatable(metric.labelKey()), labelWidth),
                    layout.contentLeft() + MapUiTheme.SPACE_12, rowY + 11, MapUiTheme.TEXT_SECONDARY, false);
            Text value = fitText(Text.translatable(metric.valueKey(), metric.valueArguments().toArray()),
                    layout.settingControlWidth());
            context.drawText(textRenderer, value,
                    layout.settingRowRight() - MapUiTheme.SPACE_6 - textRenderer.getWidth(value),
                    rowY + 11, MapUiTheme.statusColor(metric.status()), false);
            rowY += 34;
        }
    }

    private void renderContentScrollbar(DrawContext context, int mouseX, int mouseY) {
        ScrollbarGeometry scrollbar = contentScrollbarGeometry();
        if (!scrollbar.visible()) {
            return;
        }
        context.fill(
                scrollbar.trackLeft(), scrollbar.trackTop(),
                scrollbar.trackRight(), scrollbar.trackBottom(),
                MapUiTheme.PANEL_INSET
        );
        int thumbColor = draggingContentScrollbar
                ? MapUiTheme.ACCENT
                : scrollbar.thumbContains(mouseX, mouseY)
                ? MapUiTheme.ACCENT_MUTED
                : MapUiTheme.BORDER_STRONG;
        context.fill(
                scrollbar.trackLeft(), scrollbar.thumbTop(),
                scrollbar.trackRight(), scrollbar.thumbBottom(),
                thumbColor
        );
    }

    private void renderPreview(DrawContext context) {
        MapUiTheme.panel(context, layout.previewLeft(), layout.previewTop(), layout.previewRight(), layout.previewBottom());
        context.drawText(textRenderer, fitText(Text.translatable("screen.minecraft_map.settings.preview"),
                        layout.previewWidth() - MapUiTheme.SPACE_16),
                layout.previewLeft() + MapUiTheme.SPACE_8,
                layout.previewTop() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true);
        context.drawText(textRenderer, fitText(Text.translatable(category.translationKey()),
                        layout.previewWidth() - MapUiTheme.SPACE_16),
                layout.previewLeft() + MapUiTheme.SPACE_8,
                layout.previewTop() + 22,
                MapUiTheme.TEXT_MUTED,
                false);

        PreviewRect frame = layout.previewRect();
        MapUiTheme.inset(context, frame.left(), frame.top(), frame.right(), frame.bottom());
        switch (category) {
            case WORLD_MAP -> renderWorldMapContextPreview(context, frame);
            case WAYPOINTS -> renderWaypointContextPreview(context, frame);
            case PERFORMANCE_STORAGE -> renderPerformanceContextPreview(context, frame);
            default -> renderMinimapContextPreview(context, frame);
        }

        int textY = frame.bottom() + 8;
        if (textY + 12 < layout.previewBottom()) {
            context.drawTextWrapped(textRenderer,
                    Text.translatable("screen.minecraft_map.settings.preview.description"),
                    layout.previewLeft() + MapUiTheme.SPACE_8,
                    textY,
                    layout.previewWidth() - MapUiTheme.SPACE_16,
                    MapUiTheme.TEXT_SECONDARY);
        }
    }

    private void renderMinimapContextPreview(DrawContext context, PreviewRect frame) {
        PreviewRect preview = configuredPreviewRect(frame, view.preview());
        if (!view.preview().minimapEnabled()) {
            context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("screen.minecraft_map.value.disabled"),
                    (int) frame.centerX(),
                    (int) frame.centerY() - 4,
                    MapUiTheme.TEXT_MUTED
            );
        } else if (previewCanvas != null && preview.width() >= 16 && preview.height() >= 16) {
            rebuildPreviewIfNeeded();
            previewCanvas.draw(context, preview.left() + 1, preview.top() + 1,
                    preview.width() - 2, preview.height() - 2, view.preview().opacity());
            if (view.preview().showChunkBoundaries()) {
                renderPreviewChunkBoundaries(context, preview);
            }
            if (view.preview().showRadar()) {
                renderPreviewRadar(context, preview);
            }
            drawPreviewPlayerMarker(context, preview);
            if (view.preview().circular()) {
                renderCircularPreviewMask(context, preview);
            }
            if (view.preview().border()) {
                if (view.preview().circular()) {
                    renderCircularPreviewBorder(context, preview);
                } else {
                    context.drawBorder(preview.left(), preview.top(), preview.width(), preview.height(), MapUiTheme.TEXT_SECONDARY);
                }
            }
            if (preview.width() >= 48 && preview.height() >= 36) {
                renderPreviewInformation(context, preview);
                context.drawTextWithShadow(
                        textRenderer,
                        Text.translatable(view.preview().orientationLabelKey()),
                        preview.left() + 5,
                        preview.top() + 5,
                        MapUiTheme.TEXT_PRIMARY
                );
            }
        }
    }

    private void renderWorldMapContextPreview(DrawContext context, PreviewRect frame) {
        drawContextMap(context, frame, 255);
        int centerX = (int) frame.centerX();
        int centerY = (int) frame.centerY();
        PlayerMarkerRenderer.draw(
                context,
                centerX,
                centerY,
                MapRenderMath.northFixedArrowRotationDegrees(view.preview().map().playerYaw())
        );
        if (frame.width() >= 96 && frame.height() >= 36) {
            renderSettingSummary(context, frame, "world_map.default_zoom", frame.top() + 5);
            renderSettingSummary(context, frame, "world_map.rendering_mode", frame.bottom() - 14);
        }
        if (toggleDraftValue("world_map.cave_mode", false)) {
            int sliceY = frame.bottom() - Math.max(8, frame.height() / 4);
            context.fill(frame.left() + 2, sliceY, frame.right() - 2, sliceY + 1, 0xCC8AC7FF);
        }
    }

    private void renderWaypointContextPreview(DrawContext context, PreviewRect frame) {
        drawContextMap(context, frame, 230);
        int markerX = (int) frame.centerX();
        int markerY = (int) frame.centerY();
        if (toggleDraftValue("waypoints.beacon", true)) {
            context.fill(markerX, frame.top() + 3, markerX + 1, markerY, 0x99FFD166);
        }
        context.fill(markerX - 2, markerY - 2, markerX + 3, markerY + 3, 0xFFFFD166);
        if (toggleDraftValue("waypoints.edge_indicator", true)) {
            int edgeX = frame.right() - 7;
            context.fill(edgeX - 2, markerY, edgeX + 3, markerY + 2, 0xFFFFD166);
            context.fill(edgeX, markerY - 2, edgeX + 2, markerY + 4, 0xFFFFD166);
        }
        if (frame.width() >= 96 && frame.height() >= 36) {
            renderSettingSummary(context, frame, "waypoints.beacon", frame.top() + 5);
            renderSettingSummary(context, frame, "waypoints.edge_indicator", frame.bottom() - 14);
        }
    }

    private void renderPerformanceContextPreview(DrawContext context, PreviewRect frame) {
        context.fill(frame.left() + 1, frame.top() + 1, frame.right() - 1, frame.bottom() - 1, MapUiTheme.PANEL_INSET);
        if (frame.width() >= 96 && frame.height() >= 54) {
            renderPerformanceBar(context, frame, "performance.disk_cache_mib", frame.top() + 8);
            renderPerformanceBar(context, frame, "performance.active_cache_mib", frame.top() + 30);
            renderSettingSummary(context, frame, "performance.preset", frame.bottom() - 16);
            return;
        }
        renderCompactPerformanceBar(context, frame, "performance.disk_cache_mib", frame.top() + frame.height() / 3);
        renderCompactPerformanceBar(context, frame, "performance.active_cache_mib", frame.top() + frame.height() * 2 / 3);
    }

    private void drawContextMap(DrawContext context, PreviewRect frame, int opacity) {
        if (previewCanvas == null || frame.width() < 16 || frame.height() < 16) {
            return;
        }
        rebuildPreviewIfNeeded();
        previewCanvas.draw(context, frame.left() + 1, frame.top() + 1,
                frame.width() - 2, frame.height() - 2, opacity);
        context.drawBorder(frame.left(), frame.top(), frame.width(), frame.height(), MapUiTheme.TEXT_SECONDARY);
    }

    private void renderPerformanceBar(DrawContext context, PreviewRect frame, String settingId, int y) {
        settingEntry(settingId).ifPresent(entry -> {
            MapUiModel.SettingValue value = draft.value(settingId, entry.committedValue());
            double current = value instanceof MapUiModel.RangeValue range ? range.value() : entry.minimum();
            double span = Math.max(1.0D, entry.maximum() - entry.minimum());
            double fraction = Math.max(0.0D, Math.min(1.0D, (current - entry.minimum()) / span));
            Text label = Text.translatable(entry.labelKey());
            Text amount = settingValueText(entry, value);
            context.drawText(textRenderer, label, frame.left() + 5, y, MapUiTheme.TEXT_SECONDARY, false);
            context.drawText(textRenderer, amount,
                    frame.right() - 5 - textRenderer.getWidth(amount), y, MapUiTheme.TEXT_PRIMARY, false);
            int barLeft = frame.left() + 5;
            int barRight = frame.right() - 5;
            int barTop = y + 11;
            context.fill(barLeft, barTop, barRight, barTop + 3, 0x664B5563);
            context.fill(barLeft, barTop,
                    barLeft + (int) Math.round((barRight - barLeft) * fraction), barTop + 3, 0xFF56B4E9);
        });
    }

    private void renderCompactPerformanceBar(DrawContext context, PreviewRect frame, String settingId, int y) {
        settingEntry(settingId).ifPresent(entry -> {
            MapUiModel.SettingValue value = draft.value(settingId, entry.committedValue());
            double current = value instanceof MapUiModel.RangeValue range ? range.value() : entry.minimum();
            double span = Math.max(1.0D, entry.maximum() - entry.minimum());
            double fraction = Math.max(0.0D, Math.min(1.0D, (current - entry.minimum()) / span));
            int left = frame.left() + 2;
            int right = frame.right() - 2;
            context.fill(left, y, right, y + 2, 0x664B5563);
            context.fill(left, y, left + (int) Math.round((right - left) * fraction), y + 2, 0xFF56B4E9);
        });
    }

    private void renderSettingSummary(DrawContext context, PreviewRect frame, String settingId, int y) {
        settingEntry(settingId).ifPresent(entry -> {
            MapUiModel.SettingValue value = draft.value(settingId, entry.committedValue());
            Text label = Text.translatable(entry.labelKey());
            Text renderedValue = settingValueText(entry, value);
            int right = frame.right() - 5;
            context.fill(frame.left() + 2, y - 2, frame.right() - 2, y + 10, 0xAA11161D);
            context.drawText(textRenderer, label, frame.left() + 5, y, MapUiTheme.TEXT_SECONDARY, false);
            context.drawText(textRenderer, renderedValue,
                    right - textRenderer.getWidth(renderedValue), y, MapUiTheme.TEXT_PRIMARY, false);
        });
    }

    private Optional<MapUiModel.SettingEntry> settingEntry(String settingId) {
        return view.entries().stream().filter(entry -> entry.id().equals(settingId)).findFirst();
    }

    private boolean toggleDraftValue(String settingId, boolean fallback) {
        MapUiModel.SettingValue value = draft.value(settingId, new MapUiModel.ToggleValue(fallback));
        return value instanceof MapUiModel.ToggleValue toggle ? toggle.enabled() : fallback;
    }

    private void rebuildPreviewIfNeeded() {
        if (!previewDirty || previewCanvas == null) {
            return;
        }
        MapUiModel.WorldMapView map = view.preview().map();
        try {
            previewCanvas.rebuild(
                    controller.tileProvider(),
                    map.profileId(),
                    map.dimensionId(),
                    map.layer(),
                    map.viewport().centerX(),
                    map.viewport().centerZ(),
                    view.preview().blocksPerPixel(),
                    category == MapUiModel.SettingsCategory.MINIMAP && view.preview().circular()
            );
            previewDirty = false;
        } catch (RuntimeException exception) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.preview_render"));
            previewDirty = false;
        }
    }

    private static PreviewRect configuredPreviewRect(
            PreviewRect frame,
            MapUiModel.SettingsPreview settings
    ) {
        int minimumDimension = Math.min(frame.width(), frame.height());
        int maximumSide = Math.max(16, minimumDimension - 2);
        int minimumSide = Math.min(maximumSide, Math.max(16, (int) Math.round(minimumDimension * 0.35D)));
        double effectiveSize = settings.minimapSize() * settings.guiScale();
        double normalizedSize = Math.log(effectiveSize / 32.0D) / Math.log(32.0D);
        normalizedSize = Math.max(0.0D, Math.min(1.0D, normalizedSize));
        int side = (int) Math.round(minimumSide + (maximumSide - minimumSide) * normalizedSize);
        int availableX = Math.max(0, frame.width() - side);
        int availableY = Math.max(0, frame.height() - side);
        int requestedMargin = (int) Math.round(settings.margin() / 64.0D * minimumDimension * 0.25D);
        int marginX = Math.min(availableX, requestedMargin);
        int marginY = Math.min(availableY, requestedMargin);
        boolean right = settings.cornerId().endsWith("right");
        boolean centered = settings.cornerId().endsWith("center");
        boolean bottom = settings.cornerId().startsWith("bottom");
        int left = right
                ? frame.right() - side - marginX
                : centered ? frame.left() + availableX / 2 : frame.left() + marginX;
        int top = bottom ? frame.bottom() - side - marginY : frame.top() + marginY;
        return new PreviewRect(left, top, left + side, top + side);
    }

    private void renderPreviewChunkBoundaries(DrawContext context, PreviewRect preview) {
        MapUiModel.WorldMapView map = view.preview().map();
        double blocksPerPixelX = view.preview().blocksPerPixel()
                * previewCanvas.textureWidth() / preview.width();
        double blocksPerPixelY = view.preview().blocksPerPixel()
                * previewCanvas.textureHeight() / preview.height();
        renderPreviewGridAxis(
                context,
                preview,
                map.viewport().centerX(),
                blocksPerPixelX,
                true
        );
        renderPreviewGridAxis(
                context,
                preview,
                map.viewport().centerZ(),
                blocksPerPixelY,
                false
        );
    }

    private static void renderPreviewGridAxis(
            DrawContext context,
            PreviewRect preview,
            double centerBlock,
            double blocksPerPixel,
            boolean vertical
    ) {
        double pixelsPerChunk = 16.0D / blocksPerPixel;
        if (!Double.isFinite(pixelsPerChunk) || pixelsPerChunk < 4.0D) {
            return;
        }
        double halfPixels = (vertical ? preview.width() : preview.height()) * 0.5D;
        double firstBlock = Math.floor((centerBlock - halfPixels * blocksPerPixel) / 16.0D) * 16.0D;
        int maximumLines = 64;
        for (int line = 0; line < maximumLines; line++) {
            double block = firstBlock + line * 16.0D;
            int coordinate = (int) Math.round((vertical ? preview.centerX() : preview.centerY())
                    + (block - centerBlock) / blocksPerPixel);
            if (coordinate >= (vertical ? preview.right() : preview.bottom())) {
                break;
            }
            if (coordinate < (vertical ? preview.left() : preview.top())) {
                continue;
            }
            if (vertical) {
                context.fill(coordinate, preview.top(), coordinate + 1, preview.bottom(), 0x66FFFFFF);
            } else {
                context.fill(preview.left(), coordinate, preview.right(), coordinate + 1, 0x66FFFFFF);
            }
        }
    }

    private void renderPreviewInformation(DrawContext context, PreviewRect preview) {
        MapUiModel.SettingsPreview settings = view.preview();
        MapUiModel.WorldMapView map = settings.map();
        if (settings.showCardinals()) {
            Text north = Text.translatable("hud.minecraft_map.north");
            context.drawTextWithShadow(
                    textRenderer,
                    north,
                    (int) preview.centerX() - textRenderer.getWidth(north) / 2,
                    preview.top() + 5,
                    MapUiTheme.TEXT_PRIMARY
            );
        }

        if (settings.showWaypointDistance() && preview.width() >= 54) {
            int markerX = preview.right() - 8;
            int markerY = (int) preview.centerY();
            context.fill(markerX - 1, markerY - 1, markerX + 2, markerY + 2, 0xFFFFD166);
            Text distance = Text.translatable("hud.minecraft_map.waypoint_distance", 128);
            context.drawTextWithShadow(
                    textRenderer,
                    distance,
                    Math.max(preview.left() + 4, markerX - textRenderer.getWidth(distance) - 4),
                    markerY + 4,
                    MapUiTheme.TEXT_PRIMARY
            );
        }

        List<Text> information = new ArrayList<>();
        if (settings.showCoordinates()) {
            information.add(map.privacyMode()
                    ? Text.translatable("hud.minecraft_map.coordinates.hidden")
                    : Text.translatable(
                            "hud.minecraft_map.coordinates",
                            Math.round(map.playerX()),
                            Math.round(map.playerY()),
                            Math.round(map.playerZ())
                    ));
        }
        if (!map.privacyMode() && settings.showBiome()) {
            information.add(Text.translatable("hud.minecraft_map.biome", "minecraft:plains"));
        }
        if (!map.privacyMode() && settings.showHeight()) {
            information.add(Text.translatable("hud.minecraft_map.height", Math.round(map.playerY())));
        }
        int lineHeight = clamp((int) Math.round(9.0D * Math.min(settings.guiScale(), 1.35D)), 9, 12);
        int maximumLines = Math.max(0, (preview.height() - 22) / lineHeight);
        int displayedLines = Math.min(information.size(), maximumLines);
        int y = preview.bottom() - 5 - displayedLines * lineHeight;
        for (int index = 0; index < displayedLines; index++) {
            Text line = information.get(index);
            context.drawTextWithShadow(
                    textRenderer,
                    line,
                    preview.left() + 5,
                    y + index * lineHeight,
                    MapUiTheme.TEXT_PRIMARY
            );
        }
    }

    private void renderPreviewRadar(DrawContext context, PreviewRect preview) {
        MapUiModel.WorldMapView map = view.preview().map();
        double blockScaleX = view.preview().blocksPerPixel() * previewCanvas.textureWidth() / preview.width();
        double blockScaleY = view.preview().blocksPerPixel() * previewCanvas.textureHeight() / preview.height();
        double mapRotation = previewMapRotationDegrees();
        for (RadarPoint point : map.radarPoints()) {
            if (point.category() == RadarCategory.SELF) {
                continue;
            }
            int x = (int) Math.round(preview.centerX() + (point.x() - map.viewport().centerX()) / blockScaleX);
            int y = (int) Math.round(preview.centerY() + (point.z() - map.viewport().centerZ()) / blockScaleY);
            RadarMarkerRenderer.draw(context, x, y, point, mapRotation, 0xB0000000);
        }
    }

    private void drawPreviewPlayerMarker(DrawContext context, PreviewRect preview) {
        double rotation = MapRenderMath.mapAlignedArrowRotationDegrees(
                view.preview().map().playerYaw(),
                previewMapRotationDegrees()
        );
        PlayerMarkerRenderer.draw(context, (int) preview.centerX(), (int) preview.centerY(), rotation);
    }

    private double previewMapRotationDegrees() {
        MapUiModel.SettingValue orientation = draft.value(
                "minimap.orientation",
                new MapUiModel.ChoiceValue("north_fixed")
        );
        boolean playerRotated = orientation instanceof MapUiModel.ChoiceValue choice
                && "player_rotated".equals(choice.id());
        return playerRotated
                ? MapRenderMath.playerUpMapRotationDegrees(view.preview().map().playerYaw())
                : 0.0D;
    }

    private void renderCircularPreviewMask(DrawContext context, PreviewRect preview) {
        double centerX = preview.centerX();
        double centerY = preview.centerY();
        double radius = Math.min(preview.width(), preview.height()) * 0.5D;
        for (int y = preview.top(); y < preview.bottom(); y++) {
            double dy = y + 0.5D - centerY;
            double halfWidth = Math.sqrt(Math.max(0.0D, radius * radius - dy * dy));
            int visibleLeft = (int) Math.floor(centerX - halfWidth);
            int visibleRight = (int) Math.ceil(centerX + halfWidth);
            if (visibleLeft > preview.left()) {
                context.fill(preview.left(), y, visibleLeft, y + 1, MapUiTheme.PANEL_INSET);
            }
            if (visibleRight < preview.right()) {
                context.fill(visibleRight, y, preview.right(), y + 1, MapUiTheme.PANEL_INSET);
            }
        }
    }

    private void renderCircularPreviewBorder(DrawContext context, PreviewRect preview) {
        double centerX = preview.centerX();
        double centerY = preview.centerY();
        double radius = Math.min(preview.width(), preview.height()) * 0.5D - 1.0D;
        for (int degrees = 0; degrees < 360; degrees++) {
            double radians = Math.toRadians(degrees);
            int x = (int) Math.round(centerX + Math.cos(radians) * radius);
            int y = (int) Math.round(centerY + Math.sin(radians) * radius);
            context.fill(x, y, x + 1, y + 1, MapUiTheme.TEXT_SECONDARY);
        }
    }

    private void renderFooter(DrawContext context) {
        MapUiTheme.panel(context, MapUiTheme.SPACE_8, layout.footerTop(), width - MapUiTheme.SPACE_8, height - MapUiTheme.SPACE_8);
    }

    private void renderStatus(DrawContext context) {
        MapUiModel.Status status = localResult != null
                ? localResult.status()
                : settingsSavePending() ? MapUiModel.Status.LOADING : view.status();
        Optional<MapUiModel.Message> message = localResult != null
                ? localResult.message()
                : settingsSavePending()
                ? Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.settings_saving"))
                : view.statusMessage();
        if (status == MapUiModel.Status.READY && message.isEmpty()) {
            return;
        }
        Text text = message.map(MapUiTexts::message).orElseGet(() -> MapUiTexts.status(status));
        int maximum = Math.max(120, width - 40);
        int bannerWidth = Math.min(maximum, textRenderer.getWidth(text) + 20);
        int left = (width - bannerWidth) / 2;
        int top = layout.footerTop() - 22;
        context.fill(left, top, left + bannerWidth, top + 18, 0xEE11161D);
        context.fill(left, top, left + 3, top + 18, MapUiTheme.statusColor(status));
        context.drawText(textRenderer, fitText(text, bannerWidth - 14), left + 9, top + 5,
                MapUiTheme.TEXT_PRIMARY, false);
    }

    private void renderOverlayBackdrop(DrawContext context) {
        if (overlay == Overlay.NONE) {
            return;
        }
        context.fill(0, 0, width, height, 0xE60A0D12);
        ModalRect modal = ModalRect.reset(width, height);
        MapUiTheme.panel(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        if (overlay == Overlay.SHORTCUT_CAPTURE) {
            Text action = shortcutCaptureEntry == null
                    ? Text.translatable("screen.minecraft_map.shortcut.capture.unknown")
                    : Text.translatable(shortcutCaptureEntry.labelKey());
            context.drawCenteredTextWithShadow(textRenderer,
                    fitText(Text.translatable("screen.minecraft_map.shortcut.capture.title", action),
                            modal.width() - 36),
                    width / 2, modal.top() + 16, MapUiTheme.TEXT_PRIMARY);
            Text hint = Text.translatable(shortcutModifierOnly
                    ? "screen.minecraft_map.shortcut.capture.modifier_only"
                    : "screen.minecraft_map.shortcut.capture.hint");
            context.drawTextWrapped(textRenderer, hint,
                    modal.left() + 18, modal.top() + 42, modal.width() - 36,
                    shortcutModifierOnly ? MapUiTheme.WARNING : MapUiTheme.TEXT_SECONDARY);
            if (localResult != null && localResult.status() == MapUiModel.Status.ERROR) {
                localResult.message().ifPresent(message -> context.drawTextWrapped(
                        textRenderer,
                        MapUiTexts.message(message),
                        modal.left() + 18,
                        modal.top() + 72,
                        modal.width() - 36,
                        MapUiTheme.WARNING
                ));
            }
            return;
        }
        String titleKey = overlay == Overlay.RESET_ALL
                ? "screen.minecraft_map.settings.reset_all.title"
                : "screen.minecraft_map.settings.reset_page.title";
        String messageKey = overlay == Overlay.RESET_ALL
                ? "screen.minecraft_map.settings.reset_all.confirm"
                : "screen.minecraft_map.settings.reset_page.confirm";
        context.drawCenteredTextWithShadow(textRenderer, fitText(Text.translatable(titleKey), modal.width() - 36),
                width / 2, modal.top() + 16, MapUiTheme.TEXT_PRIMARY);
        context.drawTextWrapped(textRenderer,
                Text.translatable(messageKey, Text.translatable(category.translationKey())),
                modal.left() + 18, modal.top() + 40, modal.width() - 36, MapUiTheme.TEXT_SECONDARY);
    }

    private void selectCategory(MapUiModel.SettingsCategory selected) {
        category = selected;
        if (advancedSettings) {
            advancedCategory = selected;
        } else {
            basicCategory = selected;
        }
        contentScroll = 0;
        draggingContentScrollbar = false;
        previewDirty = true;
        rebuildWidgets();
    }

    private void setAdvancedSettings(boolean enabled) {
        advancedSettings = enabled;
        category = enabled ? advancedCategory : basicCategory;
        contentScroll = 0;
        draggingContentScrollbar = false;
        previewDirty = true;
        rebuildWidgets();
    }

    private void activateSetting(String settingId) {
        preservePreviewOnRemoval = true;
        MapUiModel.ActionResult result = controller.activateSetting(settingId);
        if (client == null || client.currentScreen == this) {
            preservePreviewOnRemoval = false;
        }
        showResult(result);
    }

    private void openRadarFilter(MapUiModel.SettingEntry entry, MapUiModel.RadarFilterValue value) {
        if (client == null || settingsSavePending() || !entry.enabled()) {
            return;
        }
        preservePreviewOnRemoval = true;
        client.setScreen(new RadarFilterScreen(
                this,
                value.excludedEntityTypeIds(),
                updated -> updateSetting(entry, updated)
        ));
    }

    private void beginShortcutCapture(MapUiModel.SettingEntry entry) {
        if (client == null || settingsSavePending() || !entry.enabled()) {
            return;
        }
        shortcutCaptureEntry = entry;
        shortcutCaptureAction = shortcutAction(entry);
        shortcutModifierOnly = false;
        localResult = null;
        localResultTicks = 0;
        overlay = Overlay.SHORTCUT_CAPTURE;
        rebuildWidgets();
    }

    private void cancelShortcutCapture() {
        overlay = Overlay.NONE;
        shortcutCaptureEntry = null;
        shortcutCaptureAction = null;
        shortcutModifierOnly = false;
        rebuildWidgets();
    }

    private boolean captureShortcutKey(int keyCode, int scanCode) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            cancelShortcutCapture();
            return true;
        }
        if (client == null || shortcutCaptureEntry == null || shortcutCaptureAction == null) {
            cancelShortcutCapture();
            return true;
        }
        InputUtil.Key key = InputUtil.fromKeyCode(keyCode, scanCode);
        if (key.getCategory() != InputUtil.Type.KEYSYM
                || ShortcutBinding.isModifierKey(key.getTranslationKey())) {
            shortcutModifierOnly = true;
            return true;
        }
        List<String> modifiers = pressedModifierIds(client.getWindow().getHandle());
        ShortcutBinding candidate;
        try {
            candidate = new ShortcutBinding(key.getTranslationKey(), modifiers);
        } catch (IllegalArgumentException invalid) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.shortcut.capture.invalid"));
            return true;
        }

        ShortcutBindings current = currentShortcutBindings();
        Optional<ShortcutAction> duplicate = current.exactDuplicateFor(shortcutCaptureAction, candidate);
        if (duplicate.isPresent()) {
            showResult(MapUiModel.ActionResult.error(
                    "screen.minecraft_map.shortcut.conflict",
                    shortcutActionName(duplicate.orElseThrow())
            ));
            shortcutModifierOnly = false;
            return true;
        }

        boolean externalConflict = hasExternalShortcutConflict(candidate);
        MapUiModel.SettingEntry entry = shortcutCaptureEntry;
        updateSetting(entry, shortcutValue(candidate));
        overlay = Overlay.NONE;
        shortcutCaptureEntry = null;
        shortcutCaptureAction = null;
        shortcutModifierOnly = false;
        if (externalConflict) {
            showResult(new MapUiModel.ActionResult(
                    MapUiModel.Status.STALE,
                    Optional.of(MapUiModel.Message.of(
                            "screen.minecraft_map.shortcut.external_conflict",
                            shortcutText(shortcutValue(candidate)).getString()
                    ))
            ));
        } else {
            showResult(MapUiModel.ActionResult.success("screen.minecraft_map.shortcut.updated"));
        }
        rebuildWidgets();
        return true;
    }

    private void resetShortcut(MapUiModel.SettingEntry entry) {
        ShortcutAction action = shortcutAction(entry);
        ShortcutBinding defaultBinding = ShortcutBindings.defaults().binding(action);
        Optional<ShortcutAction> duplicate = currentShortcutBindings().exactDuplicateFor(action, defaultBinding);
        if (duplicate.isPresent()) {
            showResult(MapUiModel.ActionResult.error(
                    "screen.minecraft_map.shortcut.conflict",
                    shortcutActionName(duplicate.orElseThrow())
            ));
            return;
        }
        updateSetting(entry, shortcutValue(defaultBinding));
        showResult(MapUiModel.ActionResult.success("screen.minecraft_map.shortcut.reset"));
    }

    private ShortcutBindings currentShortcutBindings() {
        EnumMap<ShortcutAction, ShortcutBinding> bindings = new EnumMap<>(ShortcutAction.class);
        bindings.putAll(ShortcutBindings.defaults().asMap());
        for (MapUiModel.SettingEntry entry : view.entries(MapUiModel.SettingsCategory.CONTROLS)) {
            ShortcutAction action = SHORTCUT_ACTIONS.get(entry.id());
            if (action == null) {
                continue;
            }
            MapUiModel.SettingValue value = draft.value(entry.id(), entry.committedValue());
            if (value instanceof MapUiModel.ShortcutValue shortcut) {
                try {
                    bindings.put(action, shortcutBinding(shortcut));
                } catch (IllegalArgumentException ignored) {
                    // A malformed preview value is isolated to its action and falls back safely.
                }
            }
        }
        try {
            return new ShortcutBindings(bindings);
        } catch (IllegalArgumentException invalidDraft) {
            return ShortcutBindings.defaults();
        }
    }

    private boolean hasExternalShortcutConflict(ShortcutBinding candidate) {
        if (client == null) {
            return false;
        }
        for (KeyBinding binding : client.options.allKeys) {
            if (candidate.primaryKeyId().equals(binding.getBoundKeyTranslationKey())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> pressedModifierIds(long window) {
        List<String> result = new ArrayList<>(4);
        for (ModifierKey modifier : MODIFIER_KEYS) {
            if (InputUtil.isKeyPressed(window, modifier.glfwKey())) {
                result.add(modifier.translationKey());
            }
        }
        return List.copyOf(result);
    }

    private static ShortcutAction shortcutAction(MapUiModel.SettingEntry entry) {
        ShortcutAction action = SHORTCUT_ACTIONS.get(entry.id());
        if (action == null) {
            throw new IllegalArgumentException("Unknown shortcut setting: " + entry.id());
        }
        return action;
    }

    private static String shortcutActionName(ShortcutAction action) {
        return Text.translatable("screen.minecraft_map.setting."
                + shortcutSettingId(action) + ".label").getString();
    }

    private static String shortcutSettingId(ShortcutAction action) {
        for (Map.Entry<String, ShortcutAction> entry : SHORTCUT_ACTIONS.entrySet()) {
            if (entry.getValue() == action) {
                return entry.getKey();
            }
        }
        throw new IllegalArgumentException("Unknown shortcut action: " + action);
    }

    private static ShortcutBinding shortcutBinding(MapUiModel.ShortcutValue value) {
        return new ShortcutBinding(value.primaryKeyId(), value.modifierKeyIds());
    }

    private static MapUiModel.ShortcutValue shortcutValue(ShortcutBinding binding) {
        return new MapUiModel.ShortcutValue(binding.primaryKeyId(), binding.modifierKeyIds());
    }

    private static Text shortcutText(MapUiModel.ShortcutValue value) {
        List<Text> parts = new ArrayList<>(value.modifierKeyIds().size() + 1);
        value.modifierKeyIds().forEach(key -> parts.add(shortcutKeyText(key)));
        parts.add(shortcutKeyText(value.primaryKeyId()));
        net.minecraft.text.MutableText result = Text.empty();
        for (int index = 0; index < parts.size(); index++) {
            if (index > 0) {
                result.append(Text.literal(" + "));
            }
            result.append(parts.get(index));
        }
        return result;
    }

    private static Text shortcutKeyText(String translationKey) {
        if (ShortcutBinding.LEFT_ALT.equals(translationKey)
                && Util.getOperatingSystem() == Util.OperatingSystem.OSX) {
            return Text.translatable("screen.minecraft_map.shortcut.key.left_option");
        }
        try {
            return InputUtil.fromTranslationKey(translationKey).getLocalizedText();
        } catch (IllegalArgumentException invalid) {
            return Text.translatable("screen.minecraft_map.value.unavailable");
        }
    }

    private void updateSetting(MapUiModel.SettingEntry entry, MapUiModel.SettingValue value) {
        if (settingsSavePending()) {
            return;
        }
        MapUiModel.SettingsDraft candidate = draft.with(entry.id(), value);
        MapUiModel.ActionResult result = controller.previewSettings(candidate);
        if (result.status() != MapUiModel.Status.SUCCESS) {
            showResult(result);
        } else {
            draft = candidate;
            previewDirty = true;
        }
        refreshView(false);
        rebuildWidgets();
    }

    private void previewRangeSetting(MapUiModel.SettingEntry entry, double value) {
        if (settingsSavePending()) {
            return;
        }
        double next = snappedRange(entry, value);
        MapUiModel.SettingsDraft candidate = draft.with(entry.id(), new MapUiModel.RangeValue(next));
        MapUiModel.ActionResult result = controller.previewSettings(candidate);
        if (result.status() == MapUiModel.Status.SUCCESS) {
            draft = candidate;
            previewDirty = true;
            refreshView(false);
        } else {
            showResult(result);
        }
    }

    private void finishRangeInteraction() {
        refreshView(false);
        rebuildWidgets();
    }

    private static double snappedRange(MapUiModel.SettingEntry entry, double value) {
        double bounded = Math.max(entry.minimum(), Math.min(entry.maximum(), value));
        double steps = Math.round((bounded - entry.minimum()) / entry.step());
        return Math.max(entry.minimum(), Math.min(entry.maximum(), entry.minimum() + steps * entry.step()));
    }

    private void cycleChoice(MapUiModel.SettingEntry entry, String current) {
        List<MapUiModel.SettingChoice> enabled = entry.choices().stream().filter(MapUiModel.SettingChoice::enabled).toList();
        if (enabled.isEmpty()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.error.no_choices"));
            return;
        }
        int index = 0;
        for (int candidate = 0; candidate < enabled.size(); candidate++) {
            if (enabled.get(candidate).id().equals(current)) {
                index = candidate;
                break;
            }
        }
        updateSetting(entry, new MapUiModel.ChoiceValue(enabled.get((index + 1) % enabled.size()).id()));
    }

    private Text choiceText(MapUiModel.SettingEntry entry, String current) {
        return entry.choices().stream()
                .filter(choice -> choice.id().equals(current))
                .findFirst()
                .<Text>map(choice -> Text.translatable(choice.labelKey()))
                .orElseGet(() -> MapUiTexts.dynamic(current));
    }

    private Text rangeText(double value) {
        return MapUiTexts.dynamic(String.format(Locale.ROOT, "%.2f", value));
    }

    private Text settingValueText(MapUiModel.SettingEntry entry, MapUiModel.SettingValue value) {
        return switch (value) {
            case MapUiModel.ToggleValue toggle -> Text.translatable(toggle.enabled()
                    ? "screen.minecraft_map.value.enabled"
                    : "screen.minecraft_map.value.disabled");
            case MapUiModel.ChoiceValue choice -> choiceText(entry, choice.id());
            case MapUiModel.RangeValue range -> rangeText(range.value());
            case MapUiModel.ShortcutValue shortcut -> shortcutText(shortcut);
            case MapUiModel.RadarFilterValue filter -> Text.translatable(
                    "screen.minecraft_map.value.radar_filter_count",
                    filter.excludedEntityTypeIds().size()
            );
            case MapUiModel.DisplayValue display -> display.translationKey()
                    ? Text.translatable(display.value())
                    : MapUiTexts.dynamic(display.value());
        };
    }

    private void confirmReset() {
        MapUiModel.SettingsDraft candidate = draft;
        if (overlay == Overlay.RESET_ALL) {
            candidate = controller.resetAllSettings(draft);
        } else if (overlay == Overlay.RESET_PAGE) {
            candidate = resetVisibleSettings(
                    draft,
                    controller.resetCategory(draft, category),
                    currentSettingEntries()
            );
        }
        MapUiModel.ActionResult previewResult = controller.previewSettings(candidate);
        if (previewResult.status() == MapUiModel.Status.SUCCESS) {
            draft = candidate;
            showResult(MapUiModel.ActionResult.success(overlay == Overlay.RESET_ALL
                    ? "screen.minecraft_map.success.settings_reset_all"
                    : "screen.minecraft_map.success.settings_reset_page"));
            previewDirty = true;
        } else {
            showResult(previewResult);
        }
        overlay = Overlay.NONE;
        refreshView(false);
        rebuildWidgets();
    }

    private void apply() {
        if (!settingsWritesEnabled()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.action.disabled.disconnected"));
            return;
        }
        beginSettingsSave(false);
    }

    private void done() {
        if (settingsSavePending()) {
            close();
            return;
        }
        if (!isDirty()) {
            showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.settings_unchanged"));
            close();
            return;
        }
        if (!settingsWritesEnabled()) {
            close();
            return;
        }
        beginSettingsSave(true);
    }

    private void beginSettingsSave(boolean closeWhenDurable) {
        MapUiModel.SettingsSaveStart start = controller.applySettings(draft);
        showResult(start.result());
        if (start.operation().isPresent()) {
            activeSaveOperation = start.operation().orElseThrow();
            closeAfterSaveOperationId = closeWhenDurable ? activeSaveOperation.operationId() : 0L;
        } else if (start.result().status() == MapUiModel.Status.SUCCESS) {
            baseline = draft;
            if (closeWhenDurable && client != null) {
                client.setScreen(parent);
                return;
            }
        } else {
            claimCompletedSettingsSaveOnReopen(false);
        }
        refreshView(false);
        rebuildWidgets();
    }

    private void consumeOwnedSettingsSaveResult() {
        if (activeSaveOperation == null) {
            return;
        }
        controller.consumeSettingsSaveResult(activeSaveOperation.operationId())
                .ifPresent(this::completeSettingsSave);
    }

    private void claimCompletedSettingsSaveOnReopen(boolean recoverFailedDraft) {
        if (activeSaveOperation != null) {
            return;
        }
        controller.peekSettingsSaveResult().ifPresent(result -> {
            boolean sameCommittedDraft = result.operation().draft().equals(view.committedDraft());
            boolean sameLocalDraft = result.operation().draft().equals(draft);
            boolean recoverableFailure = recoverFailedDraft
                    && result.durability() == MapUiModel.SettingsSaveDurability.NOT_RECORDED;
            if (sameCommittedDraft || sameLocalDraft || recoverableFailure) {
                activeSaveOperation = result.operation();
                consumeOwnedSettingsSaveResult();
            }
        });
    }

    private void completeSettingsSave(MapUiModel.SettingsSaveResult completed) {
        if (activeSaveOperation == null
                || activeSaveOperation.operationId() != completed.operation().operationId()) {
            showResult(completed.result());
            return;
        }
        MapUiModel.SettingsSaveOperation operation = activeSaveOperation;
        boolean closeWhenDurable = closeAfterSaveOperationId == operation.operationId();
        MapUiModel.SettingsDraft localDraft = draft;
        boolean localDraftDiverged = localDraft != null && !localDraft.equals(operation.draft());
        activeSaveOperation = null;
        closeAfterSaveOperationId = 0L;
        showResult(completed.result());

        if (completed.durability() == MapUiModel.SettingsSaveDurability.NOT_RECORDED) {
            baseline = null;
            draft = null;
            refreshView(false);
            draft = localDraftDiverged ? localDraft : operation.draft();
            controller.previewSettings(draft);
            previewDirty = true;
            rebuildWidgets();
            return;
        }

        baseline = operation.draft();
        refreshView(false);
        if (localDraftDiverged) {
            draft = localDraft;
            controller.previewSettings(draft);
        }
        previewDirty = true;
        if (closeWhenDurable && !localDraftDiverged && client != null) {
            client.setScreen(parent);
            return;
        }
        rebuildWidgets();
    }

    private boolean isDirty() {
        return baseline != null && draft != null && !baseline.equals(draft);
    }

    private boolean settingsSavePending() {
        return activeSaveOperation != null;
    }

    private boolean settingsWritesEnabled() {
        return hasWritableSettings(view);
    }

    private static boolean hasWritableSettings(MapUiModel.SettingsView candidate) {
        return candidate.entries().stream().anyMatch(SettingsScreen::isWritableSetting);
    }

    private void refreshView(boolean allowWidgetRefresh) {
        boolean dirtyBeforeRefresh = isDirty();
        String previousProfileId = draftProfileId;
        MapUiModel.SettingsView next;
        try {
            next = Objects.requireNonNull(controller.settingsView(), "settingsView");
        } catch (RuntimeException exception) {
            next = fallbackView();
        }
        String nextProfileId = next.preview().map().profileId();
        boolean profileChanged = previousProfileId != null && !previousProfileId.equals(nextProfileId);
        int nextHash = Objects.hash(
                next.status(),
                next.entries(),
                next.diagnostics(),
                next.pendingSave().map(MapUiModel.SettingsSaveOperation::operationId).orElse(0L)
        );
        view = next;
        if (profileChanged) {
            activeSaveOperation = null;
            closeAfterSaveOperationId = 0L;
        }
        if (activeSaveOperation != null
                && next.pendingSave().isEmpty()
                && !hasWritableSettings(next)
                && controller.peekSettingsSaveResult()
                .filter(result -> result.operation().operationId() == activeSaveOperation.operationId())
                .isEmpty()) {
            activeSaveOperation = null;
            closeAfterSaveOperationId = 0L;
        }
        next.pendingSave().ifPresent(operation -> {
            if (activeSaveOperation == null
                    || activeSaveOperation.operationId() != operation.operationId()) {
                activeSaveOperation = operation;
                closeAfterSaveOperationId = 0L;
            }
        });
        if (baseline == null || draft == null || profileChanged) {
            baseline = next.committedDraft();
            draft = next.committedDraft();
        } else if (!dirtyBeforeRefresh) {
            baseline = next.committedDraft();
            draft = next.committedDraft();
        }
        draftProfileId = nextProfileId;
        if (allowWidgetRefresh && nextHash != structureHash && overlay == Overlay.NONE) {
            structureHash = nextHash;
            rebuildWidgets();
        } else {
            structureHash = nextHash;
        }
    }

    private MapUiModel.SettingsView fallbackView() {
        MapUiModel.WorldMapView map = new MapUiModel.WorldMapView(
                0L,
                MapUiModel.Status.ERROR,
                Optional.of(MapUiModel.Message.of("screen.minecraft_map.error.bridge")),
                "unavailable",
                "minecraft:overworld",
                MapLayer.surface(),
                new MapUiModel.Viewport(0.0D, 0.0D, 1.0D),
                0.0D,
                0.0D,
                0.0D,
                0.0F,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                false,
                false,
                false,
                false
        );
        MapUiModel.SettingsDraft empty = new MapUiModel.SettingsDraft(java.util.Map.of());
        return new MapUiModel.SettingsView(
                0L,
                MapUiModel.Status.ERROR,
                Optional.of(MapUiModel.Message.of("screen.minecraft_map.error.bridge")),
                List.of(),
                empty,
                Optional.empty(),
                List.of(),
                new MapUiModel.SettingsPreview(
                        map,
                        true,
                        true,
                        255,
                        false,
                        128,
                        "top_left",
                        8,
                        1.0D,
                        1.0D,
                        "screen.minecraft_map.setting.minimap.orientation.choice.north_fixed",
                        true,
                        true,
                        true,
                        false,
                        false,
                        false,
                        true
                )
        );
    }

    private void ensurePreviewCanvas() {
        if (client == null) {
            return;
        }
        if (!layout.previewVisible()) {
            closePreviewCanvas();
            return;
        }
        if (previewCanvas == null) {
            previewCanvas = new MapTextureCanvas(client, PREVIEW_CANVAS_SIZE, PREVIEW_CANVAS_SIZE,
                    "minecraft_map_settings_preview");
            previewDirty = true;
        }
    }

    private void closePreviewCanvas() {
        if (previewCanvas != null) {
            previewCanvas.close();
            previewCanvas = null;
        }
    }

    private int visibleSettingRows() {
        return layout.visibleSettingRows();
    }

    private int maximumContentScroll() {
        return Math.max(0, currentContentItemCount() - visibleSettingRows());
    }

    private int currentContentItemCount() {
        return category == MapUiModel.SettingsCategory.DIAGNOSTICS
                ? view.diagnostics().size()
                : currentSettingEntries().size();
    }

    private List<MapUiModel.SettingEntry> currentSettingEntries() {
        if (view == null || category == MapUiModel.SettingsCategory.DIAGNOSTICS) {
            return List.of();
        }
        return view.entries(
                category,
                advancedSettings ? MapUiModel.SettingTier.ADVANCED : MapUiModel.SettingTier.BASIC
        );
    }

    private Text categoryTitle() {
        Text categoryText = Text.translatable(category.translationKey());
        return advancedSettings
                ? Text.translatable("screen.minecraft_map.settings.advanced.section", categoryText)
                : categoryText;
    }

    static List<MapUiModel.SettingsCategory> navigationCategories(boolean advanced) {
        return advanced ? ADVANCED_CATEGORIES : BASIC_CATEGORIES;
    }

    static MapUiModel.SettingsDraft resetVisibleSettings(
            MapUiModel.SettingsDraft current,
            MapUiModel.SettingsDraft categoryDefaults,
            List<MapUiModel.SettingEntry> visibleEntries
    ) {
        Map<String, MapUiModel.SettingValue> values = new HashMap<>(current.values());
        for (MapUiModel.SettingEntry entry : visibleEntries) {
            MapUiModel.SettingValue defaultValue = categoryDefaults.values().get(entry.id());
            if (defaultValue != null) {
                values.put(entry.id(), defaultValue);
            }
        }
        return new MapUiModel.SettingsDraft(values);
    }

    private static boolean isWritableSetting(MapUiModel.SettingEntry entry) {
        return entry.enabled()
                && (entry.kind() == MapUiModel.SettingKind.TOGGLE
                || entry.kind() == MapUiModel.SettingKind.CHOICE
                || entry.kind() == MapUiModel.SettingKind.RANGE
                || entry.kind() == MapUiModel.SettingKind.SHORTCUT
                || entry.kind() == MapUiModel.SettingKind.RADAR_FILTER);
    }

    private ScrollbarGeometry contentScrollbarGeometry() {
        return scrollbarGeometry(layout, currentContentItemCount(), visibleSettingRows(), contentScroll);
    }

    static ScrollbarGeometry scrollbarGeometry(Layout layout, int totalItems, int visibleRows, int scroll) {
        int trackTop = layout.scrollbarTop();
        int trackBottom = layout.scrollbarBottom();
        int trackHeight = Math.max(1, trackBottom - trackTop);
        int safeTotal = Math.max(0, totalItems);
        int safeVisible = Math.max(1, visibleRows);
        int maximumScroll = Math.max(0, safeTotal - safeVisible);
        int thumbHeight = maximumScroll == 0
                ? trackHeight
                : Math.min(trackHeight, Math.max(
                        CONTENT_SCROLLBAR_MIN_THUMB_HEIGHT,
                        (int) Math.round(trackHeight * Math.min(safeTotal, safeVisible) / (double) safeTotal)
                ));
        int thumbTravel = Math.max(0, trackHeight - thumbHeight);
        int clampedScroll = clamp(scroll, 0, maximumScroll);
        int thumbTop = trackTop + (maximumScroll == 0
                ? 0
                : (int) Math.round(thumbTravel * clampedScroll / (double) maximumScroll));
        return new ScrollbarGeometry(
                layout.scrollbarLeft(), trackTop,
                layout.scrollbarRight(), trackBottom,
                thumbTop, thumbTop + thumbHeight,
                maximumScroll
        );
    }

    private void showResult(MapUiModel.ActionResult result) {
        localResult = Objects.requireNonNull(result, "result");
        localResultTicks = 100;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private enum Overlay {
        NONE,
        RESET_PAGE,
        RESET_ALL,
        SHORTCUT_CAPTURE
    }

    private record SwitchAnimation(double from, long startedNanos) {
    }

    private record ModifierKey(int glfwKey, String translationKey) {
    }

    record ScrollbarGeometry(
            int trackLeft,
            int trackTop,
            int trackRight,
            int trackBottom,
            int thumbTop,
            int thumbBottom,
            int maximumScroll
    ) {
        boolean visible() {
            return maximumScroll > 0;
        }

        boolean trackContains(double x, double y) {
            return x >= trackLeft - CONTENT_SCROLLBAR_HIT_PADDING
                    && x < trackRight + CONTENT_SCROLLBAR_HIT_PADDING
                    && y >= trackTop
                    && y < trackBottom;
        }

        boolean thumbContains(double x, double y) {
            return x >= trackLeft - CONTENT_SCROLLBAR_HIT_PADDING
                    && x < trackRight + CONTENT_SCROLLBAR_HIT_PADDING
                    && y >= thumbTop
                    && y < thumbBottom;
        }

        int scrollForPointer(double pointerY, double dragOffset) {
            int travel = Math.max(0, (trackBottom - trackTop) - (thumbBottom - thumbTop));
            if (maximumScroll == 0 || travel == 0) {
                return 0;
            }
            double requestedTop = pointerY - dragOffset;
            double ratio = Math.max(0.0D, Math.min(1.0D, (requestedTop - trackTop) / travel));
            return clamp((int) Math.round(ratio * maximumScroll), 0, maximumScroll);
        }
    }

    private record ModalRect(int left, int top, int right, int bottom) {
        private static ModalRect reset(int screenWidth, int screenHeight) {
            int width = Math.min(360, Math.max(240, screenWidth - 32));
            int height = 132;
            int left = (screenWidth - width) / 2;
            int top = Math.max(8, (screenHeight - height) / 2);
            return new ModalRect(left, top, left + width, top + height);
        }

        private int width() {
            return right - left;
        }
    }

    private record PreviewRect(int left, int top, int right, int bottom) {
        private int width() {
            return Math.max(1, right - left);
        }

        private int height() {
            return Math.max(1, bottom - top);
        }

        private double centerX() {
            return (left + right) * 0.5D;
        }

        private double centerY() {
            return (top + bottom) * 0.5D;
        }
    }

    record Layout(
            boolean compact,
            boolean previewVisible,
            int navigationLeft,
            int navigationTop,
            int navigationRight,
            int navigationBottom,
            int contentLeft,
            int contentTop,
            int contentRight,
            int contentBottom,
            int previewLeft,
            int previewTop,
            int previewRight,
            int previewBottom,
            int footerTop,
            int settingListTop
    ) {
        static Layout calculate(int width, int height) {
            boolean compact = width < 700 || height < 330;
            boolean previewVisible = !compact;
            int outer = MapUiTheme.SPACE_8;
            int top = MapUiTheme.HEADER_HEIGHT + MapUiTheme.SPACE_4;
            // The supported 320x180 GUI must keep the whole footer hit target inside the
            // bottom panel.  A large minimum content height used to push the footer buttons
            // six pixels below the screen at that size.
            int footerLimit = height - MapUiTheme.SPACE_8
                    - MapUiTheme.SPACE_6
                    - MapUiTheme.CONTROL_HEIGHT;
            int footerTop = Math.min(footerLimit, Math.max(top + 72, height - 40));
            int navigationWidth = width < 420 ? 108 : width < 560 ? 128 : 154;
            int navigationRight = outer + navigationWidth;
            int contentLeft = navigationRight + MapUiTheme.SPACE_4;
            int previewWidth = previewVisible ? (width >= 900 ? 226 : 176) : 0;
            int previewLeft = previewVisible ? width - outer - previewWidth : width - outer;
            int contentRight = previewVisible ? previewLeft - MapUiTheme.SPACE_4 : width - outer;
            return new Layout(
                    compact,
                    previewVisible,
                    outer, top, navigationRight, footerTop - MapUiTheme.SPACE_4,
                    contentLeft, top, contentRight, footerTop - MapUiTheme.SPACE_4,
                    previewLeft, top, width - outer, footerTop - MapUiTheme.SPACE_4,
                    footerTop,
                    top + 32
            );
        }

        static Layout empty() {
            return calculate(800, 480);
        }

        private int navigationWidth() {
            return Math.max(1, navigationRight - navigationLeft);
        }

        private int contentWidth() {
            return Math.max(1, contentRight - contentLeft);
        }

        private int previewWidth() {
            return Math.max(1, previewRight - previewLeft);
        }

        boolean contentContains(double x, double y) {
            return x >= contentLeft && x < contentRight && y >= contentTop && y < contentBottom;
        }

        private PreviewRect previewRect() {
            int inset = MapUiTheme.SPACE_8;
            int top = Math.min(previewBottom - 18, previewTop + 36);
            int availableWidth = Math.max(16, previewWidth() - inset * 2);
            int reservedDescription = compact ? 4 : 52;
            int availableHeight = Math.max(16, previewBottom - top - reservedDescription);
            int size = Math.min(availableWidth, availableHeight);
            int left = previewLeft + (previewWidth() - size) / 2;
            return new PreviewRect(left, top, left + size, top + size);
        }

        boolean navigationTitleVisible() {
            return navigationBottom - navigationTop >= 190;
        }

        int navigationListTop() {
            return navigationTop + (navigationTitleVisible() ? 26 : MapUiTheme.SPACE_6);
        }

        int navigationButtonGap() {
            return navigationTitleVisible() ? 3 : MapUiTheme.SPACE_2;
        }

        int navigationColumns(int categoryCount) {
            return !navigationTitleVisible() && categoryCount > 5 ? 2 : 1;
        }

        int navigationRows(int categoryCount) {
            int columns = navigationColumns(categoryCount);
            return Math.max(1, (Math.max(1, categoryCount) + columns - 1) / columns);
        }

        int navigationButtonHeight(int categoryCount) {
            int rows = navigationRows(categoryCount);
            int available = navigationBottom - navigationListTop() - MapUiTheme.SPACE_6;
            int gaps = navigationButtonGap() * Math.max(0, rows - 1);
            return clamp((available - gaps) / rows, 12, 22);
        }

        int navigationButtonWidth(int categoryCount) {
            int columns = navigationColumns(categoryCount);
            int available = navigationWidth() - MapUiTheme.SPACE_12
                    - navigationButtonGap() * Math.max(0, columns - 1);
            return Math.max(20, available / columns);
        }

        int navigationButtonLeft(int index, int categoryCount) {
            int columns = navigationColumns(categoryCount);
            int column = Math.floorMod(index, columns);
            return navigationLeft + MapUiTheme.SPACE_6
                    + column * (navigationButtonWidth(categoryCount) + navigationButtonGap());
        }

        int navigationButtonTop(int index, int categoryCount) {
            int columns = navigationColumns(categoryCount);
            int row = Math.max(0, index) / columns;
            return navigationListTop()
                    + row * (navigationButtonHeight(categoryCount) + navigationButtonGap());
        }

        int settingControlWidth() {
            return Math.min(178, Math.max(96, (settingRowRight() - contentLeft) / 3));
        }

        int settingControlLeft() {
            return settingRowRight() - MapUiTheme.SPACE_4 - settingControlWidth();
        }

        int settingLabelRight() {
            return Math.max(contentLeft + 9, settingControlLeft() - MapUiTheme.SPACE_6);
        }

        int visibleSettingRows() {
            int available = contentBottom - settingListTop - MapUiTheme.SPACE_8;
            return Math.max(1, available / SETTING_ROW_HEIGHT);
        }

        int settingRowRight() {
            return Math.max(contentLeft + MapUiTheme.SPACE_8, scrollbarLeft() - MapUiTheme.SPACE_4);
        }

        int scrollbarLeft() {
            return Math.max(contentLeft + 1, scrollbarRight() - CONTENT_SCROLLBAR_WIDTH);
        }

        int scrollbarRight() {
            return Math.max(contentLeft + 2, contentRight - MapUiTheme.SPACE_6);
        }

        int scrollbarTop() {
            return settingListTop;
        }

        int scrollbarBottom() {
            return Math.max(settingListTop + 1, contentBottom - MapUiTheme.SPACE_8);
        }
    }
}
