package dev.softraced.core;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Routes Photonics-style hook notifications (Minecraft section dirtying and world lifecycle,
 * Embeddium/Rubidium section rebuilds, Oculus pipeline lifecycle) into a bounded, lock-free
 * queue that {@link SrEngine} drains on the client tick.
 *
 * Hook callbacks may run on the render thread, the client packet thread, or Embeddium builder
 * threads, so they never touch engine state or take the engine lock: they only enqueue packed
 * section coordinates. The periodic column sweep stays intact as the fallback, so a dropped or
 * coalesced notification only delays a rescan until the next sweep.
 */
public final class SrHookRouter {
    public enum Source {
        MINECRAFT_SECTION,
        MINECRAFT_BLOCK,
        MINECRAFT_CHUNK_LOAD,
        MINECRAFT_CHUNK_DROP,
        MINECRAFT_WORLD,
        EMBEDDIUM_REBUILD,
        OCULUS_PIPELINE_CREATED,
        OCULUS_PIPELINE_DESTROYED,
        OCULUS_LEVEL_BEGIN
    }

    /** Maximum queued section notifications; overflow falls back to a full priority refresh. */
    public static final int MAX_QUEUED = 8192;

    private static final ConcurrentLinkedQueue<Long> DIRTY_SECTIONS = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger QUEUED = new AtomicInteger();
    private static final AtomicBoolean OVERFLOW = new AtomicBoolean();
    private static final AtomicBoolean WORLD_RESET = new AtomicBoolean();
    private static final AtomicBoolean PIPELINE_RELOAD = new AtomicBoolean();
    private static final AtomicLongArray COUNTS = new AtomicLongArray(Source.values().length);
    private static final AtomicLong DRAINED = new AtomicLong();

    private SrHookRouter() {}

    /** Records a dirty 16x16x16 section. Allocation-free apart from the queue node. */
    public static void sectionDirty(Source source, int sectionX, int sectionY, int sectionZ) {
        COUNTS.incrementAndGet(source.ordinal());
        if (QUEUED.get() >= MAX_QUEUED) {
            OVERFLOW.set(true);
            return;
        }
        DIRTY_SECTIONS.add(pack(sectionX, sectionY, sectionZ));
        QUEUED.incrementAndGet();
    }

    /** Records a dirty block position (converted to its section). */
    public static void blockDirty(Source source, int blockX, int blockY, int blockZ) {
        sectionDirty(source, blockX >> 4, blockY >> 4, blockZ >> 4);
    }

    /** Records every section of a chunk column as dirty (chunk load or unload). */
    public static void chunkColumnDirty(Source source, int chunkX, int chunkZ) {
        COUNTS.incrementAndGet(source.ordinal());
        // Vertical range is clipped by the engine to its current window, so enqueue a generous vanilla-sized span.
        for (int sy = -8; sy < 24; sy++) {
            if (QUEUED.get() >= MAX_QUEUED) { OVERFLOW.set(true); return; }
            DIRTY_SECTIONS.add(pack(chunkX, sy, chunkZ));
            QUEUED.incrementAndGet();
        }
    }

    /** Minecraft world lifecycle: level swapped or cleared in LevelRenderer.setLevel. */
    public static void worldChanged(Source source) {
        COUNTS.incrementAndGet(source.ordinal());
        WORLD_RESET.set(true);
    }

    /** Oculus pipeline created or destroyed (shaderpack switch / reload). */
    public static void pipelineLifecycle(Source source) {
        COUNTS.incrementAndGet(source.ordinal());
        PIPELINE_RELOAD.set(true);
    }

    /** Oculus world-rendering phase start. Counted only; uploads stay on the existing terrain hook. */
    public static void levelRenderBegin(Source source) {
        COUNTS.incrementAndGet(source.ordinal());
    }

    public static Long pollSection() {
        Long v = DIRTY_SECTIONS.poll();
        if (v != null) { QUEUED.decrementAndGet(); DRAINED.incrementAndGet(); }
        return v;
    }

    public static boolean consumeOverflow() { return OVERFLOW.getAndSet(false); }
    public static boolean consumeWorldReset() { return WORLD_RESET.getAndSet(false); }
    public static boolean consumePipelineReload() { return PIPELINE_RELOAD.getAndSet(false); }
    public static boolean pipelineReloadPending() { return PIPELINE_RELOAD.get(); }

    public static long count(Source source) { return COUNTS.get(source.ordinal()); }
    public static long drainedSections() { return DRAINED.get(); }
    public static int queuedSections() { return QUEUED.get(); }

    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (z & 0x3FFFFF) << 20) | (y & 0xFFFFF);
    }

    public static int unpackX(long k) { int v = (int) (k >> 42); return (v << 10) >> 10; }
    public static int unpackZ(long k) { int v = (int) ((k >> 20) & 0x3FFFFF); return (v << 10) >> 10; }
    public static int unpackY(long k) { int v = (int) (k & 0xFFFFF); return (v << 12) >> 12; }

    /** Test helper: clears all queued state and counters. */
    public static void resetForTest() {
        DIRTY_SECTIONS.clear();
        QUEUED.set(0);
        OVERFLOW.set(false);
        WORLD_RESET.set(false);
        PIPELINE_RELOAD.set(false);
        DRAINED.set(0);
        for (int i = 0; i < COUNTS.length(); i++) COUNTS.set(i, 0);
    }
}
