package com.zoyluo.minecraftmap.pipeline;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Function;

public final class CoalescingWorkQueue<K, V> {
    public record OfferResult<V>(boolean accepted, Optional<V> evicted) {
        public OfferResult {
            evicted = Objects.requireNonNull(evicted, "evicted");
        }
    }

    private final LinkedHashMap<K, V> entries = new LinkedHashMap<>();
    private final Function<V, K> keyFunction;
    private final int maximumSize;
    private boolean closed;
    private long dropped;

    public CoalescingWorkQueue(int maximumSize, Function<V, K> keyFunction) {
        if (maximumSize <= 0) {
            throw new IllegalArgumentException("maximumSize must be positive");
        }
        this.maximumSize = maximumSize;
        this.keyFunction = Objects.requireNonNull(keyFunction, "keyFunction");
    }

    public synchronized boolean offer(V value) {
        return offerTracked(value).accepted();
    }

    /**
     * Offers a value without blocking. Existing keys are refreshed in place; a new distinct
     * value is rejected when the bounded queue is full so already accepted work is never lost.
     */
    public synchronized OfferResult<V> offerTracked(V value) {
        return offerTracked(value, (existing, incoming) -> true);
    }

    /**
     * Non-blocking offer with the same conflict guard as {@link #putTracked(Object, BiPredicate)}.
     * This is used by asynchronous continuations that may execute on the sole consumer thread:
     * they must never wait for capacity that only that consumer can release.
     */
    public synchronized OfferResult<V> offerTracked(
            V value,
            BiPredicate<V, V> shouldReplace
    ) {
        Objects.requireNonNull(shouldReplace, "shouldReplace");
        if (closed) {
            return new OfferResult<>(false, Optional.empty());
        }
        K key = keyFunction.apply(value);
        V existing = entries.get(key);
        if (existing != null) {
            if (!shouldReplace.test(existing, value)) {
                return new OfferResult<>(false, Optional.empty());
            }
            V replaced = entries.remove(key);
            entries.put(key, value);
            notifyAll();
            return new OfferResult<>(true, Optional.of(replaced));
        }
        if (entries.size() >= maximumSize) {
            dropped++;
            return new OfferResult<>(false, Optional.empty());
        }
        entries.put(key, value);
        notifyAll();
        return new OfferResult<>(true, Optional.empty());
    }

    /**
     * Waits for capacity and then accepts a value. This is intended for background continuations
     * whose work was already accepted before an asynchronous dependency completed.
     */
    public synchronized OfferResult<V> putTracked(V value) throws InterruptedException {
        return putTracked(value, (existing, incoming) -> true);
    }

    /**
     * Background insertion with a conflict guard. The guard prevents an older async continuation
     * from replacing newer same-key work that arrived while its dependency was loading.
     */
    public synchronized OfferResult<V> putTracked(
            V value,
            BiPredicate<V, V> shouldReplace
    ) throws InterruptedException {
        Objects.requireNonNull(shouldReplace, "shouldReplace");
        K key = keyFunction.apply(value);
        while (!closed && !entries.containsKey(key) && entries.size() >= maximumSize) {
            wait();
        }
        if (closed) {
            return new OfferResult<>(false, Optional.empty());
        }
        V existing = entries.get(key);
        if (existing != null && !shouldReplace.test(existing, value)) {
            return new OfferResult<>(false, Optional.empty());
        }
        V replaced = entries.remove(key);
        entries.put(key, value);
        notifyAll();
        return new OfferResult<>(true, Optional.ofNullable(replaced));
    }

    public synchronized Optional<V> take() throws InterruptedException {
        while (entries.isEmpty() && !closed) {
            wait();
        }
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        var iterator = entries.entrySet().iterator();
        Map.Entry<K, V> entry = iterator.next();
        iterator.remove();
        notifyAll();
        return Optional.of(entry.getValue());
    }

    public synchronized void clear() {
        entries.clear();
        notifyAll();
    }

    public synchronized void close() {
        closeAndDiscard();
    }

    public synchronized List<V> closeAndDiscard() {
        closed = true;
        List<V> discarded = List.copyOf(entries.values());
        entries.clear();
        notifyAll();
        return discarded;
    }

    /** Stops new offers while allowing a consumer to drain already accepted work. */
    public synchronized void finish() {
        closed = true;
        notifyAll();
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized long dropped() {
        return dropped;
    }
}
