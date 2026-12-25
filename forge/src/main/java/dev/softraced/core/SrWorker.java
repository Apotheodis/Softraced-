package dev.softraced.core;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Low-priority coordinator for CPU-only engine preparation jobs. The shared lock serializes
 * background preparation with client-thread engine mutations. Jobs may inspect engine-owned
 * data while holding this lock, but must never access Minecraft world objects, resource
 * managers, textures, or graphics APIs.
 */
public final class SrWorker {
    private final ReentrantLock lock = new ReentrantLock();
    private final Semaphore wake = new Semaphore(0);
    private volatile Thread thread;
    private volatile boolean running;
    private volatile Runnable job;
    private volatile Throwable lastFailure;
    private String lastReported;                                    // worker thread: avoids logging one failure every period
    private static final System.Logger LOG = System.getLogger("Softraced/worker");
    private final long periodMs;

    public SrWorker(long periodMs) { this.periodMs = periodMs; }

    public boolean tryLock() { return lock.tryLock(); }
    public void lock() { lock.lock(); }
    public void unlock() { lock.unlock(); }

    public boolean isRunning() { return running && thread != null && thread.isAlive(); }

    /** True while a stopped worker is still finishing an uninterruptible job. */
    public boolean isStopping() {
        Thread current = thread;
        return !running && current != null && current.isAlive();
    }

    /** Most recent unchecked failure reported by the coordinator, or null. */
    public Throwable lastFailure() { return lastFailure; }

    public void clearFailure() { lastFailure = null; lastReported = null; }

    /**
     * Runs the job now instead of at the next period. Call right after releasing the lock, so the job
     * runs between client ticks rather than colliding with one. Signals do not accumulate.
     */
    public void signal() { if (wake.availablePermits() == 0) wake.release(); }

    /** Starts the thread if needed and sets the job to run (every period). */
    public synchronized void start(Runnable job) {
        Thread current = thread;
        if (current != null && current.isAlive()) {
            // Update a running worker's job, but never resurrect or duplicate a worker
            // that stop() has asked to exit and that is still unwinding its current job.
            if (running) this.job = job;
            return;
        }
        this.job = job;
        running = true;
        Thread t = new Thread(this::loop, "Softraced-worker");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        thread = t;
        t.start();
    }

    /** Stops the thread; a still-running job retains ownership until it really exits. */
    public void stop() { stop(2000L); }

    /** Package-private timeout overload keeps shutdown-race regression tests fast. */
    void stop(long timeoutMs) {
        Thread current;
        synchronized (this) {
            running = false;
            current = thread;
        }
        if (current == null || current == Thread.currentThread()) return;
        current.interrupt();
        try {
            current.join(Math.max(1L, timeoutMs));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        if (!current.isAlive()) {
            synchronized (this) {
                if (thread == current) thread = null;
            }
        }
    }

    private void loop() {
        Thread self = Thread.currentThread();
        try {
            while (running) {
                Runnable currentJob = job;
                if (currentJob != null) {
                    lock.lock();
                    try {
                        if (running) currentJob.run();
                    } catch (Throwable failure) {
                        lastFailure = failure;
                        String summary = failure.toString();
                        if (!summary.equals(lastReported)) {
                            lastReported = summary;
                            LOG.log(System.Logger.Level.WARNING, "Softraced background job failed; repeats of this error are not logged", failure);
                        }
                        if (failure instanceof Error error) throw error;
                    } finally {
                        lock.unlock();
                    }
                }
                try {
                    wake.tryAcquire(Math.max(5L, periodMs), TimeUnit.MILLISECONDS);
                    wake.drainPermits();
                } catch (InterruptedException interrupted) {
                    if (!running) return;
                }
            }
        } finally {
            synchronized (this) {
                if (thread == self) {
                    thread = null;
                    running = false;
                }
            }
        }
    }
}
