package com.zoyluo.minecraftmap.waypoint;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

public final class WaypointService {
    public static final String GENERAL_GROUP = "general";
    public static final Set<String> FIXED_GROUPS = Set.of(
            GENERAL_GROUP,
            "base",
            "resources",
            "danger"
    );

    public enum SortOrder {
        NAME_ASC,
        CREATED_NEWEST,
        GROUP_ASC,
        DIMENSION_ASC,
        DISTANCE
    }

    public record DistanceOrigin(String dimensionId, double x, double y, double z) {
        public DistanceOrigin {
            dimensionId = WaypointValidation.requireDimensionId(dimensionId);
            x = WaypointValidation.requireCoordinate(x, "x");
            y = WaypointValidation.requireCoordinate(y, "y");
            z = WaypointValidation.requireCoordinate(z, "z");
        }
    }

    private final LinkedHashMap<UUID, Waypoint> waypoints = new LinkedHashMap<>();
    private final LinkedHashMap<String, WaypointGroup> customGroups = new LinkedHashMap<>();
    private DeathPoint latestDeath;
    private UndoSnapshot undoSnapshot;

    public WaypointService() {
        this(WaypointData.empty());
    }

    public WaypointService(WaypointData initialData) {
        Objects.requireNonNull(initialData, "initialData");
        for (Waypoint waypoint : initialData.waypoints()) {
            waypoints.put(waypoint.id(), waypoint);
        }
        for (WaypointGroup group : initialData.customGroups()) {
            customGroups.put(group.id(), group);
        }
        latestDeath = initialData.latestDeath().orElse(null);
    }

    public synchronized WaypointData snapshot() {
        return new WaypointData(
                List.copyOf(waypoints.values()),
                Optional.ofNullable(latestDeath),
                List.copyOf(customGroups.values())
        );
    }

    /**
     * Creates an independent mutation authority while preserving the panel-scoped undo memento.
     * Immutable waypoint values may be shared; all mutable maps and subsequent undo ownership are
     * isolated, so a failed optimistic mutation can restore the original service object exactly.
     */
    public synchronized WaypointService copyPreservingUndo() {
        WaypointService copy = new WaypointService(snapshot());
        copy.undoSnapshot = undoSnapshot;
        return copy;
    }

    public synchronized void put(Waypoint waypoint) {
        Objects.requireNonNull(waypoint, "waypoint");
        if (waypoint.equals(waypoints.get(waypoint.id()))) {
            return;
        }
        if (!waypoints.containsKey(waypoint.id()) && waypoints.size() >= WaypointValidation.MAX_WAYPOINTS) {
            throw new IllegalStateException("Waypoint count exceeds the supported limit");
        }
        clearUndo();
        waypoints.put(waypoint.id(), waypoint);
    }

    /**
     * Resolves a fixed ID, existing custom ID/display name, or legacy group before committing the
     * waypoint and any newly required custom-group metadata as one in-memory transaction.
     */
    public synchronized Waypoint putResolvingGroup(Waypoint waypoint) {
        Objects.requireNonNull(waypoint, "waypoint");
        Waypoint previous = waypoints.get(waypoint.id());
        if (previous == null && waypoints.size() >= WaypointValidation.MAX_WAYPOINTS) {
            throw new IllegalStateException("Waypoint count exceeds the supported limit");
        }

        String requested = waypoint.group().strip();
        String resolvedGroup = requested.isEmpty() ? GENERAL_GROUP : null;
        WaypointGroup pendingGroup = null;
        if (resolvedGroup == null) {
            resolvedGroup = FIXED_GROUPS.stream()
                    .filter(group -> group.equalsIgnoreCase(requested))
                    .findFirst()
                    .orElse(null);
        }
        if (resolvedGroup == null) {
            resolvedGroup = customGroups.values().stream()
                    .filter(group -> group.id().equals(requested)
                            || group.displayName().equalsIgnoreCase(requested))
                    .map(WaypointGroup::id)
                    .findFirst()
                    .orElse(null);
        }
        if (resolvedGroup == null && waypoints.values().stream()
                .anyMatch(existing -> existing.group().equals(requested))) {
            resolvedGroup = requested;
        }
        if (resolvedGroup == null) {
            if (customGroups.size() >= WaypointData.MAX_CUSTOM_GROUPS) {
                throw new IllegalStateException("Custom group count exceeds the supported limit");
            }
            for (int attempt = 0; attempt < 8 && pendingGroup == null; attempt++) {
                WaypointGroup candidate = WaypointGroup.create(requested);
                if (!customGroups.containsKey(candidate.id())) {
                    pendingGroup = candidate;
                    resolvedGroup = candidate.id();
                }
            }
            if (pendingGroup == null) {
                throw new IllegalStateException("Could not generate a unique custom group ID");
            }
        }

        Waypoint resolved = waypoint.withGroup(resolvedGroup);
        if (resolved.equals(previous)) {
            return resolved;
        }
        clearUndo();
        if (pendingGroup != null) {
            customGroups.put(pendingGroup.id(), pendingGroup);
        }
        waypoints.put(resolved.id(), resolved);
        return resolved;
    }

