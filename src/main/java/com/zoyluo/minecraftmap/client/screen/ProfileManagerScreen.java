package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.profile.ProfileUiController;
import com.zoyluo.minecraftmap.client.profile.ProfileUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTexts;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Responsive, privacy-safe management screen for local map profiles. */
public final class ProfileManagerScreen extends Screen {
    private static final int PROFILE_ROW_HEIGHT = 26;
    private static final int VIEW_REFRESH_TICKS = 10;
    private static final int RESULT_DISPLAY_TICKS = 100;
    private static final int SCROLLBAR_WIDTH = 6;
    private static final int SCROLLBAR_MIN_THUMB_HEIGHT = 16;
    private static final int SCROLLBAR_HIT_PADDING = 3;

    private final Screen parent;
    private final ProfileUiController controller;

    private ProfileUiModel.ProfileView view = ProfileUiModel.ProfileView.loading();
    private Layout layout = Layout.empty();
    private ProfileTab tab = ProfileTab.ACTIVE;
    private Overlay overlay = Overlay.NONE;
    private String highlightedToken;
    private String editorText = "";
    private int listScroll;
    private int tickCounter;
    private int structureHash;
    private ProfileUiModel.ActionResult localResult;
    private int localResultTicks;
    private String overlayTargetToken;
    private TextFieldWidget nameField;
    private ButtonWidget editorSaveButton;
    private ProfileUiModel.ActionOperation activeActionOperation;
    private String activeActionTargetToken;
    private long closeAfterSwitchOperationId;
    private boolean draggingListScrollbar;
    private double listScrollbarDragOffset;
    private final IdentityHashMap<Element, String> widgetFocusKeys = new IdentityHashMap<>();
    private final Map<String, Element> focusTargets = new HashMap<>();

    public ProfileManagerScreen(Screen parent, ProfileUiController controller) {
        super(Text.translatable("screen.minecraft_map.profile.title"));
        this.parent = parent;
        this.controller = Objects.requireNonNull(controller, "controller");
    }

    @Override
    protected void init() {
        refreshView(false);
        layout = Layout.calculate(width, height);
        consumeOwnedProfileActionResult();
        claimDetachedProfileActionResult();
        rebuildWidgets();
    }

