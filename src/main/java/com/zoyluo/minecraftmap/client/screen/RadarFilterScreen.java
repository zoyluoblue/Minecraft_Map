package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.client.ui.MapUiTheme;
import com.zoyluo.minecraftmap.radar.RadarEntityCatalog;
import com.zoyluo.minecraftmap.radar.RadarEntityFilter;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/** Searchable, responsive EntityType selector backed by the parent Settings draft. */
final class RadarFilterScreen extends Screen {
    private static final int ROW_HEIGHT = 24;
    private static final int SCROLLBAR_WIDTH = 6;
    private static final int SCROLLBAR_MIN_THUMB = 16;
    private static final int SCROLLBAR_HIT_PADDING = 3;

    private final Screen parent;
    private final Consumer<MapUiModel.RadarFilterValue> commit;
    private final List<EntityTypeOption> catalog;
    private final Set<String> catalogIds;
    private final LinkedHashSet<String> excluded;
    private final IdentityHashMap<Element, String> widgetFocusKeys = new IdentityHashMap<>();
    private final Map<String, Element> focusTargets = new HashMap<>();

    private Group selectedGroup = Group.ALL;
    private TextFieldWidget searchField;
    private String search = "";
    private int scroll;
    private boolean exclusionLimitReached;
    private Layout layout = Layout.empty();
    private boolean draggingScrollbar;
    private double scrollbarDragOffset;

    RadarFilterScreen(
            Screen parent,
            Set<String> excludedEntityTypeIds,
            Consumer<MapUiModel.RadarFilterValue> commit
    ) {
        super(Text.translatable("screen.minecraft_map.radar_filter.title"));
        this.parent = Objects.requireNonNull(parent, "parent");
        this.commit = Objects.requireNonNull(commit, "commit");
        this.excluded = new LinkedHashSet<>(new RadarEntityFilter(excludedEntityTypeIds).excludedEntityTypeIds());
        this.catalog = buildCatalog();
        LinkedHashSet<String> ids = new LinkedHashSet<>(catalog.size());
        catalog.forEach(option -> ids.add(option.id()));
        this.catalogIds = Set.copyOf(ids);
    }

    @Override
    protected void init() {
        rebuildWidgets();
    }

    private void rebuildWidgets() {
        String focusKey = getFocused() == null ? null : widgetFocusKeys.get(getFocused());
        TextFieldWidget retainedSearchField = searchField;
        clearChildren();
        widgetFocusKeys.clear();
        focusTargets.clear();
        layout = Layout.calculate(width, height);

        if (retainedSearchField == null) {
            searchField = new TextFieldWidget(
                    textRenderer,
                    layout.searchLeft(),
                    layout.searchTop(),
                    layout.searchWidth(),
                    MapUiTheme.CONTROL_HEIGHT,
                    Text.translatable("screen.minecraft_map.radar_filter.search")
            );
            searchField.setPlaceholder(Text.translatable("screen.minecraft_map.radar_filter.search.placeholder"));
            searchField.setMaxLength(96);
            searchField.setText(search);
            searchField.setChangedListener(value -> {
                search = value;
                scroll = 0;
                rebuildWidgets();
            });
        } else {
            searchField = retainedSearchField;
            searchField.setDimensionsAndPosition(
                    layout.searchWidth(),
                    MapUiTheme.CONTROL_HEIGHT,
                    layout.searchLeft(),
                    layout.searchTop()
            );
        }
        track("search", searchField);

        if (layout.compact()) {
            addCompactGroupToolbar();
        } else {
            addSidebarGroups();
            addWideBulkActions();
        }
        addVisibleRows();
        addFooterWidgets();
        if (!restoreFocus(focusKey)) {
            setInitialFocus(searchField);
        }
    }

    private void addSidebarGroups() {
        int y = layout.groupTop();
        for (Group group : Group.values()) {
            GroupCount count = groupCount(group);
            Text fullLabel = Text.translatable(group.translationKey(), count.shown(), count.total());
            ButtonWidget button = ButtonWidget.builder(
                            fitText(fullLabel, layout.sidebarButtonWidth() - 10),
                            ignored -> selectGroup(group))
                    .dimensions(layout.sidebarLeft(), y, layout.sidebarButtonWidth(), MapUiTheme.CONTROL_HEIGHT)
                    .build();
            button.active = group != selectedGroup;
            button.setTooltip(Tooltip.of(fullLabel));
            track("group:" + group.name(), button);
            y += MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_2;
        }
    }

