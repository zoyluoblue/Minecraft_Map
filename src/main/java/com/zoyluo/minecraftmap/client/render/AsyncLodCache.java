package com.zoyluo.minecraftmap.client.render;

import com.zoyluo.minecraftmap.lod.LodGenerator;
import com.zoyluo.minecraftmap.lod.LodLevel;
import com.zoyluo.minecraftmap.map.MapTileKey;
import com.zoyluo.minecraftmap.map.MapTileSnapshot;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded, non-blocking LOD cache owned by one map canvas.
 *
 * <p>Workers only receive immutable tile snapshots and never touch Minecraft,
 * providers, textures, or render-thread-owned objects.</p>
 */
final class AsyncLodCache implements AutoCloseable {
    static final int DEFAULT_MAXIMUM_ENTRIES = 32;
    static final int DEFAULT_MAXIMUM_QUEUED_TASKS = 2;

    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();

    private final int maximumEntries;
    private final LodGenerator generator = new LodGenerator();
    private final ConcurrentHashMap<LodCacheKey, LodLevel> cache = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<LodCacheKey> evictionOrder = new ConcurrentLinkedQueue<>();
    private final Set<LodCacheKey> inFlight = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean();

    AsyncLodCache() {
        this(DEFAULT_MAXIMUM_ENTRIES, DEFAULT_MAXIMUM_QUEUED_TASKS);
    }

    AsyncLodCache(int maximumEntries, int maximumQueuedTasks) {
        if (maximumEntries <= 0 || maximumEntries > 512) {
            throw new IllegalArgumentException("maximumEntries must be within 1..512");
        }
        if (maximumQueuedTasks <= 0 || maximumQueuedTasks > 512) {
            throw new IllegalArgumentException("maximumQueuedTasks must be within 1..512");
        }
        this.maximumEntries = maximumEntries;
        ThreadFactory threadFactory = task -> {
            Thread thread = new Thread(task, "minecraft-map-lod-" + THREAD_SEQUENCE.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
            return thread;
        };
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maximumQueuedTasks),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /** Returns a ready level or schedules it without waiting. */
    Optional<LodLevel> getOrSchedule(MapTileSnapshot snapshot, int scale) {
        Objects.requireNonNull(snapshot, "snapshot");
        LodCacheKey key = new LodCacheKey(snapshot.key(), snapshot.revision(), scale);
        if (closed.get()) {
            return Optional.empty();
        }

        LodLevel ready = cache.get(key);
        if (ready != null) {
            return Optional.of(ready);
        }
        if (!inFlight.add(key)) {
            return Optional.empty();
        }
        if (closed.get()) {
            inFlight.remove(key);
            return Optional.empty();
        }

        try {
            executor.execute(() -> generate(key, snapshot));
        } catch (RejectedExecutionException exception) {
            inFlight.remove(key);
        }
        return Optional.empty();
    }

    int cacheSize() {
        return cache.size();
    }

    int queuedTaskCount() {
        return executor.getQueue().size();
    }

    int inFlightCount() {
        return inFlight.size();
    }

    boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        executor.shutdownNow();
        executor.getQueue().clear();
        inFlight.clear();
        cache.clear();
        evictionOrder.clear();
    }

    private void generate(LodCacheKey key, MapTileSnapshot snapshot) {
        try {
            if (!closed.get()) {
                store(key, generator.generate(snapshot, key.scale()));
            }
        } catch (RuntimeException ignored) {
            // The render path safely keeps using the base snapshot and may retry later.
        } finally {
            inFlight.remove(key);
        }
    }

    private void store(LodCacheKey key, LodLevel level) {
        if (closed.get()) {
            return;
        }
        while (cache.size() >= maximumEntries) {
            LodCacheKey oldest = evictionOrder.poll();
            if (oldest == null) {
                cache.clear();
                break;
            }
            cache.remove(oldest);
        }
        if (closed.get()) {
            return;
        }
        cache.put(key, level);
        evictionOrder.offer(key);
        if (closed.get()) {
            cache.remove(key, level);
            evictionOrder.remove(key);
        }
    }

    record LodCacheKey(MapTileKey tileKey, long revision, int scale) {
        LodCacheKey {
            Objects.requireNonNull(tileKey, "tileKey");
            if (revision < 0L) {
                throw new IllegalArgumentException("revision cannot be negative");
            }
            if (scale != 2 && scale != 4 && scale != 8) {
                throw new IllegalArgumentException("scale must be 2, 4, or 8");
            }
        }
    }
}