    @Override
    public void tick() {
        tickCounter++;
        consumeOwnedProfileActionResult();
        claimDetachedProfileActionResult();
        if (localResultTicks > 0 && --localResultTicks == 0) {
            localResult = null;
        }
        if (tickCounter % VIEW_REFRESH_TICKS == 0) {
            refreshView(true);
        }
        super.tick();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, MapUiTheme.BACKDROP);
        renderHeader(context);
        renderTabs(context);
        renderProfileList(context, mouseX, mouseY);
        if (!layout.compact()) {
            renderDetails(context);
        }
        renderFooter(context);
        renderStatus(context);
        renderOverlayBackdrop(context);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (overlay != Overlay.NONE || !layout.listContains(mouseX, mouseY) || verticalAmount == 0.0D) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        int maximum = Math.max(0, visibleProfiles().size() - visibleProfileRows());
        listScroll = clamp(listScroll - (int) Math.signum(verticalAmount), 0, maximum);
        rebuildWidgets();
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (overlay == Overlay.NONE && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            ScrollbarGeometry scrollbar = listScrollbarGeometry();
            if (scrollbar.visible() && scrollbar.trackContains(mouseX, mouseY)) {
                if (scrollbar.thumbContains(mouseX, mouseY)) {
                    draggingListScrollbar = true;
                    listScrollbarDragOffset = mouseY - scrollbar.thumbTop();
                } else {
                    setListScroll(listScroll + (mouseY < scrollbar.thumbTop()
                            ? -visibleProfileRows() : visibleProfileRows()));
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingListScrollbar && overlay == Overlay.NONE) {
            ScrollbarGeometry scrollbar = listScrollbarGeometry();
            int next = scrollbar.scrollForPointer(mouseY, listScrollbarDragOffset);
            if (next != listScroll) {
                listScroll = next;
                rebuildWidgets();
            }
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
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && overlay != Overlay.NONE) {
            closeOverlay();
            return true;
        }
        if (overlay == Overlay.CREATE || overlay == Overlay.RENAME) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                if (editorSaveButton != null && editorSaveButton.active) {
                    saveEditor();
                }
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (overlay == Overlay.ARCHIVE_CONFIRM
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            confirmArchive();
            return true;
        }
        if (overlay == Overlay.NONE && keyCode == GLFW.GLFW_KEY_UP) {
            moveHighlight(-1);
            return true;
        }
        if (overlay == Overlay.NONE && keyCode == GLFW.GLFW_KEY_DOWN) {
            moveHighlight(1);
            return true;
        }
        if (overlay == Overlay.NONE) {
            int nextScroll = switch (keyCode) {
                case GLFW.GLFW_KEY_PAGE_UP -> listScroll - visibleProfileRows();
                case GLFW.GLFW_KEY_PAGE_DOWN -> listScroll + visibleProfileRows();
                case GLFW.GLFW_KEY_HOME -> 0;
                case GLFW.GLFW_KEY_END -> Math.max(0, visibleProfiles().size() - visibleProfileRows());
                default -> Integer.MIN_VALUE;
            };
            if (nextScroll != Integer.MIN_VALUE) {
                setListScroll(nextScroll);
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
        if (client != null) {
            client.setScreen(parent);
        }
    }

    private void rebuildWidgets() {
        String retainedFocus = getFocused() == null ? null : widgetFocusKeys.get(getFocused());
        clearChildren();
        widgetFocusKeys.clear();
        focusTargets.clear();
        nameField = null;
        editorSaveButton = null;
        layout = Layout.calculate(width, height);
        if (overlay != Overlay.NONE) {
            addOverlayWidgets();
            restoreFocus(retainedFocus);
            return;
        }

        ButtonWidget activeTab = addTabWidgets();
        ButtonWidget highlightedRow = addProfileRowWidgets();
        addRecoveryWidget();
        addFooterWidgets();
        if (restoreFocus(retainedFocus)) {
            return;
        }
        if (highlightedRow != null) {
            setInitialFocus(highlightedRow);
        } else {
            setInitialFocus(activeTab);
        }
    }

    private ButtonWidget addTabWidgets() {
        int gap = MapUiTheme.SPACE_4;
        int buttonWidth = (layout.tabsWidth() - gap - MapUiTheme.SPACE_12) / 2;
        int x = layout.tabsLeft() + MapUiTheme.SPACE_6;
        int y = layout.tabsTop() + MapUiTheme.SPACE_4;
        ButtonWidget active = ButtonWidget.builder(
                        fitText(Text.translatable(
                                tab == ProfileTab.ACTIVE
                                        ? "screen.minecraft_map.profile.tab.active.selected"
                                        : "screen.minecraft_map.profile.tab.active",
                                view.activeProfiles().size()
                        ), buttonWidth - 10),
                        ignored -> selectTab(ProfileTab.ACTIVE))
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        active.setTooltip(Tooltip.of(Text.translatable(
                tab == ProfileTab.ACTIVE
                        ? "screen.minecraft_map.profile.tab.active.selected"
                        : "screen.minecraft_map.profile.tab.active",
                view.activeProfiles().size()
        )));
        track("tab:active", active);

        ButtonWidget archived = ButtonWidget.builder(
                        fitText(Text.translatable(
                                tab == ProfileTab.ARCHIVED
                                        ? "screen.minecraft_map.profile.tab.archived.selected"
                                        : "screen.minecraft_map.profile.tab.archived",
                                view.archivedProfiles().size()
                        ), buttonWidth - 10),
                        ignored -> selectTab(ProfileTab.ARCHIVED))
                .dimensions(x + buttonWidth + gap, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        archived.setTooltip(Tooltip.of(Text.translatable(
                tab == ProfileTab.ARCHIVED
                        ? "screen.minecraft_map.profile.tab.archived.selected"
                        : "screen.minecraft_map.profile.tab.archived",
                view.archivedProfiles().size()
        )));
        track("tab:archived", archived);
        return tab == ProfileTab.ACTIVE ? active : archived;
    }

    private ButtonWidget addProfileRowWidgets() {
        List<ProfileUiModel.ProfileEntryView> profiles = visibleProfiles();
        int visibleRows = visibleProfileRows();
        listScroll = clamp(listScroll, 0, Math.max(0, profiles.size() - visibleRows));
        int end = Math.min(profiles.size(), listScroll + visibleRows);
        int x = layout.listLeft() + MapUiTheme.SPACE_6;
        int widthAvailable = Math.max(40, layout.listRowRight() - x);
        int y = layout.listRowsTop();
        ButtonWidget highlighted = null;
        for (int index = listScroll; index < end; index++) {
            ProfileUiModel.ProfileEntryView profile = profiles.get(index);
            boolean isHighlighted = profile.opaqueToken().equals(highlightedToken);
            String rowKey = isHighlighted
                    ? "screen.minecraft_map.profile.row.highlighted"
                    : "screen.minecraft_map.profile.row";
            Text fullRowLabel = Text.translatable(rowKey, profileName(profile), profileStatus(profile));
            ButtonWidget row = ButtonWidget.builder(
                            fitText(fullRowLabel, widthAvailable - 10),
                            ignored -> highlight(profile))
                    .dimensions(x, y, widthAvailable, PROFILE_ROW_HEIGHT - MapUiTheme.SPACE_2)
                    .build();
            Text stateTooltip = Text.translatable(profile.selected()
                    ? "screen.minecraft_map.profile.tooltip.current"
                    : profile.archived()
                    ? "screen.minecraft_map.profile.tooltip.archived"
                    : "screen.minecraft_map.profile.tooltip.active");
            row.setTooltip(Tooltip.of(Text.empty().append(fullRowLabel).append("\n").append(stateTooltip)));
            track("row:" + profile.opaqueToken(), row);
            if (isHighlighted) {
                highlighted = row;
            }
            y += PROFILE_ROW_HEIGHT;
        }
        return highlighted;
    }

    private void addRecoveryWidget() {
        boolean rebuildRequired = controller.recoveryRequired()
                && view.status() == ProfileUiModel.Status.STALE;
        if ((!rebuildRequired && view.status() != ProfileUiModel.Status.ERROR)
                || !view.profiles().isEmpty()) {
            return;
        }
        int widthAvailable = Math.min(140, Math.max(72, layout.listWidth() - 40));
        ButtonWidget recovery = ButtonWidget.builder(
                        Text.translatable(rebuildRequired
                                ? "screen.minecraft_map.profile.action.recover"
                                : "screen.minecraft_map.profile.action.retry"),
                        ignored -> {
                            if (rebuildRequired) {
                                showResult(controller.requestProfileDataRecovery());
                            } else {
                                retryLoad();
                            }
                        })
                .dimensions(
                        layout.listCenterX() - widthAvailable / 2,
                        layout.compact()
                                ? layout.listRowsTop()
                                : Math.min(layout.listBottom() - 28, layout.listRowsTop() + 36),
                        widthAvailable,
                        MapUiTheme.CONTROL_HEIGHT
                )
                .build();
        view.statusMessage().ifPresent(message -> recovery.setTooltip(Tooltip.of(messageText(message))));
        track("recovery", recovery);
    }

    private void addFooterWidgets() {
        ProfileUiModel.ProfileEntryView selected = highlightedProfile().orElse(null);
        ProfileUiModel.ActionAvailability create = effectiveAvailability(view.createAction());
        ProfileUiModel.ActionAvailability rename = selected == null
                ? noSelectionAvailability()
                : effectiveAvailability(selected.renameAction());
        ProfileUiModel.ActionAvailability switchTo = selected == null
                ? noSelectionAvailability()
                : switchAvailability(selected);
        ProfileUiModel.ActionAvailability archive = selected == null
                ? noSelectionAvailability()
                : selected.archived()
                ? effectiveAvailability(selected.unarchiveAction())
                : archiveAvailability(selected);

        if (layout.compact()) {
            addCompactFooterWidgets(selected, create, rename, switchTo, archive);
            return;
        }

        int gap = MapUiTheme.SPACE_4;
        int left = MapUiTheme.SPACE_12;
        int available = width - MapUiTheme.SPACE_12 * 2;
        int buttonWidth = Math.max(48, (available - gap * 4) / 5);
        int y = layout.footerTop() + MapUiTheme.SPACE_6;
        addActionButton("screen.minecraft_map.profile.action.create", ignored -> openCreateEditor(),
                left, y, buttonWidth, create);
        left += buttonWidth + gap;
        addActionButton("screen.minecraft_map.profile.action.rename", ignored -> openRenameEditor(),
                left, y, buttonWidth, rename);
        left += buttonWidth + gap;
        addActionButton("screen.minecraft_map.profile.action.switch", ignored -> switchProfile(),
                left, y, buttonWidth, switchTo);
        left += buttonWidth + gap;
        addActionButton(selected != null && selected.archived()
                        ? "screen.minecraft_map.profile.action.unarchive"
                        : "screen.minecraft_map.profile.action.archive",
                ignored -> archiveOrUnarchive(), left, y, buttonWidth, archive);
        left += buttonWidth + gap;
        Text closeLabel = Text.translatable("screen.minecraft_map.profile.action.close");
        ButtonWidget close = ButtonWidget.builder(
                        fitText(closeLabel, buttonWidth - 10),
                        ignored -> close())
                .dimensions(left, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        close.setTooltip(Tooltip.of(closeLabel));
        track("footer:close", close);
    }

    private void addCompactFooterWidgets(
            ProfileUiModel.ProfileEntryView selected,
            ProfileUiModel.ActionAvailability create,
            ProfileUiModel.ActionAvailability rename,
            ProfileUiModel.ActionAvailability switchTo,
            ProfileUiModel.ActionAvailability archive
    ) {
        int gap = MapUiTheme.SPACE_4;
        int left = MapUiTheme.SPACE_12;
        int available = width - MapUiTheme.SPACE_12 * 2;
        int topWidth = Math.max(20, (available - gap) / 2);
        int topY = layout.footerTop() + MapUiTheme.SPACE_4;
        addActionButton("screen.minecraft_map.profile.action.create", ignored -> openCreateEditor(),
                left, topY, topWidth, create);
        addActionButton("screen.minecraft_map.profile.action.rename", ignored -> openRenameEditor(),
                left + topWidth + gap, topY, topWidth, rename);

        int bottomWidth = Math.max(20, (available - gap * 2) / 3);
        int bottomY = topY + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_2;
        addActionButton("screen.minecraft_map.profile.action.switch", ignored -> switchProfile(),
                left, bottomY, bottomWidth, switchTo);
        addActionButton(selected != null && selected.archived()
                        ? "screen.minecraft_map.profile.action.unarchive"
                        : "screen.minecraft_map.profile.action.archive",
                ignored -> archiveOrUnarchive(), left + bottomWidth + gap, bottomY, bottomWidth, archive);
        Text closeLabel = Text.translatable("screen.minecraft_map.profile.action.close");
        ButtonWidget close = ButtonWidget.builder(
                        fitText(closeLabel, bottomWidth - 10),
                        ignored -> close())
                .dimensions(left + (bottomWidth + gap) * 2, bottomY, bottomWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        close.setTooltip(Tooltip.of(closeLabel));
        track("footer:close", close);
    }

    private ButtonWidget addActionButton(
            String translationKey,
            ButtonWidget.PressAction action,
            int x,
            int y,
            int buttonWidth,
            ProfileUiModel.ActionAvailability availability
    ) {
        ButtonWidget button = ButtonWidget.builder(Text.translatable(translationKey), action)
                .dimensions(x, y, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        Text fullLabel = Text.translatable(translationKey);
        Text fittedLabel = fitText(fullLabel, buttonWidth - 10);
        button.setMessage(fittedLabel);
        button.active = availability.enabled();
        if (availability.disabledReason().isPresent()) {
            button.setTooltip(Tooltip.of(messageText(availability.disabledReason().orElseThrow())));
        } else if (!fittedLabel.getString().equals(fullLabel.getString())) {
            button.setTooltip(Tooltip.of(fullLabel));
        }
        track("footer:" + translationKey, button);
        return button;
    }

    private void addOverlayWidgets() {
        if (overlay == Overlay.CREATE || overlay == Overlay.RENAME) {
            addEditorWidgets();
            return;
        }
        if (overlay == Overlay.ARCHIVE_CONFIRM) {
            addArchiveConfirmationWidgets();
        }
    }

    private void addEditorWidgets() {
        ModalRect modal = ModalRect.editor(width, height);
        nameField = new TextFieldWidget(
                textRenderer,
                modal.left() + 18,
                modal.editorFieldTop(),
                modal.width() - 36,
                MapUiTheme.CONTROL_HEIGHT,
                Text.translatable("screen.minecraft_map.profile.field.name")
        );
        nameField.setMaxLength(ProfileUiModel.MAX_DISPLAY_NAME_LENGTH);
        nameField.setPlaceholder(Text.translatable(
                overlay == Overlay.CREATE
                        ? "screen.minecraft_map.profile.field.name.optional"
                        : "screen.minecraft_map.profile.field.name.required"
        ));
        nameField.setText(editorText);
        nameField.setEditable(!profileActionPending());
        nameField.setChangedListener(value -> {
            editorText = value;
            updateEditorSaveState();
        });
        track("overlay:name", nameField);

        int gap = MapUiTheme.SPACE_4;
        int buttonWidth = (modal.width() - 40) / 2;
        int buttonY = modal.bottom() - 30;
        Text saveLabel = Text.translatable("screen.minecraft_map.profile.action.save");
        editorSaveButton = ButtonWidget.builder(
                        fitText(saveLabel, buttonWidth - 10),
                        ignored -> saveEditor())
                .dimensions(modal.left() + 18, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        track("overlay:save", editorSaveButton);
        editorSaveButton.setTooltip(Tooltip.of(saveLabel));
        Text cancelLabel = Text.translatable("screen.minecraft_map.profile.action.cancel");
        ButtonWidget cancel = ButtonWidget.builder(
                        fitText(cancelLabel, buttonWidth - 10),
                        ignored -> closeOverlay())
                .dimensions(modal.left() + 22 + buttonWidth, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        cancel.active = !profileActionPending();
        cancel.setTooltip(Tooltip.of(cancelLabel));
        track("overlay:cancel", cancel);
        updateEditorSaveState();
        setInitialFocus(nameField);
    }

    private void addArchiveConfirmationWidgets() {
        ModalRect modal = ModalRect.confirm(width, height);
        int gap = MapUiTheme.SPACE_4;
        int buttonWidth = (modal.width() - 40) / 2;
        int buttonY = modal.bottom() - 30;
        Text confirmLabel = Text.translatable("screen.minecraft_map.profile.action.archive_confirm");
        ButtonWidget confirm = ButtonWidget.builder(
                        fitText(confirmLabel, buttonWidth - 10),
                        ignored -> confirmArchive())
                .dimensions(modal.left() + 18, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        confirm.active = !profileActionPending();
        confirm.setTooltip(Tooltip.of(confirmLabel));
        track("overlay:confirm", confirm);
        Text cancelLabel = Text.translatable("screen.minecraft_map.profile.action.cancel");
        ButtonWidget cancel = ButtonWidget.builder(
                        fitText(cancelLabel, buttonWidth - 10),
                        ignored -> closeOverlay())
                .dimensions(modal.left() + 18 + buttonWidth + gap, buttonY, buttonWidth, MapUiTheme.CONTROL_HEIGHT)
                .build();
        cancel.active = !profileActionPending();
        cancel.setTooltip(Tooltip.of(cancelLabel));
        track("overlay:cancel", cancel);
        setInitialFocus(confirm);
    }

    private <T extends ClickableWidget> T track(String focusKey, T widget) {
        addDrawableChild(widget);
        widgetFocusKeys.put(widget, focusKey);
        focusTargets.put(focusKey, widget);
        return widget;
    }

    private boolean restoreFocus(String focusKey) {
        if (focusKey == null) {
            return false;
        }
        Element target = focusTargets.get(focusKey);
        if (target == null) {
            return false;
        }
        setInitialFocus(target);
        return true;
    }

    private void renderHeader(DrawContext context) {
        MapUiTheme.panel(
                context,
                MapUiTheme.SPACE_8,
                MapUiTheme.SPACE_8,
                width - MapUiTheme.SPACE_8,
                MapUiTheme.HEADER_HEIGHT
        );
        int titleMaximum = width >= 420 ? Math.max(60, width / 2 - MapUiTheme.SPACE_16) : width - MapUiTheme.SPACE_16 * 2;
        context.drawText(textRenderer, fitText(title, titleMaximum), MapUiTheme.SPACE_16, 16,
                MapUiTheme.TEXT_PRIMARY, true);
        if (width >= 420) {
            Text summary = Text.translatable(
                    "screen.minecraft_map.profile.summary",
                    view.activeProfiles().size(),
                    view.archivedProfiles().size()
            );
            Text fitted = fitText(summary, Math.max(60, width / 2 - MapUiTheme.SPACE_16));
            context.drawText(
                    textRenderer,
                    fitted,
                    width - MapUiTheme.SPACE_16 - textRenderer.getWidth(fitted),
                    16,
                    MapUiTheme.TEXT_SECONDARY,
                    false
            );
        }
    }

    private void renderTabs(DrawContext context) {
        MapUiTheme.panel(
                context,
                layout.tabsLeft(),
                layout.tabsTop(),
                layout.tabsRight(),
                layout.tabsBottom()
        );
    }

    private void renderProfileList(DrawContext context, int mouseX, int mouseY) {
        MapUiTheme.panel(
                context,
                layout.listLeft(),
                layout.listTop(),
                layout.listRight(),
                layout.listBottom()
        );
        Text section = Text.translatable(tab.translationKey);
        int sectionMaximum = Math.max(40, layout.listWidth() / 2 - MapUiTheme.SPACE_12);
        context.drawText(
                textRenderer,
                fitText(section, sectionMaximum),
                layout.listLeft() + MapUiTheme.SPACE_12,
                layout.listTop() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true
        );

        List<ProfileUiModel.ProfileEntryView> profiles = visibleProfiles();
        if (profiles.isEmpty()) {
            Text state = Text.translatable(view.status().translationKey());
            Text fittedState = fitText(state, sectionMaximum);
            context.drawText(textRenderer, fittedState,
                    layout.listRight() - MapUiTheme.SPACE_12 - textRenderer.getWidth(fittedState),
                    layout.listTop() + MapUiTheme.SPACE_8,
                    statusColor(view.status()), false);
            renderEmptyListState(context);
            renderListScrollbar(context, mouseX, mouseY);
            return;
        }
        int end = Math.min(profiles.size(), listScroll + visibleProfileRows());
        if (profiles.size() > visibleProfileRows()) {
            Text range = Text.translatable(
                    "screen.minecraft_map.profile.range",
                    listScroll + 1,
                    end,
                    profiles.size()
            );
            Text fittedRange = fitText(range, sectionMaximum);
            context.drawText(
                    textRenderer,
                    fittedRange,
                    layout.listRight() - MapUiTheme.SPACE_12 - textRenderer.getWidth(fittedRange),
                    layout.listTop() + MapUiTheme.SPACE_8,
                    MapUiTheme.TEXT_MUTED,
                    false
            );
        }
        renderListScrollbar(context, mouseX, mouseY);
    }

    private void renderEmptyListState(DrawContext context) {
        ProfileUiModel.Message message;
        if (view.statusMessage().isPresent()
                && (view.status() == ProfileUiModel.Status.LOADING
                || view.status() == ProfileUiModel.Status.ERROR
                || view.status() == ProfileUiModel.Status.DISABLED)) {
            message = view.statusMessage().orElseThrow();
        } else {
            message = ProfileUiModel.Message.of(tab == ProfileTab.ACTIVE
                    ? "screen.minecraft_map.profile.empty.active"
                    : "screen.minecraft_map.profile.empty.archived");
        }
        boolean hasRecoveryAction = (controller.recoveryRequired() && view.status() == ProfileUiModel.Status.STALE)
                || view.status() == ProfileUiModel.Status.ERROR;
        int textTop = layout.listRowsTop() + (layout.compact() ? 7 : MapUiTheme.SPACE_8);
        int textWidth = layout.listWidth() - MapUiTheme.SPACE_16 * 2;
        if (!hasRecoveryAction || !layout.compact()) {
            if (layout.compact()) {
                context.drawText(textRenderer, fitText(messageText(message), textWidth),
                        layout.listLeft() + MapUiTheme.SPACE_16, textTop, statusColor(view.status()), false);
            } else {
                context.drawTextWrapped(
                        textRenderer,
                        messageText(message),
                        layout.listLeft() + MapUiTheme.SPACE_16,
                        textTop,
                        textWidth,
                        statusColor(view.status())
                );
            }
        }
        if (view.status() == ProfileUiModel.Status.LOADING
                && layout.listBottom() - textTop >= 64) {
            int barLeft = layout.listLeft() + MapUiTheme.SPACE_16;
            int barRight = layout.listRight() - MapUiTheme.SPACE_16;
            int barTop = textTop + 30;
            for (int index = 0; index < 3; index++) {
                int rightInset = index * 18;
                context.fill(
                        barLeft,
                        barTop + index * 15,
                        Math.max(barLeft + 16, barRight - rightInset),
                        barTop + index * 15 + 6,
                        MapUiTheme.PANEL_HOVER
                );
            }
        }
    }

    private void renderDetails(DrawContext context) {
        MapUiTheme.panel(
                context,
                layout.detailsLeft(),
                layout.detailsTop(),
                layout.detailsRight(),
                layout.detailsBottom()
        );
        context.drawText(
                textRenderer,
                Text.translatable("screen.minecraft_map.profile.details.title"),
                layout.detailsLeft() + MapUiTheme.SPACE_12,
                layout.detailsTop() + MapUiTheme.SPACE_8,
                MapUiTheme.TEXT_PRIMARY,
                true
        );
        Optional<ProfileUiModel.ProfileEntryView> selected = highlightedProfile();
        if (selected.isEmpty()) {
            context.drawTextWrapped(
                    textRenderer,
                    Text.translatable("screen.minecraft_map.profile.details.empty"),
                    layout.detailsLeft() + MapUiTheme.SPACE_16,
                    layout.detailsTop() + 34,
                    layout.detailsWidth() - MapUiTheme.SPACE_16 * 2,
                    MapUiTheme.TEXT_SECONDARY
            );
            return;
        }

        ProfileUiModel.ProfileEntryView profile = selected.orElseThrow();
        int textLeft = layout.detailsLeft() + MapUiTheme.SPACE_16;
        int textWidth = layout.detailsWidth() - MapUiTheme.SPACE_16 * 2;
        Text nameLine = Text.translatable("screen.minecraft_map.profile.details.name", profileName(profile));
        context.drawText(
                textRenderer,
                fitText(nameLine, textWidth),
                textLeft,
                layout.detailsTop() + 34,
                MapUiTheme.TEXT_PRIMARY,
                false
        );
        context.drawTextWrapped(
                textRenderer,
                Text.translatable("screen.minecraft_map.profile.details.status", profileStatus(profile)),
                textLeft,
                layout.detailsTop() + 58,
                textWidth,
                profile.selected() ? MapUiTheme.SUCCESS : MapUiTheme.TEXT_SECONDARY
        );
        context.drawTextWrapped(
                textRenderer,
                Text.translatable(profile.archived()
                        ? "screen.minecraft_map.profile.details.archived"
                        : profile.selected()
                        ? "screen.minecraft_map.profile.details.current"
                        : "screen.minecraft_map.profile.details.active"),
                textLeft,
                layout.detailsTop() + 86,
                textWidth,
                MapUiTheme.TEXT_SECONDARY
        );
        context.drawTextWrapped(
                textRenderer,
                Text.translatable("screen.minecraft_map.profile.details.archive_keeps_data"),
                textLeft,
                Math.min(layout.detailsBottom() - 44, layout.detailsTop() + 130),
                textWidth,
                MapUiTheme.TEXT_MUTED
        );
    }

    private void renderFooter(DrawContext context) {
        MapUiTheme.panel(
                context,
                MapUiTheme.SPACE_8,
                layout.footerTop(),
                width - MapUiTheme.SPACE_8,
                height - MapUiTheme.SPACE_8
        );
    }

    private void renderStatus(DrawContext context) {
        ProfileUiModel.Status status = localResult != null ? localResult.status() : view.status();
        Optional<ProfileUiModel.Message> message = localResult != null
                ? localResult.message()
                : view.statusMessage();
        if ((status == ProfileUiModel.Status.READY && message.isEmpty())
                || (layout.compact() && view.profiles().isEmpty() && localResult == null)) {
            return;
        }
        Text text = message.map(this::messageText)
                .orElseGet(() -> Text.translatable(status.translationKey()));
        int maximum = Math.max(80, width - 32);
        int bannerWidth = Math.min(maximum, textRenderer.getWidth(text) + 20);
        int left = (width - bannerWidth) / 2;
        int top = Math.max(MapUiTheme.HEADER_HEIGHT + 2, layout.footerTop() - 22);
        context.fill(left, top, left + bannerWidth, top + 18, 0xEE11161D);
        context.fill(left, top, left + 3, top + 18, statusColor(status));
        context.drawText(textRenderer, fitText(text, bannerWidth - 14), left + 9, top + 5,
                MapUiTheme.TEXT_PRIMARY, false);
    }

    private void renderOverlayBackdrop(DrawContext context) {
        if (overlay == Overlay.NONE) {
            return;
        }
        context.fill(0, 0, width, height, 0xE60A0D12);
        ModalRect modal = overlay == Overlay.ARCHIVE_CONFIRM
                ? ModalRect.confirm(width, height)
                : ModalRect.editor(width, height);
        MapUiTheme.panel(context, modal.left(), modal.top(), modal.right(), modal.bottom());
        if (overlay == Overlay.ARCHIVE_CONFIRM) {
            renderArchiveConfirmation(context, modal);
            return;
        }
        Text editorTitle = Text.translatable(overlay == Overlay.CREATE
                ? "screen.minecraft_map.profile.create.title"
                : "screen.minecraft_map.profile.rename.title");
        context.drawCenteredTextWithShadow(
                textRenderer,
                fitText(editorTitle, modal.width() - 36),
                width / 2,
                modal.top() + 16,
                MapUiTheme.TEXT_PRIMARY
        );
        context.enableScissor(modal.left() + 18, modal.top() + 28,
                modal.right() - 18, modal.editorFieldTop() - MapUiTheme.SPACE_4);
        context.drawTextWrapped(
                textRenderer,
                Text.translatable(overlay == Overlay.CREATE
                        ? "screen.minecraft_map.profile.create.description"
                        : "screen.minecraft_map.profile.rename.description"),
                modal.left() + 18,
                modal.top() + 30,
                modal.width() - 36,
                MapUiTheme.TEXT_SECONDARY
        );
        context.disableScissor();
    }

    private void renderArchiveConfirmation(DrawContext context, ModalRect modal) {
        Text archiveTitle = Text.translatable("screen.minecraft_map.profile.archive.title");
        context.drawCenteredTextWithShadow(
                textRenderer,
                fitText(archiveTitle, modal.width() - 36),
                width / 2,
                modal.top() + 16,
                MapUiTheme.TEXT_PRIMARY
        );
        Text name = overlayTargetProfile().map(this::profileName)
                .orElseGet(() -> Text.translatable("screen.minecraft_map.profile.default_name"));
        context.drawTextWrapped(
                textRenderer,
                Text.translatable("screen.minecraft_map.profile.archive.confirm", name),
                modal.left() + 18,
                modal.top() + 38,
                modal.width() - 36,
                MapUiTheme.TEXT_SECONDARY
        );
        context.drawTextWrapped(
                textRenderer,
                Text.translatable("screen.minecraft_map.profile.archive.keeps_data"),
                modal.left() + 18,
                modal.top() + 94,
                modal.width() - 36,
                MapUiTheme.WARNING
        );
    }

    private void selectTab(ProfileTab selectedTab) {
        tab = selectedTab;
        listScroll = 0;
        highlightedToken = preferredProfile(visibleProfiles()).map(ProfileUiModel.ProfileEntryView::opaqueToken)
                .orElse(null);
        rebuildWidgets();
    }

    private void highlight(ProfileUiModel.ProfileEntryView profile) {
        highlightedToken = profile.opaqueToken();
        rebuildWidgets();
    }

    private void moveHighlight(int direction) {
        List<ProfileUiModel.ProfileEntryView> profiles = visibleProfiles();
        if (profiles.isEmpty()) {
            return;
        }
        int current = -1;
        for (int index = 0; index < profiles.size(); index++) {
            if (profiles.get(index).opaqueToken().equals(highlightedToken)) {
                current = index;
                break;
            }
        }
        int next = clamp(current < 0 ? 0 : current + direction, 0, profiles.size() - 1);
        highlightedToken = profiles.get(next).opaqueToken();
        int rows = visibleProfileRows();
        if (next < listScroll) {
            listScroll = next;
        } else if (next >= listScroll + rows) {
            listScroll = next - rows + 1;
        }
        rebuildWidgets();
    }

    private void openCreateEditor() {
        if (!requireAvailable(effectiveAvailability(view.createAction()))) {
            return;
        }
        overlay = Overlay.CREATE;
        overlayTargetToken = null;
        editorText = "";
        rebuildWidgets();
    }

    private void openRenameEditor() {
        Optional<ProfileUiModel.ProfileEntryView> selected = highlightedProfile();
        if (selected.isEmpty() || !requireAvailable(effectiveAvailability(selected.orElseThrow().renameAction()))) {
            return;
        }
        overlay = Overlay.RENAME;
        ProfileUiModel.ProfileEntryView profile = selected.orElseThrow();
        overlayTargetToken = profile.opaqueToken();
        editorText = profile.displayName();
        rebuildWidgets();
    }

    private void saveEditor() {
        String displayName = editorText.strip();
        ProfileUiModel.ActionStart start;
        String targetToken = overlayTargetToken;
        boolean creating = overlay == Overlay.CREATE;
        if (creating) {
            if (!requireAvailable(effectiveAvailability(view.createAction()))) {
                return;
            }
            start = invoke(() -> controller.createProfile(displayName));
        } else if (overlay == Overlay.RENAME) {
            Optional<ProfileUiModel.ProfileEntryView> target = overlayTargetProfile();
            if (target.isEmpty()) {
                closeOverlay();
                showResult(ProfileUiModel.ActionResult.disabled(
                        "screen.minecraft_map.profile.rename.disabled.unavailable"
                ));
                return;
            }
            if (displayName.isEmpty()) {
                showResult(ProfileUiModel.ActionResult.disabled(
                        "screen.minecraft_map.profile.rename.disabled.empty"
                ));
                return;
            }
            if (!requireAvailable(effectiveAvailability(target.orElseThrow().renameAction()))) {
                return;
            }
            String token = target.orElseThrow().opaqueToken();
            start = invoke(() -> controller.renameProfile(token, displayName));
        } else {
            return;
        }
        acceptProfileAction(start, targetToken, false);
        refreshView(false);
        ensureHighlight();
        rebuildWidgets();
    }

    private void updateEditorSaveState() {
        if (editorSaveButton == null) {
            return;
        }
        boolean pending = profileActionPending();
        boolean enabled = (overlay == Overlay.CREATE || !editorText.isBlank()) && !pending;
        editorSaveButton.active = enabled;
        if (!enabled) {
            editorSaveButton.setTooltip(Tooltip.of(Text.translatable(
                    pending
                            ? "screen.minecraft_map.profile.action.disabled.busy"
                            : "screen.minecraft_map.profile.rename.disabled.empty"
            )));
        }
    }

    private void switchProfile() {
        Optional<ProfileUiModel.ProfileEntryView> selected = highlightedProfile();
        if (selected.isEmpty() || !requireAvailable(switchAvailability(selected.orElseThrow()))) {
            return;
        }
        String token = selected.orElseThrow().opaqueToken();
        ProfileUiModel.ActionStart start = invoke(() -> controller.switchProfile(token));
        acceptProfileAction(start, token, true);
        refreshView(false);
        rebuildWidgets();
    }

    private void archiveOrUnarchive() {
        Optional<ProfileUiModel.ProfileEntryView> selected = highlightedProfile();
        if (selected.isEmpty()) {
            showResult(ProfileUiModel.ActionResult.disabled(
                    "screen.minecraft_map.profile.action.disabled.no_selection"
            ));
            return;
        }
        ProfileUiModel.ProfileEntryView profile = selected.orElseThrow();
        if (profile.archived()) {
            unarchive(profile);
            return;
        }
        if (!requireAvailable(archiveAvailability(profile))) {
            return;
        }
        overlay = Overlay.ARCHIVE_CONFIRM;
        overlayTargetToken = profile.opaqueToken();
        rebuildWidgets();
    }

    private void confirmArchive() {
        Optional<ProfileUiModel.ProfileEntryView> target = overlayTargetProfile();
        if (target.isEmpty() || target.orElseThrow().archived()) {
            closeOverlay();
            showResult(ProfileUiModel.ActionResult.disabled(
                    "screen.minecraft_map.profile.archive.disabled.unavailable"
            ));
            return;
        }
        ProfileUiModel.ProfileEntryView profile = target.orElseThrow();
        if (!requireAvailable(archiveAvailability(profile))) {
            closeOverlay();
            return;
        }
        String token = profile.opaqueToken();
        ProfileUiModel.ActionStart start = invoke(() -> controller.archiveProfile(token));
        acceptProfileAction(start, token, false);
        refreshView(false);
        ensureHighlight();
        rebuildWidgets();
    }

    private void unarchive(ProfileUiModel.ProfileEntryView profile) {
        if (!requireAvailable(effectiveAvailability(profile.unarchiveAction()))) {
            return;
        }
        String token = profile.opaqueToken();
        ProfileUiModel.ActionStart start = invoke(() -> controller.unarchiveProfile(token));
        acceptProfileAction(start, token, false);
        refreshView(false);
        ensureHighlight();
        rebuildWidgets();
    }

    private void retryLoad() {
        showResult(controller.retryProfileLoad());
        refreshView(false);
        ensureHighlight();
        rebuildWidgets();
    }

    private ProfileUiModel.ActionStart invoke(Supplier<ProfileUiModel.ActionStart> operation) {
        ProfileUiModel.ActionStart start;
        try {
            start = Objects.requireNonNull(operation.get(), "profile action start");
        } catch (RuntimeException exception) {
            start = new ProfileUiModel.ActionStart(
                    Optional.empty(),
                    ProfileUiModel.ActionResult.error(
                            "screen.minecraft_map.profile.error.operation_failed"
                    )
            );
        }
        showResult(start.result());
        return start;
    }

    private boolean acceptProfileAction(
            ProfileUiModel.ActionStart start,
            String targetToken,
            boolean closeAfterCommit
    ) {
        if (start.operation().isEmpty()) {
            return false;
        }
        activeActionOperation = start.operation().orElseThrow();
        activeActionTargetToken = targetToken;
        closeAfterSwitchOperationId = closeAfterCommit ? activeActionOperation.operationId() : 0L;
        return true;
    }

    private void consumeOwnedProfileActionResult() {
        if (activeActionOperation == null) {
            return;
        }
        controller.consumeProfileActionResult(activeActionOperation.operationId())
                .ifPresent(this::completeProfileAction);
    }

    private void claimDetachedProfileActionResult() {
        if (activeActionOperation != null || view.pendingAction().isPresent()) {
            return;
        }
        controller.claimLatestProfileActionResult().ifPresent(completion -> {
            // This screen did not start the operation. It may report the durable result, but it
            // must never inherit navigation intent such as an old SWITCH closing this screen.
            if (completion.status() != ProfileUiModel.ActionCompletionStatus.STALE) {
                showResult(completion.result());
            }
            refreshView(false);
            ensureHighlight();
            rebuildWidgets();
        });
    }

    private void completeProfileAction(ProfileUiModel.ActionCompletion completion) {
        if (activeActionOperation == null
                || activeActionOperation.operationId() != completion.operation().operationId()) {
            return;
        }
        ProfileUiModel.ActionOperation operation = activeActionOperation;
        String targetToken = activeActionTargetToken;
        boolean closeAfterCommit = closeAfterSwitchOperationId == operation.operationId();
        activeActionOperation = null;
        activeActionTargetToken = null;
        closeAfterSwitchOperationId = 0L;

        if (completion.status() != ProfileUiModel.ActionCompletionStatus.STALE) {
            showResult(completion.result());
        }
        refreshView(false);
        if (completion.status() == ProfileUiModel.ActionCompletionStatus.COMMITTED) {
            switch (operation.kind()) {
                case CREATE -> {
                    clearOverlayState();
                    tab = ProfileTab.ACTIVE;
                    highlightedToken = null;
                }
                case RENAME -> {
                    clearOverlayState();
                    highlightedToken = targetToken;
                }
                case ARCHIVE -> {
                    clearOverlayState();
                    tab = ProfileTab.ACTIVE;
                    highlightedToken = null;
                }
                case UNARCHIVE -> {
                    tab = ProfileTab.ACTIVE;
                    highlightedToken = targetToken;
                }
                case SWITCH -> {
                    if (closeAfterCommit && client != null) {
                        client.setScreen(parent);
                        return;
                    }
                }
            }
        }
        ensureHighlight();
        rebuildWidgets();
    }

    private boolean requireAvailable(ProfileUiModel.ActionAvailability availability) {
        if (availability.enabled()) {
            return true;
        }
        ProfileUiModel.Message message = availability.disabledReason()
                .orElseGet(() -> ProfileUiModel.Message.of(
                        "screen.minecraft_map.profile.action.disabled"
                ));
        showResult(new ProfileUiModel.ActionResult(
                ProfileUiModel.Status.DISABLED,
                Optional.of(message)
        ));
        return false;
    }

    private ProfileUiModel.ActionAvailability effectiveAvailability(
            ProfileUiModel.ActionAvailability availability
    ) {
        if (profileActionPending()) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.action.disabled.busy"
            );
        }
        if (!actionsAllowedByView()) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.action.disabled.state"
            );
        }
        return availability;
    }

    private ProfileUiModel.ActionAvailability switchAvailability(
            ProfileUiModel.ProfileEntryView profile
    ) {
        if (profile.archived()) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.switch.disabled.archived"
            );
        }
        if (profile.selected()) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.switch.disabled.current"
            );
        }
        return effectiveAvailability(profile.switchAction());
    }

    private ProfileUiModel.ActionAvailability archiveAvailability(
            ProfileUiModel.ProfileEntryView profile
    ) {
        if (profile.archived()) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.archive.disabled.unavailable"
            );
        }
        if (view.activeProfiles().size() <= 1) {
            return ProfileUiModel.ActionAvailability.disabled(
                    "screen.minecraft_map.profile.archive.disabled.last_active"
            );
        }
        return effectiveAvailability(profile.archiveAction());
    }

