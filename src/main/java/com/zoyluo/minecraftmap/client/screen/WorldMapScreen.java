package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.render.MapTextureCanvas;
import com.zoyluo.minecraftmap.client.render.MapRenderMath;
import com.zoyluo.minecraftmap.client.render.PlayerMarkerRenderer;
import com.zoyluo.minecraftmap.client.render.WaypointMarkerRenderer;
import com.zoyluo.minecraftmap.client.ui.MapUiController;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTexts;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import com.zoyluo.minecraftmap.map.MapLayer;
import com.zoyluo.minecraftmap.radar.RadarPoint;
import com.zoyluo.minecraftmap.waypoint.CoordinateParser;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.DoubleConsumer;

/** Full-screen map with responsive waypoint management and nested interactions. */
public final class WorldMapScreen extends Screen {
    private static final int CANVAS_LIMIT = 512;
    private static final int WAYPOINT_ROW_HEIGHT = 22;
    private static final int MAX_MARKERS_PER_FRAME = 4096;
    private static final int COORDINATE_AXIS_LABEL_WIDTH = 12;
    private static final int WAYPOINT_CELL_SIZE = 512;
    private static final int MAX_CUSTOM_GROUPS = 128;
    private static final int DOUBLE_CLICK_MILLIS = 300;
    private static final double ZOOM_STEP = 1.25D;

    private final Screen parent;
    private final MapUiController controller;
    private final Set<UUID> selectedWaypoints = new LinkedHashSet<>();

    private MapUiModel.WorldMapView view;
    private MapUiModel.Viewport viewport;
    private Layout layout = Layout.empty();
    private MapTextureCanvas canvas;
    private boolean canvasDirty = true;
    private boolean drawerOpen;
    private boolean draggingMap;
    private boolean viewportInitialized;
    private int waypointScroll;
    private int tickCounter;
    private int lastStructureHash;
    private long lastMapClickTime;
    private long lastWaypointClickTime;
    private UUID lastWaypointClick;
    private String waypointSearch = "";
    private boolean waypointSearchDirty;
    private WaypointSort waypointSort = WaypointSort.NAME;
    private String waypointDimensionFilter = FILTER_CURRENT_DIMENSION;
    private WaypointVisibilityFilter waypointVisibilityFilter = WaypointVisibilityFilter.ALL;
    private TextFieldWidget waypointSearchField;
    private Map<UUID, MapUiModel.WaypointView> waypointById = Map.of();
    private Map<String, String> waypointGroupNames = Map.of();
    private Map<String, Map<Long, List<MapUiModel.WaypointView>>> waypointSpatialIndex = Map.of();
    private List<MapUiModel.WaypointView> visibleMapWaypointCache = List.of();
    private VisibleWaypointCacheKey visibleMapWaypointCacheKey;
    private List<MapUiModel.WaypointView> drawerWaypointCache = List.of();
    private DrawerCacheKey drawerWaypointCacheKey;

    private static final String FILTER_CURRENT_DIMENSION = "@current";
    private static final String FILTER_ALL_DIMENSIONS = "@all";

    private Overlay overlay = Overlay.NONE;
    private WaypointEditorState editor;
    private ContextMenuState contextMenu;
    private int optionPickerPage;
    private TextFieldWidget newGroupField;
    private TextFieldWidget groupPickerSearchField;
    private String groupPickerSearch = "";
    private boolean groupPickerSearchDirty;
    private int customColorOriginal;
    private int customRed;
    private int customGreen;
    private int customBlue;
    private MapUiModel.ActionResult localResult;
    private int localResultTicks;
    private long activeLayerOperationId;
    private long activeWaypointOperationId;
    private PendingWaypointUiAction pendingWaypointUiAction = PendingWaypointUiAction.NONE;
    private HoverCache hoverCache;
    private VerticalZoomWidget zoomControl;
    private boolean lastRecoveryRequired;

