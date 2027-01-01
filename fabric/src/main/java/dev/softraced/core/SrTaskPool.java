package dev.softraced.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded CPU task pool for engine-data serialization while the caller holds the engine lock.
 * It may read detached immutable palette copies, but must never access a live Minecraft world,
 * resource manager, texture, or graphics API.
 */
public final class SrTaskPool implements AutoCloseable {
    private static final SrTaskPool SHARED = new SrTaskPool(defaultWorkerCount(), 128, false);
    private final ThreadPoolExecutor executor;
    private final boolean closeable;
    private final AtomicInteger activeTasks = new AtomicInteger();
    private final AtomicInteger peakConcurrentTasks = new AtomicInteger();
    private final AtomicLong completedTasks = new AtomicLong();
    private final AtomicLong completedBatches = new AtomicLong();
    private static final System.Logger PERF_LOG = System.getLogger("Softraced/cpu-pool");

    public static SrTaskPool shared() { return SHARED; }

    public SrTaskPool(int workers) { this(workers, 32, true); }

    SrTaskPool(int workers, int queueCapacity) { this(workers, queueCapacity, true); }

    private SrTaskPool(int workers, int queueCapacity, boolean closeable) {
        this.closeable = closeable;
        int count = Math.max(1, Math.min(8, workers));
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = task -> {
            Thread thread = new Thread(task, "Softraced-CPU-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        };
        executor = new ThreadPoolExecutor(count, count, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), factory,
                (task, pool) -> {
                    if (pool.isShutdown()) {
                        throw new RejectedExecutionException("Softraced CPU task pool is shut down");
                    }
                    task.run();
                });
        // Keep the bounded worker set warm while Softraced is active. The pool itself
        // is process-scoped, and loader lifecycle gates task submission when no
        // compatible shaderpack is active, so idle workers do not perform work.
    }

    private static int defaultWorkerCount() {
        return automaticWorkerCount();
    }

    /** Automatic CPU preparation worker count: 1..4 depending on available processors (mobile-safe on low-core CPUs). */
    public static int automaticWorkerCount() {
        return automaticWorkerCount(Runtime.getRuntime().availableProcessors());
    }

    /**
     * Automatic sizing used when the configured worker count is automatic (0).
     * Low-core and mobile CPUs keep a single Softraced worker so the render thread and
     * Sodium chunk builders retain headroom. Larger machines scale up to 4.
     */
    public static int automaticWorkerCount(int processors) {
        int cores = Math.max(1, processors);
        if (cores <= 4) return 1;          // phones / low-core: leave cores for chunk builders
        if (cores <= 6) return 2;
        if (cores <= 8) return 3;
        return Math.min(4, cores - 4);     // reserve render + chunk-builder headroom
    }

    /** Applies the configured worker cap (0 = automatic) and mobile safe mode to this pool. */
    public synchronized void applyConfiguredWorkerLimit() {
        int want = dev.softraced.config.SoftracedConfig.active().effectiveWorkerThreads(defaultWorkerCount());
        if (want == executor.getCorePoolSize() && want == executor.getMaximumPoolSize()) return;
        if (want > executor.getMaximumPoolSize()) {
            executor.setMaximumPoolSize(want);
            executor.setCorePoolSize(want);
        } else {
            executor.setCorePoolSize(want);
            executor.setMaximumPoolSize(want);
        }
    }

    /** Reused per calling thread so repeated batches do not allocate wrapper lists every call. */
    private final ThreadLocal<BatchScratch> scratch = ThreadLocal.withInitial(BatchScratch::new);

    private static final class BatchScratch {
        final ArrayList<Callable<Object>> measured = new ArrayList<>();
        final ArrayList<Object> results = new ArrayList<>();
    }

    /** Runs independent CPU tasks and returns results in submission order. */
    @SuppressWarnings("unchecked")
    public <T> List<T> invokeAll(List<? extends Callable<T>> tasks) {
        if (tasks == null || tasks.isEmpty()) return List.of();
        BatchScratch slot = scratch.get();
        List<Callable<T>> measuredTasks = (List<Callable<T>>) (List<?>) slot.measured;
        measuredTasks.clear();
        for (Callable<T> task : tasks) measuredTasks.add(() -> {
            int active = activeTasks.incrementAndGet();
            peakConcurrentTasks.accumulateAndGet(active, Math::max);
            try { return task.call(); }
            finally { activeTasks.decrementAndGet(); completedTasks.incrementAndGet(); }
        });
        final List<Future<T>> futures;
        try {
            futures = executor.invokeAll(measuredTasks);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for Softraced CPU tasks", interrupted);
        }
        List<T> results = (List<T>) (List<?>) slot.results;
        results.clear();
        for (Future<T> future : futures) {
            try {
                results.add(future.get());
            } catch (InterruptedException interrupted) {
                for (Future<T> pending : futures) pending.cancel(true);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while collecting Softraced CPU tasks", interrupted);
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error error) throw error;
                throw new IllegalStateException("Softraced CPU task failed", cause);
            }
        }
        long batches = completedBatches.incrementAndGet();
        dev.softraced.config.SoftracedConfig ext = dev.softraced.config.SoftracedConfig.active();
        if (ext.debugTelemetry && batches % Math.max(10, ext.telemetrySamplingInterval) == 0L) {
            PERF_LOG.log(System.Logger.Level.INFO,
                    "CPU preparation pool: workers={0}, peakConcurrentTasks={1}, completedTasks={2}, queuedTasks={3}",
                    workerCount(), peakConcurrentTaskCount(), completedTaskCount(), queuedTaskCount());
        }
        // Copy out: the scratch list is reused by the next batch on this thread.
        return new ArrayList<>(results);
    }

    public int workerCount() { return executor.getCorePoolSize(); }
    public int queuedTaskCount() { return executor.getQueue().size(); }
    /** Highest number of independent CPU tasks observed executing concurrently. */
    public int peakConcurrentTaskCount() { return peakConcurrentTasks.get(); }
    public int activeTaskCount() { return activeTasks.get(); }
    public long completedTaskCount() { return completedTasks.get(); }

    @Override public void close() {
        if (!closeable) {
            throw new UnsupportedOperationException("The shared Softraced CPU task pool is process-scoped");
        }
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS))
                throw new IllegalStateException("Softraced CPU workers did not stop");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