    private boolean actionsAllowedByView() {
        return switch (view.status()) {
            case READY, EMPTY, SUCCESS -> true;
            case LOADING, ERROR, DISABLED, STALE -> false;
        };
    }

    private boolean profileActionPending() {
        return activeActionOperation != null || view.pendingAction().isPresent();
    }

    private ProfileUiModel.ActionAvailability noSelectionAvailability() {
        return ProfileUiModel.ActionAvailability.disabled(
                "screen.minecraft_map.profile.action.disabled.no_selection"
        );
    }

    private void closeOverlay() {
        if (profileActionPending()) {
            showResult(ProfileUiModel.ActionResult.disabled(
                    "screen.minecraft_map.profile.action.disabled.busy"
            ));
            return;
        }
        clearOverlayState();
        rebuildWidgets();
    }

    private void clearOverlayState() {
        overlay = Overlay.NONE;
        overlayTargetToken = null;
        editorText = "";
    }

    private void showResult(ProfileUiModel.ActionResult result) {
        localResult = Objects.requireNonNull(result, "result");
        localResultTicks = RESULT_DISPLAY_TICKS;
    }

    private void refreshView(boolean allowWidgetRefresh) {
        ProfileUiModel.ProfileView next;
        try {
            next = Objects.requireNonNull(controller.profileView(), "profileView");
        } catch (RuntimeException exception) {
            next = ProfileUiModel.ProfileView.error(
                    "screen.minecraft_map.profile.error.load_failed"
            );
        }
        int nextHash = Objects.hash(
                next.revision(),
                next.status(),
                next.profiles(),
                next.createAction(),
                next.pendingAction().map(ProfileUiModel.ActionOperation::operationId).orElse(0L)
        );
        view = next;
        next.pendingAction().ifPresent(operation -> {
            if (activeActionOperation == null) {
                activeActionOperation = operation;
                activeActionTargetToken = null;
                closeAfterSwitchOperationId = 0L;
            }
        });
        if (activeActionOperation != null
                && next.pendingAction().isEmpty()
                && (next.status() == ProfileUiModel.Status.DISABLED
                || next.status() == ProfileUiModel.Status.ERROR)) {
            activeActionOperation = null;
            activeActionTargetToken = null;
            closeAfterSwitchOperationId = 0L;
        }
        ensureHighlight();
        if (allowWidgetRefresh && nextHash != structureHash && overlay == Overlay.NONE) {
            structureHash = nextHash;
            rebuildWidgets();
        } else {
            structureHash = nextHash;
        }
    }

