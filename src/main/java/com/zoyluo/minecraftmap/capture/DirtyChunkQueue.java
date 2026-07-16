package com.zoyluo.minecraftmap.capture;

import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Client-thread coalescing queue for layer-specific chunk refresh work. */
public final class DirtyChunkQueue {
    public record Work(int chunkX, int chunkZ, MapLayer layer) {
        public Work {
            Objects.requireNonNull(layer, "layer");
        }
    }

    private record Key(long chunk, MapLayer layer) {
    }

    private final int capacity;
    private final LinkedHashMap<Key, Work> entries = new LinkedHashMap<>();
    private long coalesced;
    private long dropped;
    private boolean reconciliationRequested;

    public DirtyChunkQueue(int capacity) {
        if (capacity < 16 || capacity > 4096) {
            throw new IllegalArgumentException("Dirty queue capacity must be within 16..4096");
        }
        this.capacity = capacity;
    }

    public synchronized boolean offer(int chunkX, int chunkZ, MapLayer layer) {
        Work work = new Work(chunkX, chunkZ, layer);
        Key key = new Key(pack(chunkX, chunkZ), layer);
        if (entries.remove(key) != null) {
            coalesced++;
        } else if (entries.size() >= capacity) {
            dropped++;
            reconciliationRequested = true;
            return false;
        }
        entries.put(key, work);
        return true;
    }

    public synchronized Optional<Work> poll() {
        Iterator<Map.Entry<Key, Work>> iterator = entries.entrySet().iterator();
        if (!iterator.hasNext()) {
            return Optional.empty();
        }
        Work next = iterator.next().getValue();
        iterator.remove();
        return Optional.of(next);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized long coalesced() {
        return coalesced;
    }

    public synchronized long dropped() {
        return dropped;
    }

    public synchronized void clear() {
        entries.clear();
        reconciliationRequested = false;
    }

    public synchronized int remainingCapacity() {
        return capacity - entries.size();
    }

    /** One-shot signal telling the session to rescan its bounded loaded-chunk window. */
    public synchronized boolean consumeReconciliationRequest() {
        boolean requested = reconciliationRequested;
        reconciliationRequested = false;
        return requested;
    }

    private static long pack(int chunkX, int chunkZ) {
        return (long) chunkX & 0xFFFFFFFFL | ((long) chunkZ & 0xFFFFFFFFL) << 32;
    }
}
