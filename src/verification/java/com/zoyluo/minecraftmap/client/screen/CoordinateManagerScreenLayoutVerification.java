package com.zoyluo.minecraftmap.client.screen;

import com.zoyluo.minecraftmap.client.ui.MapUiModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Deterministic adversarial checks for coordinate-manager breakpoints and editor collisions. */
public final class CoordinateManagerScreenLayoutVerification {
    private CoordinateManagerScreenLayoutVerification() {
    }

    public static int verify() {
        int checks = 0;
        for (int[] size : new int[][]{
                {320, 180}, {320, 240}, {427, 240}, {512, 288},
                {759, 359}, {760, 300}, {960, 359}
        }) {
            checks += verifyCompactMain(size[0], size[1], false);
            checks += verifyCompactMain(size[0], size[1], true);
            checks += verifyCompactPickersAndDetails(size[0], size[1]);
        }

        for (int[] size : new int[][]{{760, 360}, {960, 360}, {960, 540}, {1_920, 1_080}}) {
            checks += verifyWideMain(size[0], size[1], false);
            checks += verifyWideMain(size[0], size[1], true);
        }
        checks += verifyScrollbarGeometry();
        checks += verifyHiddenFilterReset();

        for (int[] size : new int[][]{
                {320, 180}, {320, 240}, {427, 240}, {512, 288}, {640, 360}, {900, 480}
        }) {
            checks += verifyEditor(size[0], size[1], CoordinateManagerScreen.EditorPage.POSITION);
            checks += verifyEditor(size[0], size[1], CoordinateManagerScreen.EditorPage.APPEARANCE);
        }
        MapUiModel.WaypointOption sameNamedCustom = new MapUiModel.WaypointOption(
                "custom:stable-id",
                "screen.minecraft_map.coordinates.group.custom",
                0,
                Optional.of("Same visible name"),
                true
        );
        expect(CoordinateManagerScreen.editorGroupValue(sameNamedCustom).equals("custom:stable-id"),
                "Existing custom groups must round-trip through stable IDs, never display names");
        checks++;
        String longChinese = "坐标与路径点".repeat(24);
        String fittedChinese = CoordinateManagerScreen.ellipsize(longChinese, 20, String::length);
        expect(fittedChinese.length() <= 20 && fittedChinese.endsWith("…"),
                "Legal maximum-length Chinese text must be visibly ellipsized to its content band");
        String longEnglish = "Waypoint group ".repeat(16);
        String fittedEnglish = CoordinateManagerScreen.ellipsize(longEnglish, 24, String::length);
        expect(fittedEnglish.length() <= 24 && fittedEnglish.endsWith("…"),
                "Legal maximum-length English text must be visibly ellipsized to its content band");
        expect(CoordinateManagerScreen.ellipsize("short", 20, String::length).equals("short"),
                "Short labels must not receive a synthetic ellipsis");
        expect(CoordinateManagerScreen.waypointWidgetsLocked(41L)
                        && !CoordinateManagerScreen.waypointWidgetsLocked(0L),
                "A pending waypoint operation must freeze every rebuilt screen control");
        expect(!CoordinateManagerScreen.waypointStateReconciliationAllowed(41L),
                "Optimistic waypoint state must not dismantle its owning modal during a pending operation");
        expect(CoordinateManagerScreen.waypointStateReconciliationAllowed(0L),
                "Waypoint availability may reconcile again after operation ownership is released");
        expect(CoordinateManagerScreen.resolveSort(CoordinateManagerScreen.Sort.DISTANCE, true)
                        == CoordinateManagerScreen.Sort.NAME,
                "Privacy Mode must resolve distance sorting to name sorting");
        expect(CoordinateManagerScreen.resolveSort(CoordinateManagerScreen.Sort.DISTANCE, false)
                        == CoordinateManagerScreen.Sort.DISTANCE,
                "Distance sorting must remain available outside Privacy Mode");
        expect(CoordinateManagerScreen.listOwnsKeyboardShortcut(false, false, false),
                "An unfocused screen must allow explicit list navigation mode");
        expect(CoordinateManagerScreen.listOwnsKeyboardShortcut(true, true, false),
                "A focused waypoint row must own list shortcuts");
        expect(CoordinateManagerScreen.listOwnsKeyboardShortcut(true, false, true),
                "A focused waypoint checkbox must own list shortcuts");
        expect(!CoordinateManagerScreen.listOwnsKeyboardShortcut(true, false, false),
                "An unrelated focused control must retain Enter, Space, and navigation keys");
        expect(CoordinateManagerScreen.listEnterOpensDetails(true, true, false, false),
                "Enter on a wide waypoint row must open its details");
        expect(CoordinateManagerScreen.listEnterOpensDetails(true, false, true, false),
                "Enter on a waypoint checkbox must open details instead of toggling selection");
        expect(CoordinateManagerScreen.listEnterOpensDetails(true, false, false, true),
                "Compact list navigation must be able to open the primary waypoint details");
        expect(!CoordinateManagerScreen.listEnterOpensDetails(true, false, false, false),
                "An unrelated wide control must keep its own Enter action");
        expect(CoordinateManagerScreen.compactDetailReturnAvailable(true, true, true),
                "Nested confirmation cancellation must restore an available compact detail surface");
        expect(!CoordinateManagerScreen.compactDetailReturnAvailable(false, true, true),
                "A top-level confirmation must not synthesize compact-detail history");
        expect(!CoordinateManagerScreen.compactDetailReturnAvailable(true, false, true),
                "A resized wide manager must not reopen the compact-only detail modal");
        expect(!CoordinateManagerScreen.compactDetailReturnAvailable(true, true, false),
                "A deleted or filtered target must not reopen stale compact details");
        expect(CoordinateManagerScreen.compactDetailsOverlayInvalid(true, false, true),
                "Growing across the wide breakpoint must replace compact details with persistent details");
        expect(CoordinateManagerScreen.compactDetailsOverlayInvalid(true, true, false),
                "A compact detail modal must close when its target disappears");
        expect(!CoordinateManagerScreen.compactDetailsOverlayInvalid(true, true, true),
                "A valid compact detail modal must survive an in-band rebuild");
        expect(!CoordinateManagerScreen.compactDetailsOverlayInvalid(false, false, false),
                "The main manager must not synthesize a compact-detail invalidation");
        expect(CoordinateManagerScreen.responsiveDetailResultMovesToMain(true, false, true, true),
                "A visible compact-detail result must migrate to the wide manager on resize");
        expect(!CoordinateManagerScreen.responsiveDetailResultMovesToMain(true, true, true, true),
                "An in-band compact rebuild must keep result ownership on compact details");
        expect(!CoordinateManagerScreen.responsiveDetailResultMovesToMain(true, false, false, true),
                "A result owned by a missing target must not leak to the main manager");
        expect(!CoordinateManagerScreen.responsiveDetailResultMovesToMain(true, false, true, false),
                "A responsive transition must not synthesize absent feedback");
        expect(CoordinateManagerScreen.detailAnchorNeedsRowFallback(true, true, true),
                "A detail action resized to compact must return focus to its source row");
        expect(!CoordinateManagerScreen.detailAnchorNeedsRowFallback(false, true, true),
                "A non-detail action must retain its semantic focus anchor");
        expect(!CoordinateManagerScreen.detailAnchorNeedsRowFallback(true, false, true),
                "A wide detail action must keep its visible detail focus anchor");
        expect(!CoordinateManagerScreen.detailAnchorNeedsRowFallback(true, true, false),
                "A missing row target must fall through to the stable screen fallback");
        expect(CoordinateManagerScreen.completionAnchorNeedsRowFallback(false, true, false, true),
                "A detail SIMPLE completion resized to compact must restore its source row");
        expect(!CoordinateManagerScreen.completionAnchorNeedsRowFallback(true, true, false, true),
                "An open compact-detail modal must keep its own detail action focus");
        expect(!CoordinateManagerScreen.completionAnchorNeedsRowFallback(false, true, true, true),
                "An available wide detail action must retain its semantic focus anchor");
        expect(!CoordinateManagerScreen.completionAnchorNeedsRowFallback(false, true, false, false),
                "A missing source row must use the stable screen-level focus fallback");
        expect(!CoordinateManagerScreen.shouldReplaceReturnFocusOrigin(true, true, false),
                "Nested detail actions must preserve a checkbox-origin return target");
        expect(CoordinateManagerScreen.shouldReplaceReturnFocusOrigin(true, true, true),
                "A newly focused list control must be allowed to refresh its return origin");
        expect(CoordinateManagerScreen.shouldReplaceReturnFocusOrigin(false, false, false),
                "The first overlay action must establish a return origin");
        expect(CoordinateManagerScreen.shouldReplaceReturnFocusOrigin(true, false, false),
                "Changing the target must replace a stale return origin");
        expect(CoordinateManagerScreen.shouldApplyPendingListFocus(false, true, true),
                "A rebuilt list focus request must apply on the next unobstructed tick");
        expect(!CoordinateManagerScreen.shouldApplyPendingListFocus(true, true, true),
                "An open overlay must defer list focus restoration");
        expect(!CoordinateManagerScreen.shouldApplyPendingListFocus(false, false, true),
                "A list widget must not receive focus without a pending request");
        expect(!CoordinateManagerScreen.shouldApplyPendingListFocus(false, true, false),
                "A pending request must wait until its rebuilt widget exists");
        expect(CoordinateManagerScreen.shouldClearDetachedFocus(true, false),
                "A focused widget removed by a rebuild must be cleared");
        expect(!CoordinateManagerScreen.shouldClearDetachedFocus(true, true),
                "A focus target that still belongs to the current widget tree must be retained");
        expect(!CoordinateManagerScreen.shouldClearDetachedFocus(false, false),
                "An unfocused screen must not synthesize a detached-focus repair");
        expect(CoordinateManagerScreen.shouldSubmitFormOnEnter(true, false, false),
                "Enter may submit an active editor when no child owns focus");
        expect(CoordinateManagerScreen.shouldSubmitFormOnEnter(true, true, true),
                "Enter may submit an active editor from one of its text fields");
        expect(!CoordinateManagerScreen.shouldSubmitFormOnEnter(true, true, false),
                "A focused button or slider must receive Enter instead of submitting the editor");
        expect(!CoordinateManagerScreen.shouldSubmitFormOnEnter(false, true, true),
                "Enter must not submit a disabled editor action");
        checks += 51;
        checks += check(CoordinateManagerScreen.emptyStateKey(
                        true, null, false).endsWith(".unavailable"),
                "A missing coordinate view must report unavailable data");
        checks += check(CoordinateManagerScreen.emptyStateKey(
                        true, MapUiModel.Status.ERROR, false).endsWith(".unavailable"),
                "An errored coordinate view must not masquerade as an empty read-only list");
        checks += check(CoordinateManagerScreen.emptyStateKey(
                        true, MapUiModel.Status.STALE, false).endsWith(".read_only"),
                "Stale cached coordinates must identify their read-only state");
        checks += check(CoordinateManagerScreen.emptyStateKey(
                        false, MapUiModel.Status.STALE, false).endsWith(".filtered"),
                "A filtered cached view must distinguish no matches from no data");
        checks += check(CoordinateManagerScreen.emptyStateKey(
                        true, MapUiModel.Status.READY, true).endsWith(".unfiltered"),
                "A ready empty list must retain its normal first-use empty state");
        return checks;
    }