    private void ensureHighlight() {
        List<ProfileUiModel.ProfileEntryView> profiles = visibleProfiles();
        boolean currentExists = highlightedToken != null && profiles.stream()
                .anyMatch(profile -> profile.opaqueToken().equals(highlightedToken));
        if (!currentExists) {
            highlightedToken = preferredProfile(profiles)
                    .map(ProfileUiModel.ProfileEntryView::opaqueToken)
                    .orElse(null);
        }
        listScroll = clamp(listScroll, 0, Math.max(0, profiles.size() - visibleProfileRows()));
    }

    private Optional<ProfileUiModel.ProfileEntryView> preferredProfile(
            List<ProfileUiModel.ProfileEntryView> profiles
    ) {
        return profiles.stream().filter(ProfileUiModel.ProfileEntryView::selected).findFirst()
                .or(() -> profiles.stream().findFirst());
    }

    private Optional<ProfileUiModel.ProfileEntryView> highlightedProfile() {
        if (highlightedToken == null) {
            return Optional.empty();
        }
        return view.profiles().stream()
                .filter(profile -> profile.opaqueToken().equals(highlightedToken))
                .findFirst();
    }

    private Optional<ProfileUiModel.ProfileEntryView> overlayTargetProfile() {
        if (overlayTargetToken == null) {
            return Optional.empty();
        }
        return view.profiles().stream()
                .filter(profile -> profile.opaqueToken().equals(overlayTargetToken))
                .findFirst();
    }

