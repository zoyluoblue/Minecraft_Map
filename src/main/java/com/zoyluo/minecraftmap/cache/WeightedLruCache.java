package com.zoyluo.minecraftmap.cache;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.ToLongFunction;

public final class WeightedLruCache<K, V> {
    private final LinkedHashMap<K, V> values = new LinkedHashMap<>(16, 0.75f, true);
    private final ToLongFunction<V> weight;
    private long maximumWeight;
    private long currentWeight;

    public WeightedLruCache(long maximumWeight, ToLongFunction<V> weight) {
        if (maximumWeight < 0) {
            throw new IllegalArgumentException("maximumWeight cannot be negative");
        }
        this.maximumWeight = maximumWeight;
        this.weight = Objects.requireNonNull(weight, "weight");
    }

    public synchronized Optional<V> get(K key) {
        return Optional.ofNullable(values.get(key));
    }

    public synchronized List<V> put(K key, V value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        V replaced = values.put(key, value);
        if (replaced != null) {
            currentWeight -= normalizedWeight(replaced);
        }
        currentWeight += normalizedWeight(value);
        return evictToLimit();
    }

    public synchronized Optional<V> remove(K key) {
        V removed = values.remove(key);
        if (removed != null) {
            currentWeight -= normalizedWeight(removed);
        }
        return Optional.ofNullable(removed);
    }

    public synchronized List<V> setMaximumWeight(long maximumWeight) {
        if (maximumWeight < 0) {
            throw new IllegalArgumentException("maximumWeight cannot be negative");
        }
        this.maximumWeight = maximumWeight;
        return evictToLimit();
    }

    public synchronized List<V> clear() {
        List<V> removed = new ArrayList<>(values.values());
        values.clear();
        currentWeight = 0;
        return removed;
    }

    public synchronized int size() {
        return values.size();
    }

    public synchronized long currentWeight() {
        return currentWeight;
    }

    public synchronized long maximumWeight() {
        return maximumWeight;
    }

    private List<V> evictToLimit() {
        List<V> evicted = new ArrayList<>();
        var iterator = values.entrySet().iterator();
        while (currentWeight > maximumWeight && iterator.hasNext()) {
            Map.Entry<K, V> entry = iterator.next();
            V removed = entry.getValue();
            currentWeight -= normalizedWeight(removed);
            iterator.remove();
            evicted.add(removed);
        }
        return evicted;
    }

    private long normalizedWeight(V value) {
        return Math.max(0L, weight.applyAsLong(value));
    }
}