    private void addCompactGroupToolbar() {
        int y = layout.groupTop();
        int x = layout.groupToolbarLeft();
        int small = layout.groupToolbarSmallWidth();
        int gap = MapUiTheme.SPACE_2;
        ButtonWidget previous = ButtonWidget.builder(Text.literal("\u2039"), ignored -> moveGroup(-1))
                .dimensions(x, y, small, MapUiTheme.CONTROL_HEIGHT)
                .build();
        previous.setTooltip(Tooltip.of(groupLabel(previousGroup())));
        track("group:previous", previous);
        x += small + gap;

        Text selectedLabel = groupLabel(selectedGroup);
        ButtonWidget current = ButtonWidget.builder(
                        fitText(selectedLabel, layout.groupToolbarMainWidth() - 10),
                        ignored -> moveGroup(1))
                .dimensions(x, y, layout.groupToolbarMainWidth(), MapUiTheme.CONTROL_HEIGHT)
                .build();
        current.setTooltip(Tooltip.of(selectedLabel));
        track("group:current", current);
        x += layout.groupToolbarMainWidth() + gap;

        ButtonWidget next = ButtonWidget.builder(Text.literal("\u203a"), ignored -> moveGroup(1))
                .dimensions(x, y, small, MapUiTheme.CONTROL_HEIGHT)
                .build();
        next.setTooltip(Tooltip.of(groupLabel(nextGroup())));
        track("group:next", next);
        x += small + gap;

        ButtonWidget select = ButtonWidget.builder(Text.literal("\u2713"), ignored -> setVisibleForSelectedGroup(true))
                .dimensions(x, y, small, MapUiTheme.CONTROL_HEIGHT)
                .build();
        select.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.radar_filter.select_group")));
        track("bulk:select_group", select);
        x += small + gap;

        ButtonWidget clear = ButtonWidget.builder(Text.literal("\u00d7"), ignored -> setVisibleForSelectedGroup(false))
                .dimensions(x, y, small, MapUiTheme.CONTROL_HEIGHT)
                .build();
        clear.setTooltip(Tooltip.of(Text.translatable("screen.minecraft_map.radar_filter.clear_group")));
        track("bulk:clear_group", clear);
    }

    private void addWideBulkActions() {
        Text selectLabel = Text.translatable("screen.minecraft_map.radar_filter.select_group");
        ButtonWidget select = ButtonWidget.builder(
                        fitText(selectLabel, layout.bulkButtonWidth() - 10),
                        ignored -> setVisibleForSelectedGroup(true))
                .dimensions(layout.bulkLeft(), layout.searchTop(), layout.bulkButtonWidth(), MapUiTheme.CONTROL_HEIGHT)
                .build();
        select.setTooltip(Tooltip.of(selectLabel));
        track("bulk:select_group", select);

        Text clearLabel = Text.translatable("screen.minecraft_map.radar_filter.clear_group");
        ButtonWidget clear = ButtonWidget.builder(
                        fitText(clearLabel, layout.bulkButtonWidth() - 10),
                        ignored -> setVisibleForSelectedGroup(false))
                .dimensions(layout.bulkLeft() + layout.bulkButtonWidth() + MapUiTheme.SPACE_4,
                        layout.searchTop(), layout.bulkButtonWidth(), MapUiTheme.CONTROL_HEIGHT)
                .build();
        clear.setTooltip(Tooltip.of(clearLabel));
        track("bulk:clear_group", clear);
    }

    private void addVisibleRows() {
        List<EntityTypeOption> visible = filteredOptions();
        int visibleRows = layout.visibleRows();
        scroll = clamp(scroll, 0, Math.max(0, visible.size() - visibleRows));
        int end = Math.min(visible.size(), scroll + visibleRows);
        int rowY = layout.listTop();
        for (int index = scroll; index < end; index++) {
            EntityTypeOption option = visible.get(index);
            boolean checked = !excluded.contains(option.id());
            Text fullLabel = Text.empty()
                    .append(checked ? "\u2713  " : "\u25a1  ")
                    .append(option.name());
            ButtonWidget checkbox = ButtonWidget.builder(
                            fitText(fullLabel, layout.rowWidth() - 12),
                            ignored -> toggle(option.id()))
                    .dimensions(layout.listLeft(), rowY, layout.rowWidth(), MapUiTheme.CONTROL_HEIGHT)
                    .build();
            checkbox.setTooltip(Tooltip.of(Text.empty().append(option.name()).append("\n").append(option.id())));
            track("entity:" + option.id(), checkbox);
            rowY += ROW_HEIGHT;
        }
    }