    private List<ProfileUiModel.ProfileEntryView> visibleProfiles() {
        return tab == ProfileTab.ACTIVE ? view.activeProfiles() : view.archivedProfiles();
    }

    private Text profileName(ProfileUiModel.ProfileEntryView profile) {
        return profile.displayName().isBlank()
                ? Text.translatable("screen.minecraft_map.profile.default_name")
                : MapUiTexts.dynamic(profile.displayName());
    }

    private Text profileStatus(ProfileUiModel.ProfileEntryView profile) {
        return Text.translatable(profile.selected()
                ? "screen.minecraft_map.profile.status.current"
                : profile.archived()
                ? "screen.minecraft_map.profile.status.archived"
                : "screen.minecraft_map.profile.status.active");
    }

    private Text messageText(ProfileUiModel.Message message) {
        return Text.translatable(message.translationKey(), message.arguments().toArray());
    }

    private int visibleProfileRows() {
        int available = layout.listRowsBottom() - layout.listRowsTop();
        return Math.max(1, (available + MapUiTheme.SPACE_2) / PROFILE_ROW_HEIGHT);
    }

    private void setListScroll(int requested) {
        int maximum = Math.max(0, visibleProfiles().size() - visibleProfileRows());
        int next = clamp(requested, 0, maximum);
        if (next != listScroll) {
            listScroll = next;
            rebuildWidgets();
        }
    }