    public synchronized List<WaypointGroup> customGroups() {
        return List.copyOf(customGroups.values());
    }

    public synchronized WaypointGroup createGroup(String displayName) {
        String validatedDisplayName = WaypointValidation.requireGroupDisplayName(displayName);
        if (customGroups.size() >= WaypointData.MAX_CUSTOM_GROUPS) {
            throw new IllegalStateException("Custom group count exceeds the supported limit");
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            WaypointGroup group = WaypointGroup.create(validatedDisplayName);
            if (!customGroups.containsKey(group.id())) {
                clearUndo();
                customGroups.put(group.id(), group);
                return group;
            }
        }
        throw new IllegalStateException("Could not generate a unique custom group ID");
    }

    public synchronized WaypointGroup renameGroup(String groupId, String displayName) {
        String validatedId = WaypointValidation.requireCustomGroupId(groupId);
        String validatedDisplayName = WaypointValidation.requireGroupDisplayName(displayName);
        WaypointGroup current = customGroups.get(validatedId);
        if (current == null) {
            throw new IllegalArgumentException("Custom group does not exist");
        }
        WaypointGroup updated = current.withDisplayName(validatedDisplayName);
        if (!updated.equals(current)) {
            clearUndo();
            customGroups.put(validatedId, updated);
        }
        return updated;
    }

    public synchronized Optional<Waypoint> remove(UUID waypointId) {
        Objects.requireNonNull(waypointId, "waypointId");
        if (!waypoints.containsKey(waypointId)) {
            return Optional.empty();
        }
        clearUndo();
        return Optional.ofNullable(waypoints.remove(waypointId));
    }

    public synchronized List<Waypoint> query(
            String searchText,
            String dimensionFilter,
            String groupFilter,
            Boolean visibleFilter,
            SortOrder sortOrder
    ) {
        return query(
                searchText,
                dimensionFilter,
                groupFilter,
                visibleFilter,
                sortOrder,
                null
        );
    }

    /**
     * Query overload for location-aware distance ordering. Waypoints in the origin dimension
     * sort by full three-dimensional Euclidean distance; other dimensions sort after them.
     */
    public synchronized List<Waypoint> query(
            String searchText,
            String dimensionFilter,
            String groupFilter,
            Boolean visibleFilter,
            SortOrder sortOrder,
            DistanceOrigin distanceOrigin
    ) {
        String search = normalize(WaypointValidation.requireQueryText(
                searchText == null ? "" : searchText,
                "searchText",
                WaypointValidation.MAX_NAME_LENGTH
        ));
        String dimension = dimensionFilter == null
                ? null
                : WaypointValidation.requireDimensionId(dimensionFilter);
        String group = groupFilter == null
                ? null
                : WaypointValidation.requireQueryText(
                        groupFilter,
                        "groupFilter",
                        WaypointValidation.MAX_GROUP_LENGTH
                );
        Comparator<Waypoint> comparator = comparator(
                Objects.requireNonNull(sortOrder, "sortOrder"),
                distanceOrigin
        );

        return waypoints.values().stream()
                .filter(waypoint -> search.isEmpty() || searchableText(waypoint).contains(search))
                .filter(waypoint -> dimension == null || waypoint.dimensionId().equals(dimension))
                .filter(waypoint -> group == null || waypoint.group().equals(group))
                .filter(waypoint -> visibleFilter == null || waypoint.visible() == visibleFilter)
                .sorted(comparator)
                .toList();
    }

    public synchronized void setLatestDeath(DeathPoint deathPoint) {
        DeathPoint newDeath = Objects.requireNonNull(deathPoint, "deathPoint");
        if (newDeath.equals(latestDeath)) {
            return;
        }
        clearUndo();
        latestDeath = newDeath;
    }

    public synchronized Optional<DeathPoint> latestDeath() {
        return Optional.ofNullable(latestDeath);
    }

    public synchronized Optional<DeathPoint> clearLatestDeath() {
        DeathPoint removed = latestDeath;
        if (removed == null) {
            return Optional.empty();
        }
        clearUndo();
        latestDeath = null;
        return Optional.of(removed);
    }