    private static int verifyCompactMain(int width, int height, boolean footerVisible) {
        int checks = 0;
        CoordinateManagerScreen.Layout layout =
                CoordinateManagerScreen.Layout.calculate(width, height, footerVisible);
        checks += check(layout.compact(), "Compact fixture must use one list column");
        checks += check(layout.sidebarLeft() == layout.sidebarRight(),
                "Compact layout must not reserve a hidden sidebar");
        checks += check(layout.detailsLeft() == layout.detailsRight(),
                "Compact layout must open details as a modal instead of reserving a column");
        checks += check(layout.headerLeft() >= 0 && layout.headerRight() <= width,
                "Compact header must stay on screen");
        checks += check(layout.headerBottom() < layout.contentTop()
                        && layout.contentTop() < layout.contentBottom(),
                "Compact header and content must retain disjoint vertical bands");
        checks += check(layout.listLeft() < layout.listRight(),
                "Compact list must retain positive width");
        checks += verifyListToolbarAndTrack(layout);
        checks += verifyFooter(layout, footerVisible);
        int minimumRows = width == 320 && height == 180 && footerVisible ? 2 : 1;
        checks += check(layout.visibleRowCount() >= minimumRows,
                "Supported compact layout must retain its minimum selectable rows at "
                        + width + "x" + height + " footer=" + footerVisible);

        CoordinateManagerScreen.Modal details = CoordinateManagerScreen.Modal.details(width, height);
        checks += check(details.left() >= 0 && details.right() <= width
                        && details.top() >= 0 && details.bottom() <= height,
                "Compact details must remain bounded");
        checks += check(details.right() - details.left() >= 240,
                "Compact details must retain room for two action columns");
        checks += check(details.bottom() - details.top() >= Math.min(200, height - 16),
                "Compact details must consume the safe height available on short screens");
        return checks;
    }