    private ScrollbarGeometry listScrollbarGeometry() {
        return ScrollbarGeometry.calculate(layout, visibleProfiles().size(), visibleProfileRows(), listScroll);
    }

    private void renderListScrollbar(DrawContext context, int mouseX, int mouseY) {
        ScrollbarGeometry scrollbar = listScrollbarGeometry();
        if (!scrollbar.visible()) {
            return;
        }
        context.fill(scrollbar.trackLeft(), scrollbar.trackTop(), scrollbar.trackRight(), scrollbar.trackBottom(),
                MapUiTheme.PANEL_INSET);
        int color = draggingListScrollbar
                ? MapUiTheme.ACCENT
                : scrollbar.thumbContains(mouseX, mouseY) ? MapUiTheme.ACCENT_MUTED : MapUiTheme.BORDER_STRONG;
        context.fill(scrollbar.trackLeft(), scrollbar.thumbTop(), scrollbar.trackRight(), scrollbar.thumbBottom(), color);
    }

    private Text fitText(Text value, int maximumWidth) {
        if (maximumWidth <= 0 || textRenderer.getWidth(value) <= maximumWidth) {
            return value;
        }
        String ellipsis = "\u2026";
        int available = Math.max(0, maximumWidth - textRenderer.getWidth(ellipsis));
        return Text.literal(textRenderer.trimToWidth(value.getString(), available) + ellipsis);
    }

