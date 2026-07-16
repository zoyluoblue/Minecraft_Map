package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.render.WaypointMarkerRenderer;
import com.zoyluo.minecraftmap.client.ui.MapUiController;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTexts;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import com.zoyluo.minecraftmap.waypoint.CoordinateParser;
import com.zoyluo.minecraftmap.waypoint.WaypointData;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.PressableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;

/** Responsive coordinate and waypoint manager opened by the configurable B shortcut. */
public final class CoordinateManagerScreen extends Screen {
    private static final String FILTER_ALL = "@all";
    private static final String FILTER_FAVORITES = "@favorites";
    private static final int ROW_HEIGHT = 25;
    private static final int ROW_WIDGET_HEIGHT = ROW_HEIGHT - 2;
    private static final int STATUS_HEIGHT = 9;
    private static final int REFRESH_TICKS = 5;
    private static final int LIST_SCROLLBAR_WIDTH = 6;
    private static final int LIST_SCROLLBAR_HIT_PADDING = 2;
    private static final int LIST_SCROLLBAR_MIN_THUMB_HEIGHT = 18;
    private static final long DOUBLE_CLICK_MILLIS = 300L;

    private final Screen parent;
    private final MapUiController controller;
    private final LinkedHashSet<UUID> selected = new LinkedHashSet<>();
    private final LinkedHashSet<UUID> pendingDeleteIds = new LinkedHashSet<>();

    private MapUiModel.WorldMapView view;
    private Layout layout = Layout.empty();
    private String search = "";
    private String groupFilter = FILTER_ALL;
    private String dimensionFilter = FILTER_ALL;
    private Sort sort = Sort.DISTANCE;
    private UUID primaryId;
    private int listScroll;
    private boolean draggingListScrollbar;
    private double listScrollbarDragOffset;
    private UUID requestedListFocusId;
    private boolean requestedListCheckboxFocus;
    private ClickableWidget requestedListFocusWidget;
    private ClickableWidget requestedInitialFocusWidget;
    private final EnumMap<FocusAnchor, ClickableWidget> focusAnchors = new EnumMap<>(FocusAnchor.class);
    private FocusAnchor requestedFocusAnchor = FocusAnchor.NONE;
    private FocusAnchor overlayReturnAnchor = FocusAnchor.NONE;
    private FocusAnchor editorPopupReturnAnchor = FocusAnchor.NONE;
    private UUID overlayReturnFocusId;
    private boolean overlayReturnCheckboxFocus;
    private UUID lastClickedWaypointId;
    private long lastWaypointClickMillis;
    private boolean sessionStateLoaded;
    private String sessionStateProfileId = "";
    private int tickCounter;
    private boolean searchDirty;
    private int structureHash;
    private TextFieldWidget searchField;
    private Overlay overlay = Overlay.NONE;
    private Editor editor;
    private UUID duplicateId;
    private TeleportTarget teleportTarget;
    private boolean teleportReturnsToEditor;
    private boolean teleportReturnsToCompactDetails;
    private boolean deleteReturnsToCompactDetails;
    private MapUiModel.ActionResult localResult;
    private FocusSurface localResultSurface;
    private int resultTicks;
    private int pickerPage;
    private GroupPickerPurpose groupPickerPurpose = GroupPickerPurpose.FILTER;

    private TextFieldWidget nameField;
    private TextFieldWidget xField;
    private TextFieldWidget yField;
    private TextFieldWidget zField;
    private TextFieldWidget editorPickerSearchField;
    private TextFieldWidget newGroupField;
    private TextFieldWidget renameGroupField;
    private String newGroupDraft = "";
    private String renameGroupDraft = "";
    private ButtonWidget editorSaveButton;
    private ButtonWidget editorTeleportButton;
    private ButtonWidget teleportConfirmButton;
    private EditorPage editorPage = EditorPage.POSITION;
    private EditorPopup editorPopup = EditorPopup.NONE;
    private String editorPickerSearch = "";
    private int editorPickerScroll;
    private boolean editorPickerSearchDirty;
    private int customColorOriginal;
    private int customRed;
    private int customGreen;
    private int customBlue;
    private long activeWaypointOperationId;
    private PendingWaypointUiAction pendingWaypointUiAction = PendingWaypointUiAction.NONE;
    private FocusAnchor pendingWaypointFocusAnchor = FocusAnchor.NONE;

    // The runtime reuses the validated waypoint list until its revision changes. Cache the
    // expensive 10k-item filter/sort by list identity and the small set of view inputs.
    private List<MapUiModel.WaypointView> filteredCache = List.of();
    private List<MapUiModel.WaypointView> filteredSource;
    private String cachedSearch = "";
    private String cachedGroupFilter = "";
    private String cachedDimensionFilter = "";
    private Sort cachedSort;
    private String cachedPlayerDimension = "";
    private double cachedPlayerX = Double.NaN;
    private double cachedPlayerY = Double.NaN;
    private double cachedPlayerZ = Double.NaN;
    private List<MapUiModel.WaypointView> primarySource;
    private List<MapUiModel.WaypointView> availabilitySource;
    private UUID cachedPrimaryId;
    private MapUiModel.WaypointView cachedPrimary;
    private List<MapUiModel.WaypointView> groupStatsSource;
    private List<MapUiModel.WaypointOption> cachedGroupOptions = List.of();
    private List<String> cachedGroupFilters = List.of(FILTER_ALL, FILTER_FAVORITES);
    private Map<String, Integer> cachedGroupCounts = Map.of();
    private Map<String, String> cachedGroupSearchTexts = Map.of();
    private Map<String, String> cachedDimensionSearchTexts = Map.of();
    private Map<String, String> cachedDimensionSortTexts = Map.of();

