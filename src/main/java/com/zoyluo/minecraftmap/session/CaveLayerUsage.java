package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.MapConstants;
import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * Per-chunk cave-layer LRU. It stores only layer indices and never owns world or chunk objects.
 */
public final class CaveLayerUsage {
    private final LinkedHashSet<Integer> oldestFirst = new LinkedHashSet<>();

    public OptionalInt touch(MapLayer requested, MapLayer currentView) {
        Objects.requireNonNull(requested, "requested");
        Objects.requireNonNull(currentView, "currentView");
        if (requested.kind() != MapLayer.Kind.CAVE) {
            return OptionalInt.empty();
        }

        int requestedIndex = requested.index();
        if (oldestFirst.remove(requestedIndex)) {
            oldestFirst.add(requestedIndex);
            return OptionalInt.empty();
        }

        OptionalInt evicted = OptionalInt.empty();
        if (oldestFirst.size() >= MapConstants.MAX_CAVE_LAYERS_PER_CHUNK) {
            Integer pinned = currentView.kind() == MapLayer.Kind.CAVE ? currentView.index() : null;
            Integer victim = oldestFirst.stream()
                    .filter(index -> !Objects.equals(index, pinned))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No unpinned cave layer is available for eviction"));
            oldestFirst.remove(victim);
            evicted = OptionalInt.of(victim);
        }
        oldestFirst.add(requestedIndex);
        return evicted;
    }

    public boolean contains(int layerIndex) {
        return oldestFirst.contains(layerIndex);
    }

    public int size() {
        return oldestFirst.size();
    }

    public List<Integer> oldestFirst() {
        return List.copyOf(new ArrayList<>(oldestFirst));
    }
}