    private static int statusColor(ProfileUiModel.Status status) {
        return switch (status) {
            case ERROR -> MapUiTheme.ERROR;
            case DISABLED, STALE -> MapUiTheme.WARNING;
            case SUCCESS -> MapUiTheme.SUCCESS;
            case LOADING -> MapUiTheme.ACCENT;
            case READY, EMPTY -> MapUiTheme.TEXT_SECONDARY;
        };
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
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
        static ScrollbarGeometry calculate(Layout layout, int totalItems, int visibleRows, int scroll) {
            int trackHeight = Math.max(1, layout.listRowsBottom() - layout.listRowsTop());
            int safeVisible = Math.max(1, visibleRows);
            int maximum = Math.max(0, totalItems - safeVisible);
            int thumbHeight = maximum == 0
                    ? trackHeight
                    : Math.min(trackHeight, Math.max(
                            SCROLLBAR_MIN_THUMB_HEIGHT,
                            (int) Math.round(trackHeight * Math.min(totalItems, safeVisible) / (double) totalItems)
                    ));
            int travel = Math.max(0, trackHeight - thumbHeight);
            int clamped = clamp(scroll, 0, maximum);
            int thumbTop = layout.listRowsTop() + (maximum == 0
                    ? 0
                    : (int) Math.round(travel * clamped / (double) maximum));
            return new ScrollbarGeometry(
                    layout.scrollbarLeft(), layout.listRowsTop(), layout.scrollbarRight(), layout.listRowsBottom(),
                    thumbTop, thumbTop + thumbHeight, maximum
            );
        }

        boolean visible() {
            return maximumScroll > 0;
        }

        boolean trackContains(double x, double y) {
            return x >= trackLeft - SCROLLBAR_HIT_PADDING && x < trackRight + SCROLLBAR_HIT_PADDING
                    && y >= trackTop && y < trackBottom;
        }

        boolean thumbContains(double x, double y) {
            return x >= trackLeft - SCROLLBAR_HIT_PADDING && x < trackRight + SCROLLBAR_HIT_PADDING
                    && y >= thumbTop && y < thumbBottom;
        }

        int scrollForPointer(double pointerY, double dragOffset) {
            int travel = Math.max(0, (trackBottom - trackTop) - (thumbBottom - thumbTop));
            if (maximumScroll == 0 || travel == 0) {
                return 0;
            }
            double ratio = Math.max(0.0D, Math.min(1.0D,
                    (pointerY - dragOffset - trackTop) / travel));
            return clamp((int) Math.round(ratio * maximumScroll), 0, maximumScroll);
        }
    }