    private static int verifyWideMain(int width, int height, boolean footerVisible) {
        int checks = 0;
        CoordinateManagerScreen.Layout layout =
                CoordinateManagerScreen.Layout.calculate(width, height, footerVisible);
        checks += check(!layout.compact(), "A fixture at least 760x360 must use the wide layout");
        checks += check(layout.sidebarLeft() == layout.sidebarRight(),
                "Wide layout must not reserve the removed sidebar");
        checks += check(layout.listLeft() == layout.headerLeft()
                        && layout.listLeft() < layout.listRight(),
                "Wide list must begin at the content edge and retain positive width");
        checks += check(layout.listRight() < layout.detailsLeft(),
                "Wide list and details columns must retain a visible gutter");
        checks += check(layout.detailsLeft() < layout.detailsRight()
                        && layout.detailsRight() <= width,
                "Wide details column must remain bounded on the right");
        checks += check(layout.listTitleVisible(), "Wide list must retain its section title");
        checks += verifyListToolbarAndTrack(layout);
        checks += verifyFooter(layout, footerVisible);
        checks += check(layout.visibleRowCount() >= 1,
                "Wide layout must retain at least one selectable list row");
        int sixthTextBottom = layout.contentTop() + 38 + 5 * 18 + 9;
        int actionTop = layout.contentBottom() - 76;
        checks += check(sixthTextBottom <= actionTop,
                "Wide detail metadata must end before its three action rows");
        return checks;
    }