    public WorldMapScreen(Screen parent, MapUiController controller) {
        super(Text.translatable("screen.minecraft_map.world_map.title"));
        this.parent = parent;
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    @Override
    protected void init() {
        refreshView(false);
        layout = Layout.calculate(width, height, drawerOpen);
        ensureCanvas();
        rebuildWidgets();
    }

    @Override
    public void resize(MinecraftClient client, int width, int height) {
        captureEditorFocus();
        super.resize(client, width, height);
    }

    @Override
    public void setFocused(Element focused) {
        captureEditorFocus();
        super.setFocused(focused);
    }

    @Override
    public void tick() {
        tickCounter++;
        consumeOwnedLayerSelectionResult();
        consumeOwnedWaypointMutationResult();
        if (localResultTicks > 0 && --localResultTicks == 0) {
            localResult = null;
        }
        if (tickCounter % 5 == 0 && activeWaypointOperationId == 0L) {
            refreshView(true);
        }
        if (waypointSearchDirty && overlay == Overlay.NONE) {
            waypointSearchDirty = false;
            rebuildWidgets();
            if (waypointSearchField != null) {
                waypointSearchField.setFocused(true);
                waypointSearchField.setCursorToEnd(false);
            }
        }
        if (groupPickerSearchDirty && overlay == Overlay.GROUP_PICKER) {
            groupPickerSearchDirty = false;
            rebuildWidgets();
            if (groupPickerSearchField != null) {
                groupPickerSearchField.setFocused(true);
                groupPickerSearchField.setCursorToEnd(false);
            }
        }
        if (tickCounter % 10 == 0) {
            canvasDirty = true;
        }
        super.tick();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, MapUiTheme.BACKDROP);
        MapUiTheme.panel(context, MapUiTheme.SPACE_8, MapUiTheme.SPACE_8, width - MapUiTheme.SPACE_8, MapUiTheme.HEADER_HEIGHT);
        renderHeader(context);
        renderMap(context);
        if (drawerOpen) {
            renderWaypointDrawer(context);
        }
        renderOverlayBackdrop(context);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        // Status must render after child widgets so short-screen actions cannot paint over feedback.
        renderStatus(context);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean handledByWidget = super.mouseClicked(mouseX, mouseY, button);
        if (handledByWidget) {
            lastMapClickTime = 0L;
            return true;
        }
        if (zoomControl != null && zoomControl.isMouseOver(mouseX, mouseY)) {
            // ClickableWidget only consumes its primary button. Other buttons must still stop at
            // the zoom rail instead of leaking through to the map context-menu surface beneath.
            lastMapClickTime = 0L;
            return true;
        }
        if (!interactive()) {
            return true;
        }
        if (overlay != Overlay.NONE) {
            return true;
        }
        if (drawerOpen && layout.compact() && layout.drawerContains(mouseX, mouseY)) {
            return true;
        }
        if (!layout.mapContains(mouseX, mouseY)) {
            return false;
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            openContextMenu(mouseX, mouseY);
            return true;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }

        Optional<MapUiModel.WaypointView> marker = waypointAt(mouseX, mouseY);
        if (marker.isPresent()) {
            toggleWaypointSelection(marker.get().id());
            drawerOpen = true;
            layout = Layout.calculate(width, height, drawerOpen);
            ensureCanvas();
            rebuildWidgets();
            return true;
        }

        long now = Util.getMeasuringTimeMs();
        if (now - lastMapClickTime <= DOUBLE_CLICK_MILLIS) {
            double[] world = worldAt(mouseX, mouseY);
            openWaypointEditor(null, world[0], view.playerY(), world[1]);
            lastMapClickTime = 0L;
            return true;
        }
        lastMapClickTime = now;
        draggingMap = true;
        setFocused(null);
        setDragging(true);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (interactive() && overlay == Overlay.NONE && draggingMap && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (Math.abs(deltaX) + Math.abs(deltaY) > 1.0D) {
                lastMapClickTime = 0L;
            }
            viewport = viewport.withCenter(
                    viewport.centerX() - deltaX * viewport.blocksPerPixel(),
                    viewport.centerZ() - deltaY * viewport.blocksPerPixel()
            );
            viewportChanged();
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (draggingMap) {
            draggingMap = false;
            setDragging(false);
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (overlay != Overlay.NONE) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        if (drawerOpen && layout.drawerContains(mouseX, mouseY)) {
            int visibleRows = visibleWaypointRows();
            int maximum = Math.max(0, drawerWaypoints().size() - visibleRows);
            waypointScroll = clamp(waypointScroll - (int) Math.signum(verticalAmount), 0, maximum);
            rebuildWidgets();
            return true;
        }
        if (!interactive() || !layout.mapContains(mouseX, mouseY) || verticalAmount == 0.0D) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }

        double[] before = worldAt(mouseX, mouseY);
        double nextScale = viewport.blocksPerPixel() * Math.pow(ZOOM_STEP, -verticalAmount);
        MapUiModel.Viewport scaled = viewport.withScale(Math.min(nextScale, maximumViewportBlocksPerPixel()));
        double offsetX = mouseX - layout.mapCenterX();
        double offsetZ = mouseY - layout.mapCenterY();
        viewport = new MapUiModel.Viewport(
                before[0] - offsetX * scaled.blocksPerPixel(),
                before[1] - offsetZ * scaled.blocksPerPixel(),
                scaled.blocksPerPixel()
        );
        viewportChanged();
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (activeWaypointOperationId != 0L
                && (keyCode == GLFW.GLFW_KEY_ESCAPE
                || keyCode == GLFW.GLFW_KEY_ENTER
                || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return true;
        }
        if (overlay == Overlay.GROUP_CREATE
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            confirmNewGroup();
            return true;
        }
        if (overlay == Overlay.EDITOR && coordinateFieldFocused() && Screen.isPaste(keyCode) && client != null) {
            String clipboard = client.keyboard.getClipboard();
            if (clipboard.length() > CoordinateParser.MAX_INPUT_LENGTH) {
                showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
                return true;
            }
            try {
                applyPastedCoordinates(CoordinateParser.parse(clipboard));
                showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_pasted"));
                return true;
            } catch (IllegalArgumentException ignored) {
                // Keep normal one-value paste behavior for the focused X, Y, or Z field.
            }
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && overlay != Overlay.NONE) {
            escapeOverlay();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && drawerOpen && layout.compact()) {
            drawerOpen = false;
            layout = Layout.calculate(width, height, false);
            ensureCanvas();
            rebuildWidgets();
            return true;
        }
        boolean mapShortcutAllowed = shouldHandleMapShortcut(
                overlay,
                getFocused() instanceof TextFieldWidget
        );
        if (mapShortcutAllowed && keyCode == GLFW.GLFW_KEY_HOME) {
            recenterOnPlayer();
            return true;
        }
        if (overlay == Overlay.NONE && zoomControl != null && zoomControl.isFocused()
                && zoomControl.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }
        if (interactive() && mapShortcutAllowed && keyCode == GLFW.GLFW_KEY_DELETE
                && !selectedWaypoints.isEmpty()) {
            openDeleteConfirmation();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    static boolean shouldHandleMapShortcut(Overlay overlay, boolean textFieldFocused) {
        return overlay == Overlay.NONE && !textFieldFocused;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        if (client != null) {
            client.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        controller.waypointPanelClosed();
        closeCanvas();
        super.removed();
    }

    /** Releases dynamic textures/LOD after a client resource reload; the next frame rebuilds them. */
    public void invalidateMapTexture() {
        closeCanvas();
        canvasDirty = true;
    }

    private void rebuildWidgets() {
        captureEditorFocus();
        clearChildren();
        zoomControl = null;
        newGroupField = null;
        groupPickerSearchField = null;
        layout = Layout.calculate(width, height, drawerOpen);
        if (overlay != Overlay.NONE) {
            addOverlayWidgets();
            return;
        }

        boolean recoveryRequired = controller.recoveryRequired();
        boolean interactive = interactive();
        if (!interactive && drawerOpen) {
            drawerOpen = false;
            layout = Layout.calculate(width, height, false);
            ensureCanvas();
        }
        if (interactive) {
            addDrawableChild(ButtonWidget.builder(
                            Text.translatable(drawerOpen
                                    ? "screen.minecraft_map.action.waypoints.hide"
                                    : "screen.minecraft_map.action.waypoints.show"),
                            button -> toggleDrawer())
                    .dimensions(MapUiTheme.SPACE_12, 12, layout.compact() ? 62 : 86, MapUiTheme.CONTROL_HEIGHT)
                    .build());
        }

        int right = width - MapUiTheme.SPACE_12;
        right = addRightHeaderButton(right, layout.compact() ? 44 : 58,
                "screen.minecraft_map.action.close", button -> close());
        right = addRightHeaderButton(right, layout.compact() ? 44 : 68,
                "screen.minecraft_map.action.settings", button -> openSettings());
        int homeWidth = layout.compact() ? 44 : 62;
        if (recoveryRequired) {
            addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.action.recover"),
                            button -> showResult(controller.requestDataRecovery()))
                    .dimensions(right - homeWidth, 12, homeWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build());
            return;
        }
        if (!interactive) {
            return;
        }
        ButtonWidget home = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.home"),
                        button -> recenterOnPlayer())
                .dimensions(right - homeWidth, 12, homeWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        home.active = view.playerInViewedDimension();
        if (!home.active) {
            home.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.action.disabled.player_other_dimension"
            )));
        }
        addDrawableChild(home);

        addDimensionWidgets();
        addLayerWidget();
        addZoomControl();
        if (drawerOpen) {
            addWaypointWidgets();
        }
    }

    private void addZoomControl() {
        int controlHeight = zoomControlHeight(layout);
        if (layout.mapWidth() < 72 || controlHeight < VerticalZoomWidget.MINIMUM_HEIGHT) {
            return;
        }
        double maximum = maximumViewportBlocksPerPixel();
        if (maximum <= MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL) {
            return;
        }
        int controlWidth = VerticalZoomWidget.WIDTH;
        int x = layout.mapRight() - MapUiTheme.SPACE_8 - controlWidth;
        int y = (int) Math.round(layout.mapCenterY() - controlHeight * 0.5D);
        zoomControl = new VerticalZoomWidget(
                x,
                y,
                controlHeight,
                viewport.blocksPerPixel(),
                MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL,
                maximum,
                this::setCenteredZoom
        );
        zoomControl.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.world_map.zoom_hint")));
        addDrawableChild(zoomControl);
    }

    static int zoomControlHeight(Layout layout) {
        return Math.min(148, layout.mapHeight() - MapUiTheme.SPACE_16);
    }

    private int addRightHeaderButton(int right, int buttonWidth, String translationKey, ButtonWidget.PressAction action) {
        int left = right - buttonWidth;
        addDrawableChild(ButtonWidget.builder(Text.translatable(translationKey), action)
                .dimensions(left, 12, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build());
        return left - MapUiTheme.SPACE_4;
    }

    private void addDimensionWidgets() {
        if (view.dimensions().isEmpty()) {
            return;
        }
        int startX = layout.mapLeft() + MapUiTheme.SPACE_4;
        int available = Math.max(76, width - startX - 230);
        if (layout.compact() || available < view.dimensions().size() * 76) {
            MapUiModel.DimensionOption current = view.dimensions().stream()
                    .filter(option -> option.id().equals(view.dimensionId()))
                    .findFirst()
                    .orElse(view.dimensions().getFirst());
            ButtonWidget button = ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.dimension.current", Text.translatable(current.labelKey())),
                            ignored -> selectNextDimension())
                    .dimensions(startX, layout.mapTop() - 24, Math.min(150, available), MapUiTheme.CONTROL_HEIGHT)
                    .build();
            addDrawableChild(button);
            return;
        }

        int buttonWidth = Math.min(104, Math.max(76, available / view.dimensions().size() - MapUiTheme.SPACE_4));
        int x = startX;
        for (MapUiModel.DimensionOption option : view.dimensions()) {
            ButtonWidget button = ButtonWidget.builder(Text.translatable(option.labelKey()), ignored -> selectDimension(option))
                    .dimensions(x, layout.mapTop() - 24, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build();
            button.active = option.enabled() && !option.id().equals(view.dimensionId());
            option.disabledReasonKey().ifPresent(key -> button.setTooltip(Tooltip.of(Text.translatable(key))));
            addDrawableChild(button);
            x += buttonWidth + MapUiTheme.SPACE_4;
        }
    }

    private void addLayerWidget() {
        Optional<MapUiModel.LayerOption> selectedLayer = view.layers().stream()
                .filter(MapUiModel.LayerOption::selected)
                .findFirst();
        Text layerText = selectedLayer
                .map(this::layerOptionText)
                .orElseGet(() -> Text.translatable("screen.minecraft_map.layer.automatic_surface"));
        int buttonWidth = layout.compact() ? 72 : 112;
        ButtonWidget layerButton = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.layer.current", layerText),
                        ignored -> openLayerMenu())
                .dimensions(layout.mapRight() - buttonWidth - MapUiTheme.SPACE_4,
                        layout.mapTop() - 24, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        boolean hasSelectableLayer = view.layers().stream()
                .anyMatch(option -> option.enabled() && !option.selected());
        layerButton.active = hasSelectableLayer;
        if (!hasSelectableLayer) {
            String tooltipKey = selectedLayer
                    .flatMap(MapUiModel.LayerOption::disabledReasonKey)
                    .orElse("screen.minecraft_map.layer.disabled.automatic");
            layerButton.setTooltip(Tooltip.of(Text.translatable(tooltipKey)));
        }
        addDrawableChild(layerButton);
    }

    private void addWaypointWidgets() {
        int left = layout.drawerLeft() + MapUiTheme.SPACE_6;
        int widthAvailable = layout.drawerWidth() - MapUiTheme.SPACE_12;
        DrawerControlsLayout controls = DrawerControlsLayout.calculate(layout);
        int actionY = controls.actionY();
        int smallWidth = Math.max(38, (widthAvailable - MapUiTheme.SPACE_8) / 3);

        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.add"), ignored ->
                        openWaypointEditor(null, view.playerX(), view.playerY(), view.playerZ()))
                .dimensions(left, actionY, smallWidth, MapUiTheme.CONTROL_HEIGHT)
                .build());
        ButtonWidget edit = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.edit"), ignored -> editSelectedWaypoint())
                .dimensions(left + smallWidth + MapUiTheme.SPACE_4, actionY, smallWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        edit.active = selectedWaypoints.size() == 1;
        addDrawableChild(edit);
        ButtonWidget hide = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.toggle_visibility"), ignored -> toggleSelectedVisibility())
                .dimensions(left + (smallWidth + MapUiTheme.SPACE_4) * 2, actionY, smallWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        hide.active = !selectedWaypoints.isEmpty();
        addDrawableChild(hide);

        if (!controls.shortHeight()) {
            int secondaryWidth = Math.max(46, (widthAvailable - MapUiTheme.SPACE_8) / 3);
            addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.select_all"), ignored -> selectAllWaypoints())
                    .dimensions(left, controls.secondaryY(), secondaryWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build());
            ButtonWidget delete = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.delete"), ignored -> openDeleteConfirmation())
                    .dimensions(left + secondaryWidth + MapUiTheme.SPACE_4, controls.secondaryY(), secondaryWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build();
            delete.active = !selectedWaypoints.isEmpty();
            addDrawableChild(delete);
            ButtonWidget undo = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.undo"), ignored -> undoWaypointDelete())
                    .dimensions(left + (secondaryWidth + MapUiTheme.SPACE_4) * 2, controls.secondaryY(), secondaryWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build();
            undo.active = view.canUndoWaypointDelete();
            addDrawableChild(undo);
        }

        waypointSearchField = new TextFieldWidget(
                textRenderer,
                left,
                controls.searchY(),
                widthAvailable,
                MapUiTheme.CONTROL_HEIGHT,
                Text.translatable("screen.minecraft_map.waypoint.search")
        );
        waypointSearchField.setMaxLength(64);
        waypointSearchField.setPlaceholder(Text.translatable("screen.minecraft_map.waypoint.search.placeholder"));
        waypointSearchField.setText(waypointSearch);
        waypointSearchField.setChangedListener(value -> {
            waypointSearch = value;
            waypointScroll = 0;
            waypointSearchDirty = true;
        });
        addDrawableChild(waypointSearchField);

        if (!controls.shortHeight()) {
            int filterWidth = Math.max(42, (widthAvailable - MapUiTheme.SPACE_8) / 3);
            addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.waypoint.sort", Text.translatable(waypointSort.translationKey)),
                            ignored -> {
                                waypointSort = waypointSort.next();
                                waypointScroll = 0;
                                rebuildWidgets();
                            })
                    .dimensions(left, controls.filterY(), filterWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build());
            addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.waypoint.dimension_filter", dimensionFilterText()),
                            ignored -> {
                                waypointDimensionFilter = nextDimensionFilter();
                                waypointScroll = 0;
                                rebuildWidgets();
                            })
                    .dimensions(left + filterWidth + MapUiTheme.SPACE_4, controls.filterY(), filterWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build());
            addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.waypoint.visibility_filter",
                                    Text.translatable(waypointVisibilityFilter.translationKey)),
                            ignored -> {
                                waypointVisibilityFilter = waypointVisibilityFilter.next();
                                waypointScroll = 0;
                                rebuildWidgets();
                            })
                    .dimensions(left + (filterWidth + MapUiTheme.SPACE_4) * 2,
                            controls.filterY(), filterWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build());
        }

        List<MapUiModel.WaypointView> waypoints = drawerWaypoints();
        int maximumScroll = Math.max(0, waypoints.size() - visibleWaypointRows());
        waypointScroll = clamp(waypointScroll, 0, maximumScroll);
        int end = Math.min(waypoints.size(), waypointScroll + visibleWaypointRows());
        int rowY = layout.drawerListTop();
        for (int index = waypointScroll; index < end; index++) {
            MapUiModel.WaypointView waypoint = waypoints.get(index);
            boolean selected = selectedWaypoints.contains(waypoint.id());
            String key = waypoint.deathPoint()
                    ? "screen.minecraft_map.waypoint.row.death"
                    : selected
                    ? "screen.minecraft_map.waypoint.row.selected"
                    : "screen.minecraft_map.waypoint.row";
            ButtonWidget row = ButtonWidget.builder(Text.translatable(key, waypoint.name()), ignored -> waypointRowPressed(waypoint))
                    .dimensions(left, rowY, widthAvailable, WAYPOINT_ROW_HEIGHT - 2)
                    .build();
            Text coordinates = view.privacyMode()
                    ? Text.translatable("screen.minecraft_map.privacy.coordinates_hidden")
                    : MapUiTexts.coordinates(waypoint.x(), waypoint.y(), waypoint.z());
            Text group = Text.translatable(
                    "screen.minecraft_map.coordinates.details.group",
                    MapUiTexts.dynamic(waypointGroupName(waypoint.groupId()))
            );
            row.setTooltip(Tooltip.of(Text.empty().append(group).append("\n").append(coordinates)));
            addDrawableChild(row);
            rowY += WAYPOINT_ROW_HEIGHT;
        }

        Optional<MapUiModel.WaypointView> selected = selectedWaypoint();
        if (selected.isPresent()) {
            MapUiModel.WaypointView waypoint = selected.get();
            int bottomY = layout.drawerBottom() - MapUiTheme.CONTROL_HEIGHT - MapUiTheme.SPACE_6;
            int halfWidth = (widthAvailable - MapUiTheme.SPACE_4) / 2;
            ButtonWidget copy = ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.action.copy_coordinates"),
                            ignored -> copyWaypointCoordinates(waypoint))
                    .dimensions(left, bottomY, halfWidth, MapUiTheme.CONTROL_HEIGHT).build();
            copy.active = !view.privacyMode();
            if (view.privacyMode()) {
                copy.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.privacy.copy_disabled")));
            }
            addDrawableChild(copy);
            ButtonWidget teleport = ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.teleport"), ignored -> teleport(waypoint))
                    .dimensions(left + halfWidth + MapUiTheme.SPACE_4, bottomY, halfWidth, MapUiTheme.CONTROL_HEIGHT)
                    .build();
            teleport.active = waypoint.teleportEnabled();
            waypoint.teleportDisabledReasonKey().ifPresent(key -> teleport.setTooltip(Tooltip.of(Text.translatable(key))));
            addDrawableChild(teleport);
        }
    }

    private void addOverlayWidgets() {
        switch (overlay) {
            case NONE -> {
            }
            case EDITOR -> addEditorWidgets();
            case COLOR_PICKER -> addColorPickerWidgets();
            case GROUP_PICKER -> addGroupPickerWidgets();
            case GROUP_CREATE -> addGroupCreateWidgets();
            case COLOR_CUSTOM -> addCustomColorWidgets();
            case DELETE_CONFIRM -> addDeleteConfirmationWidgets();
            case CONTEXT_MENU -> addContextMenuWidgets();
            case LAYER_MENU -> addLayerMenuWidgets();
        }
    }

    private void focusOverlay(Element element, OverlayFocusTarget target) {
        if (element != null && overlay.initialFocusTarget() == target) {
            setInitialFocus(element);
        }
    }

    private void addEditorWidgets() {
        if (editor == null) {
            return;
        }
        ModalRect modal = ModalRect.editor(width, height);
        EditorLayout editorLayout = EditorLayout.calculate(modal);
        int fieldX = editorLayout.contentLeft();
        int fieldWidth = editorLayout.contentWidth();
        boolean editable = interactive();

        editor.nameField = new TextFieldWidget(textRenderer, fieldX, editorLayout.nameY(), fieldWidth, 20,
                Text.translatable("screen.minecraft_map.waypoint.field.name"));
        editor.nameField.setMaxLength(64);
        editor.nameField.setPlaceholder(Text.translatable("screen.minecraft_map.waypoint.placeholder.name"));
        editor.nameField.setText(editor.name);
        editor.nameField.setChangedListener(value -> editor.name = value);
        editor.nameField.active = editable;
        addDrawableChild(editor.nameField);

        int coordinateFieldWidth = editorLayout.coordinateFieldWidth();
        editor.xField = coordinateField(editorLayout.coordinateFieldX(0), editorLayout.coordinatesY(),
                coordinateFieldWidth,
                "screen.minecraft_map.waypoint.field.x", editor.x, value -> editor.x = value);
        editor.yField = coordinateField(editorLayout.coordinateFieldX(1), editorLayout.coordinatesY(),
                coordinateFieldWidth,
                "screen.minecraft_map.waypoint.field.y", editor.y, value -> editor.y = value);
        editor.zField = coordinateField(editorLayout.coordinateFieldX(2), editorLayout.coordinatesY(),
                coordinateFieldWidth,
                "screen.minecraft_map.waypoint.field.z", editor.z, value -> editor.z = value);
        ButtonWidget paste = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.paste_xyz"),
                        ignored -> pasteCoordinates())
                .dimensions(editorLayout.pasteX(), editorLayout.coordinatesY(), editorLayout.pasteWidth(),
                        MapUiTheme.CONTROL_HEIGHT)
                .build();
        paste.active = editable && !view.privacyMode();
        if (!paste.active) {
            paste.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.privacy.manual_disabled")));
        }
        addDrawableChild(paste);

        int primaryWidth = (fieldWidth - MapUiTheme.SPACE_4) / 2;
        ColorSwatchButton color = new ColorSwatchButton(
                fieldX,
                editorLayout.primaryOptionsY(),
                primaryWidth,
                MapUiTheme.CONTROL_HEIGHT,
                editorColorText(),
                editor.colorArgb,
                true,
                this::openColorPicker
        );
        color.active = editable;
        color.setTooltip(Tooltip.of(editorColorText()));
        addDrawableChild(color);
        ButtonWidget group = ButtonWidget.builder(editorGroupText(), ignored -> openGroupPicker())
                .dimensions(fieldX + primaryWidth + MapUiTheme.SPACE_4,
                        editorLayout.primaryOptionsY(), primaryWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        group.active = editable;
        group.setTooltip(Tooltip.of(editorGroupText()));
        addDrawableChild(group);

        int secondaryWidth = (fieldWidth - MapUiTheme.SPACE_8) / 3;
        ButtonWidget icon = ButtonWidget.builder(editorIconText(), ignored -> cycleEditorIcon())
                .dimensions(fieldX, editorLayout.secondaryOptionsY(), secondaryWidth,
                        MapUiTheme.CONTROL_HEIGHT).build();
        icon.active = editable;
        addDrawableChild(icon);
        ButtonWidget visible = ButtonWidget.builder(
                        Text.translatable(editor.visible
                                ? "screen.minecraft_map.coordinates.editor.visible.on"
                                : "screen.minecraft_map.coordinates.editor.visible.off"),
                        ignored -> {
                            editor.visible = !editor.visible;
                            rebuildWidgets();
                        })
                .dimensions(fieldX + secondaryWidth + MapUiTheme.SPACE_4,
                        editorLayout.secondaryOptionsY(), secondaryWidth, MapUiTheme.CONTROL_HEIGHT).build();
        visible.active = editable;
        addDrawableChild(visible);
        ButtonWidget favorite = ButtonWidget.builder(
                        Text.translatable(editor.favorite
                                ? "screen.minecraft_map.coordinates.editor.favorite.on"
                                : "screen.minecraft_map.coordinates.editor.favorite.off"),
                        ignored -> {
                            editor.favorite = !editor.favorite;
                            rebuildWidgets();
                        })
                .dimensions(fieldX + (secondaryWidth + MapUiTheme.SPACE_4) * 2,
                        editorLayout.secondaryOptionsY(), secondaryWidth, MapUiTheme.CONTROL_HEIGHT).build();
        favorite.active = editable;
        addDrawableChild(favorite);

        int buttonWidth = (fieldWidth - 4) / 2;
        ButtonWidget save = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.save"), ignored -> saveWaypointEditor())
                .dimensions(fieldX, editorLayout.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        save.active = editable;
        addDrawableChild(save);
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"), ignored -> closeOverlay())
                .dimensions(fieldX + buttonWidth + 4, editorLayout.footerY(), buttonWidth,
                        MapUiTheme.CONTROL_HEIGHT).build());
        restoreEditorFocus();
    }

    private void addColorPickerWidgets() {
        if (editor == null) {
            return;
        }
        PickerLayout picker = PickerLayout.color(width, height);
        List<ColorChoice> choices = editorColorChoices();
        int pageCount = pageCount(choices.size(), picker.pageSize());
        optionPickerPage = clamp(optionPickerPage, 0, pageCount - 1);
        int start = optionPickerPage * picker.pageSize();
        int end = Math.min(choices.size(), start + picker.pageSize());
        ColorSwatchButton firstChoice = null;
        for (int index = start; index < end; index++) {
            ColorChoice choice = choices.get(index);
            int local = index - start;
            int column = local % picker.columns();
            int row = local / picker.columns();
            int x = picker.contentLeft() + column * (picker.cellWidth() + MapUiTheme.SPACE_4);
            int y = picker.contentTop() + row * picker.rowStride();
            ColorSwatchButton button = new ColorSwatchButton(
                    x,
                    y,
                    picker.cellWidth(),
                    MapUiTheme.CONTROL_HEIGHT,
                    choice.label(),
                    choice.colorArgb(),
                    choice.colorArgb() == editor.colorArgb,
                    () -> selectEditorColor(choice.colorArgb())
            );
            addDrawableChild(button);
            if (firstChoice == null) {
                firstChoice = button;
            }
        }
        addColorPickerNavigation(picker, pageCount);
        focusOverlay(firstChoice, OverlayFocusTarget.FIRST_OPTION);
    }

    private void addGroupPickerWidgets() {
        if (editor == null) {
            return;
        }
        PickerLayout picker = PickerLayout.group(width, height);
        groupPickerSearchField = new TextFieldWidget(
                textRenderer,
                picker.contentLeft(),
                picker.searchY(),
                picker.contentWidth(),
                MapUiTheme.CONTROL_HEIGHT,
                Text.translatable("screen.minecraft_map.coordinates.editor.picker.search")
        );
        groupPickerSearchField.setMaxLength(64);
        groupPickerSearchField.setPlaceholder(Text.translatable(
                "screen.minecraft_map.coordinates.editor.picker.search"));
        groupPickerSearchField.setText(groupPickerSearch);
        groupPickerSearchField.setChangedListener(value -> {
            groupPickerSearch = value;
            optionPickerPage = 0;
            groupPickerSearchDirty = true;
        });
        addDrawableChild(groupPickerSearchField);

        List<GroupChoice> choices = filteredEditorGroupChoices();
        int pageCount = pageCount(choices.size(), picker.pageSize());
        optionPickerPage = clamp(optionPickerPage, 0, pageCount - 1);
        int start = optionPickerPage * picker.pageSize();
        int end = Math.min(choices.size(), start + picker.pageSize());
        for (int index = start; index < end; index++) {
            GroupChoice option = choices.get(index);
            int local = index - start;
            int column = local % picker.columns();
            int row = local / picker.columns();
            int x = picker.contentLeft() + column * (picker.cellWidth() + MapUiTheme.SPACE_4);
            int y = picker.contentTop() + row * picker.rowStride();
            Text label = option.label();
            if (option.id().equals(editor.groupId)) {
                label = Text.translatable("screen.minecraft_map.waypoint.row.selected", label);
            }
            ButtonWidget button = ButtonWidget.builder(label, ignored -> selectEditorGroup(option.id()))
                    .dimensions(x, y, picker.cellWidth(), MapUiTheme.CONTROL_HEIGHT)
                    .build();
            button.setTooltip(Tooltip.of(option.label()));
            addDrawableChild(button);
        }
        addPickerNavigation(picker, pageCount, this::backToEditor, true);
        focusOverlay(groupPickerSearchField, OverlayFocusTarget.GROUP_SEARCH);
        groupPickerSearchField.setCursorToEnd(false);
    }

    private void addGroupCreateWidgets() {
        if (editor == null) {
            return;
        }
        ModalRect modal = ModalRect.confirm(width, height);
        int left = modal.left() + MapUiTheme.SPACE_12;
        int contentWidth = modal.width() - MapUiTheme.SPACE_12 * 2;
        newGroupField = new TextFieldWidget(
                textRenderer,
                left,
                modal.top() + 40,
                contentWidth,
                MapUiTheme.CONTROL_HEIGHT,
                Text.translatable("screen.minecraft_map.coordinates.group_rename.field")
        );
        newGroupField.setMaxLength(CoordinateParser.MAX_INPUT_LENGTH);
        newGroupField.setPlaceholder(Text.translatable("screen.minecraft_map.coordinates.group_rename.field"));
        newGroupField.setText(editor.pendingGroupName);
        newGroupField.setChangedListener(value -> editor.pendingGroupName = value);
        addDrawableChild(newGroupField);
        int buttonWidth = (contentWidth - MapUiTheme.SPACE_4) / 2;
        int buttonY = modal.bottom() - MapUiTheme.CONTROL_HEIGHT - MapUiTheme.SPACE_8;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.action.add_custom"),
                        ignored -> confirmNewGroup())
                .dimensions(left, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> backToGroupPicker())
                .dimensions(left + buttonWidth + MapUiTheme.SPACE_4, buttonY,
                        buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        focusOverlay(newGroupField, OverlayFocusTarget.NEW_GROUP);
        newGroupField.setCursorToEnd(false);
    }

    private void addCustomColorWidgets() {
        if (editor == null) {
            return;
        }
        PickerLayout picker = PickerLayout.color(width, height);
        SettingSliderWidget firstSlider = addColorChannelSlider(
                picker.contentLeft(), picker.contentTop(), picker.contentWidth(),
                "screen.minecraft_map.coordinates.editor.color.red", customRed,
                value -> customRed = value);
        addColorChannelSlider(picker.contentLeft(), picker.contentTop() + 24, picker.contentWidth(),
                "screen.minecraft_map.coordinates.editor.color.green", customGreen,
                value -> customGreen = value);
        addColorChannelSlider(picker.contentLeft(), picker.contentTop() + 48, picker.contentWidth(),
                "screen.minecraft_map.coordinates.editor.color.blue", customBlue,
                value -> customBlue = value);
        int buttonWidth = (picker.contentWidth() - MapUiTheme.SPACE_4) / 2;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.apply"), ignored -> {
                    overlay = Overlay.EDITOR;
                    optionPickerPage = 0;
                    rebuildWidgets();
                })
                .dimensions(picker.contentLeft(), picker.footerY(), buttonWidth,
                        MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"), ignored ->
                        cancelCustomColor())
                .dimensions(picker.contentLeft() + buttonWidth + MapUiTheme.SPACE_4,
                        picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        focusOverlay(firstSlider, OverlayFocusTarget.FIRST_SLIDER);
    }

    private SettingSliderWidget addColorChannelSlider(
            int x,
            int y,
            int width,
            String key,
            int initialValue,
            java.util.function.IntConsumer update
    ) {
        SettingSliderWidget slider = new SettingSliderWidget(
                x,
                y,
                width,
                MapUiTheme.CONTROL_HEIGHT,
                initialValue,
                0.0D,
                255.0D,
                1.0D,
                value -> Text.translatable(key, Math.round(value)),
                value -> {
                    update.accept((int) Math.round(value));
                    editor.colorArgb = composeColor(customRed, customGreen, customBlue);
                },
                () -> { }
        );
        addDrawableChild(slider);
        return slider;
    }

    private TextFieldWidget coordinateField(
            int x,
            int y,
            int width,
            String narrationKey,
            String value,
            java.util.function.Consumer<String> listener
    ) {
        TextFieldWidget field = new TextFieldWidget(textRenderer, x, y, width, 20, Text.translatable(narrationKey));
        field.setMaxLength(24);
        if (view.privacyMode()) {
            field.setText(I18n.translate("screen.minecraft_map.privacy.masked_coordinate"));
            field.active = false;
        } else {
            field.setText(value);
            field.setPlaceholder(Text.translatable(narrationKey));
            field.setChangedListener(listener);
            field.active = interactive();
        }
        addDrawableChild(field);
        return field;
    }

    private void addDeleteConfirmationWidgets() {
        ModalRect modal = ModalRect.confirm(width, height);
        int buttonY = modal.bottom() - 30;
        int buttonWidth = (modal.width() - 40) / 2;
        ButtonWidget confirm = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.delete_confirm"),
                        ignored -> confirmWaypointDelete())
                .dimensions(modal.left() + 18, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        addDrawableChild(confirm);
        ButtonWidget cancel = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.cancel"), ignored -> closeOverlay())
                .dimensions(modal.left() + 22 + buttonWidth, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        addDrawableChild(cancel);
        focusOverlay(cancel, OverlayFocusTarget.CANCEL);
    }

    private void addContextMenuWidgets() {
        if (contextMenu == null) {
            return;
        }
        int x = contextMenu.screenX;
        int y = contextMenu.screenY;
        int menuWidth = 144;
        x = clamp(x, 8, Math.max(8, width - menuWidth - 8));
        y = clamp(y, MapUiTheme.HEADER_HEIGHT + 4, Math.max(MapUiTheme.HEADER_HEIGHT + 4, height - 76));
        final int menuX = x;
        final int menuY = y;
        ButtonWidget create = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.context.create_waypoint"), ignored ->
                        openWaypointEditor(null, contextMenu.worldX, view.playerY(), contextMenu.worldZ))
                .dimensions(menuX, menuY, menuWidth, MapUiTheme.CONTROL_HEIGHT).build();
        addDrawableChild(create);
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.context.center_here"), ignored -> {
                    viewport = viewport.withCenter(contextMenu.worldX, contextMenu.worldZ);
                    closeOverlay();
                    viewportChanged();
                })
                .dimensions(menuX, menuY + 22, menuWidth, MapUiTheme.CONTROL_HEIGHT).build());
        ButtonWidget copy = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.context.copy_coordinates"),
                        ignored -> copyContextCoordinates())
                .dimensions(menuX, menuY + 44, menuWidth, MapUiTheme.CONTROL_HEIGHT).build();
        copy.active = !view.privacyMode();
        if (view.privacyMode()) {
            copy.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.privacy.copy_disabled")));
        }
        addDrawableChild(copy);
        focusOverlay(create, OverlayFocusTarget.FIRST_ACTION);
    }

    private void addLayerMenuWidgets() {
        int menuWidth = Math.min(180, width - 24);
        int x = clamp(layout.mapRight() - menuWidth - 6, 12, Math.max(12, width - menuWidth - 12));
        int y = layout.mapTop() + 4;
        ButtonWidget firstEnabled = null;
        for (MapUiModel.LayerOption option : view.layers()) {
            if (y + MapUiTheme.CONTROL_HEIGHT > height - 12) {
                break;
            }
            ButtonWidget button = ButtonWidget.builder(layerOptionText(option), ignored -> selectLayer(option))
                    .dimensions(x, y, menuWidth, MapUiTheme.CONTROL_HEIGHT).build();
            button.active = option.enabled() && !option.selected();
            option.disabledReasonKey().ifPresent(key -> button.setTooltip(Tooltip.of(Text.translatable(key))));
            addDrawableChild(button);
            if (firstEnabled == null && button.active) {
                firstEnabled = button;
            }
            y += MapUiTheme.CONTROL_HEIGHT + 2;
        }
        focusOverlay(firstEnabled, OverlayFocusTarget.FIRST_OPTION);
    }

    private void renderHeader(DrawContext context) {
        if (layout.compact() && width < 380) {
            return;
        }
        int titleX = layout.compact() ? 82 : 108;
        context.drawText(textRenderer, title, titleX, 16, MapUiTheme.TEXT_PRIMARY, true);
        if (!layout.compact()) {
            context.drawText(
                    textRenderer,
                    Text.translatable(
                            "screen.minecraft_map.world_map.scale",
                            String.format(Locale.ROOT, "%.2f", viewport.blocksPerPixel())
                    ),
                    titleX,
                    27,
                    MapUiTheme.TEXT_MUTED,
                    false
            );
        }
    }

    private void renderMap(DrawContext context) {
        MapUiTheme.inset(context, layout.mapLeft(), layout.mapTop(), layout.mapRight(), layout.mapBottom());
        context.enableScissor(layout.mapLeft() + 1, layout.mapTop() + 1, layout.mapRight() - 1, layout.mapBottom() - 1);
        if (canvas != null) {
            rebuildCanvasIfNeeded();
            CanvasProjection projection = canvasProjection();
            context.getMatrices().push();
            context.getMatrices().translate(projection.left(), projection.top(), 0.0D);
            context.getMatrices().scale((float) projection.scale(), (float) projection.scale(), 1.0F);
            canvas.draw(context, 0, 0, canvas.textureWidth(), canvas.textureHeight(), 255);
            context.getMatrices().pop();
        }
        renderRadar(context);
        renderWaypointMarkers(context);
        renderPlayerMarker(context);
        context.disableScissor();
        renderHoverDetails(context);
    }

    private void rebuildCanvasIfNeeded() {
        if (!canvasDirty || canvas == null) {
            return;
        }
        constrainViewportToCanvas();
        double canvasBlocksPerPixel = viewport.blocksPerPixel() * canvasProjection().scale();
        try {
            canvas.rebuild(
                    controller.tileProvider(),
                    view.profileId(),
                    view.dimensionId(),
                    view.layer(),
                    viewport.centerX(),
                    viewport.centerZ(),
                    Math.min(MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL, canvasBlocksPerPixel),
                    false
            );
            canvasDirty = false;
        } catch (RuntimeException exception) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.map_render"));
            canvasDirty = false;
        }
    }

    private void renderRadar(DrawContext context) {
        for (RadarPoint point : view.radarPoints()) {
            if (point.category() == com.zoyluo.minecraftmap.radar.RadarCategory.SELF) {
                continue;
            }
            int x = mapPixelX(point.x());
            int y = mapPixelY(point.z());
            int color = point.category().argb();
            context.fill(x - 2, y - 2, x + 3, y + 3, 0xFF11151B);
            context.fill(x - 1, y - 1, x + 2, y + 2, color);
        }
    }

    private void renderWaypointMarkers(DrawContext context) {
        int rendered = 0;
        for (MapUiModel.WaypointView waypoint : visibleMapWaypoints()) {
            int x = mapPixelX(waypoint.x());
            int y = mapPixelY(waypoint.z());
            if (rendered++ >= MAX_MARKERS_PER_FRAME) {
                break;
            }
            int color = waypoint.colorArgb() | 0xFF000000;
            WaypointMarkerRenderer.draw(
                    context,
                    x,
                    y,
                    waypoint.iconId(),
                    color,
                    waypoint.deathPoint()
            );
            if (selectedWaypoints.contains(waypoint.id())) {
                context.drawBorder(x - 5, y - 5, 11, 11, MapUiTheme.TEXT_PRIMARY);
            }
        }
    }

    private void renderPlayerMarker(DrawContext context) {
        if (!view.playerInViewedDimension()) {
            return;
        }
        PlayerMarkerRenderer.draw(
                context,
                mapPixelX(view.playerX()),
                mapPixelY(view.playerZ()),
                MapRenderMath.northFixedArrowRotationDegrees(view.playerYaw())
        );
    }

    private void renderHoverDetails(DrawContext context) {
        if (overlay != Overlay.NONE) {
            return;
        }
        double mouseX = client == null ? -1 : client.mouse.getX() * width / client.getWindow().getWidth();
        double mouseY = client == null ? -1 : client.mouse.getY() * height / client.getWindow().getHeight();
        if (zoomControl != null && zoomControl.isMouseOver(mouseX, mouseY)) {
            return;
        }
        if (!layout.mapContains(mouseX, mouseY)) {
            return;
        }
        double[] world = worldAt(mouseX, mouseY);
        int blockX = floorToInt(world[0]);
        int blockZ = floorToInt(world[1]);
        if (hoverCache == null || !hoverCache.matches(view.dimensionId(), view.layer(), blockX, blockZ)) {
            MapUiModel.TerrainDetails details;
            try {
                details = controller.terrainAt(view.dimensionId(), view.layer(), blockX, blockZ);
            } catch (RuntimeException exception) {
                details = new MapUiModel.TerrainDetails(
                        MapUiModel.Status.ERROR,
                        blockX,
                        blockZ,
                        0,
                        "minecraft:unknown",
                        "minecraft:air",
                        Optional.of(MapUiModel.Message.of("screen.minecraft_map.error.terrain_query"))
                );
            }
            hoverCache = new HoverCache(view.dimensionId(), view.layer(), blockX, blockZ, details);
        }

        MapUiModel.TerrainDetails details = hoverCache.details();
        int panelWidth = Math.min(260, Math.max(180, layout.mapWidth() - 16));
        int panelHeight = details.status() == MapUiModel.Status.READY ? 48 : 28;
        int left = clamp((int) mouseX + 12, layout.mapLeft() + 6, layout.mapRight() - panelWidth - 6);
        int top = clamp((int) mouseY + 12, layout.mapTop() + 6, layout.mapBottom() - panelHeight - 6);
        MapUiTheme.panel(context, left, top, left + panelWidth, top + panelHeight);
        context.drawText(textRenderer,
                view.privacyMode()
                        ? Text.translatable("screen.minecraft_map.privacy.coordinates_hidden")
                        : Text.translatable("screen.minecraft_map.terrain.coordinates", details.blockX(), details.blockZ()),
                left + 7, top + 6, MapUiTheme.TEXT_PRIMARY, false);
        if (details.status() == MapUiModel.Status.READY) {
            context.drawText(textRenderer,
                    view.privacyMode()
                            ? Text.translatable("screen.minecraft_map.terrain.details_private", details.biomeId(), details.blockId())
                            : Text.translatable("screen.minecraft_map.terrain.details", details.height(), details.biomeId(), details.blockId()),
                    left + 7, top + 18, MapUiTheme.TEXT_SECONDARY, false);
            context.drawText(textRenderer,
                    Text.translatable("screen.minecraft_map.world_map.zoom_hint"),
                    left + 7, top + 32, MapUiTheme.TEXT_MUTED, false);
        } else {
            Text status = details.message().map(MapUiTexts::message).orElseGet(() -> MapUiTexts.status(details.status()));
            context.drawText(textRenderer, status, left + 7, top + 18, MapUiTheme.statusColor(details.status()), false);
        }
    }

    private void renderWaypointDrawer(DrawContext context) {
        List<MapUiModel.WaypointView> waypoints = drawerWaypoints();
        if (layout.compact()) {
            context.fill(0, MapUiTheme.HEADER_HEIGHT, width, height, 0x66000000);
        }
        MapUiTheme.panel(context, layout.drawerLeft(), layout.drawerTop(), layout.drawerRight(), layout.drawerBottom());
        context.drawText(textRenderer,
                Text.translatable("screen.minecraft_map.waypoints.title", waypoints.size()),
                layout.drawerLeft() + MapUiTheme.SPACE_8,
                layout.drawerTop() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true);
        if (waypoints.isEmpty()) {
            context.drawTextWrapped(
                    textRenderer,
                    Text.translatable(waypointSearch.isBlank()
                            ? "screen.minecraft_map.waypoints.empty"
                            : "screen.minecraft_map.waypoints.search_empty"),
                    layout.drawerLeft() + MapUiTheme.SPACE_12,
                    layout.drawerListTop() + MapUiTheme.SPACE_8,
                    layout.drawerWidth() - MapUiTheme.SPACE_16 * 2,
                    MapUiTheme.TEXT_SECONDARY
            );
        } else if (!DrawerControlsLayout.calculate(layout).shortHeight()) {
            int end = Math.min(waypoints.size(), waypointScroll + visibleWaypointRows());
            context.drawText(textRenderer,
                    Text.translatable("screen.minecraft_map.waypoints.range", waypointScroll + 1, end, waypoints.size()),
                    layout.drawerLeft() + MapUiTheme.SPACE_8,
                    layout.drawerListTop() - 11,
                    MapUiTheme.TEXT_MUTED,
                    false);
        }
    }

    private void renderStatus(DrawContext context) {
        if (overlay == Overlay.EDITOR || overlay == Overlay.GROUP_CREATE) {
            return;
        }
        MapUiModel.Status status = activeWaypointOperationId != 0L
                ? MapUiModel.Status.LOADING
                : localResult != null ? localResult.status() : view.status();
        Optional<MapUiModel.Message> message = activeWaypointOperationId != 0L
                ? Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.waypoint_saving"))
                : localResult != null
                ? localResult.message()
                : view.statusMessage();
        if (status == MapUiModel.Status.READY && message.isEmpty()) {
            return;
        }
        Text text = message.map(MapUiTexts::message).orElseGet(() -> MapUiTexts.status(status));
        int textWidth = Math.min(width - 32, textRenderer.getWidth(text) + 20);
        int left = (width - textWidth) / 2;
        int top = statusToastTop(height, layout, drawerOpen && selectedWaypoint().isPresent());
        context.fill(left, top, left + textWidth, top + 18, 0xEE11161D);
        context.fill(left, top, left + 3, top + 18, MapUiTheme.statusColor(status));
        context.drawText(textRenderer, text, left + 9, top + 5, MapUiTheme.TEXT_PRIMARY, false);
    }

    static int statusToastTop(int screenHeight, Layout layout, boolean drawerFooterVisible) {
        int defaultTop = Math.max(MapUiTheme.HEADER_HEIGHT + MapUiTheme.SPACE_4, screenHeight - 24);
        if (!drawerFooterVisible) {
            return defaultTop;
        }
        int footerTop = layout.drawerBottom() - MapUiTheme.CONTROL_HEIGHT - MapUiTheme.SPACE_6;
        return Math.max(MapUiTheme.HEADER_HEIGHT + MapUiTheme.SPACE_4,
                Math.min(defaultTop, footerTop - 18 - MapUiTheme.SPACE_4));
    }

    private void renderOverlayBackdrop(DrawContext context) {
        if (overlay == Overlay.NONE) {
            return;
        }
        context.fill(0, 0, width, height, 0x99000000);
        switch (overlay) {
            case EDITOR -> renderEditorBackdrop(context);
            case COLOR_PICKER -> renderPickerBackdrop(
                    context,
                    PickerLayout.color(width, height),
                    Text.translatable("screen.minecraft_map.coordinates.picker.color")
            );
            case GROUP_PICKER -> renderPickerBackdrop(
                    context,
                    PickerLayout.group(width, height),
                    Text.translatable("screen.minecraft_map.coordinates.picker.move_group")
            );
            case GROUP_CREATE -> renderGroupCreateBackdrop(context);
            case COLOR_CUSTOM -> renderCustomColorBackdrop(context);
            case DELETE_CONFIRM -> renderDeleteConfirmationBackdrop(context);
            case CONTEXT_MENU -> renderContextMenuBackdrop(context);
            case LAYER_MENU -> renderLayerMenuBackdrop(context);
            case NONE -> {
            }
        }
    }

    private void renderEditorBackdrop(DrawContext context) {
        ModalRect modal = ModalRect.editor(width, height);
        EditorLayout editorLayout = EditorLayout.calculate(modal);
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        context.drawText(textRenderer,
                Text.translatable(editor != null && editor.id.isPresent()
                        ? "screen.minecraft_map.waypoint.editor.edit_title"
                        : "screen.minecraft_map.waypoint.editor.create_title"),
                modal.left() + MapUiTheme.SPACE_12,
                modal.top() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true);
        renderCoordinateAxis(context, editorLayout, 0, "screen.minecraft_map.waypoint.field.x");
        renderCoordinateAxis(context, editorLayout, 1, "screen.minecraft_map.waypoint.field.y");
        renderCoordinateAxis(context, editorLayout, 2, "screen.minecraft_map.waypoint.field.z");
        renderModalResult(context, editorLayout.contentLeft(), editorLayout.footerY() - 12,
                editorLayout.contentWidth());
    }

    private void renderCoordinateAxis(DrawContext context, EditorLayout editorLayout, int index, String key) {
        context.drawText(
                textRenderer,
                Text.translatable(key),
                editorLayout.coordinateCellX(index) + 1,
                editorLayout.coordinatesY() + (MapUiTheme.CONTROL_HEIGHT - textRenderer.fontHeight) / 2,
                MapUiTheme.TEXT_SECONDARY,
                false
        );
    }

    private void renderPickerBackdrop(DrawContext context, PickerLayout picker, Text title) {
        ModalRect modal = picker.modal();
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        context.drawText(textRenderer, title, modal.left() + MapUiTheme.SPACE_12,
                modal.top() + MapUiTheme.SPACE_8, MapUiTheme.TEXT_PRIMARY, true);
        if (overlay == Overlay.GROUP_PICKER && filteredEditorGroupChoices().isEmpty()) {
            context.drawCenteredTextWithShadow(
                    textRenderer,
                    Text.translatable("screen.minecraft_map.coordinates.editor.picker.empty"),
                    (modal.left() + modal.right()) / 2,
                    picker.contentTop() + MapUiTheme.SPACE_8,
                    MapUiTheme.TEXT_MUTED
            );
        }
    }

    private void renderGroupCreateBackdrop(DrawContext context) {
        ModalRect modal = ModalRect.confirm(width, height);
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        context.drawText(textRenderer,
                Text.translatable("screen.minecraft_map.waypoint.option.group.custom"),
                modal.left() + MapUiTheme.SPACE_12,
                modal.top() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true);
        renderModalResult(context, modal.left() + MapUiTheme.SPACE_12, modal.bottom() - 40,
                modal.width() - MapUiTheme.SPACE_12 * 2);
    }

    private void renderCustomColorBackdrop(DrawContext context) {
        PickerLayout picker = PickerLayout.color(width, height);
        ModalRect modal = picker.modal();
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        context.drawText(textRenderer,
                Text.translatable("screen.minecraft_map.coordinates.editor.custom_color"),
                modal.left() + MapUiTheme.SPACE_12,
                modal.top() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true);
        ModalRect preview = customColorPreviewRect(picker);
        context.fill(preview.left() - 1, preview.top() - 1, preview.right() + 1, preview.bottom() + 1,
                MapUiTheme.BORDER_STRONG);
        context.fill(preview.left(), preview.top(), preview.right(), preview.bottom(), editor.colorArgb);
    }

    static ModalRect customColorPreviewRect(PickerLayout picker) {
        ModalRect modal = picker.modal();
        int right = modal.right() - MapUiTheme.SPACE_12;
        int top = modal.top() + MapUiTheme.SPACE_4;
        return new ModalRect(right - 36, top, right, top + 10);
    }

    private void renderModalResult(DrawContext context, int x, int y, int maximumWidth) {
        MapUiModel.Status status = activeWaypointOperationId != 0L
                ? MapUiModel.Status.LOADING
                : localResult != null ? localResult.status() : view.status();
        Optional<MapUiModel.Message> activeMessage = activeWaypointOperationId != 0L
                ? Optional.of(MapUiModel.Message.of("screen.minecraft_map.status.waypoint_saving"))
                : localResult != null
                ? localResult.message()
                : view.statusMessage();
        if (status == MapUiModel.Status.READY && activeMessage.isEmpty()) {
            return;
        }
        Text message = activeMessage.map(MapUiTexts::message).orElseGet(() -> MapUiTexts.status(status));
        String clipped = textRenderer.trimToWidth(message.getString(), Math.max(1, maximumWidth));
        context.drawText(textRenderer, clipped, x, y, MapUiTheme.statusColor(status), false);
    }

    private void renderDeleteConfirmationBackdrop(DrawContext context) {
        ModalRect modal = ModalRect.confirm(width, height);
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        boolean containsDeath = selectedWaypointViews().stream().anyMatch(MapUiModel.WaypointView::deathPoint);
        context.drawCenteredTextWithShadow(textRenderer,
                Text.translatable("screen.minecraft_map.waypoint.delete.title"),
                width / 2, modal.top() + 16, MapUiTheme.TEXT_PRIMARY);
        context.drawTextWrapped(textRenderer,
                Text.translatable(containsDeath
                                ? "screen.minecraft_map.waypoint.delete.confirm_with_death"
                                : "screen.minecraft_map.waypoint.delete.confirm",
                        selectedWaypoints.size()),
                modal.left() + 18, modal.top() + 38, modal.width() - 36, MapUiTheme.TEXT_SECONDARY);
    }

    private void renderContextMenuBackdrop(DrawContext context) {
        if (contextMenu == null) {
            return;
        }
        int menuWidth = 144;
        int x = clamp(contextMenu.screenX, 8, Math.max(8, width - menuWidth - 8));
        int y = clamp(contextMenu.screenY, MapUiTheme.HEADER_HEIGHT + 4,
                Math.max(MapUiTheme.HEADER_HEIGHT + 4, height - 76));
        MapUiTheme.modal(context, x - 2, y - 2, x + menuWidth + 2, y + 66);
    }

    private void renderLayerMenuBackdrop(DrawContext context) {
        int menuWidth = Math.min(180, width - 24);
        int x = clamp(layout.mapRight() - menuWidth - 6, 12, Math.max(12, width - menuWidth - 12));
        int visible = Math.min(view.layers().size(), Math.max(1, (height - layout.mapTop() - 16) / 22));
        MapUiTheme.modal(context, x - 2, layout.mapTop() + 2, x + menuWidth + 2,
                layout.mapTop() + 6 + visible * 22);
    }

    private void refreshView(boolean allowWidgetRefresh) {
        MapUiModel.WorldMapView next;
        try {
            next = Objects.requireNonNull(controller.worldMapView(), "worldMapView");
        } catch (RuntimeException exception) {
            next = fallbackView();
        }
        boolean recoveryRequired = controller.recoveryRequired();
        boolean wasInteractive = view != null
                && view.status() == MapUiModel.Status.READY
                && !lastRecoveryRequired;
        boolean nextInteractive = next.status() == MapUiModel.Status.READY && !recoveryRequired;
        boolean losingInteraction = view != null && wasInteractive && !nextInteractive;
        int structureHash = 31 * structureHash(next) + Boolean.hashCode(recoveryRequired);
        boolean waypointListChanged = view == null || !view.waypoints().equals(next.waypoints());
        boolean groupOptionsChanged = view == null || !view.groupOptions().equals(next.groupOptions());
        boolean contextChanged = view != null
                && (!view.dimensionId().equals(next.dimensionId()) || !view.layer().equals(next.layer()));
        if (losingInteraction && overlay != Overlay.NONE) {
            if (editor != null && overlay.editorFlow()) {
                overlay = Overlay.EDITOR;
            } else {
                overlay = Overlay.NONE;
                contextMenu = null;
            }
        }
        view = next;
        lastRecoveryRequired = recoveryRequired;
        if (groupOptionsChanged) {
            LinkedHashMap<String, String> groupNames = new LinkedHashMap<>();
            next.groupOptions().forEach(option -> groupNames.put(
                    option.id(),
                    option.displayName().orElseGet(() -> I18n.translate(option.labelKey()))
            ));
            waypointGroupNames = Map.copyOf(groupNames);
            drawerWaypointCache = List.of();
            drawerWaypointCacheKey = null;
        }
        if (waypointListChanged) {
            rebuildWaypointCaches(next.waypoints());
        }
        if (!viewportInitialized || contextChanged) {
            viewport = next.viewport();
            viewportInitialized = true;
            canvasDirty = true;
            hoverCache = null;
            constrainViewportToCanvas();
        }
        selectedWaypoints.removeIf(id -> !waypointById.containsKey(id));
        if (allowWidgetRefresh && (structureHash != lastStructureHash || waypointListChanged)) {
            lastStructureHash = structureHash;
            rebuildWidgets();
        } else {
            lastStructureHash = structureHash;
        }
    }

    private MapUiModel.WorldMapView fallbackView() {
        MapUiModel.Viewport fallbackViewport = viewport != null
                ? viewport
                : new MapUiModel.Viewport(0.0D, 0.0D, 1.0D);
        return new MapUiModel.WorldMapView(
                0L,
                MapUiModel.Status.ERROR,
                Optional.of(MapUiModel.Message.of("screen.minecraft_map.error.bridge")),
                "unavailable",
                "minecraft:overworld",
                MapLayer.surface(),
                fallbackViewport,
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
    }

    private int structureHash(MapUiModel.WorldMapView candidate) {
        return Objects.hash(
                candidate.status(),
                candidate.dimensionId(),
                candidate.layer(),
                candidate.dimensions(),
                candidate.layers(),
                candidate.groupOptions(),
                candidate.fairPlay(),
                candidate.privacyMode(),
                candidate.playerInViewedDimension(),
                candidate.canUndoWaypointDelete()
        );
    }

    private void ensureCanvas() {
        if (client == null || layout.mapWidth() < 16 || layout.mapHeight() < 16) {
            return;
        }
        int innerWidth = Math.max(1, layout.mapWidth() - 2);
        int innerHeight = Math.max(1, layout.mapHeight() - 2);
        double scale = Math.min(1.0D, (double) CANVAS_LIMIT / Math.max(innerWidth, innerHeight));
        int targetWidth = Math.max(16, (int) Math.round(innerWidth * scale));
        int targetHeight = Math.max(16, (int) Math.round(innerHeight * scale));
        if (canvas != null && canvas.textureWidth() == targetWidth && canvas.textureHeight() == targetHeight) {
            constrainViewportToCanvas();
            return;
        }
        closeCanvas();
        canvas = new MapTextureCanvas(client, targetWidth, targetHeight, "minecraft_map_world_map");
        canvasDirty = true;
        constrainViewportToCanvas();
    }

    private CanvasProjection canvasProjection() {
        int innerWidth = Math.max(1, layout.mapWidth() - 2);
        int innerHeight = Math.max(1, layout.mapHeight() - 2);
        double scale = MapRenderMath.uniformCoverScale(
                innerWidth,
                innerHeight,
                canvas.textureWidth(),
                canvas.textureHeight()
        );
        double renderedWidth = canvas.textureWidth() * scale;
        double renderedHeight = canvas.textureHeight() * scale;
        return new CanvasProjection(
                layout.mapCenterX() - renderedWidth * 0.5D,
                layout.mapCenterY() - renderedHeight * 0.5D,
                scale
        );
    }

    private double maximumViewportBlocksPerPixel() {
        double textureLimit = canvas == null
                ? MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL
                : MapRenderMath.maximumLogicalBlocksPerPixel(
                        canvasProjection().scale(),
                        MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL
                );
        double diameterLimit = MapRenderMath.maximumBlocksPerPixelForDiameter(
                layout.mapWidth(),
                layout.mapHeight(),
                MapRenderMath.MAX_WORLD_MAP_DIAMETER_BLOCKS
        );
        return Math.max(
                MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL,
                Math.min(MapUiModel.Viewport.MAX_BLOCKS_PER_PIXEL, Math.min(textureLimit, diameterLimit))
        );
    }

    private void constrainViewportToCanvas() {
        if (viewport == null || canvas == null) {
            return;
        }
        double maximum = Math.max(
                MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL,
                maximumViewportBlocksPerPixel()
        );
        if (viewport.blocksPerPixel() <= maximum) {
            return;
        }
        viewport = new MapUiModel.Viewport(viewport.centerX(), viewport.centerZ(), maximum);
        canvasDirty = true;
        hoverCache = null;
        if (zoomControl != null) {
            zoomControl.sync(viewport.blocksPerPixel(), maximum);
        }
    }

    private void closeCanvas() {
        if (canvas != null) {
            canvas.close();
            canvas = null;
        }
    }

    private void toggleDrawer() {
        drawerOpen = !drawerOpen;
        if (!drawerOpen) {
            controller.waypointPanelClosed();
            selectedWaypoints.clear();
        }
        layout = Layout.calculate(width, height, drawerOpen);
        ensureCanvas();
        rebuildWidgets();
        canvasDirty = true;
    }

    private void openSettings() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        if (client != null) {
            client.setScreen(new SettingsScreen(this, controller));
        }
    }

    private void recenterOnPlayer() {
        if (!view.playerInViewedDimension()) {
            showResult(MapUiModel.ActionResult.disabled(
                    "screen.minecraft_map.action.disabled.player_other_dimension"
            ));
            return;
        }
        viewport = viewport.withCenter(view.playerX(), view.playerZ());
        viewportChanged();
    }

    private void viewportChanged() {
        canvasDirty = true;
        hoverCache = null;
        if (zoomControl != null) {
            zoomControl.sync(viewport.blocksPerPixel(), maximumViewportBlocksPerPixel());
        }
        controller.viewportChanged(view.dimensionId(), view.layer(), viewport);
    }

    private void setCenteredZoom(double blocksPerPixel) {
        double clamped = Math.max(
                MapUiModel.Viewport.MIN_BLOCKS_PER_PIXEL,
                Math.min(maximumViewportBlocksPerPixel(), blocksPerPixel)
        );
        if (Math.abs(clamped - viewport.blocksPerPixel()) <= Math.max(1.0E-9D, clamped * 1.0E-6D)) {
            return;
        }
        viewport = viewport.withScale(clamped);
        viewportChanged();
    }

    private void selectNextDimension() {
        if (view.dimensions().isEmpty()) {
            return;
        }
        int current = 0;
        for (int index = 0; index < view.dimensions().size(); index++) {
            if (view.dimensions().get(index).id().equals(view.dimensionId())) {
                current = index;
                break;
            }
        }
        for (int offset = 1; offset <= view.dimensions().size(); offset++) {
            MapUiModel.DimensionOption option = view.dimensions().get((current + offset) % view.dimensions().size());
            if (option.enabled()) {
                selectDimension(option);
                return;
            }
        }
    }

    private void selectDimension(MapUiModel.DimensionOption option) {
        if (!option.enabled()) {
            option.disabledReasonKey().ifPresent(key -> showResult(MapUiModel.ActionResult.disabled(key)));
            return;
        }
        MapUiModel.ActionResult result = controller.selectDimension(option.id());
        showResult(result);
        if (result.status() != MapUiModel.Status.SUCCESS) {
            return;
        }
        refreshView(false);
        viewport = view.viewport();
        constrainViewportToCanvas();
        viewportInitialized = true;
        canvasDirty = true;
        hoverCache = null;
        selectedWaypoints.clear();
        waypointScroll = 0;
        rebuildWidgets();
    }

    private void openLayerMenu() {
        if (view.layers().stream().noneMatch(option -> option.enabled() && !option.selected())) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.layer.disabled.automatic"));
            return;
        }
        overlay = Overlay.LAYER_MENU;
        rebuildWidgets();
    }

    private void selectLayer(MapUiModel.LayerOption option) {
        if (!option.enabled()) {
            option.disabledReasonKey().ifPresent(key -> showResult(MapUiModel.ActionResult.disabled(key)));
            return;
        }
        if (activeLayerOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.settings_saving"));
            return;
        }
        MapUiModel.ConfigActionStart start = controller.startLayerSelection(option.selection());
        showResult(start.result());
        start.operation().ifPresent(operation -> activeLayerOperationId = operation.operationId());
    }

    private void consumeOwnedLayerSelectionResult() {
        if (activeLayerOperationId == 0L) {
            return;
        }
        controller.consumeConfigActionResult(activeLayerOperationId).ifPresent(completed -> {
            activeLayerOperationId = 0L;
            showResult(completed.result());
            boolean committed = completed.durability() == MapUiModel.ConfigActionDurability.COMMITTED
                    && completed.result().status() == MapUiModel.Status.SUCCESS;
            if (committed && overlay == Overlay.LAYER_MENU) {
                overlay = Overlay.NONE;
            }
            // JOURNALED_PENDING already has durable intent and remains the live selection, while
            // NOT_RECORDED has been rolled back by the controller. Refresh both from authority;
            // only a fully committed success dismisses the layer menu.
            refreshLayerSelectionView();
        });
    }

    private void refreshLayerSelectionView() {
        refreshView(false);
        viewport = view.viewport();
        constrainViewportToCanvas();
        viewportInitialized = true;
        canvasDirty = true;
        hoverCache = null;
        rebuildWidgets();
    }

    private Text layerOptionText(MapUiModel.LayerOption option) {
        return Text.translatable(option.labelKey(), option.labelArguments().toArray());
    }

    private void openContextMenu(double mouseX, double mouseY) {
        double[] world = worldAt(mouseX, mouseY);
        contextMenu = new ContextMenuState((int) mouseX, (int) mouseY, world[0], world[1]);
        overlay = Overlay.CONTEXT_MENU;
        rebuildWidgets();
    }

    private void copyContextCoordinates() {
        if (contextMenu == null || client == null) {
            return;
        }
        if (view.privacyMode()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.privacy.copy_disabled"));
            return;
        }
        client.keyboard.setClipboard(String.format(Locale.ROOT, "%.1f %.1f", contextMenu.worldX, contextMenu.worldZ));
        showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_copied"));
        closeOverlay();
    }

    private void waypointRowPressed(MapUiModel.WaypointView waypoint) {
        long now = Util.getMeasuringTimeMs();
        if (waypoint.id().equals(lastWaypointClick) && now - lastWaypointClickTime <= DOUBLE_CLICK_MILLIS) {
            openWaypointEditor(waypoint, waypoint.x(), waypoint.y(), waypoint.z());
            lastWaypointClick = null;
            lastWaypointClickTime = 0L;
            return;
        }
        lastWaypointClick = waypoint.id();
        lastWaypointClickTime = now;
        toggleWaypointSelection(waypoint.id());
        rebuildWidgets();
    }

    private void toggleWaypointSelection(UUID waypointId) {
        if (!selectedWaypoints.add(waypointId)) {
            selectedWaypoints.remove(waypointId);
        }
    }

    private void selectAllWaypoints() {
        List<MapUiModel.WaypointView> visible = drawerWaypoints().stream()
                .filter(waypoint -> !waypoint.deathPoint())
                .toList();
        if (!visible.isEmpty() && visible.stream().allMatch(waypoint -> selectedWaypoints.contains(waypoint.id()))) {
            visible.forEach(waypoint -> selectedWaypoints.remove(waypoint.id()));
        } else {
            visible.forEach(waypoint -> selectedWaypoints.add(waypoint.id()));
        }
        rebuildWidgets();
    }

    private void editSelectedWaypoint() {
        selectedWaypoint().ifPresent(waypoint -> openWaypointEditor(waypoint, waypoint.x(), waypoint.y(), waypoint.z()));
    }

    private void openWaypointEditor(MapUiModel.WaypointView waypoint, double x, double y, double z) {
        editor = waypoint == null
                ? WaypointEditorState.create(view, x, y, z)
                : WaypointEditorState.edit(waypoint);
        localResult = null;
        localResultTicks = 0;
        optionPickerPage = 0;
        overlay = Overlay.EDITOR;
        rebuildWidgets();
    }

    private void saveWaypointEditor() {
        if (editor == null) {
            return;
        }
        if (!interactive()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.state.disabled"));
            return;
        }
        if (editor.name.isBlank()) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.waypoint_name_required"));
            return;
        }
        double x;
        double y;
        double z;
        try {
            x = parseFinite(editor.x);
            y = parseFinite(editor.y);
            z = parseFinite(editor.z);
        } catch (NumberFormatException exception) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
            return;
        }
        MapUiModel.WaypointDraft draft = new MapUiModel.WaypointDraft(
                editor.id,
                editor.name.trim(),
                editor.colorArgb,
                editor.iconId,
                editor.groupId,
                editor.dimensionId,
                x,
                y,
                z,
                editor.visible,
                editor.favorite,
                editor.deathPoint
        );
        beginWaypointMutation(
                editor.id.isPresent()
                        ? controller.startUpdateWaypoint(draft)
                        : controller.startCreateWaypoint(draft),
                PendingWaypointUiAction.EDITOR_SAVE
        );
    }

    private void cycleEditorIcon() {
        if (editor == null || view.iconOptions().isEmpty()) {
            return;
        }
        editor.iconId = nextOptionId(view.iconOptions(), editor.iconId);
        rebuildWidgets();
    }

    private Text editorColorText() {
        return Text.translatable("screen.minecraft_map.waypoint.field.color",
                colorName(editor.colorArgb));
    }

    private Text editorIconText() {
        return Text.translatable("screen.minecraft_map.waypoint.field.icon", optionText(view.iconOptions(), editor.iconId));
    }

    private Text editorGroupText() {
        return Text.translatable("screen.minecraft_map.waypoint.field.group", optionText(view.groupOptions(), editor.groupId));
    }

    private Text optionText(List<MapUiModel.WaypointOption> options, String id) {
        return options.stream()
                .filter(option -> option.id().equals(id))
                .findFirst()
                .<Text>map(option -> option.displayName().<Text>map(MapUiTexts::dynamic)
                        .orElseGet(() -> Text.translatable(option.labelKey())))
                .orElseGet(() -> MapUiTexts.dynamic(id));
    }

    private String nextOptionId(List<MapUiModel.WaypointOption> options, String currentId) {
        for (int index = 0; index < options.size(); index++) {
            if (options.get(index).id().equals(currentId)) {
                return options.get((index + 1) % options.size()).id();
            }
        }
        return options.getFirst().id();
    }

    private void toggleSelectedVisibility() {
        List<MapUiModel.WaypointView> selected = selectedWaypointViews();
        if (selected.isEmpty()) {
            return;
        }
        if (selected.stream().anyMatch(MapUiModel.WaypointView::deathPoint)) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.action.disabled.death_read_only"));
            return;
        }
        boolean targetVisible = selected.stream().anyMatch(waypoint -> !waypoint.visible());
        beginWaypointMutation(
                controller.startSetWaypointsVisible(Set.copyOf(selectedWaypoints), targetVisible),
                PendingWaypointUiAction.SIMPLE
        );
    }

    private void openDeleteConfirmation() {
        if (selectedWaypoints.isEmpty()) {
            return;
        }
        overlay = Overlay.DELETE_CONFIRM;
        rebuildWidgets();
    }

    private void confirmWaypointDelete() {
        boolean containsDeath = selectedWaypointViews().stream().anyMatch(MapUiModel.WaypointView::deathPoint);
        beginWaypointMutation(
                controller.startDeleteWaypoints(Set.copyOf(selectedWaypoints), containsDeath),
                PendingWaypointUiAction.DELETE
        );
    }

    private void undoWaypointDelete() {
        beginWaypointMutation(
                controller.startUndoLastWaypointDelete(),
                PendingWaypointUiAction.SIMPLE
        );
    }

    private void teleport(MapUiModel.WaypointView waypoint) {
        if (!waypoint.teleportEnabled()) {
            waypoint.teleportDisabledReasonKey().ifPresent(key -> showResult(MapUiModel.ActionResult.disabled(key)));
            return;
        }
        showResult(controller.teleportToWaypoint(waypoint.id()));
    }

    private void copyWaypointCoordinates(MapUiModel.WaypointView waypoint) {
        if (client == null) {
            return;
        }
        if (view.privacyMode()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.privacy.copy_disabled"));
            return;
        }
        client.keyboard.setClipboard(String.format(
                Locale.ROOT,
                "%.1f %.1f %.1f",
                waypoint.x(),
                waypoint.y(),
                waypoint.z()
        ));
        showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_copied"));
    }

    private void closeOverlay() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        overlay = Overlay.NONE;
        editor = null;
        contextMenu = null;
        optionPickerPage = 0;
        rebuildWidgets();
    }

    private void captureEditorFocus() {
        if (overlay != Overlay.EDITOR || editor == null) {
            return;
        }
        if (getFocused() == editor.nameField) {
            editor.focus = EditorFocus.NAME;
            editor.cursor = editor.nameField.getCursor();
        } else if (getFocused() == editor.xField) {
            editor.focus = EditorFocus.X;
            editor.cursor = editor.xField.getCursor();
        } else if (getFocused() == editor.yField) {
            editor.focus = EditorFocus.Y;
            editor.cursor = editor.yField.getCursor();
        } else if (getFocused() == editor.zField) {
            editor.focus = EditorFocus.Z;
            editor.cursor = editor.zField.getCursor();
        }
    }

    private void restoreEditorFocus() {
        if (editor == null) {
            return;
        }
        TextFieldWidget target = switch (editor.focus) {
            case NAME -> editor.nameField;
            case X -> editor.xField;
            case Y -> editor.yField;
            case Z -> editor.zField;
        };
        if (target == null || !target.active) {
            target = editor.nameField != null && editor.nameField.active ? editor.nameField : null;
        }
        if (target != null) {
            setInitialFocus(target);
            target.setCursor(Math.min(editor.cursor, target.getText().length()), false);
        }
    }

    private void escapeOverlay() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        if (overlay == Overlay.COLOR_CUSTOM) {
            cancelCustomColor();
            return;
        }
        Overlay target = overlay.escapeTarget();
        if (target == Overlay.EDITOR) {
            backToEditor();
        } else if (target == Overlay.GROUP_PICKER) {
            backToGroupPicker();
        } else {
            closeOverlay();
        }
    }

    private void openColorPicker() {
        if (editor == null) {
            return;
        }
        captureEditorFocus();
        optionPickerPage = pageContainingColor(editor.colorArgb, PickerLayout.color(width, height).pageSize());
        overlay = Overlay.COLOR_PICKER;
        rebuildWidgets();
    }

    private void openGroupPicker() {
        if (editor == null) {
            return;
        }
        captureEditorFocus();
        groupPickerSearch = "";
        groupPickerSearchDirty = false;
        optionPickerPage = pageContainingGroup(editor.groupId, PickerLayout.group(width, height).pageSize());
        overlay = Overlay.GROUP_PICKER;
        rebuildWidgets();
    }

    private void backToEditor() {
        if (editor == null) {
            closeOverlay();
            return;
        }
        overlay = Overlay.EDITOR;
        optionPickerPage = 0;
        groupPickerSearch = "";
        groupPickerSearchDirty = false;
        rebuildWidgets();
    }

    private void backToGroupPicker() {
        if (editor == null) {
            closeOverlay();
            return;
        }
        overlay = Overlay.GROUP_PICKER;
        rebuildWidgets();
    }

    private void selectEditorColor(int colorArgb) {
        if (editor == null) {
            return;
        }
        editor.colorArgb = colorArgb;
        backToEditor();
    }

    private void selectEditorGroup(String groupId) {
        if (editor == null) {
            return;
        }
        editor.groupId = groupId;
        editor.pendingGroupName = "";
        backToEditor();
    }

    private void confirmNewGroup() {
        if (editor == null || newGroupField == null) {
            return;
        }
        String displayName = newGroupField.getText().strip();
        if (displayName.isEmpty()) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_name_required"));
            return;
        }
        if (displayName.length() > 64) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_name_too_long"));
            return;
        }
        Optional<MapUiModel.WaypointOption> existing = view.groupOptions().stream()
                .filter(option -> option.id().equalsIgnoreCase(displayName)
                        || option.displayName().map(name -> name.equalsIgnoreCase(displayName)).orElse(false))
                .findFirst();
        if (existing.isPresent()) {
            editor.groupId = existing.orElseThrow().id();
            editor.pendingGroupName = "";
            backToEditor();
            return;
        }
        if (!canResolveGroupName(false, customGroupCount())) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_limit"));
            return;
        }
        editor.pendingGroupName = displayName;
        editor.groupId = displayName;
        backToEditor();
    }

    private void addPickerNavigation(
            PickerLayout picker,
            int pageCount,
            Runnable cancelAction,
            boolean includeCreate
    ) {
        int buttonCount = includeCreate ? 4 : 3;
        int buttonWidth = (picker.contentWidth() - MapUiTheme.SPACE_4 * (buttonCount - 1)) / buttonCount;
        int x = picker.contentLeft();
        ButtonWidget previous = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.previous"),
                        ignored -> changePickerPage(-1))
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        previous.active = optionPickerPage > 0;
        addDrawableChild(previous);
        x += buttonWidth + MapUiTheme.SPACE_4;
        if (includeCreate) {
            ButtonWidget create = ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.coordinates.action.add_custom"),
                            ignored -> openGroupCreate())
                    .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
            addDrawableChild(create);
            x += buttonWidth + MapUiTheme.SPACE_4;
        }
        ButtonWidget next = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.next"),
                        ignored -> changePickerPage(1))
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        next.active = optionPickerPage + 1 < pageCount;
        addDrawableChild(next);
        x += buttonWidth + MapUiTheme.SPACE_4;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> cancelAction.run())
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void addColorPickerNavigation(PickerLayout picker, int pageCount) {
        int buttonWidth = (picker.contentWidth() - MapUiTheme.SPACE_12) / 4;
        int x = picker.contentLeft();
        ButtonWidget previous = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.previous"),
                        ignored -> changePickerPage(-1))
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        previous.active = optionPickerPage > 0;
        addDrawableChild(previous);
        x += buttonWidth + MapUiTheme.SPACE_4;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.custom_color"),
                        ignored -> openCustomColor())
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        x += buttonWidth + MapUiTheme.SPACE_4;
        ButtonWidget next = ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.next"),
                        ignored -> changePickerPage(1))
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build();
        next.active = optionPickerPage + 1 < pageCount;
        addDrawableChild(next);
        x += buttonWidth + MapUiTheme.SPACE_4;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> backToEditor())
                .dimensions(x, picker.footerY(), buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void openGroupCreate() {
        if (editor == null) {
            return;
        }
        editor.pendingGroupName = "";
        overlay = Overlay.GROUP_CREATE;
        rebuildWidgets();
    }

    private void openCustomColor() {
        if (editor == null) {
            return;
        }
        customColorOriginal = editor.colorArgb;
        customRed = editor.colorArgb >>> 16 & 0xFF;
        customGreen = editor.colorArgb >>> 8 & 0xFF;
        customBlue = editor.colorArgb & 0xFF;
        overlay = Overlay.COLOR_CUSTOM;
        rebuildWidgets();
    }

    private void cancelCustomColor() {
        if (editor != null) {
            editor.colorArgb = customColorOriginal;
        }
        overlay = Overlay.COLOR_PICKER;
        optionPickerPage = pageContainingColor(customColorOriginal,
                PickerLayout.color(width, height).pageSize());
        rebuildWidgets();
    }

    private void changePickerPage(int delta) {
        optionPickerPage = Math.max(0, optionPickerPage + delta);
        rebuildWidgets();
    }

    private int customGroupCount() {
        return view == null ? MAX_CUSTOM_GROUPS : (int) view.groupOptions().stream()
                .filter(MapUiModel.WaypointOption::custom)
                .count();
    }

    static boolean canResolveGroupName(boolean existing, int customGroupCount) {
        return existing || customGroupCount < MAX_CUSTOM_GROUPS;
    }

    static int composeColor(int red, int green, int blue) {
        return 0xFF000000
                | clamp(red, 0, 255) << 16
                | clamp(green, 0, 255) << 8
                | clamp(blue, 0, 255);
    }

    private List<ColorChoice> editorColorChoices() {
        List<ColorChoice> choices = new ArrayList<>();
        boolean includesCurrent = false;
        for (MapUiModel.WaypointOption option : view.colorOptions()) {
            choices.add(new ColorChoice(option.colorArgb(), Text.translatable(option.labelKey())));
            includesCurrent |= option.colorArgb() == editor.colorArgb;
        }
        if (!includesCurrent) {
            choices.addFirst(new ColorChoice(
                    editor.colorArgb,
                    Text.translatable("screen.minecraft_map.waypoint.option.color.custom")
            ));
        }
        return List.copyOf(choices);
    }

    private List<GroupChoice> editorGroupChoices() {
        List<GroupChoice> choices = new ArrayList<>();
        boolean includesCurrent = false;
        for (MapUiModel.WaypointOption option : view.groupOptions()) {
            choices.add(new GroupChoice(option.id(), optionText(view.groupOptions(), option.id())));
            includesCurrent |= option.id().equals(editor.groupId);
        }
        if (!includesCurrent && !editor.groupId.isBlank()) {
            choices.addFirst(new GroupChoice(editor.groupId, MapUiTexts.dynamic(editor.groupId)));
        }
        return List.copyOf(choices);
    }

    private List<GroupChoice> filteredEditorGroupChoices() {
        String query = groupPickerSearch.strip().toLowerCase(Locale.ROOT);
        if (query.isEmpty()) {
            return editorGroupChoices();
        }
        return editorGroupChoices().stream()
                .filter(option -> (option.id() + " " + option.label().getString())
                        .toLowerCase(Locale.ROOT)
                        .contains(query))
                .toList();
    }

    private Text colorName(int colorArgb) {
        return view.colorOptions().stream()
                .filter(option -> option.colorArgb() == colorArgb)
                .findFirst()
                .<Text>map(option -> Text.translatable(option.labelKey()))
                .orElseGet(() -> Text.translatable("screen.minecraft_map.waypoint.option.color.custom"));
    }

    private int pageContainingColor(int colorArgb, int pageSize) {
        List<ColorChoice> choices = editorColorChoices();
        for (int index = 0; index < choices.size(); index++) {
            if (choices.get(index).colorArgb() == colorArgb) {
                return index / Math.max(1, pageSize);
            }
        }
        return 0;
    }

    private int pageContainingGroup(String groupId, int pageSize) {
        List<GroupChoice> choices = editorGroupChoices();
        for (int index = 0; index < choices.size(); index++) {
            if (choices.get(index).id().equals(groupId)) {
                return index / Math.max(1, pageSize);
            }
        }
        return 0;
    }

    static int pageCount(int itemCount, int pageSize) {
        return Math.max(1, (itemCount + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
    }

    private boolean coordinateFieldFocused() {
        return editor != null && (editor.xField != null && editor.xField.isFocused()
                || editor.yField != null && editor.yField.isFocused()
                || editor.zField != null && editor.zField.isFocused());
    }

    private void pasteCoordinates() {
        if (editor == null || view.privacyMode() || client == null) {
            return;
        }
        String clipboard = client.keyboard.getClipboard();
        if (clipboard.length() > CoordinateParser.MAX_INPUT_LENGTH) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
            return;
        }
        try {
            applyPastedCoordinates(CoordinateParser.parse(clipboard));
            showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_pasted"));
        } catch (IllegalArgumentException failure) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
        }
    }

    private void applyPastedCoordinates(CoordinateParser.Coordinates coordinates) {
        if (editor == null || view.privacyMode()) {
            return;
        }
        editor.x = MapUiTexts.formatCoordinate(coordinates.x());
        editor.y = MapUiTexts.formatCoordinate(coordinates.y());
        editor.z = MapUiTexts.formatCoordinate(coordinates.z());
        if (editor.xField != null) {
            editor.xField.setText(editor.x);
        }
        if (editor.yField != null) {
            editor.yField.setText(editor.y);
        }
        if (editor.zField != null) {
            editor.zField.setText(editor.z);
        }
    }

    private void showResult(MapUiModel.ActionResult result) {
        localResult = Objects.requireNonNull(result, "result");
        localResultTicks = 100;
    }

    private void beginWaypointMutation(
            MapUiModel.WaypointMutationStart start,
            PendingWaypointUiAction action
    ) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(action, "action");
        showResult(start.result());
        if (activeWaypointOperationId != 0L || start.operation().isEmpty()) {
            rebuildWidgets();
            return;
        }
        activeWaypointOperationId = start.operation().orElseThrow().operationId();
        pendingWaypointUiAction = action;
        rebuildWidgets();
    }

    private void consumeOwnedWaypointMutationResult() {
        if (activeWaypointOperationId == 0L) {
            return;
        }
        controller.consumeWaypointMutationResult(activeWaypointOperationId).ifPresent(completed -> {
            PendingWaypointUiAction action = pendingWaypointUiAction;
            activeWaypointOperationId = 0L;
            pendingWaypointUiAction = PendingWaypointUiAction.NONE;
            showResult(completed.result());
            boolean committed = completed.durability() == MapUiModel.WaypointMutationDurability.COMMITTED
                    && completed.result().status() == MapUiModel.Status.SUCCESS;
            if (committed) {
                switch (action) {
                    case EDITOR_SAVE -> {
                        overlay = Overlay.NONE;
                        editor = null;
                    }
                    case DELETE -> {
                        selectedWaypoints.clear();
                        overlay = Overlay.NONE;
                    }
                    case SIMPLE, NONE -> {
                    }
                }
            }
            // A failed or cancelled operation keeps the editor/confirmation/selection intact;
            // the authoritative refresh below shows the exact session rollback.
            refreshView(false);
            rebuildWidgets();
        });
    }

    private boolean interactive() {
        return activeWaypointOperationId == 0L
                && view != null
                && view.status() == MapUiModel.Status.READY
                && !controller.recoveryRequired();
    }

    private Optional<MapUiModel.WaypointView> waypointAt(double mouseX, double mouseY) {
        return visibleMapWaypoints().stream()
                .filter(waypoint -> Math.abs(mapPixelX(waypoint.x()) - mouseX) <= 6.0D
                        && Math.abs(mapPixelY(waypoint.z()) - mouseY) <= 6.0D)
                .min(Comparator.comparingDouble(waypoint ->
                        Math.abs(mapPixelX(waypoint.x()) - mouseX) + Math.abs(mapPixelY(waypoint.z()) - mouseY)));
    }

    private Optional<MapUiModel.WaypointView> selectedWaypoint() {
        if (selectedWaypoints.size() != 1) {
            return Optional.empty();
        }
        UUID id = selectedWaypoints.iterator().next();
        return Optional.ofNullable(waypointById.get(id));
    }

    private List<MapUiModel.WaypointView> selectedWaypointViews() {
        return selectedWaypoints.stream()
                .map(waypointById::get)
                .filter(Objects::nonNull)
                .toList();
    }

    private List<MapUiModel.WaypointView> visibleMapWaypoints() {
        VisibleWaypointCacheKey key = new VisibleWaypointCacheKey(
                view.dimensionId(),
                viewport.centerX(),
                viewport.centerZ(),
                viewport.blocksPerPixel(),
                layout.mapWidth(),
                layout.mapHeight()
        );
        if (key.equals(visibleMapWaypointCacheKey)) {
            return visibleMapWaypointCache;
        }
        double halfWidth = layout.mapWidth() * viewport.blocksPerPixel() * 0.5D;
        double halfHeight = layout.mapHeight() * viewport.blocksPerPixel() * 0.5D;
        double minimumX = viewport.centerX() - halfWidth;
        double maximumX = viewport.centerX() + halfWidth;
        double minimumZ = viewport.centerZ() - halfHeight;
        double maximumZ = viewport.centerZ() + halfHeight;
        Map<Long, List<MapUiModel.WaypointView>> dimensionIndex = waypointSpatialIndex
                .getOrDefault(view.dimensionId(), Map.of());
        ArrayList<MapUiModel.WaypointView> visible = new ArrayList<>();
        int minimumCellX = waypointCell(minimumX);
        int maximumCellX = waypointCell(maximumX);
        int minimumCellZ = waypointCell(minimumZ);
        int maximumCellZ = waypointCell(maximumZ);
        outer:
        for (int cellZ = minimumCellZ; cellZ <= maximumCellZ; cellZ++) {
            for (int cellX = minimumCellX; cellX <= maximumCellX; cellX++) {
                for (MapUiModel.WaypointView waypoint : dimensionIndex.getOrDefault(
                        waypointCellKey(cellX, cellZ), List.of()
                )) {
                    if (waypoint.x() < minimumX || waypoint.x() > maximumX
                            || waypoint.z() < minimumZ || waypoint.z() > maximumZ) {
                        continue;
                    }
                    visible.add(waypoint);
                    if (visible.size() >= MAX_MARKERS_PER_FRAME) {
                        break outer;
                    }
                }
            }
        }
        visibleMapWaypointCache = List.copyOf(visible);
        visibleMapWaypointCacheKey = key;
        return visibleMapWaypointCache;
    }

    private List<MapUiModel.WaypointView> drawerWaypoints() {
        DrawerCacheKey cacheKey = new DrawerCacheKey(
                waypointSearch,
                waypointSort,
                waypointDimensionFilter,
                waypointVisibilityFilter,
                view.dimensionId()
        );
        if (cacheKey.equals(drawerWaypointCacheKey)) {
            return drawerWaypointCache;
        }
        Comparator<MapUiModel.WaypointView> comparator = switch (waypointSort) {
            case NAME -> Comparator.comparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case NEWEST -> Comparator.comparingLong(MapUiModel.WaypointView::createdAtEpochMillis).reversed();
            case GROUP -> Comparator.<MapUiModel.WaypointView, String>comparing(
                            waypoint -> waypointGroupName(waypoint.groupId()),
                            String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case DIMENSION -> Comparator.comparing(MapUiModel.WaypointView::dimensionId, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
        };
        String query = waypointSearch.trim().toLowerCase(Locale.ROOT);
        drawerWaypointCache = view.waypoints().stream()
                .filter(this::matchesDimensionFilter)
                .filter(waypointVisibilityFilter::matches)
                .filter(waypoint -> matchesWaypointSearch(
                        waypoint.name(),
                        waypoint.dimensionId(),
                        waypoint.groupId(),
                        waypointGroupName(waypoint.groupId()),
                        query
                ))
                .sorted(Comparator.comparing(MapUiModel.WaypointView::deathPoint).reversed().thenComparing(comparator))
                .toList();
        drawerWaypointCacheKey = cacheKey;
        return drawerWaypointCache;
    }

    private void rebuildWaypointCaches(List<MapUiModel.WaypointView> waypoints) {
        LinkedHashMap<UUID, MapUiModel.WaypointView> byId = new LinkedHashMap<>();
        HashMap<String, HashMap<Long, ArrayList<MapUiModel.WaypointView>>> mutableIndex = new HashMap<>();
        for (MapUiModel.WaypointView waypoint : waypoints) {
            byId.put(waypoint.id(), waypoint);
            if (waypoint.visible()) {
                mutableIndex.computeIfAbsent(waypoint.dimensionId(), ignored -> new HashMap<>())
                        .computeIfAbsent(
                                waypointCellKey(waypointCell(waypoint.x()), waypointCell(waypoint.z())),
                                ignored -> new ArrayList<>()
                        )
                        .add(waypoint);
            }
        }
        waypointById = Map.copyOf(byId);
        HashMap<String, Map<Long, List<MapUiModel.WaypointView>>> frozenIndex = new HashMap<>();
        mutableIndex.forEach((dimension, cells) -> {
            HashMap<Long, List<MapUiModel.WaypointView>> frozenCells = new HashMap<>();
            cells.forEach((cell, entries) -> frozenCells.put(cell, List.copyOf(entries)));
            frozenIndex.put(dimension, Map.copyOf(frozenCells));
        });
        waypointSpatialIndex = Map.copyOf(frozenIndex);
        visibleMapWaypointCache = List.of();
        visibleMapWaypointCacheKey = null;
        drawerWaypointCache = List.of();
        drawerWaypointCacheKey = null;
    }

    private static int waypointCell(double coordinate) {
        return Math.toIntExact(Math.floorDiv((long) Math.floor(coordinate), WAYPOINT_CELL_SIZE));
    }

    private static long waypointCellKey(int cellX, int cellZ) {
        return (long) cellX << 32 | cellZ & 0xFFFFFFFFL;
    }

    private record VisibleWaypointCacheKey(
            String dimension,
            double centerX,
            double centerZ,
            double blocksPerPixel,
            int width,
            int height
    ) {
    }

    private record DrawerCacheKey(
            String search,
            WaypointSort sort,
            String dimensionFilter,
            WaypointVisibilityFilter visibilityFilter,
            String viewedDimension
    ) {
    }

    private boolean matchesDimensionFilter(MapUiModel.WaypointView waypoint) {
        if (FILTER_ALL_DIMENSIONS.equals(waypointDimensionFilter)) {
            return true;
        }
        if (FILTER_CURRENT_DIMENSION.equals(waypointDimensionFilter)) {
            return waypoint.dimensionId().equals(view.dimensionId());
        }
        return waypoint.dimensionId().equals(waypointDimensionFilter);
    }

    private String waypointGroupName(String groupId) {
        return waypointGroupName(waypointGroupNames, groupId);
    }

    static String waypointGroupName(Map<String, String> groupNames, String groupId) {
        return groupNames.getOrDefault(groupId, groupId);
    }

    static boolean matchesWaypointSearch(
            String name,
            String dimensionId,
            String groupId,
            String groupDisplayName,
            String normalizedQuery
    ) {
        if (normalizedQuery.isEmpty()) {
            return true;
        }
        return name.toLowerCase(Locale.ROOT).contains(normalizedQuery)
                || dimensionId.toLowerCase(Locale.ROOT).contains(normalizedQuery)
                || groupId.toLowerCase(Locale.ROOT).contains(normalizedQuery)
                || groupDisplayName.toLowerCase(Locale.ROOT).contains(normalizedQuery);
    }

    private Text dimensionFilterText() {
        if (FILTER_CURRENT_DIMENSION.equals(waypointDimensionFilter)) {
            return Text.translatable("screen.minecraft_map.waypoint.dimension_filter.current");
        }
        if (FILTER_ALL_DIMENSIONS.equals(waypointDimensionFilter)) {
            return Text.translatable("screen.minecraft_map.waypoint.dimension_filter.all");
        }
        return view.dimensions().stream()
                .filter(option -> option.id().equals(waypointDimensionFilter))
                .findFirst()
                .<Text>map(option -> Text.translatable(option.labelKey()))
                .orElseGet(() -> MapUiTexts.dynamic(waypointDimensionFilter));
    }

    private String nextDimensionFilter() {
        List<String> filters = new ArrayList<>();
        filters.add(FILTER_CURRENT_DIMENSION);
        filters.add(FILTER_ALL_DIMENSIONS);
        filters.addAll(view.dimensions().stream().map(MapUiModel.DimensionOption::id).toList());
        int index = filters.indexOf(waypointDimensionFilter);
        return filters.get((Math.max(0, index) + 1) % filters.size());
    }

    private int visibleWaypointRows() {
        return Math.max(1, (layout.drawerBottom() - layout.drawerListTop() - 34) / WAYPOINT_ROW_HEIGHT);
    }

    private int mapPixelX(double worldX) {
        return (int) Math.round(layout.mapCenterX() + (worldX - viewport.centerX()) / viewport.blocksPerPixel());
    }

    private int mapPixelY(double worldZ) {
        return (int) Math.round(layout.mapCenterY() + (worldZ - viewport.centerZ()) / viewport.blocksPerPixel());
    }

    private double[] worldAt(double mouseX, double mouseY) {
        return new double[]{
                viewport.centerX() + (mouseX - layout.mapCenterX()) * viewport.blocksPerPixel(),
                viewport.centerZ() + (mouseY - layout.mapCenterY()) * viewport.blocksPerPixel()
        };
    }

    private static double parseFinite(String value) {
        double parsed = Double.parseDouble(value.trim());
        if (!Double.isFinite(parsed)) {
            throw new NumberFormatException("Coordinate is not finite");
        }
        return parsed;
    }

    private static int floorToInt(double value) {
        if (value <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (value >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) Math.floor(value);
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    /** Map-inset zoom rail. Its logarithmic scale matches wheel zoom over the full range. */
    static final class VerticalZoomWidget extends ClickableWidget {
        static final int WIDTH = 22;
        static final int MINIMUM_HEIGHT = 64;
        private static final int BUTTON_HEIGHT = 20;
        private static final int TRACK_PADDING = 6;
        private static final int THUMB_WIDTH = 12;
        private static final int THUMB_HEIGHT = 6;
        private static final long DRAG_DISPATCH_INTERVAL_MILLIS = 16L;

        private final DoubleConsumer changeHandler;
        private final double minimum;
        private double maximum;
        private double value;
        private double lastDispatchedValue;
        private long lastDispatchMillis = Long.MIN_VALUE;
        private boolean draggingThumb;

        VerticalZoomWidget(
                int x,
                int y,
                int height,
                double value,
                double minimum,
                double maximum,
                DoubleConsumer changeHandler
        ) {
            super(x, y, WIDTH, height, zoomMessage(value));
            if (!(minimum > 0.0D) || !(maximum > minimum)) {
                throw new IllegalArgumentException("Zoom widget requires a positive, increasing range");
            }
            this.minimum = minimum;
            this.maximum = maximum;
            this.value = clamp(value, minimum, maximum);
            this.lastDispatchedValue = this.value;
            this.changeHandler = Objects.requireNonNull(changeHandler, "changeHandler");
            updateMessage();
        }

        void sync(double updatedValue, double updatedMaximum) {
            maximum = Math.max(minimum + 1.0E-9D, updatedMaximum);
            value = clamp(updatedValue, minimum, maximum);
            lastDispatchedValue = value;
            updateMessage();
        }

        double valueForVerification() {
            return value;
        }

        @Override
        protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
            MapUiTheme.panel(context, getX(), getY(), getRight(), getBottom());
            if (isHovered()) {
                context.fill(getX() + 2, getY() + 2, getRight() - 2, getBottom() - 2, 0x5A303844);
            }
            if (isFocused()) {
                context.drawBorder(getX(), getY(), getWidth(), getHeight(), MapUiTheme.ACCENT);
            }

            int centerX = getX() + getWidth() / 2;
            int plusY = getY() + BUTTON_HEIGHT / 2;
            context.fill(centerX - 4, plusY - 1, centerX + 5, plusY + 1, MapUiTheme.TEXT_PRIMARY);
            context.fill(centerX - 1, plusY - 4, centerX + 1, plusY + 5, MapUiTheme.TEXT_PRIMARY);

            int minusY = getBottom() - BUTTON_HEIGHT / 2;
            context.fill(centerX - 4, minusY - 1, centerX + 5, minusY + 1, MapUiTheme.TEXT_PRIMARY);

            int trackTop = trackTop();
            int trackBottom = trackBottom();
            int thumbCenter = thumbCenterY();
            context.fill(centerX - 1, trackTop, centerX + 1, trackBottom + 1, MapUiTheme.BORDER_STRONG);
            context.fill(centerX - 1, trackTop, centerX + 1, thumbCenter + 1, MapUiTheme.ACCENT_MUTED);
            context.fill(
                    centerX - THUMB_WIDTH / 2 - 1,
                    thumbCenter - THUMB_HEIGHT / 2 - 1,
                    centerX + THUMB_WIDTH / 2 + 1,
                    thumbCenter + (THUMB_HEIGHT + 1) / 2 + 1,
                    MapUiTheme.PANEL_INSET
            );
            context.fill(
                    centerX - THUMB_WIDTH / 2,
                    thumbCenter - THUMB_HEIGHT / 2,
                    centerX + THUMB_WIDTH / 2,
                    thumbCenter + (THUMB_HEIGHT + 1) / 2,
                    isFocused() || isHovered() ? MapUiTheme.ACCENT : MapUiTheme.TEXT_SECONDARY
            );
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            if (mouseY < getY() + BUTTON_HEIGHT) {
                step(1.0D / ZOOM_STEP);
                return;
            }
            if (mouseY >= getBottom() - BUTTON_HEIGHT) {
                step(ZOOM_STEP);
                return;
            }
            draggingThumb = true;
            updateFromPointer(mouseY, true);
        }

        @Override
        protected void onDrag(double mouseX, double mouseY, double deltaX, double deltaY) {
            if (draggingThumb) {
                updateFromPointer(mouseY, false);
            }
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            if (draggingThumb) {
                updateFromPointer(mouseY, true);
            }
            draggingThumb = false;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            return switch (keyCode) {
                case GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_RIGHT,
                     GLFW.GLFW_KEY_KP_ADD, GLFW.GLFW_KEY_EQUAL -> {
                    step(1.0D / ZOOM_STEP);
                    yield true;
                }
                case GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_LEFT,
                     GLFW.GLFW_KEY_KP_SUBTRACT, GLFW.GLFW_KEY_MINUS -> {
                    step(ZOOM_STEP);
                    yield true;
                }
                case GLFW.GLFW_KEY_PAGE_UP -> {
                    step(1.0D / Math.pow(ZOOM_STEP, 4.0D));
                    yield true;
                }
                case GLFW.GLFW_KEY_PAGE_DOWN -> {
                    step(Math.pow(ZOOM_STEP, 4.0D));
                    yield true;
                }
                default -> false;
            };
        }

        @Override
        protected void appendClickableNarrations(NarrationMessageBuilder builder) {
            appendDefaultNarrations(builder);
        }

        private void step(double factor) {
            setValue(value * factor, true);
        }

        private void updateFromPointer(double pointerY, boolean forceDispatch) {
            double travel = Math.max(1.0D, trackBottom() - trackTop());
            double position = (pointerY - trackTop()) / travel;
            setValue(MapRenderMath.blocksPerPixelAtZoomSliderPosition(
                    position,
                    minimum,
                    maximum
            ), forceDispatch);
        }

        private void setValue(double updatedValue, boolean forceDispatch) {
            value = clamp(updatedValue, minimum, maximum);
            updateMessage();
            dispatch(forceDispatch);
        }

        private void dispatch(boolean force) {
            double epsilon = Math.max(1.0E-9D, value * 1.0E-6D);
            if (Math.abs(value - lastDispatchedValue) <= epsilon) {
                return;
            }
            long now = Util.getMeasuringTimeMs();
            if (!force && lastDispatchMillis != Long.MIN_VALUE
                    && now - lastDispatchMillis < DRAG_DISPATCH_INTERVAL_MILLIS) {
                return;
            }
            lastDispatchedValue = value;
            lastDispatchMillis = now;
            changeHandler.accept(value);
        }

        private void updateMessage() {
            setMessage(zoomMessage(value));
        }

        int trackTop() {
            return getY() + BUTTON_HEIGHT + TRACK_PADDING;
        }

        int trackBottom() {
            return getBottom() - BUTTON_HEIGHT - TRACK_PADDING;
        }

        private int thumbCenterY() {
            double position = MapRenderMath.zoomSliderPosition(value, minimum, maximum);
            return (int) Math.round(trackTop() + position * (trackBottom() - trackTop()));
        }

        private static Text zoomMessage(double blocksPerPixel) {
            return Text.translatable(
                    "screen.minecraft_map.world_map.scale",
                    String.format(Locale.ROOT, "%.2f", blocksPerPixel)
            );
        }

        private static double clamp(double value, double minimum, double maximum) {
            return Math.max(minimum, Math.min(maximum, value));
        }
    }

    private enum PendingWaypointUiAction {
        NONE,
        EDITOR_SAVE,
        DELETE,
        SIMPLE
    }

    enum Overlay {
        NONE,
        EDITOR,
        COLOR_PICKER,
        COLOR_CUSTOM,
        GROUP_PICKER,
        GROUP_CREATE,
        DELETE_CONFIRM,
        CONTEXT_MENU,
        LAYER_MENU;

        Overlay escapeTarget() {
            return switch (this) {
                case COLOR_PICKER, GROUP_PICKER -> EDITOR;
                case COLOR_CUSTOM -> COLOR_PICKER;
                case GROUP_CREATE -> GROUP_PICKER;
                default -> NONE;
            };
        }

        boolean editorFlow() {
            return switch (this) {
                case EDITOR, COLOR_PICKER, COLOR_CUSTOM, GROUP_PICKER, GROUP_CREATE -> true;
                default -> false;
            };
        }

        OverlayFocusTarget initialFocusTarget() {
            return switch (this) {
                case EDITOR -> OverlayFocusTarget.EDITOR_DRAFT;
                case COLOR_PICKER, LAYER_MENU -> OverlayFocusTarget.FIRST_OPTION;
                case COLOR_CUSTOM -> OverlayFocusTarget.FIRST_SLIDER;
                case GROUP_PICKER -> OverlayFocusTarget.GROUP_SEARCH;
                case GROUP_CREATE -> OverlayFocusTarget.NEW_GROUP;
                case DELETE_CONFIRM -> OverlayFocusTarget.CANCEL;
                case CONTEXT_MENU -> OverlayFocusTarget.FIRST_ACTION;
                case NONE -> OverlayFocusTarget.NONE;
            };
        }
    }

    enum OverlayFocusTarget {
        NONE,
        EDITOR_DRAFT,
        FIRST_OPTION,
        GROUP_SEARCH,
        NEW_GROUP,
        FIRST_SLIDER,
        CANCEL,
        FIRST_ACTION
    }

    private enum WaypointSort {
        NAME("screen.minecraft_map.waypoint.sort.name"),
        NEWEST("screen.minecraft_map.waypoint.sort.newest"),
        GROUP("screen.minecraft_map.waypoint.sort.group"),
        DIMENSION("screen.minecraft_map.waypoint.sort.dimension");

        private final String translationKey;

        WaypointSort(String translationKey) {
            this.translationKey = translationKey;
        }

        private WaypointSort next() {
            WaypointSort[] values = values();
            return values[(ordinal() + 1) % values.length];
        }
    }

    private enum WaypointVisibilityFilter {
        ALL("screen.minecraft_map.waypoint.visibility_filter.all") {
            @Override
            boolean matches(MapUiModel.WaypointView waypoint) {
                return true;
            }
        },
        VISIBLE("screen.minecraft_map.waypoint.visibility_filter.visible") {
            @Override
            boolean matches(MapUiModel.WaypointView waypoint) {
                return waypoint.visible();
            }
        },
        HIDDEN("screen.minecraft_map.waypoint.visibility_filter.hidden") {
            @Override
            boolean matches(MapUiModel.WaypointView waypoint) {
                return !waypoint.visible();
            }
        };

        private final String translationKey;

        WaypointVisibilityFilter(String translationKey) {
            this.translationKey = translationKey;
        }

        abstract boolean matches(MapUiModel.WaypointView waypoint);

        private WaypointVisibilityFilter next() {
            WaypointVisibilityFilter[] values = values();
            return values[(ordinal() + 1) % values.length];
        }
    }

    private record ContextMenuState(int screenX, int screenY, double worldX, double worldZ) {
    }

    private record HoverCache(
            String dimensionId,
            MapLayer layer,
            int blockX,
            int blockZ,
            MapUiModel.TerrainDetails details
    ) {
        private boolean matches(String dimension, MapLayer currentLayer, int x, int z) {
            return dimensionId.equals(dimension) && layer.equals(currentLayer) && blockX == x && blockZ == z;
        }
    }

    private record CanvasProjection(double left, double top, double scale) {
    }

    private record ColorChoice(int colorArgb, Text label) {
        private ColorChoice {
            Objects.requireNonNull(label, "label");
        }
    }

    private record GroupChoice(String id, Text label) {
        private GroupChoice {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Group choice id is blank");
            }
            Objects.requireNonNull(label, "label");
        }
    }

    private enum EditorFocus {
        NAME,
        X,
        Y,
        Z
    }

    private static final class WaypointEditorState {
        private final Optional<UUID> id;
        private final String dimensionId;
        private final boolean deathPoint;
        private String name;
        private int colorArgb;
        private String iconId;
        private String groupId;
        private String x;
        private String y;
        private String z;
        private boolean visible;
        private boolean favorite;
        private String pendingGroupName = "";
        private EditorFocus focus = EditorFocus.NAME;
        private int cursor;
        private TextFieldWidget nameField;
        private TextFieldWidget xField;
        private TextFieldWidget yField;
        private TextFieldWidget zField;

        private WaypointEditorState(
                Optional<UUID> id,
                String name,
                int colorArgb,
                String iconId,
                String groupId,
                String dimensionId,
                double x,
                double y,
                double z,
                boolean visible,
                boolean favorite,
                boolean deathPoint
        ) {
            this.id = id;
            this.name = name;
            this.colorArgb = colorArgb;
            this.iconId = iconId;
            this.groupId = groupId;
            this.dimensionId = dimensionId;
            this.x = MapUiTexts.formatCoordinate(x);
            this.y = MapUiTexts.formatCoordinate(y);
            this.z = MapUiTexts.formatCoordinate(z);
            this.visible = visible;
            this.favorite = favorite;
            this.deathPoint = deathPoint;
            this.cursor = name.length();
        }

        private static WaypointEditorState create(MapUiModel.WorldMapView view, double x, double y, double z) {
            int color = view.colorOptions().isEmpty() ? 0xFF5B8DEF : view.colorOptions().getFirst().colorArgb();
            String icon = view.iconOptions().isEmpty() ? "minecraft_map:marker" : view.iconOptions().getFirst().id();
            String group = view.groupOptions().isEmpty() ? "minecraft_map:default" : view.groupOptions().getFirst().id();
            return new WaypointEditorState(Optional.empty(), "", color, icon, group,
                    view.dimensionId(), x, y, z, true, false, false);
        }

        private static WaypointEditorState edit(MapUiModel.WaypointView waypoint) {
            return new WaypointEditorState(
                    Optional.of(waypoint.id()),
                    waypoint.name(),
                    waypoint.colorArgb(),
                    waypoint.iconId(),
                    waypoint.groupId(),
                    waypoint.dimensionId(),
                    waypoint.x(),
                    waypoint.y(),
                    waypoint.z(),
                    waypoint.visible(),
                    waypoint.favorite(),
                    waypoint.deathPoint()
            );
        }
    }

    record ModalRect(int left, int top, int right, int bottom) {
        static ModalRect editor(int screenWidth, int screenHeight) {
            int margin = screenHeight < 240 ? MapUiTheme.SPACE_4 : MapUiTheme.SPACE_12;
            int width = Math.min(430, Math.max(260, screenWidth - margin * 2));
            int height = Math.min(232, Math.max(1, screenHeight - margin * 2));
            return centered(screenWidth, screenHeight, width, height);
        }

        static ModalRect confirm(int screenWidth, int screenHeight) {
            int margin = screenHeight < 180 ? MapUiTheme.SPACE_4 : MapUiTheme.SPACE_8;
            int width = Math.min(360, Math.max(240, screenWidth - margin * 2));
            int height = Math.min(130, Math.max(1, screenHeight - margin * 2));
            return centered(screenWidth, screenHeight, width, height);
        }

        static ModalRect centered(int screenWidth, int screenHeight, int width, int height) {
            int left = (screenWidth - width) / 2;
            int top = (screenHeight - height) / 2;
            return new ModalRect(left, top, left + width, top + height);
        }

        int width() {
            return right - left;
        }
    }

    record EditorLayout(
            ModalRect modal,
            int contentLeft,
            int contentWidth,
            int nameY,
            int coordinatesY,
            int coordinateWidth,
            int pasteX,
            int pasteWidth,
            int primaryOptionsY,
            int secondaryOptionsY,
            int footerY
    ) {
        static EditorLayout calculate(ModalRect modal) {
            int contentLeft = modal.left() + MapUiTheme.SPACE_12;
            int contentWidth = modal.width() - MapUiTheme.SPACE_12 * 2;
            int nameY = modal.top() + 26;
            int coordinatesY = nameY + 26;
            int requestedPasteWidth = Math.min(82, Math.max(60, contentWidth / 4));
            int coordinateWidth = Math.max(1,
                    (contentWidth - requestedPasteWidth - MapUiTheme.SPACE_12) / 3);
            int pasteX = contentLeft + (coordinateWidth + MapUiTheme.SPACE_4) * 3;
            int pasteWidth = contentLeft + contentWidth - pasteX;
            int primaryOptionsY = coordinatesY + 26;
            int secondaryOptionsY = primaryOptionsY + 26;
            int footerY = modal.bottom() - MapUiTheme.CONTROL_HEIGHT - MapUiTheme.SPACE_4;
            return new EditorLayout(modal, contentLeft, contentWidth, nameY, coordinatesY,
                    coordinateWidth, pasteX, pasteWidth,
                    primaryOptionsY, secondaryOptionsY, footerY);
        }

        int coordinateCellX(int index) {
            if (index < 0 || index > 2) {
                throw new IllegalArgumentException("coordinate index must be between 0 and 2");
            }
            return contentLeft + (coordinateWidth + MapUiTheme.SPACE_4) * index;
        }

        int coordinateFieldX(int index) {
            return coordinateCellX(index) + COORDINATE_AXIS_LABEL_WIDTH;
        }

        int coordinateFieldWidth() {
            return Math.max(1, coordinateWidth - COORDINATE_AXIS_LABEL_WIDTH);
        }
    }

    record PickerLayout(
            ModalRect modal,
            int contentLeft,
            int contentTop,
            int searchY,
            int contentWidth,
            int footerY,
            int columns,
            int rows,
            int cellWidth
    ) {
        private static final int ROW_STRIDE = MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_2;

        static PickerLayout color(int screenWidth, int screenHeight) {
            return calculate(screenWidth, screenHeight, 2, false);
        }

        static PickerLayout group(int screenWidth, int screenHeight) {
            return calculate(screenWidth, screenHeight, screenWidth >= 420 ? 2 : 1, true);
        }

        private static PickerLayout calculate(
                int screenWidth,
                int screenHeight,
                int columns,
                boolean searchable
        ) {
            int margin = screenHeight < 240 ? MapUiTheme.SPACE_4 : MapUiTheme.SPACE_12;
            int modalWidth = Math.min(430, Math.max(260, screenWidth - margin * 2));
            int modalHeight = Math.min(250, Math.max(1, screenHeight - margin * 2));
            ModalRect modal = ModalRect.centered(screenWidth, screenHeight, modalWidth, modalHeight);
            int contentLeft = modal.left() + MapUiTheme.SPACE_12;
            int contentWidth = modal.width() - MapUiTheme.SPACE_12 * 2;
            int searchY = modal.top() + 28;
            int contentTop = searchY + (searchable ? MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4 : 0);
            int footerY = modal.bottom() - MapUiTheme.CONTROL_HEIGHT - MapUiTheme.SPACE_4;
            int rows = Math.max(1, (footerY - MapUiTheme.SPACE_4 - contentTop) / ROW_STRIDE);
            int cellWidth = (contentWidth - MapUiTheme.SPACE_4 * (columns - 1)) / columns;
            return new PickerLayout(modal, contentLeft, contentTop, searchY, contentWidth, footerY,
                    columns, rows, cellWidth);
        }

        int pageSize() {
            return Math.max(1, columns * rows);
        }

        int rowStride() {
            return ROW_STRIDE;
        }
    }

    record DrawerControlsLayout(
            boolean shortHeight,
            int actionY,
            int secondaryY,
            int searchY,
            int filterY
    ) {
        static DrawerControlsLayout calculate(Layout layout) {
            boolean shortHeight = layout.drawerBottom() - layout.drawerTop() < 180;
            int actionY = layout.drawerTop() + 30;
            int secondaryY = shortHeight
                    ? -1
                    : actionY + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            int searchY = shortHeight
                    ? actionY + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4
                    : secondaryY + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            int filterY = shortHeight
                    ? -1
                    : searchY + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            return new DrawerControlsLayout(shortHeight, actionY, secondaryY, searchY, filterY);
        }
    }

    record Layout(
            boolean compact,
            int mapLeft,
            int mapTop,
            int mapRight,
            int mapBottom,
            int drawerLeft,
            int drawerTop,
            int drawerRight,
            int drawerBottom,
            int drawerListTop
    ) {
        static Layout calculate(int width, int height, boolean drawerOpen) {
            boolean compact = width < 620 || height < 330;
            int outer = MapUiTheme.SPACE_8;
            int mapTop = MapUiTheme.HEADER_HEIGHT + 30;
            int mapBottom = Math.max(mapTop + 32, height - 28);
            int drawerWidth = !drawerOpen
                    ? 0
                    : compact
                    ? Math.min(220, Math.max(1, width - 24))
                    : Math.min(220, Math.max(1, width * 3 / 10));
            int drawerLeft = compact ? 12 : outer;
            int drawerRight = drawerLeft + drawerWidth;
            int mapLeft = drawerOpen && !compact ? drawerRight + MapUiTheme.SPACE_8 : outer;
            int mapRight = Math.max(mapLeft + 32, width - outer);
            int drawerTop = MapUiTheme.HEADER_HEIGHT + 4;
            int drawerBottom = Math.max(drawerTop + 100, height - outer);
            boolean shortDrawer = drawerBottom - drawerTop < 180;
            int preferredListTop = drawerTop + (shortDrawer ? 78 : 136);
            int listTop = Math.min(preferredListTop, drawerBottom - 54);
            return new Layout(
                    compact,
                    mapLeft,
                    mapTop,
                    mapRight,
                    mapBottom,
                    drawerLeft,
                    drawerTop,
                    drawerRight,
                    drawerBottom,
                    listTop
            );
        }

        private static Layout empty() {
            return calculate(320, 240, false);
        }

        int mapWidth() {
            return Math.max(1, mapRight - mapLeft);
        }

        int mapHeight() {
            return Math.max(1, mapBottom - mapTop);
        }

        private double mapCenterX() {
            return (mapLeft + mapRight) * 0.5D;
        }

        private double mapCenterY() {
            return (mapTop + mapBottom) * 0.5D;
        }

        private boolean mapContains(double x, double y) {
            return x >= mapLeft && x < mapRight && y >= mapTop && y < mapBottom;
        }

        int drawerWidth() {
            return Math.max(0, drawerRight - drawerLeft);
        }

        private boolean drawerContains(double x, double y) {
            return x >= drawerLeft && x < drawerRight && y >= drawerTop && y < drawerBottom;
        }
    }
}