    private enum ProfileTab {
        ACTIVE("screen.minecraft_map.profile.section.active"),
        ARCHIVED("screen.minecraft_map.profile.section.archived");

        private final String translationKey;

        ProfileTab(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private enum Overlay {
        NONE,
        CREATE,
        RENAME,
        ARCHIVE_CONFIRM
    }

    record ModalRect(int left, int top, int right, int bottom) {
        static ModalRect editor(int screenWidth, int screenHeight) {
            int width = Math.min(390, Math.max(240, screenWidth - 32));
            return centered(screenWidth, screenHeight, width, 164);
        }

        static ModalRect confirm(int screenWidth, int screenHeight) {
            int width = Math.min(390, Math.max(240, screenWidth - 32));
            return centered(screenWidth, screenHeight, width, 184);
        }

        private static ModalRect centered(int screenWidth, int screenHeight, int width, int height) {
            width = Math.min(width, Math.max(1, screenWidth - 16));
            height = Math.min(height, Math.max(1, screenHeight - 16));
            int left = (screenWidth - width) / 2;
            int top = (screenHeight - height) / 2;
            return new ModalRect(left, top, left + width, top + height);
        }

        int width() {
            return right - left;
        }

        int editorFieldTop() {
            return Math.min(bottom - 56, top + 78);
        }
    }

    record Layout(
            boolean compact,
            int tabsLeft,
            int tabsTop,
            int tabsRight,
            int tabsBottom,
            int listLeft,
            int listTop,
            int listRight,
            int listBottom,
            int listRowsTop,
            int detailsLeft,
            int detailsTop,
            int detailsRight,
            int detailsBottom,
            int footerTop
    ) {
        static Layout calculate(int width, int height) {
            boolean compact = width < 600 || height < 300;
            int outer = MapUiTheme.SPACE_8;
            int tabsTop = MapUiTheme.HEADER_HEIGHT + MapUiTheme.SPACE_4;
            int tabsBottom = tabsTop + 26;
            int contentTop = tabsBottom + MapUiTheme.SPACE_4;
            int footerOffset = compact ? 64 : 40;
            int footerTop = Math.max(contentTop + 46, height - footerOffset);
            int contentBottom = footerTop - MapUiTheme.SPACE_4;
            if (compact) {
                return new Layout(
                        true,
                        outer, tabsTop, width - outer, tabsBottom,
                        outer, contentTop, width - outer, contentBottom, contentTop + 18,
                        width - outer, contentTop, width - outer, contentBottom,
                        footerTop
                );
            }

            int available = width - outer * 2;
            int listWidth = Math.max(260, available * 3 / 5);
            int listRight = Math.min(width - outer - 190, outer + listWidth);
            int detailsLeft = listRight + MapUiTheme.SPACE_4;
            return new Layout(
                    false,
                    outer, tabsTop, width - outer, tabsBottom,
                        outer, contentTop, listRight, contentBottom, contentTop + 26,
                    detailsLeft, contentTop, width - outer, contentBottom,
                    footerTop
            );
        }

        static Layout empty() {
            return calculate(800, 480);
        }

        int tabsWidth() {
            return Math.max(1, tabsRight - tabsLeft);
        }

        int listWidth() {
            return Math.max(1, listRight - listLeft);
        }

        int detailsWidth() {
            return Math.max(1, detailsRight - detailsLeft);
        }

        int listCenterX() {
            return (listLeft + listRight) / 2;
        }

        boolean listContains(double x, double y) {
            return x >= listLeft && x < listRight && y >= listTop && y < listBottom;
        }

        int scrollbarLeft() {
            return Math.max(listLeft + 1, listRight - MapUiTheme.SPACE_6 - SCROLLBAR_WIDTH);
        }

        int scrollbarRight() {
            return scrollbarLeft() + SCROLLBAR_WIDTH;
        }

        int listRowRight() {
            return Math.max(listLeft + MapUiTheme.SPACE_16, scrollbarLeft() - MapUiTheme.SPACE_4);
        }

        int listRowsBottom() {
            return Math.max(listRowsTop + 1, listBottom);
        }
    }
}