    private static int verifyListToolbarAndTrack(CoordinateManagerScreen.Layout layout) {
        int checks = 0;
        CoordinateManagerScreen.UiRect search = layout.searchBounds();
        CoordinateManagerScreen.UiRect selectAll = layout.selectAllBounds();
        CoordinateManagerScreen.UiRect status = layout.statusBounds();
        CoordinateManagerScreen.UiRect firstRow = layout.firstRowBounds();
        CoordinateManagerScreen.UiRect scrollbar = new CoordinateManagerScreen.UiRect(
                layout.scrollbarLeft(), layout.scrollbarTop(),
                layout.scrollbarRight(), layout.scrollbarBottom()
        );

        checks += check(search.top() >= layout.contentTop() && search.bottom() <= layout.contentBottom(),
                "Search must stay inside the list content band");
        checks += check(selectAll.top() >= layout.contentTop() && selectAll.bottom() <= layout.contentBottom(),
                "Select-all must stay inside the list content band");
        checks += check(!search.intersects(selectAll), "Search and select-all must not overlap");
        checks += check(status.top() >= search.bottom() && status.bottom() <= layout.contentBottom(),
                "Status must own a dedicated band below the toolbar");
        checks += check(firstRow.top() >= search.bottom() && firstRow.bottom() <= status.top() - 2,
                "The first list row must stay between toolbar and status");
        checks += check(scrollbar.width() > 0 && scrollbar.height() > 0,
                "The list must always reserve a visible scrollbar track");
        checks += check(!scrollbar.intersects(search) && !scrollbar.intersects(selectAll)
                        && !scrollbar.intersects(status) && !scrollbar.intersects(firstRow),
                "Scrollbar must not overlap toolbar, status, or row content");

        if (layout.filtersVisible()) {
            CoordinateManagerScreen.UiRect previous = null;
            for (int index = 0; index < 3; index++) {
                CoordinateManagerScreen.UiRect filter = layout.filterBounds(index);
                checks += check(filter.top() >= layout.contentTop()
                                && filter.bottom() <= layout.contentBottom(),
                        "Filter must remain inside the list content band");
                checks += check(!filter.intersects(search) && !filter.intersects(selectAll)
                                && !filter.intersects(scrollbar) && !filter.intersects(firstRow),
                        "Search, select-all, filters, rows, and scrollbar must remain disjoint");
                if (previous != null) {
                    checks += check(!previous.intersects(filter), "Filter controls must not overlap each other");
                }
                previous = filter;
            }
        }
        return checks;
    }