    public CoordinateManagerScreen(Screen parent, MapUiController controller) {
        super(Text.translatable("screen.minecraft_map.coordinates.title"));
        this.parent = parent;
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    @Override
    protected void init() {
        refreshPreferences();
        refreshView(false);
        restoreSessionState();
        layout = Layout.calculate(width, height, contextualFooterVisible());
        rebuildWidgets();
    }

    @Override
    public void tick() {
        tickCounter++;
        consumeOwnedWaypointMutationResult();
        if (resultTicks > 0 && --resultTicks == 0) {
            clearLocalResult();
        }
        if (searchDirty && overlay == Overlay.NONE) {
            searchDirty = false;
            rebuildWidgets(true);
            if (searchField != null) {
                searchField.setFocused(true);
            }
        }
        if (editorPickerSearchDirty && overlay == Overlay.EDITOR && editorPopup == EditorPopup.GROUP) {
            editorPickerSearchDirty = false;
            rebuildWidgets();
            if (editorPickerSearchField != null) {
                editorPickerSearchField.setFocused(true);
            }
        }
        if (tickCounter % REFRESH_TICKS == 0 && activeWaypointOperationId == 0L) {
            refreshView(true);
            if (overlay == Overlay.EDITOR) {
                refreshEditorTeleportState();
            } else if (overlay == Overlay.TELEPORT_CONFIRM) {
                refreshTeleportConfirmState();
            }
        }
        super.tick();
        clearDetachedFocus();
        applyRequestedInitialFocus();
        applyRequestedListFocus();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        if (overlay != Overlay.NONE) {
            // Modal screens own the full semantic surface. Drawing the underlying page here makes
            // high GUI-scale labels bleed through the editor and creates duplicate narration.
            context.fill(0, 0, width, height, 0xFF0A0D12);
            renderOverlay(context);
            return;
        }
        context.fill(0, 0, width, height, MapUiTheme.BACKDROP);
        MapUiTheme.panel(context, layout.headerLeft(), layout.headerTop(), layout.headerRight(), layout.headerBottom());
        MapUiTheme.panel(context, layout.listLeft(), layout.contentTop(), layout.listRight(), layout.contentBottom());
        if (!layout.compact()) {
            MapUiTheme.panel(context, layout.detailsLeft(), layout.contentTop(), layout.detailsRight(), layout.contentBottom());
        }
        if (layout.footerVisible()) {
            MapUiTheme.panel(context, layout.headerLeft(), layout.footerTop(), layout.headerRight(), layout.footerBottom());
        }
        renderHeader(context);
        renderList(context, mouseX, mouseY);
        if (!layout.compact()) {
            renderDetails(context);
        }
        renderStatus(context);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (overlay == Overlay.EDITOR && editorPopup != EditorPopup.NONE && verticalAmount != 0.0D) {
            return scrollEditorPopup(verticalAmount);
        }
        if (overlay != Overlay.NONE || activeWaypointOperationId != 0L || view == null
                || !layout.listContains(mouseX, mouseY) || verticalAmount == 0.0D) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        setListScroll(listScroll - (int) Math.signum(verticalAmount));
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                && (overlay != Overlay.NONE || children().stream().noneMatch(child ->
                child instanceof WaypointRowWidget row && row.isMouseOver(mouseX, mouseY)))) {
            lastClickedWaypointId = null;
            lastWaypointClickMillis = 0L;
        }
        if (overlay == Overlay.EDITOR && editorPopup != EditorPopup.NONE) {
            EditorLayout editorLayout = EditorLayout.calculate(width, height, editorPage);
            if (!editorLayout.popup.contains(mouseX, mouseY)) {
                closeEditorPopup();
                return true;
            }
            FocusSurface previousSurface = focusSurface();
            boolean handled = super.mouseClicked(mouseX, mouseY, button);
            repairFocusAfterDispatch(previousSurface, mouseX, mouseY);
            return handled || editorLayout.popup.contains(mouseX, mouseY);
        }
        if (overlay == Overlay.NONE && activeWaypointOperationId == 0L
                && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            ListScrollbarGeometry scrollbar = listScrollbarGeometry();
            if (scrollbar.trackContains(mouseX, mouseY)) {
                if (scrollbar.scrollable() && scrollbar.thumbContains(mouseX, mouseY)) {
                    draggingListScrollbar = true;
                    listScrollbarDragOffset = mouseY - scrollbar.thumbTop();
                } else if (scrollbar.scrollable()) {
                    int direction = mouseY < scrollbar.thumbTop() ? -1 : 1;
                    setListScroll(listScroll + direction * Math.max(1, visibleRows()));
                }
                return true;
            }
        }
        FocusSurface previousSurface = focusSurface();
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        repairFocusAfterDispatch(previousSurface, mouseX, mouseY);
        return handled;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingListScrollbar && overlay == Overlay.NONE) {
            ListScrollbarGeometry scrollbar = listScrollbarGeometry();
            setListScroll(scrollbar.scrollForPointer(mouseY, listScrollbarDragOffset));
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingListScrollbar) {
            draggingListScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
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
        if (overlay == Overlay.EDITOR && editorPopup == EditorPopup.NEW_GROUP
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && shouldSubmitFormOnEnter(newGroupField != null, getFocused() != null,
                getFocused() instanceof TextFieldWidget)) {
            confirmNewGroupDraft();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && overlay != Overlay.NONE) {
            if (overlay == Overlay.EDITOR && editorPopup != EditorPopup.NONE) {
                closeEditorPopup();
            } else if (overlay == Overlay.TELEPORT_CONFIRM) {
                cancelTeleport();
            } else if (overlay == Overlay.DELETE_CONFIRM) {
                cancelDelete();
            } else if (overlay == Overlay.DUPLICATE) {
                clearLocalResult();
                duplicateId = null;
                overlay = Overlay.EDITOR;
                requestedFocusAnchor = FocusAnchor.EDITOR_SAVE;
                rebuildWidgets();
            } else {
                closeOverlay();
            }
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
                return true;
            } catch (IllegalArgumentException ignored) {
                // A single numeric value remains a normal per-axis paste.
            }
        }
        if (overlay == Overlay.GROUP_RENAME
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && shouldSubmitFormOnEnter(renameGroupField != null, getFocused() != null,
                getFocused() instanceof TextFieldWidget)) {
            confirmGroupRename();
            return true;
        }
        if (overlay == Overlay.EDITOR
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && shouldSubmitFormOnEnter(editorSaveButton != null && editorSaveButton.active,
                getFocused() != null, getFocused() instanceof TextFieldWidget)) {
            saveEditor(false, Optional.empty());
            return true;
        }
        if (overlay == Overlay.NONE && getFocused() instanceof TextFieldWidget) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (overlay == Overlay.NONE && listOwnsKeyboardShortcut() && handleListKeyPressed(keyCode)) {
            return true;
        }
        FocusSurface previousSurface = focusSurface();
        ClickableWidget previousFocus = getFocused() instanceof ClickableWidget widget ? widget : null;
        double focusX = previousFocus == null ? Double.NaN : previousFocus.getX() + previousFocus.getWidth() / 2.0D;
        double focusY = previousFocus == null ? Double.NaN : previousFocus.getY() + previousFocus.getHeight() / 2.0D;
        boolean handled = super.keyPressed(keyCode, scanCode, modifiers);
        repairFocusAfterDispatch(previousSurface, focusX, focusY);
        return handled;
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
        controller.waypointPanelClosed();
        if (client != null) {
            client.setScreen(parent);
        }
    }

    private void refreshView(boolean rebuildIfChanged) {
        try {
            MapUiModel.WorldMapView refreshed = controller.worldMapView();
            view = refreshed;
            if (sessionStateLoaded && !Objects.equals(sessionStateProfileId, refreshed.profileId())) {
                sessionStateLoaded = false;
                selected.clear();
                primaryId = null;
                listScroll = 0;
                restoreSessionState();
            }
            boolean closedOverlay = false;
            boolean reconcileWaypointState = waypointStateReconciliationAllowed(activeWaypointOperationId);
            if (availabilitySource != refreshed.waypoints()) {
                availabilitySource = refreshed.waypoints();
                if (reconcileWaypointState) {
                    Set<UUID> available = refreshed.waypoints().stream().map(MapUiModel.WaypointView::id)
                            .collect(java.util.stream.Collectors.toSet());
                    selected.retainAll(available);
                    pendingDeleteIds.retainAll(available);
                    if (overlay == Overlay.DELETE_CONFIRM && pendingDeleteIds.isEmpty()) {
                        overlay = Overlay.NONE;
                        deleteReturnsToCompactDetails = false;
                        closedOverlay = true;
                    }
                    if (primaryId != null && !available.contains(primaryId)) {
                        primaryId = null;
                        if (overlay == Overlay.COMPACT_DETAILS) {
                            overlay = Overlay.NONE;
                            closedOverlay = true;
                        }
                    }
                }
            }
            boolean invalidGroupOverlay = (overlay == Overlay.GROUP_RENAME && !renamableFilteredGroup())
                    || (overlay == Overlay.GROUP_DELETE_CONFIRM && !deletableFilteredGroup());
            if (reconcileWaypointState && invalidGroupOverlay) {
                overlay = Overlay.NONE;
                renameGroupDraft = "";
                closedOverlay = true;
            }
            if (closedOverlay) {
                queueOverlayReturnTarget();
            }
            int nextHash = calculateStructureHash();
            if (rebuildIfChanged && nextHash != structureHash && overlay == Overlay.NONE) {
                structureHash = nextHash;
                rebuildWidgets();
            } else {
                structureHash = nextHash;
            }
        } catch (RuntimeException failure) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.coordinates.error.unavailable"));
        }
    }

    private void rebuildWidgets() {
        rebuildWidgets(false);
    }

    private void rebuildWidgets(boolean preserveSearch) {
        normalizeOverlayBeforeRebuild();
        if (overlay == Overlay.NONE && requestedListFocusId == null) {
            requestFocusedListWidgetAfterRebuild();
        }
        TextFieldWidget retainedSearch = (preserveSearch || getFocused() == searchField)
                && overlay == Overlay.NONE ? searchField : null;
        clearChildren();
        focusAnchors.clear();
        requestedListFocusWidget = null;
        requestedInitialFocusWidget = null;
        searchField = retainedSearch;
        nameField = null;
        xField = null;
        yField = null;
        zField = null;
        editorPickerSearchField = null;
        newGroupField = null;
        renameGroupField = null;
        editorSaveButton = null;
        editorTeleportButton = null;
        teleportConfirmButton = null;
        layout = Layout.calculate(width, height, contextualFooterVisible());
        if (overlay == Overlay.NONE) {
            ensureRequestedListFocusVisible();
        }
        if (overlay != Overlay.NONE) {
            addOverlayWidgets();
            resolveMissingFocusAnchor();
            disableWidgetsWhileWaypointSavePending();
            structureHash = calculateStructureHash();
            return;
        }
        addHeaderWidgets();
        addFilterWidgets();
        addWaypointRows();
        if (!layout.compact()) {
            addDetailWidgets();
        }
        addFooterWidgets();
        resolveMissingFocusAnchor();
        disableWidgetsWhileWaypointSavePending();
        structureHash = calculateStructureHash();
    }

    private void normalizeOverlayBeforeRebuild() {
        if (!waypointStateReconciliationAllowed(activeWaypointOperationId)) {
            return;
        }
        boolean invalidCompactDetails = compactDetailsOverlayInvalid(
                overlay == Overlay.COMPACT_DETAILS,
                layout.compact(),
                primaryWaypoint().isPresent()
        );
        boolean invalidGroupRename = overlay == Overlay.GROUP_RENAME && !renamableFilteredGroup();
        boolean invalidGroupDelete = overlay == Overlay.GROUP_DELETE_CONFIRM && !deletableFilteredGroup();
        if (!invalidCompactDetails && !invalidGroupRename && !invalidGroupDelete) {
            return;
        }
        boolean retainResponsiveDetailResult = responsiveDetailResultMovesToMain(
                overlay == Overlay.COMPACT_DETAILS,
                layout.compact(),
                primaryWaypoint().isPresent(),
                currentLocalResult() != null
        );
        overlay = Overlay.NONE;
        renameGroupDraft = "";
        if (retainResponsiveDetailResult) {
            localResultSurface = focusSurface();
        } else {
            clearLocalResult();
        }
        queueOverlayReturnTarget();
    }

    private int calculateStructureHash() {
        if (view == null) {
            return Objects.hash(search, groupFilter, dimensionFilter, sort, selected, primaryId, width, height);
        }
        return Objects.hash(
                view.status(), view.profileId(), view.dimensionId(), view.privacyMode(),
                view.fairPlay(), view.canUndoWaypointDelete(),
                System.identityHashCode(view.waypoints()), view.groupOptions(),
                coordinateBucket(view.actualPlayerX()), coordinateBucket(view.actualPlayerY()),
                coordinateBucket(view.actualPlayerZ()),
                search, groupFilter, dimensionFilter, sort, selected, primaryId, width, height
        );
    }

    private void disableWidgetsWhileWaypointSavePending() {
        if (!waypointWidgetsLocked(activeWaypointOperationId)) {
            return;
        }
        children().forEach(element -> {
            if (element instanceof ClickableWidget widget) {
                widget.active = false;
            }
        });
    }

    static boolean waypointWidgetsLocked(long operationId) {
        return operationId != 0L;
    }

    static boolean waypointStateReconciliationAllowed(long operationId) {
        return operationId == 0L;
    }

    private void addHeaderWidgets() {
        int gap = MapUiTheme.SPACE_4;
        int actionCount = layout.compact() ? 4 : 5;
        int available = layout.headerRight() - layout.headerLeft() - MapUiTheme.SPACE_16;
        int buttonWidth = layout.compact()
                ? Math.max(42, (available - gap * (actionCount - 1)) / actionCount)
                : 68;
        int y = layout.compact() ? layout.headerTop() + 24 : layout.headerTop() + 14;
        int x = layout.compact()
                ? layout.headerLeft() + MapUiTheme.SPACE_8
                : layout.headerRight() - MapUiTheme.SPACE_8
                - buttonWidth * actionCount - gap * (actionCount - 1);

        ButtonWidget copy = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.action.copy_current"), ignored -> copyCurrent())
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        copy.active = view != null && !view.privacyMode();
        if (view != null && view.privacyMode()) {
            copy.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.privacy.copy_disabled")));
        }
        x += buttonWidth + gap;
        ButtonWidget saveCurrent = registerFocusAnchor(FocusAnchor.HEADER_SAVE_CURRENT,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.action.save_current"), ignored -> openCurrentEditor())
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build()));
        saveCurrent.active = interactive();
        x += buttonWidth + gap;
        ButtonWidget add = registerFocusAnchor(FocusAnchor.HEADER_ADD_CUSTOM,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.action.add_custom"), ignored -> openCustomEditor())
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build()));
        add.active = interactive() && view != null && !view.privacyMode();
        if (!add.active && view != null && view.privacyMode()) {
            add.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.coordinates.privacy.manual_disabled")));
        }
        x += buttonWidth + gap;
        if (!layout.compact()) {
            ButtonWidget settings = addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.action.settings"),
                            ignored -> client.setScreen(new SettingsScreen(this, controller)))
                    .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
            settings.active = activeWaypointOperationId == 0L;
            x += buttonWidth + gap;
        }
        ButtonWidget close = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.close"), ignored -> close())
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
        close.active = activeWaypointOperationId == 0L;
    }

    private void addFilterWidgets() {
        UiRect searchBounds = layout.searchBounds();
        int x = searchBounds.left();
        int y = searchBounds.top();
        int available = searchBounds.width();
        if (searchField == null) {
            searchField = new TextFieldWidget(textRenderer, x, y, available, MapUiTheme.CONTROL_HEIGHT,
                    Text.translatable("screen.minecraft_map.coordinates.search"));
            searchField.setMaxLength(64);
            searchField.setPlaceholder(Text.translatable("screen.minecraft_map.coordinates.search.placeholder"));
            searchField.setText(search);
            searchField.setChangedListener(value -> {
                if (!Objects.equals(search, value)) {
                    selected.clear();
                    primaryId = null;
                }
                search = value;
                listScroll = 0;
                saveSessionState();
                searchDirty = true;
            });
        } else {
            searchField.setX(x);
            searchField.setY(y);
            searchField.setWidth(available);
        }
        addDrawableChild(searchField);

        UiRect selectAllBounds = layout.selectAllBounds();
        boolean collapsedFilterReset = hiddenFilterResetVisible(
                layout.filtersVisible(),
                FILTER_ALL.equals(groupFilter),
                FILTER_ALL.equals(dimensionFilter)
        );
        if (collapsedFilterReset) {
            UiRect resetBounds = splitToolbarActionBounds(selectAllBounds, true);
            ButtonWidget reset = addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.coordinates.action.clear_filters.short"),
                            ignored -> clearHiddenFilters())
                    .dimensions(resetBounds.left(), resetBounds.top(),
                            resetBounds.width(), resetBounds.height()).build());
            reset.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.action.clear_filters")));
            selectAllBounds = splitToolbarActionBounds(selectAllBounds, false);
        }
        ButtonWidget selectAll = addDrawableChild(ButtonWidget.builder(
                        Text.translatable(layout.compact()
                                ? "screen.minecraft_map.coordinates.action.select_all.short"
                                : "screen.minecraft_map.coordinates.action.select_all"),
                        ignored -> selectAll())
                .dimensions(selectAllBounds.left(), selectAllBounds.top(),
                        selectAllBounds.width(), selectAllBounds.height()).build());
        selectAll.active = interactive() && view != null && filteredWaypoints().stream()
                .anyMatch(waypoint -> !waypoint.deathPoint() && !selected.contains(waypoint.id()));
        if (layout.compact()) {
            selectAll.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.action.select_all")));
        }

        if (!layout.filtersVisible()) {
            return;
        }
        UiRect groupBounds = layout.filterBounds(0);
        registerFocusAnchor(FocusAnchor.FILTER_GROUP, addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.filter.group", groupFilterText()),
                        ignored -> openGroupFilterPicker())
                .dimensions(groupBounds.left(), groupBounds.top(),
                        groupBounds.width(), groupBounds.height()).build()));
        UiRect dimensionBounds = layout.filterBounds(1);
        ButtonWidget dimension = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.filter.dimension", dimensionFilterText()),
                        ignored -> cycleDimensionFilter())
                .dimensions(dimensionBounds.left(), dimensionBounds.top(),
                        dimensionBounds.width(), dimensionBounds.height()).build());
        dimension.active = view != null;
        UiRect sortBounds = layout.filterBounds(2);
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.sort",
                                Text.translatable(effectiveSort().key)),
                        ignored -> {
                            sort = nextAvailableSort();
                            listScroll = 0;
                            saveSessionState();
                            rebuildWidgets();
                        })
                .dimensions(sortBounds.left(), sortBounds.top(),
                        sortBounds.width(), sortBounds.height()).build());
    }

    static boolean hiddenFilterResetVisible(
            boolean filtersVisible,
            boolean groupFilterDefault,
            boolean dimensionFilterDefault
    ) {
        return !filtersVisible && (!groupFilterDefault || !dimensionFilterDefault);
    }

    static UiRect splitToolbarActionBounds(UiRect bounds, boolean leading) {
        int gap = 2;
        int leadingWidth = Math.max(1, (bounds.width() - gap) / 2);
        return leading
                ? UiRect.sized(bounds.left(), bounds.top(), leadingWidth, bounds.height())
                : new UiRect(bounds.left() + leadingWidth + gap, bounds.top(), bounds.right(), bounds.bottom());
    }

    private void clearHiddenFilters() {
        groupFilter = FILTER_ALL;
        dimensionFilter = FILTER_ALL;
        selected.clear();
        primaryId = null;
        listScroll = 0;
        saveSessionState();
        requestedFocusAnchor = FocusAnchor.FILTER_GROUP;
        rebuildWidgets();
    }

    private void addWaypointRows() {
        if (view == null) {
            return;
        }
        List<MapUiModel.WaypointView> values = filteredWaypoints();
        listScroll = clamp(listScroll, 0, Math.max(0, values.size() - visibleRows()));
        int end = Math.min(values.size(), listScroll + visibleRows());
        int x = layout.listLeft() + MapUiTheme.SPACE_6;
        int y = layout.listRowsTop();
        int rowRight = layout.scrollbarLeft() - MapUiTheme.SPACE_4;
        for (int index = listScroll; index < end; index++) {
            MapUiModel.WaypointView waypoint = values.get(index);
            SelectionCheckboxWidget check = addDrawableChild(new SelectionCheckboxWidget(
                    x, y, 22, ROW_WIDGET_HEIGHT, waypoint
            ));
            check.active = interactive() && !waypoint.deathPoint();
            WaypointRowWidget row = addDrawableChild(new WaypointRowWidget(
                    x + 24, y, Math.max(1, rowRight - x - 24), ROW_WIDGET_HEIGHT, waypoint
            ));
            if (waypoint.id().equals(requestedListFocusId)) {
                // Mouse callbacks rebuild this screen before ParentElement finishes updating its
                // focus. Keep the new widget pending and apply it on the next screen tick, after
                // the originating event stack can no longer restore the removed child.
                requestedListFocusWidget = requestedListCheckboxFocus ? check : row;
            }
            y += ROW_HEIGHT;
        }
    }

    private void addDetailWidgets() {
        Optional<MapUiModel.WaypointView> selectedWaypoint = primaryWaypoint();
        if (selectedWaypoint.isEmpty()) {
            return;
        }
        MapUiModel.WaypointView waypoint = selectedWaypoint.orElseThrow();
        int x = layout.detailsLeft() + MapUiTheme.SPACE_8;
        int widthAvailable = layout.detailsWidth() - MapUiTheme.SPACE_16;
        int half = (widthAvailable - MapUiTheme.SPACE_4) / 2;
        int y = layout.detailsBottom() - 76;

        ButtonWidget edit = registerFocusAnchor(FocusAnchor.DETAIL_EDIT,
                addDrawableChild(ButtonWidget.builder(
                                Text.translatable("screen.minecraft_map.action.edit"), ignored -> {
                                    overlayReturnAnchor = FocusAnchor.DETAIL_EDIT;
                                    openEditEditor(waypoint);
                                })
                        .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build()));
        edit.active = interactive() && !waypoint.deathPoint();
        ButtonWidget teleport = registerFocusAnchor(FocusAnchor.DETAIL_TELEPORT,
                addDrawableChild(ButtonWidget.builder(
                                Text.translatable("screen.minecraft_map.action.teleport"), ignored -> {
                                    overlayReturnAnchor = FocusAnchor.DETAIL_TELEPORT;
                                    requestWaypointTeleport(waypoint);
                                })
                        .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build()));
        teleport.active = interactive() && waypoint.teleportEnabled();
        waypoint.teleportDisabledReasonKey().ifPresent(key -> teleport.setTooltip(Tooltip.of(Text.translatable(key))));

        y += 24;
        ButtonWidget copy = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.copy_coordinates"), ignored -> copyWaypoint(waypoint))
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build());
        copy.active = view != null && !view.privacyMode();
        ButtonWidget favorite = registerFocusAnchor(FocusAnchor.DETAIL_FAVORITE,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable(waypoint.favorite()
                                ? "screen.minecraft_map.coordinates.action.unfavorite"
                                : "screen.minecraft_map.coordinates.action.favorite"),
                        ignored -> setFavorite(Set.of(waypoint.id()), !waypoint.favorite(),
                                FocusAnchor.DETAIL_FAVORITE))
                .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build()));
        favorite.active = interactive() && !waypoint.deathPoint();

        y += 24;
        ButtonWidget visibility = registerFocusAnchor(FocusAnchor.DETAIL_VISIBILITY,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable(waypoint.visible()
                                ? "screen.minecraft_map.coordinates.action.hide"
                                : "screen.minecraft_map.coordinates.action.show"),
                        ignored -> setVisibility(Set.of(waypoint.id()), !waypoint.visible(),
                                FocusAnchor.DETAIL_VISIBILITY))
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build()));
        visibility.active = interactive() && !waypoint.deathPoint();
        ButtonWidget delete = registerFocusAnchor(FocusAnchor.DETAIL_DELETE,
                addDrawableChild(ButtonWidget.builder(
                                Text.translatable("screen.minecraft_map.action.delete"), ignored -> {
                                    overlayReturnAnchor = FocusAnchor.DETAIL_DELETE;
                                    openDeleteConfirmation(Set.of(waypoint.id()));
                                })
                        .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build()));
        delete.active = interactive();
    }

    private void addFooterWidgets() {
        if (!layout.footerVisible()) {
            return;
        }
        int y = layout.footerTop() + MapUiTheme.SPACE_4;
        int x = layout.headerLeft() + MapUiTheme.SPACE_8;
        int gap = MapUiTheme.SPACE_4;
        boolean hasSelection = !selected.isEmpty();
        boolean canUndo = view != null && view.canUndoWaypointDelete();
        if (hasSelection) {
            List<MapUiModel.WaypointView> selectedValues = selectedWaypointViews();
            String visibilityKey = selectedValues.stream().anyMatch(waypoint -> !waypoint.visible())
                    ? "screen.minecraft_map.coordinates.action.show"
                    : "screen.minecraft_map.coordinates.action.hide";
            String favoriteKey = selectedValues.stream().anyMatch(waypoint -> !waypoint.favorite())
                    ? "screen.minecraft_map.coordinates.action.favorite"
                    : "screen.minecraft_map.coordinates.action.unfavorite";
            int count = 6 + (canUndo ? 1 : 0);
            int widthAvailable = layout.headerRight() - MapUiTheme.SPACE_8 - x;
            int buttonWidth = Math.max(24, (widthAvailable - gap * (count - 1)) / count);
            ButtonWidget clear = addDrawableChild(ButtonWidget.builder(
                            Text.translatable("screen.minecraft_map.coordinates.selection.count.short", selected.size()),
                            ignored -> clearSelection())
                    .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT).build());
            clear.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.selection.clear", selected.size())));
            x += buttonWidth + gap;
            registerFocusAnchor(FocusAnchor.FOOTER_VISIBILITY,
                    addContextFooterButton(x, y, buttonWidth, visibilityKey,
                            ignored -> toggleVisibility()));
            x += buttonWidth + gap;
            registerFocusAnchor(FocusAnchor.FOOTER_FAVORITE,
                    addContextFooterButton(x, y, buttonWidth, favoriteKey,
                            ignored -> favoriteSelection()));
            x += buttonWidth + gap;
            registerFocusAnchor(FocusAnchor.FOOTER_MOVE_GROUP,
                    addContextFooterButton(x, y, buttonWidth,
                            "screen.minecraft_map.coordinates.action.move_group",
                            ignored -> openGroupMovePicker()));
            x += buttonWidth + gap;
            registerFocusAnchor(FocusAnchor.FOOTER_RECOLOR,
                    addContextFooterButton(x, y, buttonWidth,
                            "screen.minecraft_map.coordinates.action.recolor",
                            ignored -> openColorPicker()));
            x += buttonWidth + gap;
            registerFocusAnchor(FocusAnchor.FOOTER_DELETE,
                    addContextFooterButton(x, y, buttonWidth, "screen.minecraft_map.action.delete", ignored -> {
                        overlayReturnAnchor = FocusAnchor.FOOTER_DELETE;
                        openDeleteConfirmation();
                    }));
            if (canUndo) {
                x += buttonWidth + gap;
                registerFocusAnchor(FocusAnchor.FOOTER_UNDO,
                        addContextFooterButton(x, y, buttonWidth,
                                "screen.minecraft_map.action.undo", ignored -> undo()));
            }
            return;
        }

        List<FooterAction> actions = new ArrayList<>();
        if (renamableFilteredGroup()) {
            actions.add(new FooterAction("screen.minecraft_map.coordinates.action.rename_group",
                    FocusAnchor.FOOTER_RENAME_GROUP, this::openGroupRename));
        }
        if (deletableFilteredGroup()) {
            actions.add(new FooterAction("screen.minecraft_map.coordinates.action.delete_group",
                    FocusAnchor.FOOTER_DELETE_GROUP, this::openGroupDeleteConfirmation));
        }
        if (canUndo) {
            actions.add(new FooterAction("screen.minecraft_map.action.undo", FocusAnchor.FOOTER_UNDO, this::undo));
        }
        int widthAvailable = layout.headerRight() - MapUiTheme.SPACE_8 - x;
        int buttonWidth = Math.min(110,
                Math.max(42, (widthAvailable - gap * Math.max(0, actions.size() - 1))
                        / Math.max(1, actions.size())));
        for (FooterAction action : actions) {
            registerFocusAnchor(action.anchor(), addContextFooterButton(
                    x, y, buttonWidth, action.key(), ignored -> action.action().run()));
            x += buttonWidth + gap;
        }
    }

    private ButtonWidget addContextFooterButton(
            int x,
            int y,
            int width,
            String key,
            ButtonWidget.PressAction action
    ) {
        ButtonWidget button = addFooterButton(x, y, width, key, action);
        button.active = interactive();
        return button;
    }

    private ButtonWidget addFooterButton(int x, int y, int width, String key, ButtonWidget.PressAction action) {
        String displayKey = layout.compact() ? compactFooterKey(key) : key;
        ButtonWidget button = addDrawableChild(ButtonWidget.builder(Text.translatable(displayKey), action)
                .dimensions(x, y, width, MapUiTheme.CONTROL_HEIGHT).build());
        if (!displayKey.equals(key)) {
            button.setTooltip(Tooltip.of(Text.translatable(key)));
        }
        return button;
    }

    private static String compactFooterKey(String key) {
        return switch (key) {
            case "screen.minecraft_map.coordinates.action.select_all" ->
                    "screen.minecraft_map.coordinates.action.select_all.short";
            case "screen.minecraft_map.action.toggle_visibility" ->
                    "screen.minecraft_map.action.toggle_visibility.short";
            case "screen.minecraft_map.coordinates.action.show" ->
                    "screen.minecraft_map.coordinates.action.show.short";
            case "screen.minecraft_map.coordinates.action.hide" ->
                    "screen.minecraft_map.coordinates.action.hide.short";
            case "screen.minecraft_map.coordinates.action.favorite" ->
                    "screen.minecraft_map.coordinates.action.favorite.short";
            case "screen.minecraft_map.coordinates.action.unfavorite" ->
                    "screen.minecraft_map.coordinates.action.unfavorite.short";
            case "screen.minecraft_map.action.delete" -> "screen.minecraft_map.action.delete.short";
            case "screen.minecraft_map.action.undo" -> "screen.minecraft_map.action.undo.short";
            case "screen.minecraft_map.coordinates.action.move_group" ->
                    "screen.minecraft_map.coordinates.action.move_group.short";
            case "screen.minecraft_map.coordinates.action.recolor" ->
                    "screen.minecraft_map.coordinates.action.recolor.short";
            case "screen.minecraft_map.coordinates.action.rename_group" ->
                    "screen.minecraft_map.coordinates.action.rename_group.short";
            case "screen.minecraft_map.coordinates.action.delete_group" ->
                    "screen.minecraft_map.coordinates.action.delete_group.short";
            default -> key;
        };
    }

    private void addOverlayWidgets() {
        switch (overlay) {
            case NONE -> { }
            case COMPACT_DETAILS -> addCompactDetailWidgets();
            case EDITOR -> addEditorWidgets();
            case GROUP_RENAME -> addGroupRenameWidgets();
            case GROUP_PICKER -> addGroupPickerWidgets();
            case COLOR_PICKER -> addColorPickerWidgets();
            case DUPLICATE -> addDuplicateWidgets();
            case TELEPORT_CONFIRM -> addTeleportConfirmWidgets();
            case DELETE_CONFIRM -> addDeleteConfirmWidgets();
            case GROUP_DELETE_CONFIRM -> addGroupDeleteConfirmWidgets();
        }
        if (requestedInitialFocusWidget == null) {
            children().stream()
                    .filter(ClickableWidget.class::isInstance)
                    .map(ClickableWidget.class::cast)
                    .filter(widget -> widget.active && widget.visible)
                    .findFirst()
                    .ifPresent(this::requestInitialFocus);
        }
    }

    private void addGroupRenameWidgets() {
        if (!renamableFilteredGroup()) {
            return;
        }
        Modal modal = Modal.confirm(width, height);
        int x = modal.left() + MapUiTheme.SPACE_16;
        int widthAvailable = modal.width() - MapUiTheme.SPACE_16 * 2;
        renameGroupField = textField(
                x, modal.top() + 48, widthAvailable, 64, renameGroupDraft,
                "screen.minecraft_map.coordinates.group_rename.field", value -> renameGroupDraft = value
        );
        int y = modal.bottom() - 42;
        int half = (widthAvailable - MapUiTheme.SPACE_4) / 2;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.group_rename.confirm"),
                        ignored -> confirmGroupRename())
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> closeOverlay())
                .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void addGroupPickerWidgets() {
        List<String> groups = groupPickerPurpose == GroupPickerPurpose.FILTER
                ? groupFilters()
                : groupFilters().stream().filter(group -> !group.startsWith("@")).toList();
        addPagedPickerWidgets(
                groups.size(),
                index -> groupPickerText(groups.get(index)),
                index -> chooseGroup(groups.get(index))
        );
    }

    private void addColorPickerWidgets() {
        List<MapUiModel.WaypointOption> colors = view == null ? List.of() : view.colorOptions();
        PickerLayout picker = PickerLayout.calculate(width, height);
        int pageCount = Math.max(1, (colors.size() + picker.pageSize - 1) / picker.pageSize);
        pickerPage = clamp(pickerPage, 0, pageCount - 1);
        int start = pickerPage * picker.pageSize;
        int end = Math.min(colors.size(), start + picker.pageSize);
        for (int index = start; index < end; index++) {
            MapUiModel.WaypointOption option = colors.get(index);
            UiRect bounds = picker.option(index - start);
            ColorSwatchButton button = addDrawableChild(new ColorSwatchButton(
                    bounds.left(), bounds.top(), bounds.width(), bounds.height(),
                    Text.translatable(option.labelKey()),
                    option.colorArgb(), false, () -> chooseColor(option.colorArgb())
            ));
            button.setTooltip(Tooltip.of(Text.translatable(option.labelKey())));
        }
        addPickerFooterWidgets(picker, pageCount);
    }

    private void addPagedPickerWidgets(
            int optionCount,
            java.util.function.IntFunction<Text> label,
            java.util.function.IntConsumer choose
    ) {
        PickerLayout picker = PickerLayout.calculate(width, height);
        int pageCount = Math.max(1, (optionCount + picker.pageSize - 1) / picker.pageSize);
        pickerPage = clamp(pickerPage, 0, pageCount - 1);
        int start = pickerPage * picker.pageSize;
        int end = Math.min(optionCount, start + picker.pageSize);
        for (int index = start; index < end; index++) {
            int local = index - start;
            int optionIndex = index;
            UiRect bounds = picker.option(local);
            addDrawableChild(ButtonWidget.builder(label.apply(index), ignored -> choose.accept(optionIndex))
                    .dimensions(bounds.left(), bounds.top(), bounds.width(), bounds.height()).build());
        }
        addPickerFooterWidgets(picker, pageCount);
    }

    private void addPickerFooterWidgets(PickerLayout picker, int pageCount) {
        ButtonWidget previous = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.previous"), ignored -> {
                            pickerPage--;
                            rebuildWidgets();
                        }).dimensions(picker.previous.left(), picker.previous.top(),
                                picker.previous.width(), picker.previous.height()).build());
        previous.active = pickerPage > 0;
        ButtonWidget next = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.picker.next"), ignored -> {
                            pickerPage++;
                            rebuildWidgets();
                        }).dimensions(picker.next.left(), picker.next.top(),
                                picker.next.width(), picker.next.height()).build());
        next.active = pickerPage + 1 < pageCount;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> closeOverlay())
                .dimensions(picker.cancel.left(), picker.cancel.top(),
                        picker.cancel.width(), picker.cancel.height()).build());
    }

    private void addCompactDetailWidgets() {
        Optional<MapUiModel.WaypointView> selectedWaypoint = primaryWaypoint();
        if (selectedWaypoint.isEmpty()) {
            return;
        }
        MapUiModel.WaypointView waypoint = selectedWaypoint.orElseThrow();
        CompactDetailLayout details = CompactDetailLayout.calculate(width, height);

        ButtonWidget edit = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.edit"), ignored -> openEditEditor(waypoint))
                .dimensions(details.edit.left(), details.edit.top(), details.edit.width(), details.edit.height()).build());
        edit.active = interactive() && !waypoint.deathPoint();
        ButtonWidget teleport = registerFocusAnchor(FocusAnchor.DETAIL_TELEPORT,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.teleport"),
                        ignored -> requestWaypointTeleport(waypoint))
                .dimensions(details.teleport.left(), details.teleport.top(),
                        details.teleport.width(), details.teleport.height()).build()));
        teleport.active = interactive() && waypoint.teleportEnabled();
        waypoint.teleportDisabledReasonKey().ifPresent(
                key -> teleport.setTooltip(Tooltip.of(Text.translatable(key))));

        ButtonWidget copy = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.copy_coordinates"),
                        ignored -> copyWaypoint(waypoint))
                .dimensions(details.copy.left(), details.copy.top(), details.copy.width(), details.copy.height()).build());
        copy.active = view != null && !view.privacyMode();
        ButtonWidget favorite = registerFocusAnchor(FocusAnchor.DETAIL_FAVORITE,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable(waypoint.favorite()
                                ? "screen.minecraft_map.coordinates.action.unfavorite"
                                : "screen.minecraft_map.coordinates.action.favorite"),
                        ignored -> setFavorite(Set.of(waypoint.id()), !waypoint.favorite(),
                                FocusAnchor.DETAIL_FAVORITE))
                .dimensions(details.favorite.left(), details.favorite.top(),
                        details.favorite.width(), details.favorite.height()).build()));
        favorite.active = interactive() && !waypoint.deathPoint();

        ButtonWidget visibility = registerFocusAnchor(FocusAnchor.DETAIL_VISIBILITY,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable(waypoint.visible()
                                ? "screen.minecraft_map.coordinates.action.hide"
                                : "screen.minecraft_map.coordinates.action.show"),
                        ignored -> setVisibility(Set.of(waypoint.id()), !waypoint.visible(),
                                FocusAnchor.DETAIL_VISIBILITY))
                .dimensions(details.visibility.left(), details.visibility.top(),
                        details.visibility.width(), details.visibility.height()).build()));
        visibility.active = interactive() && !waypoint.deathPoint();
        ButtonWidget delete = registerFocusAnchor(FocusAnchor.DETAIL_DELETE,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.action.delete"),
                        ignored -> openDeleteConfirmation(Set.of(waypoint.id())))
                .dimensions(details.delete.left(), details.delete.top(),
                        details.delete.width(), details.delete.height()).build()));
        delete.active = interactive();

        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.close"),
                        ignored -> closeOverlay())
                .dimensions(details.close.left(), details.close.top(),
                        details.close.width(), details.close.height()).build());
    }

    private void addEditorWidgets() {
        if (editor == null) {
            return;
        }
        EditorLayout editorLayout = EditorLayout.calculate(width, height, editorPage);
        if (editorPopup != EditorPopup.NONE) {
            // Nested popovers own their semantic and visual layer. Omitting the base widgets avoids
            // disabled controls being painted over the opaque popover after renderBackground().
            addEditorPopupWidgets(editorLayout);
            return;
        }
        boolean baseActive = interactive();

        ButtonWidget positionTab = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.tab.position"), ignored -> {
                            captureEditorFields();
                            clearLocalResult();
                            editorPage = EditorPage.POSITION;
                            rebuildWidgets();
                        })
                .dimensions(editorLayout.positionTab.left(), editorLayout.positionTab.top(),
                        editorLayout.positionTab.width(), editorLayout.positionTab.height()).build());
        positionTab.active = baseActive && editorPage != EditorPage.POSITION;
        ButtonWidget appearanceTab = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.tab.appearance"), ignored -> {
                            captureEditorFields();
                            clearLocalResult();
                            editorPage = EditorPage.APPEARANCE;
                            rebuildWidgets();
                        })
                .dimensions(editorLayout.appearanceTab.left(), editorLayout.appearanceTab.top(),
                        editorLayout.appearanceTab.width(), editorLayout.appearanceTab.height()).build());
        appearanceTab.active = baseActive && editorPage != EditorPage.APPEARANCE;

        if (editorPage == EditorPage.POSITION) {
            addEditorPositionWidgets(editorLayout, baseActive);
        } else {
            addEditorAppearanceWidgets(editorLayout, baseActive);
        }

        editorSaveButton = registerFocusAnchor(FocusAnchor.EDITOR_SAVE, addDrawableChild(ButtonWidget.builder(
                        Text.translatable(editor.id.isPresent()
                                ? "screen.minecraft_map.coordinates.editor.update"
                                : "screen.minecraft_map.coordinates.editor.save"),
                        ignored -> saveEditor(false, Optional.empty()))
                .dimensions(editorLayout.save.left(), editorLayout.save.top(),
                        editorLayout.save.width(), editorLayout.save.height()).build()));
        editorSaveButton.active = baseActive;
        editorTeleportButton = registerFocusAnchor(FocusAnchor.EDITOR_TELEPORT,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.teleport_once"),
                        ignored -> teleportEditorOnce())
                .dimensions(editorLayout.teleport.left(), editorLayout.teleport.top(),
                        editorLayout.teleport.width(), editorLayout.teleport.height()).build()));
        refreshEditorTeleportState();
        editorTeleportButton.active &= baseActive;
        ButtonWidget cancel = addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> cancelTeleport())
                .dimensions(editorLayout.cancel.left(), editorLayout.cancel.top(),
                        editorLayout.cancel.width(), editorLayout.cancel.height()).build());
        cancel.active = baseActive;

    }

    private void addEditorPositionWidgets(EditorLayout editorLayout, boolean active) {
        UiRect name = editorLayout.name;
        nameField = textField(name.left(), name.top(), name.width(), 128, editor.name,
                "screen.minecraft_map.coordinates.editor.name", value -> editor.name = value);
        nameField.active = active;
        if (active) {
            requestInitialFocus(nameField);
        }

        xField = axisField(editorLayout.x, editor.coordinatesLocked ? "—" : editor.xText,
                "screen.minecraft_map.waypoint.field.x",
                value -> editor.xText = value, active && !editor.coordinatesLocked);
        yField = axisField(editorLayout.y, editor.coordinatesLocked ? "—" : editor.yText,
                "screen.minecraft_map.waypoint.field.y",
                value -> editor.yText = value, active && !editor.coordinatesLocked);
        zField = axisField(editorLayout.z, editor.coordinatesLocked ? "—" : editor.zText,
                "screen.minecraft_map.waypoint.field.z",
                value -> editor.zText = value, active && !editor.coordinatesLocked);

        ButtonWidget dimension = registerFocusAnchor(FocusAnchor.EDITOR_DIMENSION,
                addDrawableChild(ButtonWidget.builder(dimensionButtonText(), ignored -> {
                    clearLocalResult();
                    editorPopupReturnAnchor = FocusAnchor.EDITOR_DIMENSION;
                    editorPopup = EditorPopup.DIMENSION;
                    editorPickerSearch = "";
                    editorPickerScroll = 0;
                    rebuildWidgets();
                }).dimensions(editorLayout.dimension.left(), editorLayout.dimension.top(),
                        editorLayout.dimension.width(), editorLayout.dimension.height()).build()));
        dimension.active = active && view != null && !view.dimensions().isEmpty();
        ButtonWidget paste = addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.paste_xyz"), ignored -> pasteCoordinates())
                .dimensions(editorLayout.paste.left(), editorLayout.paste.top(),
                        editorLayout.paste.width(), editorLayout.paste.height()).build());
        paste.active = active && !editor.coordinatesLocked;
        if (editor.coordinatesLocked) {
            paste.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.privacy.manual_disabled")));
        }
    }

    private void addEditorAppearanceWidgets(EditorLayout editorLayout, boolean active) {
        ButtonWidget group = registerFocusAnchor(FocusAnchor.EDITOR_GROUP, addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.group_value",
                                groupText(editor.group)), ignored -> {
                            clearLocalResult();
                            editorPopupReturnAnchor = FocusAnchor.EDITOR_GROUP;
                            editorPopup = EditorPopup.GROUP;
                            editorPickerSearch = "";
                            editorPickerScroll = 0;
                            rebuildWidgets();
                        })
                .dimensions(editorLayout.group.left(), editorLayout.group.top(),
                        editorLayout.group.width(), editorLayout.group.height()).build()));
        group.active = active;
        group.setTooltip(Tooltip.of(groupText(editor.group)));
        if (active) {
            requestInitialFocus(group);
        }
        ButtonWidget newGroup = registerFocusAnchor(FocusAnchor.EDITOR_NEW_GROUP,
                addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.new_group"), ignored -> {
                            clearLocalResult();
                            editorPopupReturnAnchor = FocusAnchor.EDITOR_NEW_GROUP;
                            newGroupDraft = "";
                            editorPopup = EditorPopup.NEW_GROUP;
                            rebuildWidgets();
                        })
                .dimensions(editorLayout.newGroup.left(), editorLayout.newGroup.top(),
                        editorLayout.newGroup.width(), editorLayout.newGroup.height()).build()));
        newGroup.active = active && canCreateCustomGroup();
        if (!newGroup.active) {
            newGroup.setTooltip(Tooltip.of(Text.translatable(
                    "screen.minecraft_map.coordinates.editor.group_limit")));
        }

        List<MapUiModel.WaypointOption> colors = view == null ? List.of() : view.colorOptions();
        for (int index = 0; index < colors.size() && index < 7; index++) {
            MapUiModel.WaypointOption option = colors.get(index);
            UiRect swatch = editorLayout.swatch(index);
            ColorSwatchButton button = addDrawableChild(new ColorSwatchButton(
                    swatch.left(), swatch.top(), swatch.width(), swatch.height(),
                    Text.translatable(option.labelKey()), option.colorArgb(),
                    editor.colorArgb == option.colorArgb(), () -> {
                        editor.colorArgb = option.colorArgb();
                        rebuildWidgets();
                    }
            ));
            button.active = active;
            button.setTooltip(Tooltip.of(Text.translatable(option.labelKey())));
        }
        UiRect custom = editorLayout.swatch(7);
        ColorSwatchButton customButton = registerFocusAnchor(FocusAnchor.EDITOR_CUSTOM_COLOR,
                addDrawableChild(new ColorSwatchButton(
                custom.left(), custom.top(), custom.width(), custom.height(),
                Text.translatable("screen.minecraft_map.waypoint.option.color.custom"), editor.colorArgb,
                colors.stream().noneMatch(option -> option.colorArgb() == editor.colorArgb), () -> openCustomColor()
        )));
        customButton.active = active;
        customButton.setTooltip(Tooltip.of(Text.translatable(
                "screen.minecraft_map.coordinates.editor.custom_color")));

        ButtonWidget icon = registerFocusAnchor(FocusAnchor.EDITOR_ICON,
                addDrawableChild(ButtonWidget.builder(iconButtonText(), ignored -> {
                    clearLocalResult();
                    editorPopupReturnAnchor = FocusAnchor.EDITOR_ICON;
                    editorPopup = EditorPopup.ICON;
                    editorPickerSearch = "";
                    editorPickerScroll = 0;
                    rebuildWidgets();
                }).dimensions(editorLayout.icon.left(), editorLayout.icon.top(),
                        editorLayout.icon.width(), editorLayout.icon.height()).build()));
        icon.active = active && view != null && !view.iconOptions().isEmpty();
        ButtonWidget visible = addDrawableChild(ButtonWidget.builder(Text.translatable(editor.visible
                        ? "screen.minecraft_map.coordinates.editor.visible.on"
                        : "screen.minecraft_map.coordinates.editor.visible.off"), ignored -> {
                    editor.visible = !editor.visible;
                    rebuildWidgets();
                }).dimensions(editorLayout.visible.left(), editorLayout.visible.top(),
                        editorLayout.visible.width(), editorLayout.visible.height()).build());
        visible.active = active;
        ButtonWidget favorite = addDrawableChild(ButtonWidget.builder(Text.translatable(editor.favorite
                        ? "screen.minecraft_map.coordinates.editor.favorite.on"
                        : "screen.minecraft_map.coordinates.editor.favorite.off"), ignored -> {
                    editor.favorite = !editor.favorite;
                    rebuildWidgets();
                }).dimensions(editorLayout.favorite.left(), editorLayout.favorite.top(),
                        editorLayout.favorite.width(), editorLayout.favorite.height()).build());
        favorite.active = active;
    }

    private TextFieldWidget axisField(
            UiRect bounds,
            String value,
            String narrationKey,
            java.util.function.Consumer<String> listener,
            boolean active
    ) {
        int prefixWidth = Math.min(13, Math.max(9, bounds.width() / 5));
        TextFieldWidget field = textField(bounds.left() + prefixWidth, bounds.top(),
                Math.max(1, bounds.width() - prefixWidth), 64, value,
                narrationKey, next -> {
                    listener.accept(next);
                    refreshEditorTeleportState();
                });
        field.active = active;
        return field;
    }

    private void addEditorPopupWidgets(EditorLayout editorLayout) {
        switch (editorPopup) {
            case GROUP -> addEditorGroupPickerWidgets(editorLayout);
            case NEW_GROUP -> addEditorNewGroupWidgets(editorLayout);
            case DIMENSION -> addEditorDimensionPickerWidgets(editorLayout);
            case ICON -> addEditorIconPickerWidgets(editorLayout);
            case CUSTOM_COLOR -> addEditorCustomColorWidgets(editorLayout);
            case NONE -> { }
        }
    }

    private void addEditorGroupPickerWidgets(EditorLayout editorLayout) {
        UiRect searchBounds = editorLayout.popupSearch;
        editorPickerSearchField = textField(
                searchBounds.left(), searchBounds.top(), searchBounds.width(), 64, editorPickerSearch,
                "screen.minecraft_map.coordinates.editor.picker.search", value -> {
                    editorPickerSearch = value;
                    editorPickerScroll = 0;
                    editorPickerSearchDirty = true;
                }
        );
        requestInitialFocus(editorPickerSearchField);
        List<MapUiModel.WaypointOption> options = filteredEditorGroups();
        int visibleRows = editorLayout.popupVisibleRows(true);
        editorPickerScroll = clamp(editorPickerScroll, 0, Math.max(0, options.size() - visibleRows));
        int end = Math.min(options.size(), editorPickerScroll + visibleRows);
        for (int index = editorPickerScroll; index < end; index++) {
            MapUiModel.WaypointOption option = options.get(index);
            UiRect row = editorLayout.popupRow(index - editorPickerScroll, true);
            ButtonWidget button = addDrawableChild(ButtonWidget.builder(groupOptionText(option), ignored -> {
                        editor.group = editorGroupValue(option);
                        clearLocalResult();
                        editorPopup = EditorPopup.NONE;
                        editorPickerSearch = "";
                        editorPickerScroll = 0;
                        queueEditorPopupReturnTarget();
                        rebuildWidgets();
                    })
                    .dimensions(row.left(), row.top(), row.width(), row.height()).build());
            button.setTooltip(Tooltip.of(groupOptionText(option)));
        }
    }

    private void addEditorNewGroupWidgets(EditorLayout editorLayout) {
        UiRect field = editorLayout.popupField;
        newGroupField = textField(
                field.left(), field.top(), field.width(), 64, newGroupDraft,
                "screen.minecraft_map.coordinates.editor.new_group.name", value -> newGroupDraft = value
        );
        requestInitialFocus(newGroupField);
        UiRect primary = editorLayout.popupPrimary;
        UiRect secondary = editorLayout.popupSecondary;
        addDrawableChild(ButtonWidget.builder(
                        Text.translatable("screen.minecraft_map.coordinates.editor.new_group.create"),
                        ignored -> confirmNewGroupDraft())
                .dimensions(primary.left(), primary.top(), primary.width(), primary.height()).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> closeEditorPopup())
                .dimensions(secondary.left(), secondary.top(), secondary.width(), secondary.height()).build());
    }

    private void addEditorDimensionPickerWidgets(EditorLayout editorLayout) {
        List<MapUiModel.DimensionOption> options = view == null ? List.of() : view.dimensions();
        int visibleRows = editorLayout.popupVisibleRows(false);
        editorPickerScroll = clamp(editorPickerScroll, 0, Math.max(0, options.size() - visibleRows));
        int end = Math.min(options.size(), editorPickerScroll + visibleRows);
        for (int index = editorPickerScroll; index < end; index++) {
            MapUiModel.DimensionOption option = options.get(index);
            UiRect row = editorLayout.popupRow(index - editorPickerScroll, false);
            ButtonWidget button = addDrawableChild(ButtonWidget.builder(Text.translatable(option.labelKey()), ignored -> {
                        editor.dimensionId = option.id();
                        clearLocalResult();
                        editorPopup = EditorPopup.NONE;
                        editorPickerScroll = 0;
                        queueEditorPopupReturnTarget();
                        rebuildWidgets();
                    })
                    .dimensions(row.left(), row.top(), row.width(), row.height()).build());
            button.active = option.enabled();
            option.disabledReasonKey().ifPresent(key -> button.setTooltip(Tooltip.of(Text.translatable(key))));
            if (index == editorPickerScroll) {
                requestInitialFocus(button);
            }
        }
    }

    private void addEditorIconPickerWidgets(EditorLayout editorLayout) {
        List<MapUiModel.WaypointOption> options = view == null ? List.of() : view.iconOptions();
        int visibleRows = editorLayout.popupVisibleRows(false);
        editorPickerScroll = clamp(editorPickerScroll, 0, Math.max(0, options.size() - visibleRows));
        int end = Math.min(options.size(), editorPickerScroll + visibleRows);
        for (int index = editorPickerScroll; index < end; index++) {
            MapUiModel.WaypointOption option = options.get(index);
            UiRect row = editorLayout.popupRow(index - editorPickerScroll, false);
            ButtonWidget button = addDrawableChild(ButtonWidget.builder(Text.translatable(option.labelKey()), ignored -> {
                        editor.iconId = option.id();
                        clearLocalResult();
                        editorPopup = EditorPopup.NONE;
                        editorPickerScroll = 0;
                        queueEditorPopupReturnTarget();
                        rebuildWidgets();
                    })
                    .dimensions(row.left(), row.top(), row.width(), row.height()).build());
            if (index == editorPickerScroll) {
                requestInitialFocus(button);
            }
        }
    }

    private void addEditorCustomColorWidgets(EditorLayout editorLayout) {
        SettingSliderWidget red = addColorChannelSlider(
                editorLayout.popupRed, "screen.minecraft_map.coordinates.editor.color.red",
                customRed, value -> customRed = value);
        addColorChannelSlider(editorLayout.popupGreen, "screen.minecraft_map.coordinates.editor.color.green",
                customGreen, value -> customGreen = value);
        addColorChannelSlider(editorLayout.popupBlue, "screen.minecraft_map.coordinates.editor.color.blue",
                customBlue, value -> customBlue = value);
        requestInitialFocus(red);
        UiRect primary = editorLayout.popupPrimary;
        UiRect secondary = editorLayout.popupSecondary;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.apply"), ignored -> {
                    clearLocalResult();
                    editorPopup = EditorPopup.NONE;
                    queueEditorPopupReturnTarget();
                    rebuildWidgets();
                })
                .dimensions(primary.left(), primary.top(), primary.width(), primary.height()).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> closeEditorPopup())
                .dimensions(secondary.left(), secondary.top(), secondary.width(), secondary.height()).build());
    }

    private SettingSliderWidget addColorChannelSlider(
            UiRect bounds,
            String key,
            int initialValue,
            java.util.function.IntConsumer update
    ) {
        SettingSliderWidget slider = new SettingSliderWidget(
                bounds.left(), bounds.top(), bounds.width(), bounds.height(),
                initialValue, 0.0D, 255.0D, 1.0D,
                value -> Text.translatable(key, Math.round(value)),
                value -> {
                    update.accept((int) Math.round(value));
                    editor.colorArgb = 0xFF000000 | customRed << 16 | customGreen << 8 | customBlue;
                },
                () -> { }
        );
        addDrawableChild(slider);
        return slider;
    }

    private void confirmNewGroupDraft() {
        if (editor == null || newGroupField == null) {
            return;
        }
        newGroupDraft = newGroupField.getText();
        String requested = newGroupDraft.strip();
        if (requested.isEmpty()) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_name_required"));
            return;
        }
        if (requested.length() > 64) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_name_too_long"));
            return;
        }
        Optional<MapUiModel.WaypointOption> existing = view == null ? Optional.empty() : view.groupOptions().stream()
                .filter(option -> option.id().equalsIgnoreCase(requested)
                        || option.displayName().map(name -> name.equalsIgnoreCase(requested)).orElse(false))
                .findFirst();
        if (existing.isPresent()) {
            editor.group = editorGroupValue(existing.orElseThrow());
        } else if (!canCreateCustomGroup()) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.group_limit"));
            return;
        } else {
            // The draft is resolved atomically by the waypoint service only after Save succeeds.
            // Cancelling this editor therefore never leaves orphan group metadata behind.
            editor.group = requested;
        }
        clearLocalResult();
        newGroupDraft = "";
        editorPopup = EditorPopup.NONE;
        queueEditorPopupReturnTarget();
        rebuildWidgets();
    }

    private void openCustomColor() {
        if (editor == null) {
            return;
        }
        clearLocalResult();
        editorPopupReturnAnchor = FocusAnchor.EDITOR_CUSTOM_COLOR;
        customColorOriginal = editor.colorArgb;
        customRed = editor.colorArgb >>> 16 & 0xFF;
        customGreen = editor.colorArgb >>> 8 & 0xFF;
        customBlue = editor.colorArgb & 0xFF;
        editorPopup = EditorPopup.CUSTOM_COLOR;
        rebuildWidgets();
    }

    private void closeEditorPopup() {
        if (editorPopup == EditorPopup.CUSTOM_COLOR && editor != null) {
            editor.colorArgb = customColorOriginal;
        }
        if (editorPopup == EditorPopup.NEW_GROUP) {
            newGroupDraft = "";
        }
        clearLocalResult();
        editorPopup = EditorPopup.NONE;
        editorPickerSearch = "";
        editorPickerScroll = 0;
        editorPickerSearchDirty = false;
        queueEditorPopupReturnTarget();
        rebuildWidgets();
    }

    private boolean scrollEditorPopup(double verticalAmount) {
        int optionCount = switch (editorPopup) {
            case GROUP -> filteredEditorGroups().size();
            case DIMENSION -> view == null ? 0 : view.dimensions().size();
            case ICON -> view == null ? 0 : view.iconOptions().size();
            default -> 0;
        };
        if (optionCount == 0) {
            return editorPopup != EditorPopup.NONE;
        }
        EditorLayout editorLayout = EditorLayout.calculate(width, height, editorPage);
        int visibleRows = editorLayout.popupVisibleRows(editorPopup == EditorPopup.GROUP);
        int next = clamp(editorPickerScroll - (int) Math.signum(verticalAmount),
                0, Math.max(0, optionCount - visibleRows));
        if (next != editorPickerScroll) {
            editorPickerScroll = next;
            rebuildWidgets();
        }
        return true;
    }

    private List<MapUiModel.WaypointOption> filteredEditorGroups() {
        if (view == null) {
            return List.of();
        }
        String query = editorPickerSearch.strip().toLowerCase(Locale.ROOT);
        return view.groupOptions().stream()
                .filter(option -> query.isEmpty()
                        || (option.id() + " " + groupOptionText(option).getString())
                        .toLowerCase(Locale.ROOT).contains(query))
                .toList();
    }

    private Text groupOptionText(MapUiModel.WaypointOption option) {
        return option.displayName().<Text>map(MapUiTexts::dynamic)
                .orElseGet(() -> Text.translatable(option.labelKey()));
    }

    static String editorGroupValue(MapUiModel.WaypointOption option) {
        // Persist stable IDs for existing groups. Display names are presentation-only and are
        // not unique, so round-tripping a custom group through its label can silently select a
        // different same-named group.
        return option.id();
    }

    private boolean canCreateCustomGroup() {
        return view != null && view.groupOptions().stream().filter(MapUiModel.WaypointOption::custom).count()
                < WaypointData.MAX_CUSTOM_GROUPS;
    }

    private boolean coordinateFieldFocused() {
        return xField != null && xField.isFocused()
                || yField != null && yField.isFocused()
                || zField != null && zField.isFocused();
    }

    private void pasteCoordinates() {
        if (editor == null || editor.coordinatesLocked || client == null) {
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
        if (editor == null || editor.coordinatesLocked) {
            return;
        }
        editor.xText = formatCoordinateInput(coordinates.x());
        editor.yText = formatCoordinateInput(coordinates.y());
        editor.zText = formatCoordinateInput(coordinates.z());
        if (xField != null) {
            xField.setText(editor.xText);
        }
        if (yField != null) {
            yField.setText(editor.yText);
        }
        if (zField != null) {
            zField.setText(editor.zText);
        }
        refreshEditorTeleportState();
    }

    private TextFieldWidget textField(
            int x, int y, int width, int maximumLength, String value, String narrationKey,
            java.util.function.Consumer<String> listener
    ) {
        TextFieldWidget field = new TextFieldWidget(textRenderer, x, y, width, MapUiTheme.CONTROL_HEIGHT,
                Text.translatable(narrationKey));
        field.setMaxLength(maximumLength);
        field.setPlaceholder(Text.translatable(narrationKey));
        field.setText(value);
        field.setChangedListener(listener);
        addDrawableChild(field);
        return field;
    }

    private void refreshEditorTeleportState() {
        if (editorTeleportButton == null || editor == null) {
            return;
        }
        if (editor.coordinatesLocked) {
            editorTeleportButton.active = false;
            editorTeleportButton.setTooltip(Tooltip.of(
                    Text.translatable("screen.minecraft_map.coordinates.privacy.manual_disabled")));
            return;
        }
        Optional<String> disabledReason;
        try {
            CoordinateParser.Coordinates coordinates = editor.coordinates();
            disabledReason = controller.coordinateTeleportDisabledReason(
                    editor.dimensionId, coordinates.x(), coordinates.y(), coordinates.z());
        } catch (IllegalArgumentException failure) {
            disabledReason = Optional.of("screen.minecraft_map.teleport.disabled.invalid_coordinates");
        }
        editorTeleportButton.active = disabledReason.isEmpty();
        editorTeleportButton.setTooltip(disabledReason
                .map(key -> Tooltip.of(Text.translatable(key)))
                .orElse(null));
    }

    private void refreshTeleportConfirmState() {
        if (teleportConfirmButton == null) {
            return;
        }
        Optional<String> disabledReason = teleportTarget == null
                ? Optional.of("screen.minecraft_map.teleport.disabled.invalid_coordinates")
                : controller.coordinateTeleportDisabledReason(
                        teleportTarget.dimensionId,
                        teleportTarget.x,
                        teleportTarget.y,
                        teleportTarget.z
                );
        teleportConfirmButton.active = disabledReason.isEmpty();
        teleportConfirmButton.setTooltip(disabledReason
                .map(key -> Tooltip.of(Text.translatable(key)))
                .orElse(null));
    }

    private void addDuplicateWidgets() {
        Modal modal = Modal.confirm(width, height);
        int x = modal.left() + MapUiTheme.SPACE_16;
        int y = modal.bottom() - 52;
        int widthAvailable = modal.width() - MapUiTheme.SPACE_16 * 2;
        int quarter = (widthAvailable - MapUiTheme.SPACE_12) / 4;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.duplicate.open"),
                        ignored -> openDuplicate())
                .dimensions(x, y, quarter, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.duplicate.keep_both"),
                        ignored -> saveEditor(true, Optional.empty()))
                .dimensions(x + quarter + MapUiTheme.SPACE_4, y, quarter, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.duplicate.update"),
                        ignored -> saveEditor(true, Optional.ofNullable(duplicateId)))
                .dimensions(x + (quarter + MapUiTheme.SPACE_4) * 2, y, quarter, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> {
                            clearLocalResult();
                            overlay = Overlay.EDITOR;
                            duplicateId = null;
                            requestedFocusAnchor = FocusAnchor.EDITOR_SAVE;
                            rebuildWidgets();
                        })
                .dimensions(x + (quarter + MapUiTheme.SPACE_4) * 3, y,
                        widthAvailable - (quarter + MapUiTheme.SPACE_4) * 3, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void addTeleportConfirmWidgets() {
        Modal modal = Modal.confirm(width, height);
        int x = modal.left() + MapUiTheme.SPACE_16;
        int y = modal.bottom() - 46;
        int half = (modal.width() - MapUiTheme.SPACE_16 * 2 - MapUiTheme.SPACE_4) / 2;
        teleportConfirmButton = addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.teleport.confirm"),
                        ignored -> executeTeleport())
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build());
        refreshTeleportConfirmState();
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> cancelTeleport())
                .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void addDeleteConfirmWidgets() {
        Modal modal = Modal.confirm(width, height);
        int x = modal.left() + MapUiTheme.SPACE_16;
        int y = modal.bottom() - 46;
        int half = (modal.width() - MapUiTheme.SPACE_16 * 2 - MapUiTheme.SPACE_4) / 2;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.delete.confirm"),
                        ignored -> confirmDelete())
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> cancelDelete())
                .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void addGroupDeleteConfirmWidgets() {
        Modal modal = Modal.confirm(width, height);
        int x = modal.left() + MapUiTheme.SPACE_16;
        int y = modal.bottom() - 46;
        int half = (modal.width() - MapUiTheme.SPACE_16 * 2 - MapUiTheme.SPACE_4) / 2;
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.coordinates.group_delete.confirm"),
                        ignored -> confirmGroupDelete())
                .dimensions(x, y, half, MapUiTheme.CONTROL_HEIGHT).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("screen.minecraft_map.action.cancel"),
                        ignored -> closeOverlay())
                .dimensions(x + half + MapUiTheme.SPACE_4, y, half, MapUiTheme.CONTROL_HEIGHT).build());
    }

    private void renderHeader(DrawContext context) {
        Text coordinates = view == null || view.privacyMode()
                ? Text.translatable("screen.minecraft_map.coordinates.current.hidden",
                        view == null ? Text.translatable("screen.minecraft_map.value.unavailable")
                                : dimensionText(view.actualPlayerDimensionId()))
                : Text.translatable("screen.minecraft_map.coordinates.current",
                        dimensionText(view.actualPlayerDimensionId()),
                        MapUiTexts.formatCoordinate(view.actualPlayerX()),
                        MapUiTexts.formatCoordinate(view.actualPlayerY()),
                        MapUiTexts.formatCoordinate(view.actualPlayerZ()));
        int left = layout.headerLeft() + MapUiTheme.SPACE_12;
        int textWidth = layout.compact()
                ? layout.headerRight() - left - MapUiTheme.SPACE_8
                : layout.headerActionsLeft() - left - MapUiTheme.SPACE_8;
        if (!layout.compact()) {
            drawFittedText(context, title, left, layout.headerTop() + 7,
                    textWidth, MapUiTheme.TEXT_PRIMARY, true);
        }
        drawFittedText(context, coordinates, left,
                layout.headerTop() + (layout.compact() ? 7 : 27),
                textWidth, MapUiTheme.TEXT_SECONDARY, false);
    }

    private void renderList(DrawContext context, int mouseX, int mouseY) {
        int count = view == null ? 0 : filteredWaypoints().size();
        if (layout.listTitleVisible()) {
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.list", count),
                    layout.listLeft() + MapUiTheme.SPACE_8, layout.listTop() + MapUiTheme.SPACE_8,
                    MapUiTheme.TEXT_PRIMARY, true);
        }
        if (count == 0 && visibleRows() > 0) {
            boolean unfiltered = search.isBlank() && FILTER_ALL.equals(groupFilter)
                    && FILTER_ALL.equals(dimensionFilter);
            String emptyKey = emptyStateKey(
                    unfiltered,
                    view == null ? null : view.status(),
                    interactive()
            );
            drawFittedText(context, Text.translatable(emptyKey),
                    layout.listLeft() + MapUiTheme.SPACE_16, layout.listRowsTop() + 5,
                    layout.scrollbarLeft() - layout.listLeft() - MapUiTheme.SPACE_16 * 2,
                    MapUiTheme.TEXT_SECONDARY, false);
        }
        renderListScrollbar(context, mouseX, mouseY);
    }

    static String emptyStateKey(
            boolean unfiltered,
            MapUiModel.Status status,
            boolean interactive
    ) {
        if (status == null || status == MapUiModel.Status.LOADING
                || status == MapUiModel.Status.ERROR || status == MapUiModel.Status.EMPTY) {
            return "screen.minecraft_map.coordinates.empty.unavailable";
        }
        if (!unfiltered) {
            return "screen.minecraft_map.coordinates.empty.filtered";
        }
        return interactive
                ? "screen.minecraft_map.coordinates.empty.unfiltered"
                : "screen.minecraft_map.coordinates.empty.read_only";
    }

    private void renderDetails(DrawContext context) {
        context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.details"),
                layout.detailsLeft() + MapUiTheme.SPACE_8, layout.detailsTop() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY, true);
        Optional<MapUiModel.WaypointView> selectedWaypoint = primaryWaypoint();
        if (selectedWaypoint.isEmpty()) {
            context.drawTextWrapped(textRenderer, Text.translatable("screen.minecraft_map.coordinates.details.empty"),
                    layout.detailsLeft() + MapUiTheme.SPACE_16, layout.detailsTop() + 36,
                    layout.detailsWidth() - MapUiTheme.SPACE_16 * 2, MapUiTheme.TEXT_SECONDARY);
            return;
        }
        MapUiModel.WaypointView waypoint = selectedWaypoint.orElseThrow();
        int x = layout.detailsLeft() + MapUiTheme.SPACE_16;
        int y = layout.detailsTop() + 38;
        int line = 18;
        int textWidth = layout.detailsWidth() - MapUiTheme.SPACE_16 * 2;
        drawFittedText(context, MapUiTexts.dynamic(waypoint.name()), x, y, textWidth,
                MapUiTheme.TEXT_PRIMARY, true);
        drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.details.group",
                groupText(waypoint.groupId())), x, y += line, textWidth,
                MapUiTheme.TEXT_SECONDARY, false);
        drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.details.dimension",
                dimensionText(waypoint.dimensionId())), x, y += line, textWidth,
                MapUiTheme.TEXT_SECONDARY, false);
        Text coordinateText = view.privacyMode()
                ? Text.translatable("screen.minecraft_map.privacy.coordinates_hidden")
                : MapUiTexts.coordinates(waypoint.x(), waypoint.y(), waypoint.z());
        drawFittedText(context, coordinateText, x, y += line, textWidth,
                MapUiTheme.TEXT_SECONDARY, false);
        drawFittedText(context, distanceText(waypoint), x, y += line, textWidth,
                MapUiTheme.TEXT_SECONDARY, false);
        drawFittedText(context, Text.translatable(waypoint.visible()
                        ? "screen.minecraft_map.coordinates.details.visible"
                        : "screen.minecraft_map.coordinates.details.hidden"),
                x, y += line, textWidth,
                waypoint.visible() ? MapUiTheme.SUCCESS : MapUiTheme.TEXT_MUTED, false);
    }

    private void renderStatus(DrawContext context) {
        MapUiModel.ActionResult result = currentLocalResult();
        UiRect bounds = layout.statusBounds();
        if (activeWaypointOperationId != 0L) {
            drawFittedText(context, Text.translatable("screen.minecraft_map.status.waypoint_saving"),
                    bounds.left(), bounds.top(), bounds.width(),
                    MapUiTheme.statusColor(MapUiModel.Status.LOADING), false);
            return;
        }
        if (result == null && view != null && view.statusMessage().isPresent()) {
            MapUiModel.Message message = view.statusMessage().orElseThrow();
            drawFittedText(context, MapUiTexts.message(message),
                    bounds.left(), bounds.top(), bounds.width(),
                    MapUiTheme.statusColor(view.status()), false);
            return;
        }
        if (result != null && result.message().isPresent()) {
            drawFittedText(context, MapUiTexts.message(result.message().orElseThrow()),
                    bounds.left(), bounds.top(), bounds.width(),
                    MapUiTheme.statusColor(result.status()), false);
        }
    }

    private void renderOverlay(DrawContext context) {
        Modal modal = switch (overlay) {
            case EDITOR -> Modal.editor(width, height);
            case COMPACT_DETAILS, GROUP_PICKER, COLOR_PICKER -> Modal.details(width, height);
            default -> Modal.confirm(width, height);
        };
        MapUiTheme.modal(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        Text heading = switch (overlay) {
            case EDITOR -> Text.translatable(editor != null && editor.id.isPresent()
                    ? "screen.minecraft_map.coordinates.editor.title.edit"
                    : "screen.minecraft_map.coordinates.editor.title.add");
            case COMPACT_DETAILS -> Text.translatable("screen.minecraft_map.coordinates.details");
            case DUPLICATE -> Text.translatable("screen.minecraft_map.coordinates.duplicate.title");
            case TELEPORT_CONFIRM -> Text.translatable("screen.minecraft_map.coordinates.teleport.title");
            case DELETE_CONFIRM -> pendingDeleteIds.size() == 1
                    ? Text.translatable("screen.minecraft_map.coordinates.delete.title.single")
                    : Text.translatable("screen.minecraft_map.coordinates.delete.title", pendingDeleteIds.size());
            case GROUP_DELETE_CONFIRM -> Text.translatable(
                    "screen.minecraft_map.coordinates.group_delete.title", groupText(groupFilter));
            case GROUP_RENAME -> Text.translatable(
                    "screen.minecraft_map.coordinates.group_rename.title", groupText(groupFilter));
            case GROUP_PICKER -> Text.translatable(
                    groupPickerPurpose == GroupPickerPurpose.FILTER
                            ? "screen.minecraft_map.coordinates.picker.filter_group"
                            : "screen.minecraft_map.coordinates.picker.move_group");
            case COLOR_PICKER -> Text.translatable("screen.minecraft_map.coordinates.picker.color");
            case NONE -> Text.empty();
        };
        int headingWidth = modal.width() - MapUiTheme.SPACE_16 * 2
                - (overlay == Overlay.COMPACT_DETAILS ? 54 : 0);
        drawFittedText(context, heading, modal.left() + MapUiTheme.SPACE_16,
                modal.top() + MapUiTheme.SPACE_12, headingWidth, MapUiTheme.TEXT_PRIMARY, true);
        if (overlay == Overlay.EDITOR) {
            renderEditorOverlay(context);
        } else if (overlay == Overlay.COMPACT_DETAILS) {
            renderCompactDetails(context, modal);
        } else if (overlay == Overlay.DUPLICATE) {
            context.drawTextWrapped(textRenderer, Text.translatable("screen.minecraft_map.coordinates.duplicate.description"),
                    modal.left() + MapUiTheme.SPACE_16, modal.top() + 38,
                    modal.width() - MapUiTheme.SPACE_16 * 2, MapUiTheme.TEXT_SECONDARY);
        } else if (overlay == Overlay.TELEPORT_CONFIRM && teleportTarget != null) {
            UiRect targetLine = confirmBodyLine(modal, 0);
            drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.teleport.target",
                            MapUiTexts.dynamic(teleportTarget.name)),
                    targetLine.left(), targetLine.top(), targetLine.width(), MapUiTheme.TEXT_SECONDARY, false);
            UiRect destinationLine = confirmBodyLine(modal, 1);
            Text destination = view != null && view.privacyMode()
                    ? Text.translatable("screen.minecraft_map.coordinates.teleport.destination.private")
                    : Text.translatable("screen.minecraft_map.coordinates.teleport.destination",
                            dimensionText(teleportTarget.dimensionId),
                            MapUiTexts.coordinates(teleportTarget.x, teleportTarget.y, teleportTarget.z));
            drawFittedText(context, destination, destinationLine.left(), destinationLine.top(),
                    destinationLine.width(), MapUiTheme.TEXT_SECONDARY, false);
            UiRect safetyLine = confirmBodyLine(modal, 2);
            drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.teleport.safety"),
                    safetyLine.left(), safetyLine.top(), safetyLine.width(), MapUiTheme.TEXT_MUTED, false);
        } else if (overlay == Overlay.DELETE_CONFIRM) {
            context.drawTextWrapped(textRenderer, Text.translatable(pendingDeleteIds.size() == 1
                            ? "screen.minecraft_map.coordinates.delete.description.single"
                            : "screen.minecraft_map.coordinates.delete.description"),
                    modal.left() + MapUiTheme.SPACE_16, modal.top() + 38,
                    modal.width() - MapUiTheme.SPACE_16 * 2, MapUiTheme.WARNING);
        } else if (overlay == Overlay.GROUP_DELETE_CONFIRM) {
            context.drawTextWrapped(textRenderer,
                    Text.translatable("screen.minecraft_map.coordinates.group_delete.description"),
                    modal.left() + MapUiTheme.SPACE_16, modal.top() + 38,
                    modal.width() - MapUiTheme.SPACE_16 * 2, MapUiTheme.WARNING);
        } else if (overlay == Overlay.GROUP_RENAME) {
            context.drawText(textRenderer,
                    Text.translatable("screen.minecraft_map.coordinates.group_rename.field"),
                    modal.left() + MapUiTheme.SPACE_16, modal.top() + 36,
                    MapUiTheme.TEXT_SECONDARY, false);
        }
        renderOverlayStatus(context, modal);
    }

    private void renderOverlayStatus(DrawContext context, Modal modal) {
        if (overlay == Overlay.EDITOR) {
            return;
        }
        MapUiModel.ActionResult result = currentLocalResult();
        Text message;
        int color;
        if (activeWaypointOperationId != 0L) {
            message = Text.translatable("screen.minecraft_map.status.waypoint_saving");
            color = MapUiTheme.statusColor(MapUiModel.Status.LOADING);
        } else if (result != null && result.message().isPresent()) {
            message = MapUiTexts.message(result.message().orElseThrow());
            color = MapUiTheme.statusColor(result.status());
        } else {
            return;
        }
        int statusTop = switch (overlay) {
            case COMPACT_DETAILS, GROUP_PICKER, COLOR_PICKER -> modal.top() + 29;
            case DUPLICATE -> modal.bottom() - 65;
            case GROUP_RENAME -> modal.bottom() - 55;
            default -> modal.bottom() - 59;
        };
        UiRect bounds = modalStatusBounds(modal, statusTop);
        drawFittedText(context, message, bounds.left(), bounds.top(), bounds.width(), color, false);
    }

    static UiRect modalStatusBounds(Modal modal, int preferredTop) {
        int left = modal.left() + MapUiTheme.SPACE_16;
        int right = Math.max(left + 1, modal.right() - MapUiTheme.SPACE_16);
        int top = clamp(preferredTop, modal.top() + 1, modal.bottom() - STATUS_HEIGHT - 1);
        return new UiRect(left, top, right, top + STATUS_HEIGHT);
    }

    static UiRect confirmBodyLine(Modal modal, int index) {
        int bounded = clamp(index, 0, 2);
        return UiRect.sized(
                modal.left() + MapUiTheme.SPACE_16,
                modal.top() + 38 + bounded * 14,
                modal.width() - MapUiTheme.SPACE_16 * 2,
                STATUS_HEIGHT
        );
    }

    private void renderEditorOverlay(DrawContext context) {
        if (editor == null) {
            return;
        }
        EditorLayout editorLayout = EditorLayout.calculate(width, height, editorPage);
        if (editorPage == EditorPage.POSITION && !editorLayout.shortHeight) {
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.editor.name"),
                    editorLayout.name.left(), editorLayout.name.top() - 10, MapUiTheme.TEXT_SECONDARY, false);
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.editor.coordinates"),
                    editorLayout.x.left(), editorLayout.x.top() - 10, MapUiTheme.TEXT_SECONDARY, false);
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.editor.dimension_label"),
                    editorLayout.dimension.left(), editorLayout.dimension.top() - 10,
                    MapUiTheme.TEXT_SECONDARY, false);
        } else if (editorPage == EditorPage.APPEARANCE && !editorLayout.shortHeight) {
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.editor.group"),
                    editorLayout.group.left(), editorLayout.group.top() - 10, MapUiTheme.TEXT_SECONDARY, false);
            UiRect firstSwatch = editorLayout.swatch(0);
            context.drawText(textRenderer, Text.translatable("screen.minecraft_map.coordinates.editor.color"),
                    firstSwatch.left(), firstSwatch.top() - 10, MapUiTheme.TEXT_SECONDARY, false);
        }
        if (editorPage == EditorPage.POSITION) {
            renderAxisPrefix(context, editorLayout.x, "screen.minecraft_map.waypoint.field.x");
            renderAxisPrefix(context, editorLayout.y, "screen.minecraft_map.waypoint.field.y");
            renderAxisPrefix(context, editorLayout.z, "screen.minecraft_map.waypoint.field.z");
        }

        MapUiModel.ActionResult result = editorPopup == EditorPopup.NONE ? currentLocalResult() : null;
        if (result != null && result.message().isPresent()) {
            Text message = MapUiTexts.message(result.message().orElseThrow());
            String trimmed = textRenderer.trimToWidth(message.getString(), editorLayout.status.width());
            context.drawText(textRenderer, trimmed, editorLayout.status.left(), editorLayout.status.top(),
                    MapUiTheme.statusColor(result.status()), false);
        }
        if (editorPopup != EditorPopup.NONE) {
            renderEditorPopup(context, editorLayout);
        }
    }

    private void renderAxisPrefix(DrawContext context, UiRect bounds, String key) {
        int prefixWidth = Math.min(13, Math.max(9, bounds.width() / 5));
        context.fill(bounds.left(), bounds.top(), bounds.left() + prefixWidth, bounds.bottom(),
                MapUiTheme.BORDER_STRONG);
        context.fill(bounds.left() + 1, bounds.top() + 1,
                bounds.left() + prefixWidth - 1, bounds.bottom() - 1, MapUiTheme.PANEL_INSET);
        Text label = Text.translatable(key);
        context.drawText(textRenderer, label,
                bounds.left() + Math.max(1, (prefixWidth - textRenderer.getWidth(label)) / 2),
                bounds.top() + (bounds.height() - textRenderer.fontHeight) / 2,
                MapUiTheme.TEXT_SECONDARY, false);
    }

    private void renderEditorPopup(DrawContext context, EditorLayout editorLayout) {
        UiRect popup = editorLayout.popup;
        MapUiTheme.modal(context, popup.left(), popup.top(), popup.right(), popup.bottom());
        Text title = switch (editorPopup) {
            case GROUP -> Text.translatable("screen.minecraft_map.coordinates.editor.picker.group");
            case NEW_GROUP -> Text.translatable("screen.minecraft_map.coordinates.editor.new_group");
            case DIMENSION -> Text.translatable("screen.minecraft_map.coordinates.editor.picker.dimension");
            case ICON -> Text.translatable("screen.minecraft_map.coordinates.editor.picker.icon");
            case CUSTOM_COLOR -> Text.translatable("screen.minecraft_map.coordinates.editor.custom_color");
            case NONE -> Text.empty();
        };
        context.drawText(textRenderer, title, popup.left() + MapUiTheme.SPACE_8,
                popup.top() + MapUiTheme.SPACE_6, MapUiTheme.TEXT_PRIMARY, true);
        if (editorPopup == EditorPopup.NEW_GROUP) {
            context.drawText(textRenderer, Text.translatable(
                            "screen.minecraft_map.coordinates.editor.new_group.name"),
                    editorLayout.popupField.left(), editorLayout.popupField.top() - 10,
                    MapUiTheme.TEXT_SECONDARY, false);
        } else if (editorPopup == EditorPopup.CUSTOM_COLOR) {
            int previewRight = popup.right() - MapUiTheme.SPACE_8;
            int previewTop = popup.top() + MapUiTheme.SPACE_6;
            context.fill(previewRight - 18, previewTop - 1, previewRight, previewTop + 11, 0xFF000000);
            context.fill(previewRight - 17, previewTop, previewRight - 1, previewTop + 10, editor.colorArgb);
        } else {
            boolean empty = switch (editorPopup) {
                case GROUP -> filteredEditorGroups().isEmpty();
                case DIMENSION -> view == null || view.dimensions().isEmpty();
                case ICON -> view == null || view.iconOptions().isEmpty();
                default -> false;
            };
            if (empty) {
                context.drawCenteredTextWithShadow(textRenderer,
                        Text.translatable("screen.minecraft_map.coordinates.editor.picker.empty"),
                        (popup.left() + popup.right()) / 2,
                        editorLayout.popupRow(0, editorPopup == EditorPopup.GROUP).top() + 5,
                        MapUiTheme.TEXT_MUTED);
            }
        }
        MapUiModel.ActionResult popupResult = currentLocalResult();
        if ((editorPopup == EditorPopup.NEW_GROUP || editorPopup == EditorPopup.CUSTOM_COLOR)
                && popupResult != null && popupResult.message().isPresent()) {
            Text message = MapUiTexts.message(popupResult.message().orElseThrow());
            String trimmed = textRenderer.trimToWidth(message.getString(), popup.width() - MapUiTheme.SPACE_16);
            context.drawText(textRenderer, trimmed, popup.left() + MapUiTheme.SPACE_8,
                    editorLayout.popupPrimary.top() - 12,
                    MapUiTheme.statusColor(popupResult.status()), false);
        }
    }

    private void renderCompactDetails(DrawContext context, Modal modal) {
        Optional<MapUiModel.WaypointView> selectedWaypoint = primaryWaypoint();
        if (selectedWaypoint.isEmpty()) {
            return;
        }
        MapUiModel.WaypointView waypoint = selectedWaypoint.orElseThrow();
        CompactDetailLayout details = CompactDetailLayout.calculate(width, height);
        UiRect line = details.textLine(0);
        drawFittedText(context, MapUiTexts.dynamic(waypoint.name()), line.left(), line.top(), line.width(),
                MapUiTheme.TEXT_PRIMARY, true);
        line = details.textLine(1);
        drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.details.group",
                groupText(waypoint.groupId())), line.left(), line.top(), line.width(),
                MapUiTheme.TEXT_SECONDARY, false);
        line = details.textLine(2);
        drawFittedText(context, Text.translatable("screen.minecraft_map.coordinates.details.dimension",
                dimensionText(waypoint.dimensionId())), line.left(), line.top(), line.width(),
                MapUiTheme.TEXT_SECONDARY, false);
        Text coordinates = view != null && view.privacyMode()
                ? Text.translatable("screen.minecraft_map.privacy.coordinates_hidden")
                : MapUiTexts.coordinates(waypoint.x(), waypoint.y(), waypoint.z());
        line = details.textLine(3);
        drawFittedText(context, coordinates, line.left(), line.top(), line.width(),
                MapUiTheme.TEXT_SECONDARY, false);
        if (details.shortHeight) {
            return;
        }
        line = details.textLine(4);
        drawFittedText(context, distanceText(waypoint), line.left(), line.top(), line.width(),
                MapUiTheme.TEXT_SECONDARY, false);
        line = details.textLine(5);
        drawFittedText(context, Text.translatable(waypoint.visible()
                        ? "screen.minecraft_map.coordinates.details.visible"
                        : "screen.minecraft_map.coordinates.details.hidden"),
                line.left(), line.top(), line.width(),
                waypoint.visible() ? MapUiTheme.SUCCESS : MapUiTheme.TEXT_MUTED, false);
    }

    private void openCurrentEditor() {
        if (view == null) {
            return;
        }
        clearLocalResult();
        overlayReturnAnchor = FocusAnchor.HEADER_SAVE_CURRENT;
        editor = Editor.create(
                view.privacyMode() ? "" : defaultName(view.actualPlayerX(), view.actualPlayerZ()),
                view.actualPlayerDimensionId(),
                view.actualPlayerX(), view.actualPlayerY(), view.actualPlayerZ(),
                defaultGroup(), defaultColorArgb(), defaultIconId(), view.privacyMode()
        );
        resetEditorSurface();
        overlay = Overlay.EDITOR;
        rebuildWidgets();
    }

    private void openCustomEditor() {
        if (view == null || view.privacyMode()) {
            return;
        }
        clearLocalResult();
        overlayReturnAnchor = FocusAnchor.HEADER_ADD_CUSTOM;
        editor = Editor.create("", view.actualPlayerDimensionId(),
                view.actualPlayerX(), view.actualPlayerY(), view.actualPlayerZ(),
                defaultGroup(), defaultColorArgb(), defaultIconId(), false);
        resetEditorSurface();
        overlay = Overlay.EDITOR;
        rebuildWidgets();
    }

    private void openEditEditor(MapUiModel.WaypointView waypoint) {
        if (waypoint.deathPoint()) {
            return;
        }
        clearLocalResult();
        rememberWaypointFocusForOverlay(waypoint);
        editor = Editor.edit(waypoint, view.privacyMode());
        resetEditorSurface();
        overlay = Overlay.EDITOR;
        rebuildWidgets();
    }

    private void saveEditor(boolean bypassDuplicate, Optional<UUID> updateTarget) {
        if (editor == null) {
            return;
        }
        captureEditorFields();
        if (editor.name.isBlank()) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.waypoint_name_required"));
            return;
        }
        CoordinateParser.Coordinates coordinates;
        try {
            coordinates = editor.coordinates();
        } catch (IllegalArgumentException failure) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
            return;
        }
        Optional<UUID> effectiveId = updateTarget.isPresent() ? updateTarget : editor.id;
        if (!bypassDuplicate) {
            Optional<UUID> duplicate = controller.findDuplicateWaypoint(
                    editor.dimensionId, coordinates.x(), coordinates.y(), coordinates.z(), effectiveId
            );
            if (duplicate.isPresent()) {
                clearLocalResult();
                duplicateId = duplicate.orElseThrow();
                overlay = Overlay.DUPLICATE;
                rebuildWidgets();
                return;
            }
        }
        MapUiModel.WaypointDraft draft = new MapUiModel.WaypointDraft(
                effectiveId,
                editor.name.strip(),
                editor.colorArgb,
                editor.iconId,
                editor.group.isBlank() ? "general" : editor.group.strip(),
                editor.dimensionId,
                coordinates.x(), coordinates.y(), coordinates.z(),
                editor.visible,
                editor.favorite,
                false
        );
        beginWaypointMutation(
                effectiveId.isPresent()
                        ? controller.startUpdateWaypoint(draft)
                        : controller.startCreateWaypoint(draft),
                PendingWaypointUiAction.EDITOR_SAVE
        );
    }

    private void captureEditorFields() {
        if (editor == null) {
            return;
        }
        if (nameField != null) {
            editor.name = nameField.getText();
        }
        if (!editor.coordinatesLocked) {
            if (xField != null) {
                editor.xText = xField.getText();
            }
            if (yField != null) {
                editor.yText = yField.getText();
            }
            if (zField != null) {
                editor.zText = zField.getText();
            }
        }
    }

    private void teleportEditorOnce() {
        if (editor == null || editor.coordinatesLocked) {
            return;
        }
        captureEditorFields();
        try {
            CoordinateParser.Coordinates coordinates = editor.coordinates();
            Optional<String> disabledReason = controller.coordinateTeleportDisabledReason(
                    editor.dimensionId, coordinates.x(), coordinates.y(), coordinates.z());
            if (disabledReason.isPresent()) {
                showResult(MapUiModel.ActionResult.disabled(disabledReason.orElseThrow()));
                refreshEditorTeleportState();
                return;
            }
            teleportReturnsToCompactDetails = false;
            teleportReturnsToEditor = true;
            requestTeleport(new TeleportTarget(
                    Optional.empty(),
                    editor.name.isBlank() ? "XYZ" : editor.name.strip(),
                    editor.dimensionId,
                    coordinates.x(), coordinates.y(), coordinates.z()
            ));
        } catch (IllegalArgumentException failure) {
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.invalid_coordinates"));
        }
    }

    private void requestWaypointTeleport(MapUiModel.WaypointView waypoint) {
        rememberWaypointFocusForOverlay(waypoint);
        teleportReturnsToCompactDetails = overlay == Overlay.COMPACT_DETAILS && layout.compact();
        teleportReturnsToEditor = false;
        requestTeleport(new TeleportTarget(Optional.of(waypoint.id()), waypoint.name(), waypoint.dimensionId(),
                waypoint.x(), waypoint.y(), waypoint.z()));
    }

    private void requestTeleport(TeleportTarget target) {
        clearLocalResult();
        teleportTarget = target;
        if (teleportConfirmation()) {
            overlay = Overlay.TELEPORT_CONFIRM;
            rebuildWidgets();
        } else {
            executeTeleport();
        }
    }

    private void executeTeleport() {
        if (teleportTarget == null) {
            return;
        }
        boolean restoreEditorOnFailure = teleportReturnsToEditor && editor != null;
        boolean restoreCompactDetailsOnFailure = compactDetailReturnAvailable(
                teleportReturnsToCompactDetails, layout.compact(), primaryWaypoint().isPresent());
        MapUiModel.ActionResult result = teleportTarget.waypointId.isPresent()
                ? controller.teleportToWaypoint(teleportTarget.waypointId.orElseThrow())
                : controller.teleportToCoordinates(teleportTarget.dimensionId, teleportTarget.x,
                        teleportTarget.y, teleportTarget.z);
        teleportTarget = null;
        teleportReturnsToEditor = false;
        teleportReturnsToCompactDetails = false;
        if (restoreEditorOnFailure && result.status() != MapUiModel.Status.SUCCESS) {
            overlay = Overlay.EDITOR;
            requestedFocusAnchor = FocusAnchor.EDITOR_TELEPORT;
        } else if (restoreCompactDetailsOnFailure && result.status() != MapUiModel.Status.SUCCESS) {
            overlay = Overlay.COMPACT_DETAILS;
            requestedFocusAnchor = FocusAnchor.DETAIL_TELEPORT;
        } else {
            overlay = Overlay.NONE;
            if (editor != null) {
                editor = null;
                resetEditorSurface();
            }
            queueOverlayReturnTarget();
        }
        refreshView(false);
        // Bind feedback to the final surface after refresh has reconciled a stale/deleted target.
        // Otherwise a missing waypoint could close compact details and strand the error on it.
        showResult(result);
        rebuildWidgets();
    }

    private void openDeleteConfirmation() {
        openDeleteConfirmation(Set.copyOf(selected));
    }

    private void openDeleteConfirmation(Set<UUID> waypointIds) {
        if (!interactive() || waypointIds.isEmpty()) {
            return;
        }
        clearLocalResult();
        deleteReturnsToCompactDetails = overlay == Overlay.COMPACT_DETAILS && layout.compact();
        focusedListWaypoint().ifPresent(this::rememberWaypointFocusForOverlay);
        pendingDeleteIds.clear();
        pendingDeleteIds.addAll(waypointIds);
        overlay = Overlay.DELETE_CONFIRM;
        rebuildWidgets();
    }

    private void openGroupDeleteConfirmation() {
        if (deletableFilteredGroup()) {
            clearLocalResult();
            overlayReturnAnchor = FocusAnchor.FOOTER_DELETE_GROUP;
            overlay = Overlay.GROUP_DELETE_CONFIRM;
            rebuildWidgets();
        }
    }

    private void openGroupRename() {
        if (renamableFilteredGroup()) {
            clearLocalResult();
            overlayReturnAnchor = FocusAnchor.FOOTER_RENAME_GROUP;
            renameGroupDraft = groupEditorValue(groupFilter);
            overlay = Overlay.GROUP_RENAME;
            rebuildWidgets();
        }
    }

    private void confirmGroupRename() {
        if (!renamableFilteredGroup() || renameGroupField == null) {
            closeOverlay();
            return;
        }
        renameGroupDraft = renameGroupField.getText();
        beginWaypointMutation(
                controller.startRenameWaypointGroup(groupFilter, renameGroupDraft.strip()),
                PendingWaypointUiAction.GROUP_RENAME
        );
    }

    private void confirmGroupDelete() {
        if (!deletableFilteredGroup()) {
            closeOverlay();
            return;
        }
        beginWaypointMutation(
                controller.startDeleteWaypointGroup(groupFilter),
                PendingWaypointUiAction.GROUP_DELETE
        );
    }

    private void confirmDelete() {
        if (view == null || pendingDeleteIds.isEmpty()) {
            return;
        }
        boolean includesDeath = view.waypoints().stream()
                .anyMatch(waypoint -> pendingDeleteIds.contains(waypoint.id()) && waypoint.deathPoint());
        beginWaypointMutation(
                controller.startDeleteWaypoints(Set.copyOf(pendingDeleteIds), includesDeath),
                PendingWaypointUiAction.DELETE
        );
    }

    private void openDuplicate() {
        if (duplicateId == null || view == null) {
            return;
        }
        Optional<MapUiModel.WaypointView> existing = view.waypoints().stream()
                .filter(waypoint -> waypoint.id().equals(duplicateId))
                .findFirst();
        if (existing.isEmpty()) {
            clearLocalResult();
            duplicateId = null;
            overlay = Overlay.EDITOR;
            requestedFocusAnchor = FocusAnchor.EDITOR_SAVE;
            showResult(MapUiModel.ActionResult.error("screen.minecraft_map.error.waypoint_missing"));
            rebuildWidgets();
            return;
        }
        clearLocalResult();
        clearOverlayReturnTargets();
        selectPrimary(existing.orElseThrow());
        duplicateId = null;
        editor = null;
        resetEditorSurface();
        if (!layout.compact()) {
            overlay = Overlay.NONE;
        }
        rebuildWidgets();
    }

    private void closeOverlay() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        overlay = Overlay.NONE;
        editor = null;
        duplicateId = null;
        pendingDeleteIds.clear();
        renameGroupDraft = "";
        teleportTarget = null;
        teleportReturnsToEditor = false;
        teleportReturnsToCompactDetails = false;
        deleteReturnsToCompactDetails = false;
        resetEditorSurface();
        clearLocalResult();
        queueOverlayReturnTarget();
        rebuildWidgets();
    }

    private void cancelTeleport() {
        teleportTarget = null;
        if (teleportReturnsToEditor && editor != null) {
            teleportReturnsToEditor = false;
            teleportReturnsToCompactDetails = false;
            clearLocalResult();
            overlay = Overlay.EDITOR;
            requestedFocusAnchor = FocusAnchor.EDITOR_TELEPORT;
            rebuildWidgets();
            return;
        }
        if (compactDetailReturnAvailable(
                teleportReturnsToCompactDetails, layout.compact(), primaryWaypoint().isPresent())) {
            teleportReturnsToCompactDetails = false;
            clearLocalResult();
            overlay = Overlay.COMPACT_DETAILS;
            requestedFocusAnchor = FocusAnchor.DETAIL_TELEPORT;
            rebuildWidgets();
            return;
        }
        teleportReturnsToCompactDetails = false;
        closeOverlay();
    }

    private void cancelDelete() {
        if (activeWaypointOperationId != 0L) {
            showResult(MapUiModel.ActionResult.loading("screen.minecraft_map.status.waypoint_saving"));
            return;
        }
        pendingDeleteIds.clear();
        clearLocalResult();
        if (compactDetailReturnAvailable(
                deleteReturnsToCompactDetails, layout.compact(), primaryWaypoint().isPresent())) {
            deleteReturnsToCompactDetails = false;
            overlay = Overlay.COMPACT_DETAILS;
            requestedFocusAnchor = FocusAnchor.DETAIL_DELETE;
            rebuildWidgets();
            return;
        }
        deleteReturnsToCompactDetails = false;
        closeOverlay();
    }

    private void copyCurrent() {
        if (view == null || client == null || view.privacyMode()) {
            return;
        }
        client.keyboard.setClipboard(formatCoordinates(
                view.actualPlayerX(), view.actualPlayerY(), view.actualPlayerZ()));
        showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_copied"));
    }

    private void copyWaypoint(MapUiModel.WaypointView waypoint) {
        if (client == null || view == null || view.privacyMode()) {
            showResult(MapUiModel.ActionResult.disabled("screen.minecraft_map.privacy.copy_disabled"));
            return;
        }
        client.keyboard.setClipboard(formatCoordinates(waypoint.x(), waypoint.y(), waypoint.z()));
        showResult(MapUiModel.ActionResult.success("screen.minecraft_map.success.coordinates_copied"));
    }

    private void selectPrimary(MapUiModel.WaypointView waypoint) {
        primaryId = waypoint.id();
        if (layout.compact()) {
            clearLocalResult();
            rememberWaypointFocusForOverlay(waypoint);
            overlay = Overlay.COMPACT_DETAILS;
        } else {
            requestedListFocusId = waypoint.id();
            requestedListCheckboxFocus = getFocused() instanceof SelectionCheckboxWidget;
        }
        rebuildWidgets();
    }

    private void waypointRowMousePressed(MapUiModel.WaypointView waypoint) {
        long now = Util.getMeasuringTimeMs();
        boolean doubleClick = !layout.compact()
                && waypoint.id().equals(lastClickedWaypointId)
                && now - lastWaypointClickMillis <= DOUBLE_CLICK_MILLIS;
        lastClickedWaypointId = doubleClick ? null : waypoint.id();
        lastWaypointClickMillis = doubleClick ? 0L : now;
        primaryId = waypoint.id();
        if (doubleClick && !waypoint.deathPoint()) {
            openEditEditor(waypoint);
            return;
        }
        if (layout.compact()) {
            clearLocalResult();
            rememberWaypointFocusForOverlay(waypoint);
            overlay = Overlay.COMPACT_DETAILS;
        } else {
            requestedListFocusId = waypoint.id();
            requestedListCheckboxFocus = false;
        }
        rebuildWidgets();
    }

    private void rememberWaypointFocusForOverlay(MapUiModel.WaypointView waypoint) {
        Object focused = getFocused();
        boolean listControlFocused = focused instanceof WaypointRowWidget
                || focused instanceof SelectionCheckboxWidget;
        boolean replaceOrigin = shouldReplaceReturnFocusOrigin(
                overlayReturnFocusId != null,
                waypoint.id().equals(overlayReturnFocusId),
                listControlFocused
        );
        overlayReturnFocusId = waypoint.id();
        if (replaceOrigin) {
            overlayReturnCheckboxFocus = focused instanceof SelectionCheckboxWidget;
        }
    }

    static boolean shouldReplaceReturnFocusOrigin(
            boolean existingTarget,
            boolean sameTarget,
            boolean listControlFocused
    ) {
        return !existingTarget || !sameTarget || listControlFocused;
    }

    private void queueOverlayReturnFocus() {
        UUID focusId = overlayReturnFocusId;
        boolean checkboxFocus = overlayReturnCheckboxFocus;
        overlayReturnFocusId = null;
        overlayReturnCheckboxFocus = false;
        if (focusId == null || filteredWaypoints().stream().noneMatch(waypoint -> waypoint.id().equals(focusId))) {
            if (focusId != null) {
                // Deleting or filtering away the trigger makes a row return impossible. Route to
                // the stable filter control, with the search field as its compact-layout fallback.
                requestedFocusAnchor = FocusAnchor.FILTER_GROUP;
            }
            return;
        }
        requestedListFocusId = focusId;
        requestedListCheckboxFocus = checkboxFocus;
    }

    private void clearOverlayReturnTargets() {
        overlayReturnAnchor = FocusAnchor.NONE;
        overlayReturnFocusId = null;
        overlayReturnCheckboxFocus = false;
    }

    private void toggleSelection(MapUiModel.WaypointView waypoint) {
        if (waypoint.deathPoint()) {
            return;
        }
        if (!selected.add(waypoint.id())) {
            selected.remove(waypoint.id());
        }
        primaryId = waypoint.id();
        requestedListFocusId = waypoint.id();
        requestedListCheckboxFocus = getFocused() instanceof SelectionCheckboxWidget;
        rebuildWidgets();
    }

    private void clearSelection() {
        selected.clear();
        rebuildWidgets();
    }

    private void selectAll() {
        requestFocusedListWidgetAfterRebuild();
        filteredWaypoints().stream()
                .filter(waypoint -> !waypoint.deathPoint())
                .map(MapUiModel.WaypointView::id)
                .forEach(selected::add);
        rebuildWidgets();
    }

    private void requestFocusedListWidgetAfterRebuild() {
        Object focused = getFocused();
        if (focused instanceof WaypointRowWidget row) {
            requestedListFocusId = row.waypoint.id();
            requestedListCheckboxFocus = false;
        } else if (focused instanceof SelectionCheckboxWidget checkbox) {
            requestedListFocusId = checkbox.waypoint.id();
            requestedListCheckboxFocus = true;
        }
    }

    private void toggleVisibility() {
        List<MapUiModel.WaypointView> values = selectedWaypointViews();
        if (values.isEmpty()) {
            return;
        }
        boolean target = values.stream().anyMatch(waypoint -> !waypoint.visible());
        beginWaypointMutation(
                controller.startSetWaypointsVisible(Set.copyOf(selected), target),
                PendingWaypointUiAction.SIMPLE,
                FocusAnchor.FOOTER_VISIBILITY
        );
    }

    private void setVisibility(Set<UUID> waypointIds, boolean visible, FocusAnchor focusAnchor) {
        if (waypointIds.isEmpty()) {
            return;
        }
        beginWaypointMutation(
                controller.startSetWaypointsVisible(waypointIds, visible),
                PendingWaypointUiAction.SIMPLE,
                focusAnchor
        );
    }

    private void favoriteSelection() {
        List<MapUiModel.WaypointView> values = selectedWaypointViews();
        if (values.isEmpty()) {
            return;
        }
        boolean target = values.stream().anyMatch(waypoint -> !waypoint.favorite());
        setFavorite(Set.copyOf(selected), target, FocusAnchor.FOOTER_FAVORITE);
    }

    private void openGroupMovePicker() {
        if (selectedWaypointViews().isEmpty() || view == null || view.groupOptions().isEmpty()) {
            return;
        }
        clearLocalResult();
        overlayReturnAnchor = FocusAnchor.FOOTER_MOVE_GROUP;
        groupPickerPurpose = GroupPickerPurpose.MOVE;
        pickerPage = 0;
        overlay = Overlay.GROUP_PICKER;
        rebuildWidgets();
    }

    private void openColorPicker() {
        if (selectedWaypointViews().isEmpty() || view == null || view.colorOptions().isEmpty()) {
            return;
        }
        clearLocalResult();
        overlayReturnAnchor = FocusAnchor.FOOTER_RECOLOR;
        pickerPage = 0;
        overlay = Overlay.COLOR_PICKER;
        rebuildWidgets();
    }

    private void chooseGroup(String group) {
        if (groupPickerPurpose == GroupPickerPurpose.FILTER) {
            groupFilter = group;
            selected.clear();
            primaryId = null;
            listScroll = 0;
            saveSessionState();
            overlay = Overlay.NONE;
            queueOverlayReturnTarget();
            rebuildWidgets();
            return;
        }
        beginWaypointMutation(
                controller.startSetWaypointsGroup(Set.copyOf(selected), group),
                PendingWaypointUiAction.PICKER
        );
    }

    private void chooseColor(int colorArgb) {
        beginWaypointMutation(
                controller.startSetWaypointsColor(Set.copyOf(selected), colorArgb),
                PendingWaypointUiAction.PICKER
        );
    }

    private void setFavorite(Set<UUID> ids, boolean favorite, FocusAnchor focusAnchor) {
        beginWaypointMutation(
                controller.startSetWaypointsFavorite(ids, favorite),
                PendingWaypointUiAction.SIMPLE,
                focusAnchor
        );
    }

    private void undo() {
        beginWaypointMutation(
                controller.startUndoLastWaypointDelete(),
                PendingWaypointUiAction.SIMPLE,
                FocusAnchor.FOOTER_UNDO
        );
    }

    private void openGroupFilterPicker() {
        clearLocalResult();
        overlayReturnAnchor = FocusAnchor.FILTER_GROUP;
        groupPickerPurpose = GroupPickerPurpose.FILTER;
        pickerPage = 0;
        overlay = Overlay.GROUP_PICKER;
        rebuildWidgets();
    }

    private void cycleDimensionFilter() {
        if (view == null) {
            return;
        }
        List<String> filters = new ArrayList<>();
        filters.add(FILTER_ALL);
        filters.addAll(view.dimensions().stream().map(MapUiModel.DimensionOption::id).distinct().toList());
        int index = filters.indexOf(dimensionFilter);
        dimensionFilter = filters.get((Math.max(-1, index) + 1) % filters.size());
        selected.clear();
        primaryId = null;
        listScroll = 0;
        saveSessionState();
        rebuildWidgets();
    }

    private void resetEditorSurface() {
        editorPage = EditorPage.POSITION;
        editorPopup = EditorPopup.NONE;
        editorPopupReturnAnchor = FocusAnchor.NONE;
        newGroupDraft = "";
        editorPickerSearch = "";
        editorPickerScroll = 0;
        editorPickerSearchDirty = false;
    }

    private List<MapUiModel.WaypointView> filteredWaypoints() {
        if (view == null) {
            filteredSource = null;
            filteredCache = List.of();
            return List.of();
        }
        List<MapUiModel.WaypointView> source = view.waypoints();
        refreshGroupStats();
        refreshDimensionSearchTexts();
        Sort effectiveSort = effectiveSort();
        double playerX = coordinateBucket(view.actualPlayerX());
        double playerY = coordinateBucket(view.actualPlayerY());
        double playerZ = coordinateBucket(view.actualPlayerZ());
        if (filteredSource == source
                && cachedSearch.equals(search)
                && cachedGroupFilter.equals(groupFilter)
                && cachedDimensionFilter.equals(dimensionFilter)
                && cachedSort == effectiveSort
                && cachedPlayerDimension.equals(view.actualPlayerDimensionId())
                && Double.compare(cachedPlayerX, playerX) == 0
                && Double.compare(cachedPlayerY, playerY) == 0
                && Double.compare(cachedPlayerZ, playerZ) == 0) {
            return filteredCache;
        }
        String query = search.strip().toLowerCase(Locale.ROOT);
        Comparator<MapUiModel.WaypointView> comparator = switch (effectiveSort) {
            case DISTANCE -> Comparator.comparingDouble(this::distanceForSort)
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case FAVORITES -> Comparator.comparing(MapUiModel.WaypointView::favorite).reversed()
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case NAME -> Comparator.comparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case NEWEST -> Comparator.comparingLong(MapUiModel.WaypointView::createdAtEpochMillis).reversed();
            case GROUP -> Comparator.comparing(
                            (MapUiModel.WaypointView waypoint) -> cachedGroupSearchTexts.getOrDefault(
                                    waypoint.groupId(), waypoint.groupId()),
                            String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
            case DIMENSION -> Comparator.comparing(
                            (MapUiModel.WaypointView waypoint) -> cachedDimensionSortTexts.getOrDefault(
                                    waypoint.dimensionId(), waypoint.dimensionId()),
                            String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(MapUiModel.WaypointView::name, String.CASE_INSENSITIVE_ORDER);
        };
        filteredCache = source.stream()
                .filter(waypoint -> FILTER_ALL.equals(groupFilter)
                        || FILTER_FAVORITES.equals(groupFilter) && waypoint.favorite()
                        || waypoint.groupId().equals(groupFilter))
                .filter(waypoint -> FILTER_ALL.equals(dimensionFilter)
                        || waypoint.dimensionId().equals(dimensionFilter))
                .filter(waypoint -> query.isEmpty()
                        || (waypoint.name() + " " + waypoint.groupId() + " "
                        + cachedGroupSearchTexts.getOrDefault(waypoint.groupId(), waypoint.groupId())
                        + " " + cachedDimensionSearchTexts.getOrDefault(
                        waypoint.dimensionId(), waypoint.dimensionId()))
                        .toLowerCase(Locale.ROOT).contains(query))
                .sorted(comparator)
                .toList();
        filteredSource = source;
        cachedSearch = search;
        cachedGroupFilter = groupFilter;
        cachedDimensionFilter = dimensionFilter;
        cachedSort = effectiveSort;
        cachedPlayerDimension = view.actualPlayerDimensionId();
        cachedPlayerX = playerX;
        cachedPlayerY = playerY;
        cachedPlayerZ = playerZ;
        return filteredCache;
    }

    private List<String> groupFilters() {
        refreshGroupStats();
        return cachedGroupFilters;
    }

    private void refreshGroupStats() {
        if (view == null) {
            groupStatsSource = null;
            cachedGroupOptions = List.of();
            cachedGroupFilters = List.of(FILTER_ALL, FILTER_FAVORITES);
            cachedGroupCounts = Map.of();
            cachedGroupSearchTexts = Map.of();
            return;
        }
        LinkedHashMap<String, String> searchTexts = new LinkedHashMap<>();
        for (MapUiModel.WaypointOption option : view.groupOptions()) {
            searchTexts.put(option.id(), option.displayName()
                    .orElseGet(() -> Text.translatable(option.labelKey()).getString()));
        }
        if (groupStatsSource == view.waypoints()
                && cachedGroupOptions.equals(view.groupOptions())
                && cachedGroupSearchTexts.equals(searchTexts)) {
            return;
        }
        LinkedHashSet<String> groups = new LinkedHashSet<>();
        groups.add(FILTER_ALL);
        groups.add(FILTER_FAVORITES);
        view.groupOptions().forEach(option -> groups.add(option.id()));
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        LinkedHashSet<String> derived = new LinkedHashSet<>();
        for (MapUiModel.WaypointView waypoint : view.waypoints()) {
            if (!waypoint.groupId().isBlank()) {
                derived.add(waypoint.groupId());
                counts.merge(waypoint.groupId(), 1, Integer::sum);
            }
        }
        derived.stream().sorted(String.CASE_INSENSITIVE_ORDER).forEach(groups::add);
        groupStatsSource = view.waypoints();
        cachedGroupOptions = List.copyOf(view.groupOptions());
        cachedGroupFilters = List.copyOf(groups);
        cachedGroupCounts = Map.copyOf(counts);
        cachedGroupSearchTexts = Map.copyOf(searchTexts);
        filteredSource = null;
    }

    private void refreshDimensionSearchTexts() {
        if (view == null) {
            if (!cachedDimensionSearchTexts.isEmpty()) {
                cachedDimensionSearchTexts = Map.of();
                cachedDimensionSortTexts = Map.of();
                filteredSource = null;
            }
            return;
        }
        LinkedHashMap<String, String> searchTexts = new LinkedHashMap<>();
        LinkedHashMap<String, String> sortTexts = new LinkedHashMap<>();
        for (MapUiModel.DimensionOption option : view.dimensions()) {
            String localized = Text.translatable(option.labelKey()).getString();
            searchTexts.put(option.id(), option.id() + " " + localized);
            sortTexts.put(option.id(), localized);
        }
        Map<String, String> next = Map.copyOf(searchTexts);
        Map<String, String> nextSort = Map.copyOf(sortTexts);
        if (!cachedDimensionSearchTexts.equals(next) || !cachedDimensionSortTexts.equals(nextSort)) {
            cachedDimensionSearchTexts = next;
            cachedDimensionSortTexts = nextSort;
            filteredSource = null;
        }
    }

    private Optional<MapUiModel.WaypointView> primaryWaypoint() {
        if (view == null || primaryId == null) {
            return Optional.empty();
        }
        List<MapUiModel.WaypointView> source = view.waypoints();
        if (primarySource != source || !Objects.equals(cachedPrimaryId, primaryId)) {
            primarySource = source;
            cachedPrimaryId = primaryId;
            cachedPrimary = source.stream()
                    .filter(waypoint -> waypoint.id().equals(primaryId))
                    .findFirst()
                    .orElse(null);
        }
        return Optional.ofNullable(cachedPrimary);
    }

    private List<MapUiModel.WaypointView> selectedWaypointViews() {
        return view == null ? List.of() : view.waypoints().stream()
                .filter(waypoint -> selected.contains(waypoint.id()) && !waypoint.deathPoint()).toList();
    }

    private Text waypointTooltip(MapUiModel.WaypointView waypoint) {
        MutableText details = Text.empty()
                .append(MapUiTexts.dynamic(waypoint.name()))
                .append("\n")
                .append(Text.translatable("screen.minecraft_map.coordinates.details.group",
                        groupText(waypoint.groupId())))
                .append("\n");
        return view.privacyMode()
                ? details.append(Text.translatable("screen.minecraft_map.privacy.coordinates_hidden"))
                : details.append(Text.translatable("screen.minecraft_map.coordinates.tooltip",
                        MapUiTexts.coordinates(waypoint.x(), waypoint.y(), waypoint.z()), distanceText(waypoint)));
    }

    private Text distanceText(MapUiModel.WaypointView waypoint) {
        if (view.privacyMode()) {
            return Text.translatable("screen.minecraft_map.coordinates.distance.hidden");
        }
        if (!waypoint.dimensionId().equals(view.actualPlayerDimensionId())) {
            return Text.translatable("screen.minecraft_map.coordinates.distance.other_dimension");
        }
        return Text.translatable("screen.minecraft_map.coordinates.distance.blocks",
                Math.round(distanceForSort(waypoint)));
    }

    private double distanceForSort(MapUiModel.WaypointView waypoint) {
        if (view == null || !waypoint.dimensionId().equals(view.actualPlayerDimensionId())) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = waypoint.x() - view.actualPlayerX();
        double dy = waypoint.y() - view.actualPlayerY();
        double dz = waypoint.z() - view.actualPlayerZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private Sort effectiveSort() {
        return resolveSort(sort, view != null && view.privacyMode());
    }

    static Sort resolveSort(Sort requested, boolean privacyMode) {
        return privacyMode && requested == Sort.DISTANCE ? Sort.NAME : requested;
    }

    private Sort nextAvailableSort() {
        Sort next = effectiveSort().next();
        if (view != null && view.privacyMode() && next == Sort.DISTANCE) {
            next = next.next();
        }
        return next;
    }

    private Text groupFilterText() {
        return FILTER_ALL.equals(groupFilter)
                ? Text.translatable("screen.minecraft_map.coordinates.filter.all")
                : FILTER_FAVORITES.equals(groupFilter)
                ? Text.translatable("screen.minecraft_map.coordinates.filter.favorites")
                : groupText(groupFilter);
    }

    private Text groupPickerText(String groupId) {
        return FILTER_ALL.equals(groupId)
                ? Text.translatable("screen.minecraft_map.coordinates.filter.all")
                : FILTER_FAVORITES.equals(groupId)
                ? Text.translatable("screen.minecraft_map.coordinates.filter.favorites")
                : groupText(groupId);
    }

    private Text dimensionFilterText() {
        return FILTER_ALL.equals(dimensionFilter)
                ? Text.translatable("screen.minecraft_map.coordinates.filter.all")
                : dimensionText(dimensionFilter);
    }

    private Text groupText(String groupId) {
        if (view != null) {
            Optional<MapUiModel.WaypointOption> option = view.groupOptions().stream()
                    .filter(candidate -> candidate.id().equals(groupId)).findFirst();
            if (option.isPresent()) {
                MapUiModel.WaypointOption value = option.orElseThrow();
                return value.displayName().<Text>map(MapUiTexts::dynamic)
                        .orElseGet(() -> Text.translatable(value.labelKey()));
            }
        }
        return MapUiTexts.dynamic(groupId);
    }

    private String groupEditorValue(String groupId) {
        if (view == null) {
            return groupId;
        }
        return view.groupOptions().stream()
                .filter(option -> option.id().equals(groupId))
                .findFirst()
                .flatMap(MapUiModel.WaypointOption::displayName)
                .orElse(groupId);
    }

    private Text dimensionText(String dimensionId) {
        if (view != null) {
            Optional<MapUiModel.DimensionOption> option = view.dimensions().stream()
                    .filter(candidate -> candidate.id().equals(dimensionId)).findFirst();
            if (option.isPresent()) {
                MapUiModel.DimensionOption value = option.orElseThrow();
                return Text.translatable(value.labelKey());
            }
        }
        return MapUiTexts.dynamic(dimensionId);
    }

    private Text dimensionButtonText() {
        return Text.translatable("screen.minecraft_map.coordinates.editor.dimension",
                dimensionText(editor.dimensionId));
    }

    private Text iconButtonText() {
        Optional<MapUiModel.WaypointOption> option = view.iconOptions().stream()
                .filter(candidate -> candidate.id().equals(editor.iconId)).findFirst();
        Text label = option.<Text>map(value -> Text.translatable(value.labelKey()))
                .orElseGet(() -> MapUiTexts.dynamic(editor.iconId));
        return Text.translatable("screen.minecraft_map.coordinates.editor.icon", label);
    }

    private int groupCount(String group) {
        refreshGroupStats();
        return cachedGroupCounts.getOrDefault(group, 0);
    }

    private boolean deletableFilteredGroup() {
        if (view == null || groupFilter.startsWith("@") || "general".equals(groupFilter)) {
            return false;
        }
        Optional<MapUiModel.WaypointOption> option = view.groupOptions().stream()
                .filter(candidate -> candidate.id().equals(groupFilter))
                .findFirst();
        if (option.isPresent()) {
            return option.orElseThrow().custom();
        }
        return groupCount(groupFilter) > 0;
    }

    private boolean renamableFilteredGroup() {
        return view != null && !groupFilter.startsWith("@")
                && view.groupOptions().stream()
                .anyMatch(option -> option.id().equals(groupFilter) && option.custom());
    }

    private int visibleRows() {
        return layout.visibleRowCount();
    }

    private boolean contextualFooterVisible() {
        return !selected.isEmpty()
                || view != null && view.canUndoWaypointDelete()
                || renamableFilteredGroup()
                || deletableFilteredGroup();
    }

    private int maximumListScroll() {
        return Math.max(0, filteredWaypoints().size() - visibleRows());
    }

    private void setListScroll(int requestedScroll) {
        int next = clamp(requestedScroll, 0, maximumListScroll());
        if (next != listScroll) {
            if (getFocused() instanceof WaypointRowWidget || getFocused() instanceof SelectionCheckboxWidget) {
                setFocused(null);
            }
            requestedListFocusId = null;
            requestedListFocusWidget = null;
            listScroll = next;
            rebuildWidgets();
        }
    }

    private ListScrollbarGeometry listScrollbarGeometry() {
        return listScrollbarGeometry(
                layout.scrollbarLeft(), layout.scrollbarTop(), layout.scrollbarRight(), layout.scrollbarBottom(),
                filteredWaypoints().size(), visibleRows(), listScroll
        );
    }

    static ListScrollbarGeometry listScrollbarGeometry(
            int trackLeft,
            int trackTop,
            int trackRight,
            int trackBottom,
            int totalItems,
            int visibleRows,
            int scroll
    ) {
        int trackHeight = Math.max(1, trackBottom - trackTop);
        int safeTotal = Math.max(0, totalItems);
        int safeVisible = Math.max(1, visibleRows);
        int maximumScroll = Math.max(0, safeTotal - safeVisible);
        int thumbHeight = maximumScroll == 0
                ? trackHeight
                : Math.min(trackHeight, Math.max(
                        LIST_SCROLLBAR_MIN_THUMB_HEIGHT,
                        (int) Math.round(trackHeight * Math.min(safeTotal, safeVisible) / (double) safeTotal)
                ));
        int travel = Math.max(0, trackHeight - thumbHeight);
        int clampedScroll = clamp(scroll, 0, maximumScroll);
        int thumbTop = trackTop + (maximumScroll == 0
                ? 0
                : (int) Math.round(travel * clampedScroll / (double) maximumScroll));
        return new ListScrollbarGeometry(
                trackLeft, trackTop, trackRight, trackBottom,
                thumbTop, thumbTop + thumbHeight, maximumScroll
        );
    }

    private void renderListScrollbar(DrawContext context, int mouseX, int mouseY) {
        ListScrollbarGeometry scrollbar = listScrollbarGeometry();
        context.fill(scrollbar.trackLeft(), scrollbar.trackTop(), scrollbar.trackRight(), scrollbar.trackBottom(),
                MapUiTheme.PANEL_INSET);
        int thumbColor = !scrollbar.scrollable()
                ? MapUiTheme.BORDER
                : draggingListScrollbar
                ? MapUiTheme.ACCENT
                : scrollbar.thumbContains(mouseX, mouseY)
                ? MapUiTheme.ACCENT_MUTED
                : MapUiTheme.BORDER_STRONG;
        context.fill(scrollbar.trackLeft(), scrollbar.thumbTop(),
                scrollbar.trackRight(), scrollbar.thumbBottom(), thumbColor);
    }

    private boolean listOwnsKeyboardShortcut() {
        Object focused = getFocused();
        return listOwnsKeyboardShortcut(
                focused != null,
                focused instanceof WaypointRowWidget,
                focused instanceof SelectionCheckboxWidget
        );
    }

    static boolean listOwnsKeyboardShortcut(boolean hasFocus, boolean rowFocus, boolean checkboxFocus) {
        return !hasFocus || rowFocus || checkboxFocus;
    }

    private void requestInitialFocus(ClickableWidget widget) {
        requestedInitialFocusWidget = Objects.requireNonNull(widget, "widget");
        setInitialFocus(widget);
    }

    private <T extends ClickableWidget> T registerFocusAnchor(FocusAnchor anchor, T widget) {
        if (anchor != FocusAnchor.NONE) {
            focusAnchors.put(anchor, widget);
        }
        return widget;
    }

    private void queueOverlayReturnTarget() {
        if (overlayReturnAnchor != FocusAnchor.NONE) {
            FocusAnchor anchor = overlayReturnAnchor;
            if (detailAnchorNeedsRowFallback(
                    isDetailAnchor(anchor), layout.compact(), overlayReturnFocusId != null)) {
                overlayReturnAnchor = FocusAnchor.NONE;
                queueOverlayReturnFocus();
                return;
            }
            requestedFocusAnchor = anchor;
            clearOverlayReturnTargets();
            return;
        }
        queueOverlayReturnFocus();
    }

    private static boolean isDetailAnchor(FocusAnchor anchor) {
        return switch (anchor) {
            case DETAIL_EDIT, DETAIL_TELEPORT, DETAIL_DELETE, DETAIL_VISIBILITY, DETAIL_FAVORITE -> true;
            default -> false;
        };
    }

    static boolean compactDetailReturnAvailable(
            boolean returnRequested,
            boolean compact,
            boolean primaryAvailable
    ) {
        return returnRequested && compact && primaryAvailable;
    }

    static boolean compactDetailsOverlayInvalid(
            boolean compactDetailsOpen,
            boolean compact,
            boolean primaryAvailable
    ) {
        return compactDetailsOpen && (!compact || !primaryAvailable);
    }

    static boolean responsiveDetailResultMovesToMain(
            boolean compactDetailsOpen,
            boolean compact,
            boolean primaryAvailable,
            boolean currentResultVisible
    ) {
        return compactDetailsOpen && !compact && primaryAvailable && currentResultVisible;
    }

    static boolean detailAnchorNeedsRowFallback(
            boolean detailAnchor,
            boolean compact,
            boolean rowTargetAvailable
    ) {
        return detailAnchor && compact && rowTargetAvailable;
    }

    static boolean completionAnchorNeedsRowFallback(
            boolean overlayOpen,
            boolean detailAnchor,
            boolean detailSurfaceAvailable,
            boolean rowTargetAvailable
    ) {
        return !overlayOpen && detailAnchor && !detailSurfaceAvailable && rowTargetAvailable;
    }

    private void queueEditorPopupReturnTarget() {
        if (editorPopupReturnAnchor != FocusAnchor.NONE) {
            requestedFocusAnchor = editorPopupReturnAnchor;
            editorPopupReturnAnchor = FocusAnchor.NONE;
        }
    }

    private void resolveMissingFocusAnchor() {
        if (requestedFocusAnchor == FocusAnchor.NONE) {
            return;
        }
        ClickableWidget requested = focusAnchors.get(requestedFocusAnchor);
        requestedFocusAnchor = FocusAnchor.NONE;
        if (requested != null && requested.active && requested.visible) {
            requestInitialFocus(requested);
            return;
        }
        if (overlay == Overlay.NONE && searchField != null && searchField.active && searchField.visible) {
            requestInitialFocus(searchField);
        }
    }

    private void applyRequestedInitialFocus() {
        ClickableWidget requested = requestedInitialFocusWidget;
        if (requested == null) {
            return;
        }
        boolean requestedAttached = children().stream().anyMatch(child -> child == requested);
        Object focused = getFocused();
        boolean focusedAttached = focused != null && children().stream().anyMatch(child -> child == focused);
        if (!requestedAttached || focusedAttached && focused != requested) {
            requestedInitialFocusWidget = null;
            return;
        }
        setInitialFocus(requested);
        requestedInitialFocusWidget = null;
    }

    private void clearDetachedFocus() {
        Object focused = getFocused();
        boolean attached = focused != null && children().stream().anyMatch(child -> child == focused);
        if (shouldClearDetachedFocus(focused != null, attached)) {
            setFocused(null);
        }
    }

    private void repairFocusAfterDispatch(FocusSurface previousSurface, double pointerX, double pointerY) {
        Object focused = getFocused();
        boolean attached = focused != null && children().stream().anyMatch(child -> child == focused);
        if (!shouldClearDetachedFocus(focused != null, attached)) {
            requestedInitialFocusWidget = null;
            return;
        }
        setFocused(null);
        if (overlay == Overlay.NONE) {
            applyRequestedListFocus();
        }
        if (getFocused() == null && previousSurface.equals(focusSurface())
                && Double.isFinite(pointerX) && Double.isFinite(pointerY)) {
            children().stream()
                    .filter(ClickableWidget.class::isInstance)
                    .map(ClickableWidget.class::cast)
                    .filter(widget -> widget.active && widget.visible && widget.isMouseOver(pointerX, pointerY))
                    .findFirst()
                    .ifPresent(this::setInitialFocus);
        }
        applyRequestedInitialFocus();
    }

    private FocusSurface focusSurface() {
        return overlay == Overlay.EDITOR
                ? new FocusSurface(overlay, editorPopup, editorPage)
                : new FocusSurface(overlay, EditorPopup.NONE, EditorPage.POSITION);
    }

    static boolean shouldClearDetachedFocus(boolean hasFocus, boolean focusAttached) {
        return hasFocus && !focusAttached;
    }

    static boolean shouldSubmitFormOnEnter(boolean submitActive, boolean hasFocus, boolean textFieldFocus) {
        return submitActive && (!hasFocus || textFieldFocus);
    }

    private void applyRequestedListFocus() {
        if (!shouldApplyPendingListFocus(
                overlay != Overlay.NONE,
                requestedListFocusId != null,
                requestedListFocusWidget != null
        )) {
            return;
        }
        setInitialFocus(requestedListFocusWidget);
        requestedListFocusId = null;
        requestedListCheckboxFocus = false;
        requestedListFocusWidget = null;
    }

    private void ensureRequestedListFocusVisible() {
        if (requestedListFocusId == null) {
            return;
        }
        int index = indexOfWaypoint(filteredWaypoints(), requestedListFocusId);
        if (index < 0) {
            requestedListFocusId = null;
            requestedListCheckboxFocus = false;
            requestedListFocusWidget = null;
            return;
        }
        if (index < listScroll) {
            listScroll = index;
        } else if (index >= listScroll + visibleRows()) {
            listScroll = Math.max(0, index - visibleRows() + 1);
        }
    }

    static boolean shouldApplyPendingListFocus(
            boolean overlayOpen,
            boolean requestPending,
            boolean widgetAvailable
    ) {
        return !overlayOpen && requestPending && widgetAvailable;
    }

    private record FocusSurface(Overlay overlay, EditorPopup editorPopup, EditorPage editorPage) {
    }

    private Optional<MapUiModel.WaypointView> focusedListWaypoint() {
        Object focused = getFocused();
        if (focused instanceof WaypointRowWidget row) {
            return Optional.of(row.waypoint);
        }
        if (focused instanceof SelectionCheckboxWidget checkbox) {
            return Optional.of(checkbox.waypoint);
        }
        return primaryWaypoint();
    }

    private boolean handleListKeyPressed(int keyCode) {
        Object focused = getFocused();
        boolean checkboxFocused = focused instanceof SelectionCheckboxWidget;
        boolean rowFocused = focused instanceof WaypointRowWidget;
        if (Screen.isSelectAll(keyCode)) {
            if (interactive()) {
                selectAll();
                return true;
            }
            return false;
        }
        List<MapUiModel.WaypointView> values = filteredWaypoints();
        Optional<MapUiModel.WaypointView> focusedWaypoint = focusedListWaypoint();
        if (keyCode == GLFW.GLFW_KEY_DELETE) {
            if (!interactive()) {
                return false;
            }
            Set<UUID> targets = !selected.isEmpty()
                    ? Set.copyOf(selected)
                    : focusedWaypoint.<Set<UUID>>map(waypoint -> Set.of(waypoint.id())).orElseGet(Set::of);
            if (!targets.isEmpty()) {
                openDeleteConfirmation(targets);
                return true;
            }
            return false;
        }
        if (values.isEmpty()) {
            return false;
        }
        UUID anchorId = focusedWaypoint.map(MapUiModel.WaypointView::id).orElse(null);
        int current = indexOfWaypoint(values, anchorId);
        int target = switch (keyCode) {
            case GLFW.GLFW_KEY_UP -> Math.max(0, current < 0 ? 0 : current - 1);
            case GLFW.GLFW_KEY_DOWN -> Math.min(values.size() - 1, current < 0 ? 0 : current + 1);
            case GLFW.GLFW_KEY_PAGE_UP -> Math.max(0, current < 0 ? 0 : current - Math.max(1, visibleRows()));
            case GLFW.GLFW_KEY_PAGE_DOWN -> Math.min(values.size() - 1,
                    current < 0 ? 0 : current + Math.max(1, visibleRows()));
            case GLFW.GLFW_KEY_HOME -> 0;
            case GLFW.GLFW_KEY_END -> values.size() - 1;
            default -> -1;
        };
        if (target >= 0) {
            focusWaypoint(values.get(target), checkboxFocused);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_SPACE && checkboxFocused) {
            return false;
        }
        if (keyCode == GLFW.GLFW_KEY_SPACE && interactive()
                && focusedWaypoint.isPresent() && !focusedWaypoint.orElseThrow().deathPoint()) {
            toggleSelection(focusedWaypoint.orElseThrow());
            return true;
        }
        if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && listEnterOpensDetails(focusedWaypoint.isPresent(), rowFocused,
                checkboxFocused, layout.compact())) {
            selectPrimary(focusedWaypoint.orElseThrow());
            return true;
        }
        return false;
    }

    static boolean listEnterOpensDetails(
            boolean hasWaypoint,
            boolean rowFocused,
            boolean checkboxFocused,
            boolean compact
    ) {
        return hasWaypoint && (rowFocused || checkboxFocused || compact);
    }

    private int indexOfWaypoint(List<MapUiModel.WaypointView> values, UUID waypointId) {
        if (waypointId == null) {
            return -1;
        }
        for (int index = 0; index < values.size(); index++) {
            if (values.get(index).id().equals(waypointId)) {
                return index;
            }
        }
        return -1;
    }

    private void focusWaypoint(MapUiModel.WaypointView waypoint, boolean checkboxFocus) {
        primaryId = waypoint.id();
        int index = indexOfWaypoint(filteredWaypoints(), primaryId);
        if (index < listScroll) {
            listScroll = index;
        } else if (index >= listScroll + visibleRows()) {
            listScroll = Math.max(0, index - visibleRows() + 1);
        }
        requestedListFocusId = waypoint.id();
        requestedListCheckboxFocus = checkboxFocus;
        rebuildWidgets();
    }

    private Text rowStateText(MapUiModel.WaypointView waypoint) {
        String key = waypoint.deathPoint()
                ? "screen.minecraft_map.coordinates.row.state.death"
                : waypoint.favorite() && !waypoint.visible()
                ? "screen.minecraft_map.coordinates.row.state.favorite_hidden"
                : waypoint.favorite()
                ? "screen.minecraft_map.coordinates.row.state.favorite"
                : !waypoint.visible()
                ? "screen.minecraft_map.coordinates.row.state.hidden"
                : "screen.minecraft_map.coordinates.row.state.visible";
        return Text.translatable(key);
    }

    private Text rowMetadataText(MapUiModel.WaypointView waypoint) {
        Text coordinates = view != null && view.privacyMode()
                ? Text.translatable("screen.minecraft_map.privacy.coordinates_hidden")
                : MapUiTexts.coordinates(waypoint.x(), waypoint.y(), waypoint.z());
        return Text.translatable(
                "screen.minecraft_map.coordinates.row.metadata",
                groupText(waypoint.groupId()),
                dimensionText(waypoint.dimensionId()),
                coordinates,
                distanceText(waypoint)
        );
    }

    private Text rowNarrationText(MapUiModel.WaypointView waypoint) {
        return Text.translatable(
                "screen.minecraft_map.coordinates.row.narration",
                MapUiTexts.dynamic(waypoint.name()),
                groupText(waypoint.groupId()),
                dimensionText(waypoint.dimensionId()),
                rowStateText(waypoint),
                rowMetadataText(waypoint)
        );
    }

    private boolean interactive() {
        return activeWaypointOperationId == 0L
                && view != null
                && view.status() == MapUiModel.Status.READY
                && !controller.recoveryRequired();
    }

    private Preferences preferences = Preferences.defaults();

    private void restoreSessionState() {
        String currentProfileId = view == null ? "" : view.profileId();
        if (sessionStateLoaded && Objects.equals(sessionStateProfileId, currentProfileId)) {
            return;
        }
        sessionStateLoaded = true;
        sessionStateProfileId = currentProfileId;
        try {
            MapUiModel.CoordinateManagerSessionState state = controller.coordinateManagerSessionState();
            search = state.search();
            groupFilter = groupFilters().contains(state.groupFilter()) ? state.groupFilter() : FILTER_ALL;
            boolean knownDimension = FILTER_ALL.equals(state.dimensionFilter()) || view != null
                    && view.dimensions().stream().anyMatch(option -> option.id().equals(state.dimensionFilter()));
            dimensionFilter = knownDimension ? state.dimensionFilter() : FILTER_ALL;
            sort = Sort.fromName(state.sortName());
        } catch (RuntimeException ignored) {
            search = "";
            groupFilter = FILTER_ALL;
            dimensionFilter = FILTER_ALL;
            sort = Sort.DISTANCE;
        }
    }

    private void saveSessionState() {
        if (!sessionStateLoaded) {
            return;
        }
        controller.updateCoordinateManagerSessionState(new MapUiModel.CoordinateManagerSessionState(
                search, groupFilter, dimensionFilter, sort.name()
        ));
    }

    private void refreshPreferences() {
        try {
            List<MapUiModel.SettingEntry> entries = controller.settingsView().entries();
            preferences = new Preferences(
                    choiceSetting(entries, "waypoints.default_group").orElse("general"),
                    choiceSetting(entries, "waypoints.default_color").orElse("cyan"),
                    choiceSetting(entries, "waypoints.default_icon").orElse("marker"),
                    toggleSetting(entries, "waypoints.teleport_confirmation").orElse(true)
            );
        } catch (RuntimeException ignored) {
            preferences = Preferences.defaults();
        }
    }

    private String defaultGroup() {
        return preferences.group;
    }

    private int defaultColorArgb() {
        return switch (preferences.color) {
            case "blue" -> 0xFF4A90FF;
            case "green" -> 0xFF57C96B;
            case "yellow" -> 0xFFF2C94C;
            case "red" -> 0xFFEB5757;
            case "purple" -> 0xFF9B6DFF;
            case "white" -> 0xFFFFFFFF;
            default -> 0xFF35CFF2;
        };
    }

    private String defaultIconId() {
        return "minecraft_map:" + preferences.icon;
    }

    private boolean teleportConfirmation() {
        return preferences.teleportConfirmation;
    }

    private static Optional<String> choiceSetting(List<MapUiModel.SettingEntry> entries, String id) {
        return entries.stream().filter(entry -> entry.id().equals(id)).findFirst()
                .map(MapUiModel.SettingEntry::committedValue)
                .filter(MapUiModel.ChoiceValue.class::isInstance)
                .map(MapUiModel.ChoiceValue.class::cast)
                .map(MapUiModel.ChoiceValue::id);
    }

    private static Optional<Boolean> toggleSetting(List<MapUiModel.SettingEntry> entries, String id) {
        return entries.stream().filter(entry -> entry.id().equals(id)).findFirst()
                .map(MapUiModel.SettingEntry::committedValue)
                .filter(MapUiModel.ToggleValue.class::isInstance)
                .map(MapUiModel.ToggleValue.class::cast)
                .map(MapUiModel.ToggleValue::enabled);
    }

    private void showResult(MapUiModel.ActionResult result) {
        localResult = Objects.requireNonNull(result, "result");
        localResultSurface = focusSurface();
        resultTicks = 100;
    }

    private MapUiModel.ActionResult currentLocalResult() {
        return localResult != null && Objects.equals(localResultSurface, focusSurface()) ? localResult : null;
    }

    private void clearLocalResult() {
        localResult = null;
        localResultSurface = null;
        resultTicks = 0;
    }

    private void beginWaypointMutation(
            MapUiModel.WaypointMutationStart start,
            PendingWaypointUiAction action
    ) {
        beginWaypointMutation(start, action, FocusAnchor.NONE);
    }

    private void beginWaypointMutation(
            MapUiModel.WaypointMutationStart start,
            PendingWaypointUiAction action,
            FocusAnchor focusAnchor
    ) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(focusAnchor, "focusAnchor");
        showResult(start.result());
        if (activeWaypointOperationId != 0L) {
            rebuildWidgets();
            return;
        }
        if (isDetailAnchor(focusAnchor)) {
            primaryWaypoint().ifPresent(this::rememberWaypointFocusForOverlay);
        }
        requestedFocusAnchor = focusAnchor;
        if (start.operation().isEmpty()) {
            pendingWaypointFocusAnchor = FocusAnchor.NONE;
            if (overlay == Overlay.NONE && isDetailAnchor(focusAnchor)) {
                clearOverlayReturnTargets();
            }
            rebuildWidgets();
            return;
        }
        activeWaypointOperationId = start.operation().orElseThrow().operationId();
        pendingWaypointUiAction = action;
        pendingWaypointFocusAnchor = focusAnchor;
        rebuildWidgets();
    }

    private void consumeOwnedWaypointMutationResult() {
        if (activeWaypointOperationId == 0L) {
            return;
        }
        controller.consumeWaypointMutationResult(activeWaypointOperationId).ifPresent(completed -> {
            PendingWaypointUiAction action = pendingWaypointUiAction;
            FocusAnchor completionFocusAnchor = pendingWaypointFocusAnchor;
            activeWaypointOperationId = 0L;
            pendingWaypointUiAction = PendingWaypointUiAction.NONE;
            pendingWaypointFocusAnchor = FocusAnchor.NONE;
            boolean committed = completed.durability() == MapUiModel.WaypointMutationDurability.COMMITTED
                    && completed.result().status() == MapUiModel.Status.SUCCESS;
            boolean closedOwningOverlay = false;
            if (committed) {
                switch (action) {
                    case EDITOR_SAVE -> {
                        overlay = Overlay.NONE;
                        editor = null;
                        duplicateId = null;
                        resetEditorSurface();
                        closedOwningOverlay = true;
                    }
                    case GROUP_RENAME, PICKER -> {
                        if (action == PendingWaypointUiAction.GROUP_RENAME) {
                            renameGroupDraft = "";
                        }
                        overlay = Overlay.NONE;
                        closedOwningOverlay = true;
                    }
                    case GROUP_DELETE -> {
                        groupFilter = "general";
                        selected.clear();
                        primaryId = null;
                        saveSessionState();
                        overlay = Overlay.NONE;
                        closedOwningOverlay = true;
                    }
                    case DELETE -> {
                        selected.removeAll(pendingDeleteIds);
                        if (primaryId != null && pendingDeleteIds.contains(primaryId)) {
                            primaryId = null;
                        }
                        pendingDeleteIds.clear();
                        deleteReturnsToCompactDetails = false;
                        overlay = Overlay.NONE;
                        closedOwningOverlay = true;
                    }
                    case SIMPLE, NONE -> {
                    }
                }
            }
            // COMMITTED refreshes the now-authoritative change; NOT_RECORDED refreshes the exact
            // rollback while retaining the owning editor, confirmation, picker, and selection.
            refreshView(false);
            if (committed && reconcileSelectionToFilteredView()) {
                closedOwningOverlay = true;
            }
            if (compactDetailsOverlayInvalid(
                    overlay == Overlay.COMPACT_DETAILS,
                    layout.compact(),
                    primaryWaypoint().isPresent()
            )) {
                overlay = Overlay.NONE;
                closedOwningOverlay = true;
            }
            if (closedOwningOverlay) {
                queueOverlayReturnTarget();
            } else if (completionFocusAnchor != FocusAnchor.NONE) {
                boolean detailSurfaceAvailable = !layout.compact() && primaryWaypoint().isPresent();
                if (completionAnchorNeedsRowFallback(
                        overlay != Overlay.NONE,
                        isDetailAnchor(completionFocusAnchor),
                        detailSurfaceAvailable,
                        overlayReturnFocusId != null
                )) {
                    queueOverlayReturnFocus();
                } else {
                    requestedFocusAnchor = completionFocusAnchor;
                    if (overlay == Overlay.NONE && isDetailAnchor(completionFocusAnchor)) {
                        clearOverlayReturnTargets();
                    }
                }
            }
            // Own the completion message by the post-transition surface. A failure remains with
            // its modal; a committed action closes first so its success appears on the manager.
            showResult(completed.result());
            rebuildWidgets();
        });
    }

    private boolean reconcileSelectionToFilteredView() {
        filteredSource = null;
        Set<UUID> visibleIds = filteredWaypoints().stream()
                .map(MapUiModel.WaypointView::id)
                .collect(java.util.stream.Collectors.toSet());
        selected.retainAll(visibleIds);
        boolean closedOverlay = false;
        if (primaryId != null && !visibleIds.contains(primaryId)) {
            primaryId = null;
            if (overlay == Overlay.COMPACT_DETAILS) {
                overlay = Overlay.NONE;
                closedOverlay = true;
            }
        }
        listScroll = clamp(listScroll, 0, Math.max(0, visibleIds.size() - visibleRows()));
        return closedOverlay;
    }

    private static double coordinateBucket(double coordinate) {
        return Math.floor(coordinate / 16.0D);
    }

    private static String formatCoordinateInput(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String formatCoordinates(double x, double y, double z) {
        return String.format(Locale.ROOT, "%.3f %.3f %.3f", x, y, z);
    }

    private static String defaultName(double x, double z) {
        return String.format(Locale.ROOT, "X %.0f Z %.0f", x, z);
    }

    private void drawFittedText(
            DrawContext context,
            Text text,
            int x,
            int y,
            int maximumWidth,
            int color,
            boolean shadow
    ) {
        String rendered = ellipsize(text.getString(), Math.max(0, maximumWidth), textRenderer::getWidth);
        context.drawText(textRenderer, Text.literal(rendered), x, y, color, shadow);
    }

    static String ellipsize(String value, int maximumWidth, ToIntFunction<String> widthOf) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(widthOf, "widthOf");
        if (maximumWidth <= 0) {
            return "";
        }
        if (widthOf.applyAsInt(value) <= maximumWidth) {
            return value;
        }
        String suffix = "…";
        int suffixWidth = widthOf.applyAsInt(suffix);
        if (suffixWidth > maximumWidth) {
            return "";
        }
        int codePoints = value.codePointCount(0, value.length());
        int low = 0;
        int high = codePoints;
        while (low < high) {
            int candidate = (low + high + 1) >>> 1;
            int end = value.offsetByCodePoints(0, candidate);
            String prefix = value.substring(0, end);
            if (widthOf.applyAsInt(prefix) + suffixWidth <= maximumWidth) {
                low = candidate;
            } else {
                high = candidate - 1;
            }
        }
        return value.substring(0, value.offsetByCodePoints(0, low)) + suffix;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private final class SelectionCheckboxWidget extends PressableWidget {
        private final MapUiModel.WaypointView waypoint;

        private SelectionCheckboxWidget(
                int x,
                int y,
                int width,
                int height,
                MapUiModel.WaypointView waypoint
        ) {
            super(x, y, width, height, Text.translatable(
                    selected.contains(waypoint.id())
                            ? "screen.minecraft_map.coordinates.selection.deselect"
                            : "screen.minecraft_map.coordinates.selection.select",
                    MapUiTexts.dynamic(waypoint.name())
            ));
            this.waypoint = waypoint;
            setTooltip(Tooltip.of(getMessage()));
        }

        @Override
        public void onPress() {
            if (active) {
                toggleSelection(waypoint);
            }
        }

        @Override
        protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
            int border = isFocused() || isHovered() ? MapUiTheme.ACCENT : MapUiTheme.BORDER_STRONG;
            context.fill(getX(), getY(), getRight(), getBottom(), border);
            context.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1,
                    active ? MapUiTheme.PANEL_INSET : 0xFF242A32);
            if (selected.contains(waypoint.id())) {
                context.drawCenteredTextWithShadow(textRenderer,
                        Text.translatable("screen.minecraft_map.coordinates.selection.checked"),
                        getX() + getWidth() / 2, getY() + 7,
                        active ? MapUiTheme.ACCENT : MapUiTheme.TEXT_MUTED);
            }
        }

        @Override
        protected void appendClickableNarrations(NarrationMessageBuilder builder) {
            appendDefaultNarrations(builder);
        }
    }

    private final class WaypointRowWidget extends PressableWidget {
        private final MapUiModel.WaypointView waypoint;

        private WaypointRowWidget(
                int x,
                int y,
                int width,
                int height,
                MapUiModel.WaypointView waypoint
        ) {
            super(x, y, width, height, rowNarrationText(waypoint));
            this.waypoint = waypoint;
            setTooltip(Tooltip.of(waypointTooltip(waypoint)));
        }

        @Override
        public void onPress() {
            if (active) {
                selectPrimary(waypoint);
            }
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            if (active) {
                waypointRowMousePressed(waypoint);
            }
        }

        @Override
        protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
            boolean primary = waypoint.id().equals(primaryId);
            int border = primary
                    ? MapUiTheme.ACCENT
                    : isFocused() || isHovered()
                    ? MapUiTheme.BORDER_STRONG
                    : MapUiTheme.BORDER;
            context.fill(getX(), getY(), getRight(), getBottom(), border);
            context.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1,
                    !active ? 0xFF242A32 : isHovered() ? MapUiTheme.PANEL_HOVER : MapUiTheme.PANEL_INSET);

            int iconX = getX() + 10;
            int centerY = getY() + getHeight() / 2;
            WaypointMarkerRenderer.draw(
                    context, iconX, centerY, waypoint.iconId(),
                    waypoint.colorArgb() | 0xFF000000, waypoint.deathPoint()
            );

            int textLeft = getX() + 19;
            int textRight = getRight() - MapUiTheme.SPACE_4;
            Text state = rowStateText(waypoint);
            int stateWidth = Math.min(72, textRenderer.getWidth(state));
            drawFittedText(context, state, textRight - stateWidth, getY() + 3,
                    stateWidth, waypoint.visible() ? MapUiTheme.TEXT_SECONDARY : MapUiTheme.TEXT_MUTED, false);
            drawFittedText(context, MapUiTexts.dynamic(waypoint.name()), textLeft, getY() + 3,
                    Math.max(1, textRight - stateWidth - MapUiTheme.SPACE_6 - textLeft),
                    active ? MapUiTheme.TEXT_PRIMARY : MapUiTheme.TEXT_MUTED, true);
            drawFittedText(context, rowMetadataText(waypoint), textLeft, getY() + 13,
                    Math.max(1, textRight - textLeft), MapUiTheme.TEXT_MUTED, false);
        }

        @Override
        protected void appendClickableNarrations(NarrationMessageBuilder builder) {
            appendDefaultNarrations(builder);
        }
    }

    private record FooterAction(String key, FocusAnchor anchor, Runnable action) {
        private FooterAction {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(action, "action");
        }
    }

    static record ListScrollbarGeometry(
            int trackLeft,
            int trackTop,
            int trackRight,
            int trackBottom,
            int thumbTop,
            int thumbBottom,
            int maximumScroll
    ) {
        boolean scrollable() {
            return maximumScroll > 0;
        }

        boolean trackContains(double x, double y) {
            return x >= trackLeft - LIST_SCROLLBAR_HIT_PADDING
                    && x < trackRight + LIST_SCROLLBAR_HIT_PADDING
                    && y >= trackTop && y < trackBottom;
        }

        boolean thumbContains(double x, double y) {
            return x >= trackLeft - LIST_SCROLLBAR_HIT_PADDING
                    && x < trackRight + LIST_SCROLLBAR_HIT_PADDING
                    && y >= thumbTop && y < thumbBottom;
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

    private enum Overlay {
        NONE,
        COMPACT_DETAILS,
        EDITOR,
        GROUP_RENAME,
        GROUP_PICKER,
        COLOR_PICKER,
        DUPLICATE,
        TELEPORT_CONFIRM,
        DELETE_CONFIRM,
        GROUP_DELETE_CONFIRM
    }

    private enum GroupPickerPurpose {
        FILTER,
        MOVE
    }

    private enum FocusAnchor {
        NONE,
        HEADER_SAVE_CURRENT,
        HEADER_ADD_CUSTOM,
        FILTER_GROUP,
        FOOTER_MOVE_GROUP,
        FOOTER_RECOLOR,
        FOOTER_DELETE,
        FOOTER_VISIBILITY,
        FOOTER_FAVORITE,
        FOOTER_UNDO,
        FOOTER_RENAME_GROUP,
        FOOTER_DELETE_GROUP,
        DETAIL_EDIT,
        DETAIL_TELEPORT,
        DETAIL_DELETE,
        DETAIL_VISIBILITY,
        DETAIL_FAVORITE,
        EDITOR_DIMENSION,
        EDITOR_GROUP,
        EDITOR_NEW_GROUP,
        EDITOR_ICON,
        EDITOR_CUSTOM_COLOR,
        EDITOR_SAVE,
        EDITOR_TELEPORT
    }

    private enum PendingWaypointUiAction {
        NONE,
        EDITOR_SAVE,
        GROUP_RENAME,
        GROUP_DELETE,
        DELETE,
        PICKER,
        SIMPLE
    }

    enum EditorPage {
        POSITION,
        APPEARANCE
    }

    private enum EditorPopup {
        NONE,
        GROUP,
        NEW_GROUP,
        DIMENSION,
        ICON,
        CUSTOM_COLOR
    }

    enum Sort {
        DISTANCE("screen.minecraft_map.coordinates.sort.distance"),
        FAVORITES("screen.minecraft_map.coordinates.sort.favorites"),
        NAME("screen.minecraft_map.coordinates.sort.name"),
        NEWEST("screen.minecraft_map.coordinates.sort.newest"),
        GROUP("screen.minecraft_map.coordinates.sort.group"),
        DIMENSION("screen.minecraft_map.coordinates.sort.dimension");

        private final String key;

        Sort(String key) {
            this.key = key;
        }

        private Sort next() {
            return values()[(ordinal() + 1) % values().length];
        }

        private static Sort fromName(String value) {
            try {
                return Sort.valueOf(value);
            } catch (IllegalArgumentException ignored) {
                return DISTANCE;
            }
        }
    }

    private static final class Editor {
        private final Optional<UUID> id;
        private final boolean coordinatesLocked;
        private final double lockedX;
        private final double lockedY;
        private final double lockedZ;
        private String name;
        private String xText;
        private String yText;
        private String zText;
        private String group;
        private int colorArgb;
        private String iconId;
        private String dimensionId;
        private boolean visible;
        private boolean favorite;

        private Editor(
                Optional<UUID> id,
                String name,
                String dimensionId,
                double x,
                double y,
                double z,
                String group,
                int colorArgb,
                String iconId,
                boolean visible,
                boolean favorite,
                boolean coordinatesLocked
        ) {
            this.id = id;
            this.name = name;
            this.dimensionId = dimensionId;
            this.lockedX = x;
            this.lockedY = y;
            this.lockedZ = z;
            this.xText = formatCoordinateInput(x);
            this.yText = formatCoordinateInput(y);
            this.zText = formatCoordinateInput(z);
            this.group = group;
            this.colorArgb = colorArgb;
            this.iconId = iconId;
            this.visible = visible;
            this.favorite = favorite;
            this.coordinatesLocked = coordinatesLocked;
        }

        private static Editor create(
                String name, String dimensionId, double x, double y, double z,
                String group, int colorArgb, String iconId, boolean lockCoordinates
        ) {
            return new Editor(Optional.empty(), name, dimensionId, x, y, z, group, colorArgb,
                    iconId, true, false, lockCoordinates);
        }

        private static Editor edit(MapUiModel.WaypointView waypoint, boolean lockCoordinates) {
            return new Editor(Optional.of(waypoint.id()), waypoint.name(), waypoint.dimensionId(),
                    waypoint.x(), waypoint.y(), waypoint.z(), waypoint.groupId(), waypoint.colorArgb(),
                    waypoint.iconId(), waypoint.visible(), waypoint.favorite(), lockCoordinates);
        }

        private CoordinateParser.Coordinates coordinates() {
            return coordinatesLocked
                    ? new CoordinateParser.Coordinates(lockedX, lockedY, lockedZ)
                    : CoordinateParser.parse(xText + " " + yText + " " + zText);
        }
    }

    private record TeleportTarget(
            Optional<UUID> waypointId,
            String name,
            String dimensionId,
            double x,
            double y,
            double z
    ) {
        private TeleportTarget {
            waypointId = Objects.requireNonNull(waypointId, "waypointId");
            name = Objects.requireNonNull(name, "name");
            dimensionId = Objects.requireNonNull(dimensionId, "dimensionId");
        }
    }

    private record Preferences(String group, String color, String icon, boolean teleportConfirmation) {
        private static Preferences defaults() {
            return new Preferences("general", "cyan", "marker", true);
        }
    }

    static record UiRect(int left, int top, int right, int bottom) {
        static UiRect sized(int left, int top, int width, int height) {
            return new UiRect(left, top, left + Math.max(1, width), top + Math.max(1, height));
        }

        int width() {
            return Math.max(1, right - left);
        }

        int height() {
            return Math.max(1, bottom - top);
        }

        boolean contains(double x, double y) {
            return x >= left && x < right && y >= top && y < bottom;
        }

        boolean intersects(UiRect other) {
            return left < other.right && right > other.left && top < other.bottom && bottom > other.top;
        }
    }

    /** Shared two-column picker geometry; short screens page six items instead of overlapping footer controls. */
    static final class PickerLayout {
        final Modal modal;
        final int pageSize;
        final UiRect previous;
        final UiRect next;
        final UiRect cancel;
        private final int optionLeft;
        private final int optionWidth;

        private PickerLayout(
                Modal modal,
                int pageSize,
                UiRect previous,
                UiRect next,
                UiRect cancel,
                int optionLeft,
                int optionWidth
        ) {
            this.modal = modal;
            this.pageSize = pageSize;
            this.previous = previous;
            this.next = next;
            this.cancel = cancel;
            this.optionLeft = optionLeft;
            this.optionWidth = optionWidth;
        }

        static PickerLayout calculate(int width, int height) {
            Modal modal = Modal.details(width, height);
            int x = modal.left() + MapUiTheme.SPACE_16;
            int available = modal.width() - MapUiTheme.SPACE_16 * 2;
            int half = (available - MapUiTheme.SPACE_4) / 2;
            int footerTop = modal.bottom() - 32;
            int third = (available - MapUiTheme.SPACE_8) / 3;
            UiRect previous = UiRect.sized(x, footerTop, third, MapUiTheme.CONTROL_HEIGHT);
            UiRect next = UiRect.sized(previous.right() + MapUiTheme.SPACE_4, footerTop,
                    third, MapUiTheme.CONTROL_HEIGHT);
            UiRect cancel = UiRect.sized(next.right() + MapUiTheme.SPACE_4, footerTop,
                    modal.right() - MapUiTheme.SPACE_16 - (next.right() + MapUiTheme.SPACE_4),
                    MapUiTheme.CONTROL_HEIGHT);
            return new PickerLayout(modal, modal.height() < 200 ? 6 : 8,
                    previous, next, cancel, x, half);
        }

        UiRect option(int localIndex) {
            int bounded = clamp(localIndex, 0, pageSize - 1);
            int column = bounded % 2;
            int row = bounded / 2;
            return UiRect.sized(optionLeft + column * (optionWidth + MapUiTheme.SPACE_4),
                    modal.top() + 42 + row * 24, optionWidth, MapUiTheme.CONTROL_HEIGHT);
        }
    }

    /** Text and actions share this geometry so compact detail metadata cannot bleed into its footer. */
    static final class CompactDetailLayout {
        final Modal modal;
        final UiRect close;
        final UiRect edit;
        final UiRect teleport;
        final UiRect copy;
        final UiRect favorite;
        final UiRect visibility;
        final UiRect delete;
        final boolean shortHeight;
        final int textTop;
        final int textLineHeight;
        final int textLeft;
        final int textWidth;

        private CompactDetailLayout(
                Modal modal,
                UiRect close,
                UiRect edit,
                UiRect teleport,
                UiRect copy,
                UiRect favorite,
                UiRect visibility,
                UiRect delete,
                boolean shortHeight,
                int textTop,
                int textLineHeight,
                int textLeft,
                int textWidth
        ) {
            this.modal = modal;
            this.close = close;
            this.edit = edit;
            this.teleport = teleport;
            this.copy = copy;
            this.favorite = favorite;
            this.visibility = visibility;
            this.delete = delete;
            this.shortHeight = shortHeight;
            this.textTop = textTop;
            this.textLineHeight = textLineHeight;
            this.textLeft = textLeft;
            this.textWidth = textWidth;
        }

        static CompactDetailLayout calculate(int width, int height) {
            Modal modal = Modal.details(width, height);
            int x = modal.left() + MapUiTheme.SPACE_16;
            int available = modal.width() - MapUiTheme.SPACE_16 * 2;
            int half = (available - MapUiTheme.SPACE_4) / 2;
            int firstActionTop = modal.bottom() - 82;
            UiRect edit = UiRect.sized(x, firstActionTop, half, MapUiTheme.CONTROL_HEIGHT);
            UiRect teleport = UiRect.sized(edit.right() + MapUiTheme.SPACE_4, firstActionTop,
                    half, MapUiTheme.CONTROL_HEIGHT);
            int secondActionTop = firstActionTop + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            UiRect copy = UiRect.sized(x, secondActionTop, half, MapUiTheme.CONTROL_HEIGHT);
            UiRect favorite = UiRect.sized(copy.right() + MapUiTheme.SPACE_4, secondActionTop,
                    half, MapUiTheme.CONTROL_HEIGHT);
            int thirdActionTop = secondActionTop + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            UiRect visibility = UiRect.sized(x, thirdActionTop, half, MapUiTheme.CONTROL_HEIGHT);
            UiRect delete = UiRect.sized(visibility.right() + MapUiTheme.SPACE_4, thirdActionTop,
                    half, MapUiTheme.CONTROL_HEIGHT);
            UiRect close = UiRect.sized(modal.right() - 58, modal.top() + MapUiTheme.SPACE_8,
                    46, MapUiTheme.CONTROL_HEIGHT);
            boolean shortHeight = modal.height() < 200;
            return new CompactDetailLayout(modal, close, edit, teleport, copy, favorite,
                    visibility, delete, shortHeight,
                    modal.top() + (shortHeight ? 39 : 40), shortHeight ? 11 : 16,
                    x, available);
        }

        UiRect textLine(int index) {
            return UiRect.sized(textLeft, textTop + clamp(index, 0, 5) * textLineHeight,
                    textWidth, STATUS_HEIGHT);
        }

        int metadataLineCount() {
            return shortHeight ? 4 : 6;
        }
    }

    /** One source of truth for editor widgets, labels, popovers, and layout verification. */
    static final class EditorLayout {
        final Modal modal;
        final UiRect positionTab;
        final UiRect appearanceTab;
        final UiRect name;
        final UiRect x;
        final UiRect y;
        final UiRect z;
        final UiRect dimension;
        final UiRect paste;
        final UiRect group;
        final UiRect newGroup;
        final UiRect icon;
        final UiRect visible;
        final UiRect favorite;
        final UiRect save;
        final UiRect teleport;
        final UiRect cancel;
        final UiRect status;
        final UiRect popup;
        final UiRect popupSearch;
        final UiRect popupField;
        final UiRect popupRed;
        final UiRect popupGreen;
        final UiRect popupBlue;
        final UiRect popupPrimary;
        final UiRect popupSecondary;
        final boolean shortHeight;
        private final int innerLeft;
        private final int innerWidth;
        private final int swatchTop;
        private final int swatchWidth;

        private EditorLayout(int screenWidth, int screenHeight, EditorPage page) {
            Objects.requireNonNull(page, "page");
            modal = Modal.editor(screenWidth, screenHeight);
            shortHeight = modal.height() < 220;
            innerLeft = modal.left() + MapUiTheme.SPACE_12;
            int innerRight = modal.right() - MapUiTheme.SPACE_12;
            innerWidth = Math.max(1, innerRight - innerLeft);

            int tabTop = modal.top() + (shortHeight ? 23 : 28);
            int tabWidth = Math.max(1, (innerWidth - MapUiTheme.SPACE_4) / 2);
            positionTab = UiRect.sized(innerLeft, tabTop, tabWidth, MapUiTheme.CONTROL_HEIGHT);
            appearanceTab = UiRect.sized(positionTab.right() + MapUiTheme.SPACE_4, tabTop,
                    innerRight - positionTab.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);

            int bodyTop = positionTab.bottom() + (shortHeight ? 2 : 16);
            name = UiRect.sized(innerLeft, bodyTop + (shortHeight ? 0 : 11),
                    innerWidth, MapUiTheme.CONTROL_HEIGHT);
            int axisTop = bodyTop + (shortHeight ? 24 : 47);
            int axisWidth = Math.max(1, (innerWidth - MapUiTheme.SPACE_8) / 3);
            x = UiRect.sized(innerLeft, axisTop, axisWidth, MapUiTheme.CONTROL_HEIGHT);
            y = UiRect.sized(x.right() + MapUiTheme.SPACE_4, axisTop, axisWidth, MapUiTheme.CONTROL_HEIGHT);
            z = UiRect.sized(y.right() + MapUiTheme.SPACE_4, axisTop,
                    innerRight - y.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);
            int pasteWidth = Math.min(116, Math.max(78, innerWidth / 3));
            int dimensionTop = bodyTop + (shortHeight ? 48 : 83);
            dimension = UiRect.sized(innerLeft, dimensionTop,
                    innerWidth - pasteWidth - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);
            paste = UiRect.sized(dimension.right() + MapUiTheme.SPACE_4, dimensionTop,
                    innerRight - dimension.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);

            int groupTop = bodyTop + (shortHeight ? 0 : 11);
            int newGroupWidth = Math.min(120, Math.max(84, innerWidth / 3));
            group = UiRect.sized(innerLeft, groupTop,
                    innerWidth - newGroupWidth - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);
            newGroup = UiRect.sized(group.right() + MapUiTheme.SPACE_4, groupTop,
                    innerRight - group.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);
            swatchTop = bodyTop + (shortHeight ? 24 : 48);
            swatchWidth = Math.max(1, (innerWidth - MapUiTheme.SPACE_12) / 4);
            int styleTop = bodyTop + (shortHeight ? 72 : 99);
            int styleWidth = Math.max(1, (innerWidth - MapUiTheme.SPACE_8) / 3);
            icon = UiRect.sized(innerLeft, styleTop, styleWidth, MapUiTheme.CONTROL_HEIGHT);
            visible = UiRect.sized(icon.right() + MapUiTheme.SPACE_4, styleTop,
                    styleWidth, MapUiTheme.CONTROL_HEIGHT);
            favorite = UiRect.sized(visible.right() + MapUiTheme.SPACE_4, styleTop,
                    innerRight - visible.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);

            int footerTop = modal.bottom() - (shortHeight ? 24 : 28);
            int footerWidth = Math.max(1, (innerWidth - MapUiTheme.SPACE_8) / 3);
            save = UiRect.sized(innerLeft, footerTop, footerWidth, MapUiTheme.CONTROL_HEIGHT);
            teleport = UiRect.sized(save.right() + MapUiTheme.SPACE_4, footerTop,
                    footerWidth, MapUiTheme.CONTROL_HEIGHT);
            cancel = UiRect.sized(teleport.right() + MapUiTheme.SPACE_4, footerTop,
                    innerRight - teleport.right() - MapUiTheme.SPACE_4, MapUiTheme.CONTROL_HEIGHT);
            status = shortHeight
                    ? UiRect.sized(innerLeft + innerWidth / 2, modal.top() + MapUiTheme.SPACE_12,
                            innerWidth - innerWidth / 2, 10)
                    : UiRect.sized(innerLeft, footerTop - 13, innerWidth, 10);

            int popupTop = shortHeight
                    ? modal.top() + MapUiTheme.SPACE_4
                    : Math.min(modal.top() + 52, modal.bottom() - 84);
            int popupBottom = shortHeight
                    ? modal.bottom() - MapUiTheme.SPACE_4
                    : Math.min(modal.bottom() - MapUiTheme.SPACE_4,
                            Math.max(popupTop + 72, footerTop - MapUiTheme.SPACE_4));
            popup = new UiRect(innerLeft, popupTop, innerRight, popupBottom);
            popupSearch = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popup.top() + 25,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
            popupField = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popup.top() + 37,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
            popupRed = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popup.top() + 25,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
            popupGreen = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popup.top() + 49,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
            popupBlue = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popup.top() + 73,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
            int popupButtonTop = popup.bottom() - 26;
            int popupButtonWidth = Math.max(1, (popup.width() - MapUiTheme.SPACE_12 * 2) / 2);
            popupPrimary = UiRect.sized(popup.left() + MapUiTheme.SPACE_8, popupButtonTop,
                    popupButtonWidth, MapUiTheme.CONTROL_HEIGHT);
            popupSecondary = UiRect.sized(popupPrimary.right() + MapUiTheme.SPACE_4, popupButtonTop,
                    popup.right() - MapUiTheme.SPACE_8 - popupPrimary.right() - MapUiTheme.SPACE_4,
                    MapUiTheme.CONTROL_HEIGHT);
        }

        static EditorLayout calculate(int width, int height, EditorPage page) {
            return new EditorLayout(width, height, page);
        }

        UiRect swatch(int index) {
            int bounded = clamp(index, 0, 7);
            int column = bounded % 4;
            int row = bounded / 4;
            int left = innerLeft + column * (swatchWidth + MapUiTheme.SPACE_4);
            int width = column == 3
                    ? modal.right() - MapUiTheme.SPACE_12 - left
                    : swatchWidth;
            return UiRect.sized(left, swatchTop + row * 24, width, MapUiTheme.CONTROL_HEIGHT);
        }

        UiRect popupRow(int index, boolean afterSearch) {
            int firstTop = afterSearch ? popupSearch.bottom() + MapUiTheme.SPACE_4 : popup.top() + 25;
            return UiRect.sized(popup.left() + MapUiTheme.SPACE_8, firstTop + index * 22,
                    popup.width() - MapUiTheme.SPACE_16, MapUiTheme.CONTROL_HEIGHT);
        }

        int popupVisibleRows(boolean afterSearch) {
            int firstTop = popupRow(0, afterSearch).top();
            return Math.max(1, (popup.bottom() - MapUiTheme.SPACE_6 - firstTop) / 22);
        }
    }

    static record Modal(int left, int top, int right, int bottom) {
        private static Modal editor(int width, int height) {
            return centered(width, height, Math.max(1, Math.min(620, width - 16)),
                    Math.max(1, Math.min(360, height - 16)));
        }

        static Modal confirm(int width, int height) {
            return centered(width, height, Math.max(1, Math.min(430, width - 16)),
                    Math.max(1, Math.min(146, height - 16)));
        }

        static Modal details(int width, int height) {
            return centered(width, height, Math.max(1, Math.min(430, width - 16)),
                    Math.max(1, Math.min(224, height - 16)));
        }

        private static Modal centered(int screenWidth, int screenHeight, int width, int height) {
            int left = (screenWidth - width) / 2;
            int top = (screenHeight - height) / 2;
            return new Modal(left, top, left + width, top + height);
        }

        private int width() {
            return right - left;
        }

        private int height() {
            return bottom - top;
        }
    }

    static record Layout(
            boolean compact,
            boolean footerVisible,
            int headerLeft,
            int headerTop,
            int headerRight,
            int headerBottom,
            int sidebarLeft,
            int sidebarRight,
            int listLeft,
            int listRight,
            int detailsLeft,
            int detailsRight,
            int contentTop,
            int contentBottom,
            int listRowsTop,
            int footerTop,
            int footerBottom
    ) {
        static Layout calculate(int width, int height) {
            return calculate(width, height, false);
        }

        static Layout calculate(int width, int height, boolean footerVisible) {
            // The persistent details column needs enough vertical room for six metadata lines
            // and three action rows. Short-wide windows therefore use the compact list + modal
            // flow instead of allowing the details copy to collide with its actions.
            boolean compact = width < 760 || height < 360;
            boolean shortHeight = height < 220;
            int outer = shortHeight ? MapUiTheme.SPACE_4 : MapUiTheme.SPACE_8;
            int headerTop = outer;
            int headerHeight = compact ? 46 : 48;
            int headerBottom = headerTop + headerHeight;
            int footerBottom = height - outer;
            int footerTop = footerVisible ? footerBottom - 28 : footerBottom;
            int contentTop = headerBottom + MapUiTheme.SPACE_4;
            int contentBottom = footerVisible ? footerTop - MapUiTheme.SPACE_4 : footerBottom;
            int searchTop = contentTop + (compact ? MapUiTheme.SPACE_4 : 27);
            int searchBottom = searchTop + MapUiTheme.CONTROL_HEIGHT;
            int filtersTop = searchBottom + MapUiTheme.SPACE_4;
            int statusTop = contentBottom - STATUS_HEIGHT;
            int rowsAfterFilters = filtersTop + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
            boolean showFilters = !compact || statusTop - 2 - rowsAfterFilters >= ROW_WIDGET_HEIGHT + ROW_HEIGHT;
            int listRowsTop = compact
                    ? showFilters ? rowsAfterFilters : searchBottom + MapUiTheme.SPACE_4
                    : searchBottom + MapUiTheme.SPACE_4;
            if (compact) {
                return new Layout(true, footerVisible, outer, headerTop, width - outer, headerBottom,
                        outer, outer, outer, width - outer, width - outer, width - outer,
                        contentTop, contentBottom, listRowsTop,
                        footerTop, footerBottom);
            }
            int available = width - outer * 2;
            int detailsWidth = Math.max(230, Math.min(320, available / 3));
            int detailsLeft = width - outer - detailsWidth;
            int listLeft = outer;
            int listRight = detailsLeft - MapUiTheme.SPACE_4;
            return new Layout(false, footerVisible, outer, headerTop, width - outer, headerBottom,
                    outer, outer, listLeft, listRight, detailsLeft, width - outer,
                    contentTop, contentBottom, listRowsTop, footerTop, footerBottom);
        }

        private static Layout empty() {
            return calculate(960, 540, false);
        }

        private int listTop() {
            return contentTop;
        }

        private int listBottom() {
            return contentBottom;
        }

        private int sidebarTop() {
            return contentTop;
        }

        private int detailsTop() {
            return contentTop;
        }

        private int detailsBottom() {
            return contentBottom;
        }

        private int listWidth() {
            return Math.max(1, listRight - listLeft);
        }

        private int sidebarWidth() {
            return Math.max(1, sidebarRight - sidebarLeft);
        }

        private int detailsWidth() {
            return Math.max(1, detailsRight - detailsLeft);
        }

        private int contentHeight() {
            return Math.max(1, contentBottom - contentTop);
        }

        boolean listTitleVisible() {
            return !compact;
        }

        int headerActionsLeft() {
            int count = compact ? 4 : 5;
            int gap = MapUiTheme.SPACE_4;
            int available = headerRight - headerLeft - MapUiTheme.SPACE_16;
            int buttonWidth = compact
                    ? Math.max(42, (available - gap * (count - 1)) / count)
                    : 68;
            return compact
                    ? headerLeft + MapUiTheme.SPACE_8
                    : headerRight - MapUiTheme.SPACE_8 - buttonWidth * count - gap * (count - 1);
        }

        UiRect searchBounds() {
            int innerLeft = listLeft + MapUiTheme.SPACE_6;
            int innerWidth = listWidth() - MapUiTheme.SPACE_12;
            int selectWidth = compact ? Math.min(64, Math.max(48, innerWidth / 4)) : 72;
            int searchWidth = compact
                    ? innerWidth - selectWidth - MapUiTheme.SPACE_4
                    : Math.max(112, innerWidth / 3);
            int top = contentTop + (compact ? MapUiTheme.SPACE_4 : 27);
            return UiRect.sized(innerLeft, top, searchWidth, MapUiTheme.CONTROL_HEIGHT);
        }

        UiRect selectAllBounds() {
            int innerRight = listRight - MapUiTheme.SPACE_6;
            int innerWidth = listWidth() - MapUiTheme.SPACE_12;
            int width = compact ? Math.min(64, Math.max(48, innerWidth / 4)) : 72;
            return UiRect.sized(innerRight - width, searchBounds().top(), width, MapUiTheme.CONTROL_HEIGHT);
        }

        int filtersTop() {
            return searchBounds().bottom() + MapUiTheme.SPACE_4;
        }

        boolean filtersVisible() {
            return compact ? listRowsTop > filtersTop() : true;
        }

        UiRect filterBounds(int index) {
            int bounded = clamp(index, 0, 2);
            int left;
            int right;
            int top;
            if (compact) {
                left = listLeft + MapUiTheme.SPACE_6;
                right = listRight - MapUiTheme.SPACE_6;
                top = filtersTop();
            } else {
                left = searchBounds().right() + MapUiTheme.SPACE_4;
                right = selectAllBounds().left() - MapUiTheme.SPACE_4;
                top = searchBounds().top();
            }
            int available = Math.max(3, right - left - MapUiTheme.SPACE_8);
            int third = Math.max(1, available / 3);
            int itemLeft = left + bounded * (third + MapUiTheme.SPACE_4);
            int itemRight = bounded == 2 ? right : itemLeft + third;
            return new UiRect(itemLeft, top, itemRight, top + MapUiTheme.CONTROL_HEIGHT);
        }

        int statusTop() {
            return contentBottom - STATUS_HEIGHT;
        }

        UiRect statusBounds() {
            return UiRect.sized(listLeft + MapUiTheme.SPACE_8, statusTop(),
                    scrollbarLeft() - listLeft - MapUiTheme.SPACE_16, STATUS_HEIGHT);
        }

        UiRect firstRowBounds() {
            return UiRect.sized(listLeft + MapUiTheme.SPACE_6, listRowsTop,
                    scrollbarLeft() - listLeft - MapUiTheme.SPACE_6 - MapUiTheme.SPACE_4,
                    ROW_WIDGET_HEIGHT);
        }

        UiRect footerRowBounds(int row) {
            int top = footerTop + MapUiTheme.SPACE_4;
            return UiRect.sized(headerLeft + MapUiTheme.SPACE_8, top,
                    headerRight - headerLeft - MapUiTheme.SPACE_16,
                    MapUiTheme.CONTROL_HEIGHT);
        }

        int scrollbarLeft() {
            return listRight - MapUiTheme.SPACE_6 - LIST_SCROLLBAR_WIDTH;
        }

        int scrollbarRight() {
            return scrollbarLeft() + LIST_SCROLLBAR_WIDTH;
        }

        int scrollbarTop() {
            return listRowsTop;
        }

        int scrollbarBottom() {
            return Math.max(scrollbarTop() + 1, statusTop() - 2);
        }

        int visibleRowCount() {
            int availableBottom = statusTop() - 2;
            int available = availableBottom - listRowsTop;
            if (available < ROW_WIDGET_HEIGHT) {
                return 0;
            }
            return 1 + (available - ROW_WIDGET_HEIGHT) / ROW_HEIGHT;
        }

        private boolean listContains(double x, double y) {
            return x >= listLeft && x < listRight && y >= contentTop && y < contentBottom;
        }
    }
}
