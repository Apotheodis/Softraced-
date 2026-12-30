package dev.softraced.core;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BinaryOperator;

/**
 * Lock-free staging handoff between the background packer and the render thread.
 *
 * The producer publishes a prepared value with an atomic reference update. The consumer
 * takes the published value with getAndSet(null). Neither side acquires the engine lock,
 * so a render-thread SSBO upload cannot be skipped just because the worker holds that lock.
 * A newer publication merges into a value the consumer has not taken yet.
 */
public final class SrStagingHandoff<T> {
    private final AtomicReference<T> published = new AtomicReference<>();

    /** Publishes {@code next}. When a previous value is still waiting, {@code merge} combines them. */
    public void publish(T next, BinaryOperator<T> merge) {
        if (next == null) return;
        published.updateAndGet(old -> {
            if (old == null || merge == null) return next;
            T merged = merge.apply(old, next);
            return merged == null ? next : merged;
        });
    }

    public void publish(T next) { publish(next, null); }

    /** Render thread: returns the latest published value, or null. Never blocks. */
    public T take() { return published.getAndSet(null); }

    public T peek() { return published.get(); }

    public void clear() { published.set(null); }

    public boolean hasPending() { return published.get() != null; }

    /**
     * Memory-budget backpressure helper: splits a staged payload list into the prefix that fits {@code budgetBytes}
     * and the deferred remainder. At least one payload is always kept so uploads make forward progress even when a
     * single buffer is larger than the budget. Returns the number of payloads (in order) that fit.
     */
    public static int fittingPrefix(long[] payloadBytes, long budgetBytes) {
        if (payloadBytes == null || payloadBytes.length == 0) return 0;
        if (budgetBytes <= 0L) return payloadBytes.length;
        long used = 0L;
        int kept = 0;
        for (long len : payloadBytes) {
            long size = Math.max(0L, len);
            // Subtraction-based comparison avoids signed overflow when a payload is very large.
            if (kept > 0 && (used >= budgetBytes || size > budgetBytes - used)) break;
            used = size >= budgetBytes - used ? budgetBytes : used + size;
            kept++;
        }
        return kept;
    }

    /** True when {@code stagedBytes} already fills the memory budget, so producers should wait for the consumer. */
    public static boolean budgetReached(long stagedBytes, long budgetBytes) {
        return budgetBytes > 0L && stagedBytes >= budgetBytes;
    }
}