    public synchronized Waypoint convertLatestDeath(
            String name,
            int colorRgb,
            String iconId,
            String group
    ) {
        if (latestDeath == null) {
            throw new IllegalStateException("There is no death point to convert");
        }
        if (waypoints.size() >= WaypointValidation.MAX_WAYPOINTS) {
            throw new IllegalStateException("Waypoint count exceeds the supported limit");
        }
        Waypoint waypoint = new Waypoint(
                uniqueWaypointId(),
                name,
                colorRgb,
                iconId,
                group,
                latestDeath.dimensionId(),
                latestDeath.x(),
                latestDeath.y(),
                latestDeath.z(),
                true,
                latestDeath.diedAtEpochMillis()
        );
        clearUndo();
        waypoints.put(waypoint.id(), waypoint);
        latestDeath = null;
        return waypoint;
    }

    public synchronized int batchHide(Set<UUID> waypointIds) {
        return batchSetVisible(waypointIds, false);
    }

    public synchronized int batchSetVisible(Set<UUID> waypointIds, boolean visible) {
        return batchTransform(waypointIds, waypoint -> waypoint.withVisible(visible));
    }

    public synchronized int batchSetGroup(Set<UUID> waypointIds, String group) {
        String validatedGroup = WaypointValidation.requireGroup(group);
        return batchTransform(waypointIds, waypoint -> waypoint.withGroup(validatedGroup));
    }

    public synchronized int batchSetColor(Set<UUID> waypointIds, int colorRgb) {
        int validatedColor = WaypointValidation.requireColor(colorRgb);
        return batchTransform(waypointIds, waypoint -> waypoint.withColor(validatedColor));
    }

    public synchronized int batchSetFavorite(Set<UUID> waypointIds, boolean favorite) {
        return batchTransform(waypointIds, waypoint -> waypoint.withFavorite(favorite));
    }

    public synchronized int batchToggleFavorite(Set<UUID> waypointIds) {
        return batchTransform(waypointIds, waypoint -> waypoint.withFavorite(!waypoint.favorite()));
    }

    /** Deletes custom metadata and atomically migrates every member to the general group. */
    public synchronized int deleteGroup(String group) {
        String validatedGroup = WaypointValidation.requireGroup(group);
        if (FIXED_GROUPS.contains(validatedGroup)) {
            return 0;
        }
        Map<UUID, Waypoint> replacements = new LinkedHashMap<>();
        for (Waypoint waypoint : waypoints.values()) {
            if (waypoint.group().equals(validatedGroup)) {
                replacements.put(waypoint.id(), waypoint.withGroup(GENERAL_GROUP));
            }
        }
        boolean removeMetadata = customGroups.containsKey(validatedGroup);
        if (replacements.isEmpty() && !removeMetadata) {
            return 0;
        }
        undoSnapshot = undoSnapshot();
        replacements.forEach(waypoints::put);
        customGroups.remove(validatedGroup);
        return replacements.isEmpty() ? 1 : replacements.size();
    }

    public synchronized int batchDelete(Set<UUID> waypointIds) {
        return batchDelete(waypointIds, false);
    }

    public synchronized int batchDelete(Set<UUID> waypointIds, boolean includeLatestDeath) {
        Set<UUID> validatedIds = validateExistingBatch(waypointIds);
        List<UUID> existing = List.copyOf(validatedIds);
        boolean deleteDeath = includeLatestDeath && latestDeath != null;
        if (existing.isEmpty() && !deleteDeath) {
            return 0;
        }
        undoSnapshot = undoSnapshot();
        existing.forEach(waypoints::remove);
        if (deleteDeath) {
            latestDeath = null;
        }
        return existing.size() + (deleteDeath ? 1 : 0);
    }

    public synchronized boolean undoLastBatch() {
        if (undoSnapshot == null) {
            return false;
        }
        waypoints.clear();
        for (Waypoint waypoint : undoSnapshot.waypoints()) {
            waypoints.put(waypoint.id(), waypoint);
        }
        customGroups.clear();
        for (WaypointGroup group : undoSnapshot.customGroups()) {
            customGroups.put(group.id(), group);
        }
        latestDeath = undoSnapshot.latestDeath();
        undoSnapshot = null;
        return true;
    }

    public synchronized boolean hasUndo() {
        return undoSnapshot != null;
    }

    public synchronized void closePanel() {
        clearUndo();
    }

    private void clearUndo() {
        undoSnapshot = null;
    }

    private UndoSnapshot undoSnapshot() {
        return new UndoSnapshot(
                List.copyOf(waypoints.values()),
                List.copyOf(customGroups.values()),
                latestDeath
        );
    }