    private static int verifyFooter(CoordinateManagerScreen.Layout layout, boolean expectedVisible) {
        int checks = 0;
        checks += check(layout.footerVisible() == expectedVisible,
                "Context footer visibility must follow the explicit layout input");
        if (!expectedVisible) {
            checks += check(layout.footerTop() == layout.footerBottom(),
                    "Hidden context footer must reserve no vertical space");
            checks += check(layout.contentBottom() == layout.footerBottom(),
                    "Content must reclaim the hidden context footer band");
            return checks;
        }
        CoordinateManagerScreen.UiRect first = layout.footerRowBounds(0);
        CoordinateManagerScreen.UiRect second = layout.footerRowBounds(1);
        checks += check(layout.footerBottom() - layout.footerTop() == 28,
                "Visible context footer must use one compact action row");
        checks += check(first.equals(second),
                "Context footer geometry must expose exactly one row, not the former two-row footer");
        checks += check(first.top() >= layout.footerTop() && first.bottom() <= layout.footerBottom(),
                "Context actions must remain inside their footer panel");
        checks += check(layout.contentBottom() < layout.footerTop(),
                "Content and visible context footer must retain a gutter");
        return checks;
    }

    private static int verifyScrollbarGeometry() {
        int checks = 0;
        CoordinateManagerScreen.ListScrollbarGeometry full =
                CoordinateManagerScreen.listScrollbarGeometry(100, 20, 106, 120, 2, 6, 0);
        checks += check(full.trackLeft() == 100 && full.trackRight() == 106
                        && full.trackTop() == 20 && full.trackBottom() == 120,
                "Scrollbar track must exist even when every item fits");
        checks += check(full.thumbTop() == full.trackTop() && full.thumbBottom() == full.trackBottom(),
                "A non-scrollable list must render a full-height thumb");
        checks += check(!full.scrollable() && full.scrollForPointer(80, 10) == 0,
                "A full-height thumb must be disabled and map every drag to zero");

        CoordinateManagerScreen.ListScrollbarGeometry start =
                CoordinateManagerScreen.listScrollbarGeometry(100, 20, 106, 120, 100, 10, 0);
        CoordinateManagerScreen.ListScrollbarGeometry end =
                CoordinateManagerScreen.listScrollbarGeometry(100, 20, 106, 120, 100, 10, 90);
        double dragOffset = (start.thumbBottom() - start.thumbTop()) / 2.0D;
        checks += check(start.scrollable() && start.thumbTop() == start.trackTop(),
                "Scrollable thumb must start at the track origin");
        checks += check(end.thumbBottom() == end.trackBottom(),
                "Maximum scroll must place the thumb at the track end");
        checks += check(start.scrollForPointer(start.trackTop() + dragOffset, dragOffset) == 0,
                "Dragging to the track origin must select the first row");
        checks += check(start.scrollForPointer(start.trackBottom(), dragOffset) == start.maximumScroll(),
                "Dragging beyond the track end must clamp to the last row");
        int middle = start.scrollForPointer((start.trackTop() + start.trackBottom()) / 2.0D, dragOffset);
        checks += check(Math.abs(middle - start.maximumScroll() / 2) <= 1,
                "Thumb drag mapping must remain proportional at the track midpoint");
        checks += check(start.scrollForPointer(-1_000, dragOffset) == 0
                        && start.scrollForPointer(1_000, dragOffset) == start.maximumScroll(),
                "Thumb drag mapping must clamp adversarial pointer positions");
        checks += check(start.trackContains(98, 50) && start.thumbContains(98, start.thumbTop()),
                "Scrollbar hit targets must include the configured horizontal padding");
        return checks;
    }