    private void addFooterWidgets() {
        int gap = MapUiTheme.SPACE_4;
        int x = layout.footerLeft();
        addFooterButton(
                "footer:select_all",
                Text.translatable("screen.minecraft_map.radar_filter.select_all"),
                ignored -> selectAll(),
                x
        );
        x += layout.footerButtonWidth() + gap;
        addFooterButton(
                "footer:clear_all",
                Text.translatable("screen.minecraft_map.radar_filter.clear_all"),
                ignored -> clearAll(),
                x
        );
        x = layout.footerRight() - layout.footerButtonWidth() * 2 - gap;
        addFooterButton(
                "footer:cancel",
                Text.translatable("screen.minecraft_map.action.cancel"),
                ignored -> close(),
                x
        );
        x += layout.footerButtonWidth() + gap;
        addFooterButton(
                "footer:done",
                Text.translatable("screen.minecraft_map.action.done"),
                ignored -> done(),
                x
        );
    }

    private void addFooterButton(String key, Text fullLabel, ButtonWidget.PressAction action, int x) {
        ButtonWidget button = ButtonWidget.builder(
                        fitText(fullLabel, layout.footerButtonWidth() - 10), action)
                .dimensions(x, layout.footerButtonTop(), layout.footerButtonWidth(), MapUiTheme.CONTROL_HEIGHT)
                .build();
        button.setTooltip(Tooltip.of(fullLabel));
        track(key, button);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, MapUiTheme.BACKDROP);
        MapUiTheme.panel(context, MapUiTheme.SPACE_4, MapUiTheme.SPACE_4,
                width - MapUiTheme.SPACE_4, height - MapUiTheme.SPACE_4);
        renderHeader(context);
        renderSeparation(context);
        renderListState(context);
        renderScrollbar(context, mouseX, mouseY);
    }

    private void renderHeader(DrawContext context) {
        boolean countVisible = !layout.compact() || width >= 420;
        int titleWidth = countVisible
                ? Math.max(80, width / 2 - MapUiTheme.SPACE_16)
                : width - MapUiTheme.SPACE_16 * 2;
        context.drawTextWithShadow(textRenderer, fitText(title, titleWidth), MapUiTheme.SPACE_12, 14,
                MapUiTheme.TEXT_PRIMARY);
        if (countVisible) {
            Text count = Text.translatable(
                    "screen.minecraft_map.radar_filter.visible_count",
                    catalog.size() - excluded.stream().filter(catalogIds::contains).count(),
                    catalog.size()
            );
            int maximum = Math.max(1, width / 2 - MapUiTheme.SPACE_16);
            Text fitted = fitText(count, maximum);
            context.drawText(textRenderer, fitted, width - MapUiTheme.SPACE_12 - textRenderer.getWidth(fitted),
                    14, MapUiTheme.TEXT_MUTED, false);
        }
    }

    private void renderSeparation(DrawContext context) {
        if (!layout.compact()) {
            context.fill(layout.separatorX(), layout.listTop(), layout.separatorX() + 1,
                    layout.listBottom(), MapUiTheme.BORDER);
        }
        context.fill(MapUiTheme.SPACE_8, layout.footerTop() - 1, width - MapUiTheme.SPACE_8,
                layout.footerTop(), MapUiTheme.BORDER);
    }

    private void renderListState(DrawContext context) {
        List<EntityTypeOption> visible = filteredOptions();
        int messageY = layout.rangeTop();
        if (exclusionLimitReached) {
            Text warning = Text.translatable(
                    "screen.minecraft_map.radar_filter.limit",
                    RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS
            );
            context.drawText(textRenderer, fitText(warning, layout.rowWidth()), layout.listLeft(), messageY,
                    MapUiTheme.WARNING, false);
            return;
        }
        if (visible.isEmpty()) {
            context.drawCenteredTextWithShadow(textRenderer,
                    fitText(Text.translatable("screen.minecraft_map.radar_filter.empty"), layout.rowWidth()),
                    layout.listLeft() + layout.rowWidth() / 2,
                    layout.listTop() + Math.max(8, (layout.listRowsBottom() - layout.listTop()) / 2),
                    MapUiTheme.TEXT_MUTED);
            return;
        }
        if (visible.size() > layout.visibleRows()) {
            Text range = Text.translatable("screen.minecraft_map.settings.range",
                    scroll + 1, Math.min(visible.size(), scroll + layout.visibleRows()), visible.size());
            context.drawText(textRenderer, fitText(range, layout.rowWidth()), layout.listLeft(), messageY,
                    MapUiTheme.TEXT_MUTED, false);
        }
    }

    private void renderScrollbar(DrawContext context, int mouseX, int mouseY) {
        Scrollbar scrollbar = scrollbar();
        if (!scrollbar.visible()) {
            return;
        }
        context.fill(scrollbar.left(), scrollbar.top(), scrollbar.right(), scrollbar.bottom(), MapUiTheme.PANEL_INSET);
        int color = draggingScrollbar
                ? MapUiTheme.ACCENT
                : scrollbar.thumbContains(mouseX, mouseY) ? MapUiTheme.ACCENT_MUTED : MapUiTheme.BORDER_STRONG;
        context.fill(scrollbar.left(), scrollbar.thumbTop(), scrollbar.right(), scrollbar.thumbBottom(), color);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!layout.listContains(mouseX, mouseY) || verticalAmount == 0.0D) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }
        scrollBy(-(int) Math.signum(verticalAmount));
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Scrollbar scrollbar = scrollbar();
            if (scrollbar.visible() && scrollbar.trackContains(mouseX, mouseY)) {
                if (scrollbar.thumbContains(mouseX, mouseY)) {
                    draggingScrollbar = true;
                    scrollbarDragOffset = mouseY - scrollbar.thumbTop();
                } else {
                    scrollBy(mouseY < scrollbar.thumbTop() ? -layout.visibleRows() : layout.visibleRows());
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingScrollbar) {
            Scrollbar scrollbar = scrollbar();
            int next = scrollbar.scrollForPointer(mouseY, scrollbarDragOffset);
            if (next != scroll) {
                scroll = next;
                rebuildWidgets();
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        if (!shouldHandleListNavigation(keyCode, searchField != null && searchField.isFocused())) {
            // Home/End belong to the focused text editor.  Consuming them as global list
            // shortcuts made keyboard search editing impossible at either edge of the query.
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        int next = switch (keyCode) {
            case GLFW.GLFW_KEY_PAGE_UP -> scroll - layout.visibleRows();
            case GLFW.GLFW_KEY_PAGE_DOWN -> scroll + layout.visibleRows();
            case GLFW.GLFW_KEY_HOME -> 0;
            case GLFW.GLFW_KEY_END -> maximumScroll();
            default -> Integer.MIN_VALUE;
        };
        if (next != Integer.MIN_VALUE) {
            setScroll(next);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    static boolean shouldHandleListNavigation(int keyCode, boolean searchFocused) {
        if (searchFocused && (keyCode == GLFW.GLFW_KEY_HOME || keyCode == GLFW.GLFW_KEY_END)) {
            return false;
        }
        return keyCode == GLFW.GLFW_KEY_PAGE_UP
                || keyCode == GLFW.GLFW_KEY_PAGE_DOWN
                || keyCode == GLFW.GLFW_KEY_HOME
                || keyCode == GLFW.GLFW_KEY_END;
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

    private void done() {
        commit.accept(new MapUiModel.RadarFilterValue(Set.copyOf(excluded)));
        if (client != null) {
            client.setScreen(parent);
        }
    }

    private void selectGroup(Group group) {
        selectedGroup = group;
        scroll = 0;
        rebuildWidgets();
    }

    private void moveGroup(int direction) {
        Group[] values = Group.values();
        int index = Math.floorMod(selectedGroup.ordinal() + direction, values.length);
        selectGroup(values[index]);
    }

    private Group previousGroup() {
        Group[] values = Group.values();
        return values[Math.floorMod(selectedGroup.ordinal() - 1, values.length)];
    }

    private Group nextGroup() {
        Group[] values = Group.values();
        return values[Math.floorMod(selectedGroup.ordinal() + 1, values.length)];
    }

    private Text groupLabel(Group group) {
        GroupCount count = groupCount(group);
        return Text.translatable(group.translationKey(), count.shown(), count.total());
    }

    private GroupCount groupCount(Group group) {
        int total = 0;
        int shown = 0;
        for (EntityTypeOption option : catalog) {
            if (group != Group.ALL && option.group() != group) {
                continue;
            }
            total++;
            if (!excluded.contains(option.id())) {
                shown++;
            }
        }
        return new GroupCount(shown, total);
    }

    private void toggle(String id) {
        if (excluded.contains(id)) {
            excluded.remove(id);
            exclusionLimitReached = false;
        } else {
            pruneMissingExclusions(excluded, catalogIds, 1);
            if (excluded.size() >= RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS) {
                exclusionLimitReached = true;
                rebuildWidgets();
                return;
            }
            excluded.add(id);
            exclusionLimitReached = false;
        }
        rebuildWidgets();
    }

    private void setVisibleForSelectedGroup(boolean visible) {
        ArrayList<String> additions = new ArrayList<>();
        for (EntityTypeOption option : catalog) {
            if (selectedGroup != Group.ALL && option.group() != selectedGroup) {
                continue;
            }
            if (visible) {
                excluded.remove(option.id());
            } else if (!excluded.contains(option.id())) {
                additions.add(option.id());
            }
        }
        if (!visible) {
            pruneMissingExclusions(excluded, catalogIds, additions.size());
        }
        if (!visible && excluded.size() + additions.size()
                > RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS) {
            exclusionLimitReached = true;
            rebuildWidgets();
            return;
        }
        excluded.addAll(additions);
        exclusionLimitReached = false;
        rebuildWidgets();
    }

    private void selectAll() {
        // Keep temporarily absent Mod IDs excluded so the user's choice returns with the Mod.
        for (EntityTypeOption option : catalog) {
            excluded.remove(option.id());
        }
        exclusionLimitReached = false;
        rebuildWidgets();
    }

    private void clearAll() {
        ArrayList<String> additions = new ArrayList<>();
        for (EntityTypeOption option : catalog) {
            if (!excluded.contains(option.id())) {
                additions.add(option.id());
            }
        }
        pruneMissingExclusions(excluded, catalogIds, additions.size());
        if (excluded.size() + additions.size() > RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS) {
            exclusionLimitReached = true;
            rebuildWidgets();
            return;
        }
        excluded.addAll(additions);
        exclusionLimitReached = false;
        rebuildWidgets();
    }

    /** Reclaims absent Mod IDs only when they would otherwise block a current catalog choice. */
    static int pruneMissingExclusions(
            LinkedHashSet<String> excluded,
            Set<String> currentCatalogIds,
            int requiredSlots
    ) {
        Objects.requireNonNull(excluded, "excluded");
        Objects.requireNonNull(currentCatalogIds, "currentCatalogIds");
        if (requiredSlots < 0) {
            throw new IllegalArgumentException("requiredSlots cannot be negative");
        }
        int overflow = excluded.size() + requiredSlots
                - RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS;
        if (overflow <= 0) {
            return 0;
        }
        int removed = 0;
        java.util.Iterator<String> iterator = excluded.iterator();
        while (iterator.hasNext() && removed < overflow) {
            if (!currentCatalogIds.contains(iterator.next())) {
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    private void scrollBy(int delta) {
        setScroll(scroll + delta);
    }

    private void setScroll(int requested) {
        int next = clamp(requested, 0, maximumScroll());
        if (next != scroll) {
            scroll = next;
            rebuildWidgets();
        }
    }

    private int maximumScroll() {
        return Math.max(0, filteredOptions().size() - layout.visibleRows());
    }

    private Scrollbar scrollbar() {
        return Scrollbar.calculate(layout, filteredOptions().size(), scroll);
    }

    private List<EntityTypeOption> filteredOptions() {
        String normalized = search.strip().toLowerCase(Locale.ROOT);
        return catalog.stream()
                .filter(option -> selectedGroup == Group.ALL || option.group() == selectedGroup)
                .filter(option -> normalized.isEmpty()
                        || option.id().toLowerCase(Locale.ROOT).contains(normalized)
                        || option.name().getString().toLowerCase(Locale.ROOT).contains(normalized))
                .toList();
    }

    private <T extends ClickableWidget> T track(String key, T widget) {
        addDrawableChild(widget);
        widgetFocusKeys.put(widget, key);
        focusTargets.put(key, widget);
        return widget;
    }

    private boolean restoreFocus(String key) {
        Element target = key == null ? null : focusTargets.get(key);
        if (target != null) {
            setFocused(target);
            return true;
        }
        return false;
    }

    private Text fitText(Text value, int maximumWidth) {
        if (maximumWidth <= 0 || textRenderer.getWidth(value) <= maximumWidth) {
            return value;
        }
        String ellipsis = "\u2026";
        int available = Math.max(0, maximumWidth - textRenderer.getWidth(ellipsis));
        return Text.literal(textRenderer.trimToWidth(value.getString(), available) + ellipsis);
    }

    private static List<EntityTypeOption> buildCatalog() {
        ArrayList<EntityTypeOption> result = new ArrayList<>();
        for (EntityType<?> type : RadarEntityCatalog.supportedTypes()) {
            Identifier id = Registries.ENTITY_TYPE.getId(type);
            if (id == null) {
                continue;
            }
            result.add(new EntityTypeOption(id.toString(), type.getName(), groupFor(type)));
        }
        result.sort(Comparator.comparing((EntityTypeOption option) -> option.group().ordinal())
                .thenComparing(option -> option.name().getString(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(EntityTypeOption::id));
        return List.copyOf(result);
    }

    private static Group groupFor(EntityType<?> type) {
        if (type == EntityType.PLAYER) {
            return Group.PLAYERS;
        }
        SpawnGroup group = type.getSpawnGroup();
        if (group == SpawnGroup.MONSTER) {
            return Group.HOSTILE;
        }
        if (group == SpawnGroup.CREATURE
                || group == SpawnGroup.AXOLOTLS
                || group == SpawnGroup.WATER_CREATURE
                || group == SpawnGroup.WATER_AMBIENT) {
            return Group.FRIENDLY;
        }
        if (group == SpawnGroup.AMBIENT || group == SpawnGroup.UNDERGROUND_WATER_CREATURE) {
            return Group.NEUTRAL;
        }
        return Group.OTHER;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    enum Group {
        ALL("screen.minecraft_map.radar_filter.group.all"),
        PLAYERS("screen.minecraft_map.radar_filter.group.players"),
        FRIENDLY("screen.minecraft_map.radar_filter.group.friendly"),
        NEUTRAL("screen.minecraft_map.radar_filter.group.neutral"),
        HOSTILE("screen.minecraft_map.radar_filter.group.hostile"),
        OTHER("screen.minecraft_map.radar_filter.group.other");

        private final String translationKey;

        Group(String translationKey) {
            this.translationKey = translationKey;
        }

        String translationKey() {
            return translationKey;
        }
    }

    private record GroupCount(int shown, int total) {
    }

    private record EntityTypeOption(String id, Text name, Group group) {
        private EntityTypeOption {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(group, "group");
        }
    }

    record Layout(
            boolean compact,
            int searchLeft,
            int searchTop,
            int searchWidth,
            int groupTop,
            int contentLeft,
            int listLeft,
            int listTop,
            int listRight,
            int listBottom,
            int footerTop
    ) {
        static Layout calculate(int width, int height) {
            boolean compact = width < 500 || height < 260;
            int searchTop = 32;
            int footerTop = Math.max(146, height - 32);
            if (compact) {
                int groupTop = searchTop + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_2;
                int listTop = groupTop + MapUiTheme.CONTROL_HEIGHT + MapUiTheme.SPACE_4;
                return new Layout(
                        true,
                        MapUiTheme.SPACE_8, searchTop, Math.max(80, width - MapUiTheme.SPACE_16),
                        groupTop,
                        MapUiTheme.SPACE_4,
                        MapUiTheme.SPACE_8, listTop, width - MapUiTheme.SPACE_8, footerTop - MapUiTheme.SPACE_4,
                        footerTop
                );
            }

            int contentLeft = Math.min(132, Math.max(108, width / 4));
            int bulkWidth = Math.max(52, Math.min(88, (width - contentLeft - MapUiTheme.SPACE_16) / 3));
            int bulkLeft = width - MapUiTheme.SPACE_8 - bulkWidth * 2 - MapUiTheme.SPACE_4;
            int searchLeft = contentLeft + MapUiTheme.SPACE_8;
            int searchWidth = Math.max(60, bulkLeft - MapUiTheme.SPACE_4 - searchLeft);
            return new Layout(
                    false,
                    searchLeft, 34, searchWidth,
                    68,
                    contentLeft,
                    contentLeft + MapUiTheme.SPACE_8, 68, width - MapUiTheme.SPACE_8,
                    footerTop - MapUiTheme.SPACE_4,
                    footerTop
            );
        }

        static Layout empty() {
            return calculate(800, 480);
        }

        int listRowsBottom() {
            return Math.max(listTop + 1, listBottom - 14);
        }

        int visibleRows() {
            return Math.max(1, (listRowsBottom() - listTop) / ROW_HEIGHT);
        }

        int rowWidth() {
            return Math.max(40, scrollbarLeft() - MapUiTheme.SPACE_4 - listLeft);
        }

        int separatorX() {
            return contentLeft;
        }

        int sidebarLeft() {
            return MapUiTheme.SPACE_4;
        }

        int sidebarButtonWidth() {
            return Math.max(40, contentLeft - MapUiTheme.SPACE_8);
        }

        int bulkButtonWidth() {
            return Math.max(52, Math.min(88, (listRight - contentLeft - MapUiTheme.SPACE_8) / 3));
        }

        int bulkLeft() {
            return listRight - bulkButtonWidth() * 2 - MapUiTheme.SPACE_4;
        }

        int groupToolbarLeft() {
            return MapUiTheme.SPACE_8;
        }

        int groupToolbarSmallWidth() {
            return 24;
        }

        int groupToolbarMainWidth() {
            int fixed = groupToolbarSmallWidth() * 4 + MapUiTheme.SPACE_2 * 4;
            return Math.max(64, widthAvailable() - fixed);
        }

        private int widthAvailable() {
            return Math.max(1, listRight - groupToolbarLeft());
        }

        int scrollbarLeft() {
            return Math.max(listLeft + 1, listRight - SCROLLBAR_WIDTH);
        }

        int scrollbarRight() {
            return listRight;
        }

        int rangeTop() {
            return listBottom - 10;
        }

        boolean listContains(double x, double y) {
            return x >= listLeft && x < listRight && y >= listTop && y < listBottom;
        }

        int footerLeft() {
            return MapUiTheme.SPACE_8;
        }

        int footerRight() {
            return listRight;
        }

        int footerButtonTop() {
            return footerTop + MapUiTheme.SPACE_6;
        }

        int footerButtonWidth() {
            int available = footerRight() - footerLeft() - MapUiTheme.SPACE_4 * 3;
            return Math.max(48, Math.min(92, available / 4));
        }
    }

    record Scrollbar(
            int left,
            int top,
            int right,
            int bottom,
            int thumbTop,
            int thumbBottom,
            int maximumScroll
    ) {
        static Scrollbar calculate(Layout layout, int totalRows, int scroll) {
            int trackHeight = Math.max(1, layout.listRowsBottom() - layout.listTop());
            int visibleRows = layout.visibleRows();
            int maximum = Math.max(0, totalRows - visibleRows);
            int thumbHeight = maximum == 0
                    ? trackHeight
                    : Math.min(trackHeight, Math.max(
                            SCROLLBAR_MIN_THUMB,
                            (int) Math.round(trackHeight * Math.min(totalRows, visibleRows) / (double) totalRows)
                    ));
            int travel = Math.max(0, trackHeight - thumbHeight);
            int clamped = clamp(scroll, 0, maximum);
            int thumbTop = layout.listTop() + (maximum == 0
                    ? 0
                    : (int) Math.round(travel * clamped / (double) maximum));
            return new Scrollbar(
                    layout.scrollbarLeft(), layout.listTop(), layout.scrollbarRight(), layout.listRowsBottom(),
                    thumbTop, thumbTop + thumbHeight, maximum
            );
        }

        boolean visible() {
            return maximumScroll > 0;
        }

        boolean trackContains(double x, double y) {
            return x >= left - SCROLLBAR_HIT_PADDING && x < right + SCROLLBAR_HIT_PADDING
                    && y >= top && y < bottom;
        }

        boolean thumbContains(double x, double y) {
            return x >= left - SCROLLBAR_HIT_PADDING && x < right + SCROLLBAR_HIT_PADDING
                    && y >= thumbTop && y < thumbBottom;
        }

        int scrollForPointer(double pointerY, double dragOffset) {
            int travel = Math.max(0, (bottom - top) - (thumbBottom - thumbTop));
            if (maximumScroll == 0 || travel == 0) {
                return 0;
            }
            double ratio = Math.max(0.0D, Math.min(1.0D,
                    (pointerY - dragOffset - top) / travel));
            return clamp((int) Math.round(ratio * maximumScroll), 0, maximumScroll);
        }
    }
}