    private int batchTransform(Set<UUID> waypointIds, UnaryOperator<Waypoint> transform) {
        Set<UUID> validatedIds = validateExistingBatch(waypointIds);
        Objects.requireNonNull(transform, "transform");
        Map<UUID, Waypoint> replacements = new LinkedHashMap<>();
        for (Waypoint waypoint : waypoints.values()) {
            if (!validatedIds.contains(waypoint.id())) {
                continue;
            }
            Waypoint replacement = Objects.requireNonNull(transform.apply(waypoint), "replacement");
            if (!waypoint.id().equals(replacement.id())) {
                throw new IllegalArgumentException("Batch transforms cannot change waypoint IDs");
            }
            if (!waypoint.equals(replacement)) {
                replacements.put(waypoint.id(), replacement);
            }
        }
        if (replacements.isEmpty()) {
            return 0;
        }
        undoSnapshot = undoSnapshot();
        replacements.forEach(waypoints::put);
        return replacements.size();
    }

    private static Set<UUID> validateBatch(Collection<UUID> waypointIds) {
        Objects.requireNonNull(waypointIds, "waypointIds");
        if (waypointIds.size() > WaypointValidation.MAX_WAYPOINTS
                || waypointIds.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Batch waypoint selection is invalid");
        }
        return Set.copyOf(waypointIds);
    }

    private Set<UUID> validateExistingBatch(Collection<UUID> waypointIds) {
        Set<UUID> validatedIds = validateBatch(waypointIds);
        if (validatedIds.stream().anyMatch(id -> !waypoints.containsKey(id))) {
            throw new IllegalArgumentException("Batch waypoint selection contains stale IDs");
        }
        return validatedIds;
    }

    private UUID uniqueWaypointId() {
        for (int attempt = 0; attempt < 8; attempt++) {
            UUID candidate = UUID.randomUUID();
            if (!waypoints.containsKey(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique waypoint ID");
    }

    private static Comparator<Waypoint> comparator(
            SortOrder sortOrder,
            DistanceOrigin distanceOrigin
    ) {
        Comparator<Waypoint> tieBreaker = Comparator.comparing(waypoint -> waypoint.id().toString());
        Comparator<Waypoint> requestedOrder = switch (sortOrder) {
            case NAME_ASC -> Comparator.comparing(
                    (Waypoint waypoint) -> normalize(waypoint.name())
            ).thenComparing(tieBreaker);
            case CREATED_NEWEST -> Comparator.comparingLong(Waypoint::createdAtEpochMillis)
                    .reversed()
                    .thenComparing(tieBreaker);
            case GROUP_ASC -> Comparator.comparing(
                    (Waypoint waypoint) -> normalize(waypoint.group())
            ).thenComparing(waypoint -> normalize(waypoint.name())).thenComparing(tieBreaker);
            case DIMENSION_ASC -> Comparator.comparing(Waypoint::dimensionId)
                    .thenComparing(waypoint -> normalize(waypoint.name()))
                    .thenComparing(tieBreaker);
            case DISTANCE -> {
                if (distanceOrigin == null) {
                    throw new IllegalArgumentException(
                            "distanceOrigin is required for DISTANCE sorting"
                    );
                }
                yield distanceComparator(distanceOrigin, tieBreaker);
            }
        };
        if (sortOrder == SortOrder.DISTANCE) {
            return requestedOrder;
        }
        return favoriteFirst().thenComparing(requestedOrder);
    }

    private static Comparator<Waypoint> distanceComparator(
            DistanceOrigin origin,
            Comparator<Waypoint> tieBreaker
    ) {
        return Comparator
                .comparing((Waypoint waypoint) -> !waypoint.dimensionId().equals(origin.dimensionId()))
                .thenComparing(favoriteFirst())
                .thenComparingDouble(waypoint -> waypoint.dimensionId().equals(origin.dimensionId())
                        ? distanceSquared(waypoint, origin)
                        : Double.POSITIVE_INFINITY)
                .thenComparing(Waypoint::dimensionId)
                .thenComparing(waypoint -> normalize(waypoint.name()))
                .thenComparing(tieBreaker);
    }

    private static Comparator<Waypoint> favoriteFirst() {
        return Comparator.comparing(Waypoint::favorite).reversed();
    }

    private static double distanceSquared(Waypoint waypoint, DistanceOrigin origin) {
        double deltaX = waypoint.x() - origin.x();
        double deltaY = waypoint.y() - origin.y();
        double deltaZ = waypoint.z() - origin.z();
        return deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ;
    }

    private static String searchableText(Waypoint waypoint) {
        return normalize(String.join(
                "\n",
                waypoint.name(),
                waypoint.group(),
                waypoint.iconId(),
                waypoint.dimensionId()
        ));
    }

    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private record UndoSnapshot(
            List<Waypoint> waypoints,
            List<WaypointGroup> customGroups,
            DeathPoint latestDeath
    ) {
    }
}