    private static int verifyHiddenFilterReset() {
        int checks = 0;
        checks += check(CoordinateManagerScreen.hiddenFilterResetVisible(false, false, true),
                "A hidden active group filter must expose a compact reset action");
        checks += check(CoordinateManagerScreen.hiddenFilterResetVisible(false, true, false),
                "A hidden active dimension filter must expose a compact reset action");
        checks += check(!CoordinateManagerScreen.hiddenFilterResetVisible(true, false, false),
                "Visible filter controls must remain their own reset affordance");
        checks += check(!CoordinateManagerScreen.hiddenFilterResetVisible(false, true, true),
                "Default hidden filters must not consume compact toolbar space");

        CoordinateManagerScreen.UiRect source = CoordinateManagerScreen.UiRect.sized(240, 20, 72, 20);
        CoordinateManagerScreen.UiRect leading =
                CoordinateManagerScreen.splitToolbarActionBounds(source, true);
        CoordinateManagerScreen.UiRect trailing =
                CoordinateManagerScreen.splitToolbarActionBounds(source, false);
        checks += check(inside(source, leading) && inside(source, trailing),
                "Split compact actions must remain inside the original toolbar slot");
        checks += check(leading.width() > 0 && trailing.width() > 0,
                "Both compact toolbar actions must retain a clickable width");
        checks += check(!leading.intersects(trailing),
                "Clear-filter and select-all actions must not overlap");
        checks += check(trailing.left() - leading.right() >= 2,
                "Split compact toolbar actions must retain their interaction gutter");
        return checks;
    }

    private static int verifyCompactPickersAndDetails(int width, int height) {
        CoordinateManagerScreen.PickerLayout picker = CoordinateManagerScreen.PickerLayout.calculate(width, height);
        CoordinateManagerScreen.UiRect lastOption = picker.option(picker.pageSize - 1);
        expect(inside(picker.modal, lastOption), "The last paged option must stay inside its modal");
        expect(!lastOption.intersects(picker.previous)
                        && !lastOption.intersects(picker.next)
                        && !lastOption.intersects(picker.cancel),
                "The last paged option must not overlap picker footer controls");
        expect(inside(picker.modal, picker.previous) && inside(picker.modal, picker.next)
                        && inside(picker.modal, picker.cancel),
                "Picker footer controls must stay inside the modal");
        expect(!picker.previous.intersects(picker.next) && !picker.next.intersects(picker.cancel),
                "Picker footer controls must not overlap");

        CoordinateManagerScreen.CompactDetailLayout details =
                CoordinateManagerScreen.CompactDetailLayout.calculate(width, height);
        expect(details.metadataLineCount() == (details.shortHeight ? 4 : 6),
                "Compact detail metadata count must match the lines actually rendered");
        CoordinateManagerScreen.UiRect lastText = details.textLine(details.metadataLineCount() - 1);
        expect(lastText.bottom() < details.edit.top(),
                "Compact metadata must end before its first action row");
        expect(!details.edit.intersects(details.teleport)
                        && !details.copy.intersects(details.favorite)
                        && !details.visibility.intersects(details.delete),
                "Each compact detail action pair must remain disjoint");
        expect(!details.edit.intersects(details.copy)
                        && !details.copy.intersects(details.visibility),
                "The three compact detail action rows must remain disjoint");
        expect(inside(details.modal, details.close) && inside(details.modal, details.edit)
                        && inside(details.modal, details.teleport) && inside(details.modal, details.copy)
                        && inside(details.modal, details.favorite)
                        && inside(details.modal, details.visibility) && inside(details.modal, details.delete),
                "All six compact detail actions must remain inside their modal");
        expect(details.edit.height() == details.teleport.height()
                        && details.copy.height() == details.favorite.height()
                        && details.visibility.height() == details.delete.height(),
                "Each compact detail action row must retain consistent control height");
        CoordinateManagerScreen.UiRect detailStatus = CoordinateManagerScreen.modalStatusBounds(
                details.modal, details.modal.top() + 29);
        expect(inside(details.modal, detailStatus),
                "Compact-detail feedback must remain inside its modal");
        expect(!detailStatus.intersects(details.close),
                "Compact-detail feedback must not collide with Close");
        expect(detailStatus.bottom() <= details.textLine(0).top(),
                "Compact-detail feedback must own a band before metadata");

        CoordinateManagerScreen.UiRect pickerStatus = CoordinateManagerScreen.modalStatusBounds(
                picker.modal, picker.modal.top() + 29);
        expect(inside(picker.modal, pickerStatus),
                "Picker feedback must remain inside its modal");
        expect(pickerStatus.bottom() <= picker.option(0).top(),
                "Picker feedback must own a band before the first option");
        expect(!pickerStatus.intersects(picker.previous)
                        && !pickerStatus.intersects(picker.next)
                        && !pickerStatus.intersects(picker.cancel),
                "Picker feedback must not collide with footer controls");

        CoordinateManagerScreen.Modal confirm = CoordinateManagerScreen.Modal.confirm(width, height);
        for (int index = 0; index < 3; index++) {
            expect(inside(confirm, CoordinateManagerScreen.confirmBodyLine(confirm, index)),
                    "Every bounded teleport-confirm line must stay inside its modal");
        }
        CoordinateManagerScreen.UiRect confirmStatus = CoordinateManagerScreen.modalStatusBounds(
                confirm, confirm.bottom() - 59);
        expect(CoordinateManagerScreen.confirmBodyLine(confirm, 2).bottom() <= confirmStatus.top(),
                "Teleport-confirm content must end before its feedback band");
        expect(confirmStatus.bottom() <= confirm.bottom() - 46,
                "Teleport-confirm feedback must end before its action row");
        return 21;
    }

    private static int verifyEditor(int width, int height, CoordinateManagerScreen.EditorPage page) {
        CoordinateManagerScreen.EditorLayout layout =
                CoordinateManagerScreen.EditorLayout.calculate(width, height, page);
        CoordinateManagerScreen.Modal modal = layout.modal;
        expect(modal.left() >= 0 && modal.top() >= 0 && modal.right() <= width && modal.bottom() <= height,
                "Editor modal must remain on-screen at " + width + "x" + height);

        List<CoordinateManagerScreen.UiRect> common = List.of(
                layout.positionTab, layout.appearanceTab, layout.save, layout.teleport, layout.cancel
        );
        common.forEach(rect -> expect(inside(modal, rect), "Common editor control escaped the modal"));
        expect(!layout.positionTab.intersects(layout.appearanceTab), "Editor tabs must not overlap");
        expect(!layout.save.intersects(layout.teleport) && !layout.teleport.intersects(layout.cancel),
                "Fixed editor footer actions must not overlap");

        List<CoordinateManagerScreen.UiRect> content = new ArrayList<>();
        if (page == CoordinateManagerScreen.EditorPage.POSITION) {
            content.add(layout.name);
            content.add(layout.x);
            content.add(layout.y);
            content.add(layout.z);
            content.add(layout.dimension);
            content.add(layout.paste);
            expect(!layout.x.intersects(layout.y) && !layout.y.intersects(layout.z),
                    "X/Y/Z fields must be independently visible");
            expect(!layout.dimension.intersects(layout.paste), "Dimension and paste actions must not overlap");
        } else {
            content.add(layout.group);
            content.add(layout.newGroup);
            for (int index = 0; index < 8; index++) {
                content.add(layout.swatch(index));
            }
            content.add(layout.icon);
            content.add(layout.visible);
            content.add(layout.favorite);
            expect(!layout.group.intersects(layout.newGroup), "Group selector and new-group action must not overlap");
            for (int index = 0; index < 7; index++) {
                expect(!layout.swatch(index).intersects(layout.swatch(index + 1)),
                        "Named color swatches must not overlap");
            }
            expect(!layout.icon.intersects(layout.visible) && !layout.visible.intersects(layout.favorite),
                    "Appearance actions must not overlap");
        }
        content.forEach(rect -> {
            expect(inside(modal, rect), "Editor content escaped the modal");
            expect(!rect.intersects(layout.save) && !rect.intersects(layout.teleport)
                            && !rect.intersects(layout.cancel),
                    "Editor content must not collide with the fixed footer");
        });

        expect(inside(modal, layout.popup), "Editor popover must stay inside the modal");
        expect(inside(layout.popup, layout.popupSearch), "Search field must stay inside the popover");
        expect(inside(layout.popup, layout.popupRed)
                        && inside(layout.popup, layout.popupGreen)
                        && inside(layout.popup, layout.popupBlue),
                "RGB sliders must stay inside the popover");
        expect(!layout.popupRed.intersects(layout.popupGreen)
                        && !layout.popupGreen.intersects(layout.popupBlue),
                "RGB sliders must not overlap");
        expect(!layout.popupBlue.intersects(layout.popupPrimary)
                        && !layout.popupPrimary.intersects(layout.popupSecondary),
                "RGB sliders and popover actions must not overlap");
        CoordinateManagerScreen.UiRect firstFilteredRow = layout.popupRow(0, true);
        expect(!layout.popupSearch.intersects(firstFilteredRow),
                "Group search and first result row must not overlap");
        expect(layout.popupVisibleRows(true) >= 1 && layout.popupVisibleRows(false) >= 1,
                "Every popover must retain at least one selectable row");
        return page == CoordinateManagerScreen.EditorPage.POSITION ? 29 : 50;
    }

    private static boolean inside(CoordinateManagerScreen.Modal outer, CoordinateManagerScreen.UiRect inner) {
        return inner.left() >= outer.left() && inner.top() >= outer.top()
                && inner.right() <= outer.right() && inner.bottom() <= outer.bottom();
    }

    private static boolean inside(CoordinateManagerScreen.UiRect outer, CoordinateManagerScreen.UiRect inner) {
        return inner.left() >= outer.left() && inner.top() >= outer.top()
                && inner.right() <= outer.right() && inner.bottom() <= outer.bottom();
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static int check(boolean condition, String message) {
        expect(condition, message);
        return 1;
    }
}
