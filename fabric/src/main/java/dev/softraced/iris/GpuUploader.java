package dev.softraced.iris;

import dev.softraced.core.*;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Arrays;

/**
 * Keeps the pack's SSBOs in sync with the CPU voxel grid.
 * Single-thread mode: {@link #tick} does everything on the render thread.
 * Multi-thread mode: the worker calls {@link #prepare} (CPU packing only, engine lock held) and the render thread calls
 * {@link #syncHolder} + {@link #uploadPending} (the only parts that touch OpenGL).
 */
public final class GpuUploader {
    private static final QueueTiming QUEUE_TIMING = new QueueTiming();
    private static final PipelineTiming PIPELINE_TIMING = new PipelineTiming();

    /** End-to-end CPU latency from the oldest captured snapshot in a completed batch to render-thread upload submission. */
    private static final class PipelineTiming {
        private static final int WINDOW = 600;
        private final long[] samples = new long[WINDOW];
        private int size;
        synchronized void record(long nanos) {
            samples[size++] = Math.max(0L, nanos);
            if (size < telemetryWindow()) return;
            long[] sorted = java.util.Arrays.copyOf(samples, size);
            java.util.Arrays.sort(sorted);
            long sum = 0L;
            for (long sample : sorted) sum += sample;
            if (telemetryLogs()) LOG.info("Snapshot capture-to-render-upload latency over {} uploads: p50={} ms, p95={} ms, p99={} ms, avg={} ms", sorted.length, sorted[pct(sorted.length, 50)] / 1_000_000L, sorted[pct(sorted.length, 95)] / 1_000_000L, sorted[pct(sorted.length, 99)] / 1_000_000L, sum / sorted.length / 1_000_000L);
            size = 0;
        }
    }


    /** Measures publication-to-upload queue delay, not GPU execution time. */
    private static final class QueueTiming {
        private static final int WINDOW = 600;
        private final long[] samples = new long[WINDOW];
        private int size;
        synchronized void record(long nanos) {
            samples[size++] = Math.max(0L, nanos);
            if (size < telemetryWindow()) return;
            long[] sorted = java.util.Arrays.copyOf(samples, size);
            java.util.Arrays.sort(sorted);
            long sum = 0L;
            for (long sample : sorted) sum += sample;
            if (telemetryLogs()) LOG.info("Worker publish-to-render upload queue delay over {} uploads: p50={} us, p95={} us, p99={} us, avg={} us", sorted.length, sorted[pct(sorted.length, 50)] / 1000L, sorted[pct(sorted.length, 95)] / 1000L, sorted[pct(sorted.length, 99)] / 1000L, sum / sorted.length / 1000L);
            size = 0;
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger("Softraced/upload");

    /** Packed buffers by SSBO index; null entries are unchanged. */
    public static final class Packed { final ByteBuffer[] data = new ByteBuffer[9];
        final java.util.List<GpuPacker.BufferUpdate> updates = new java.util.ArrayList<>();
        int epoch; long publishedNanos; long snapshotStartedNanos; }

    private static final TimingWindow PACK_TIMING = new TimingWindow("CPU buffer packing");
    private static final TimingWindow UPLOAD_TIMING = new TimingWindow("GPU buffer upload submission");

    /** Fixed-size rolling sample window; reports CPU-side durations only, never GPU execution time. */
    private static final class TimingWindow {
        private static final int WINDOW = 600;
        private final String label;
        private final long[] samples = new long[WINDOW];
        private int size;
        private long totalBytes;
        private long totalBuffers;

        TimingWindow(String label) { this.label = label; }

        synchronized void record(long nanos, long bytes, int buffers, Logger logger) {
            samples[size++] = Math.max(0L, nanos);
            totalBytes += bytes;
            totalBuffers += buffers;
            if (size < telemetryWindow()) return;
            long[] sorted = java.util.Arrays.copyOf(samples, size);
            java.util.Arrays.sort(sorted);
            if (telemetryLogs()) logger.info("{} over {} samples: p50={} us, p95={} us, p99={} us, avg={} us, avgBytes={}, avgBuffers={}",
                    label, sorted.length, sorted[pct(sorted.length, 50)] / 1000L, sorted[pct(sorted.length, 95)] / 1000L, sorted[pct(sorted.length, 99)] / 1000L,
                    (java.util.Arrays.stream(sorted).sum() / sorted.length) / 1000L,
                    totalBytes / sorted.length, totalBuffers / sorted.length);
            size = 0;
            totalBytes = 0L;
            totalBuffers = 0L;
        }
    }


    private ShaderStorageBufferHolder lastHolder;
    private final SrStagingHandoff<Packed> pending = new SrStagingHandoff<>();
    private volatile boolean ready, disabled, everUploaded;
    private volatile int epoch;
    // worker-side state (guarded by the engine lock)
    private int seenEpoch = -1, ticksSinceFull = 1000, frame;
    private final long[] uploadedVersions = new long[6]; // faces, shapes, brick index, occupancy, block IDs, palette
    private boolean sentFull;
    private int originX, originY, originZ;

    public boolean isLive() { return everUploaded && !disabled; }
    /** Forces a full re-upload (call with the engine lock held or from the render thread in single-thread mode). */
    public void invalidate() { inactiveScenePublished = false;  pending.clear(); everUploaded = false; ready = false; disabled = false; lastHolder = null; epoch++; }

    /** Render thread: follows pipeline changes. Returns true when the pack's buffers are usable. */
    public boolean syncHolder() {
        ShaderStorageBufferHolder h;
        try { h = IrisBridge.holder(); } catch (Throwable t) { disableOnce("Iris API unavailable: " + t); return false; }
        if (h == null) { lastHolder = null; ready = false; everUploaded = false; return false; }
        if (h != lastHolder) {
            lastHolder = h; disabled = false; everUploaded = false; pending.clear(); epoch++;
            ready = sizesMatch(h);
            if (!ready) disabled = true;
        }
        return ready && !disabled;
    }

    /** Single-thread mode entry (render thread). */
    public void tick(SrEngine engine) {
        if (!syncHolder()) return;
        uploadPending();
    }

    /** CPU only: builds the buffers that changed. May run on the worker thread (engine lock held). */
    public Packed prepare(SrEngine engine) {
        if (!ready || disabled) return null;
        final int packingEpoch = epoch;
        long startedNanos = System.nanoTime();
        long packedBytes = 0L;
        int packedBuffers = 0;
        try {
            VoxelGrid grid = engine.grid; BlockPalette palette = engine.palette; SceneState scene = engine.scene;
            if (seenEpoch != epoch) { seenEpoch = epoch; java.util.Arrays.fill(uploadedVersions, -1L); ticksSinceFull = 1000; sentFull = false; }
            ticksSinceFull++;
            Packed p = null;
            boolean dirty = palette.faceVersion() != uploadedVersions[0]
                    || grid.shapes.version() != uploadedVersions[1]
                    || grid.brickIndexVersion() != uploadedVersions[2]
                    || grid.occupancyVersion() != uploadedVersions[3]
                    || grid.blockIdVersion() != uploadedVersions[4]
                    || palette.paletteVersion() != uploadedVersions[5];
            if (dirty && ticksSinceFull >= dev.softraced.config.SoftracedConfig.active().effectiveUploadMinTicks(engine.config.uploadMinTicks(SrLayout.wide()))) {
                p = new Packed();
                
                for (GpuPacker.PreparedBuffer prepared : GpuPacker.packDirtyBuffers(grid, palette, uploadedVersions)) {
                    if (prepared.fullData() != null) p.data[prepared.bufferIndex()] = prepared.fullData();
                    if (prepared.update() != null) p.updates.add(prepared.update());
                    uploadedVersions[prepared.versionIndex()] = prepared.version();
                }
                originX = grid.originX(); originY = grid.originY(); originZ = grid.originZ();
                ticksSinceFull = 0; sentFull = true;
            }
            if (sentFull) {
                originX = grid.originX(); originY = grid.originY(); originZ = grid.originZ();
                if (p == null) p = new Packed();
                scene.originX = originX; scene.originY = originY; scene.originZ = originZ; scene.frame = frame++;
                p.data[SrLayout.BUF_SCENE] = GpuPacker.scene(scene);
            }
            if (p != null) for (ByteBuffer buffer : p.data) if (buffer != null) {
                packedBuffers++;
                packedBytes += buffer.remaining();
            }
            if (p != null) for (GpuPacker.BufferUpdate update : p.updates) {
                packedBuffers++;
                packedBytes += update.data().remaining();
            }
            if (p != null) {
                p.epoch = packingEpoch;
                p.snapshotStartedNanos = engine.consumeProcessedSnapshotBatchStartedNanos();
            }
            return p;
        } catch (Throwable t) {
            disableOnce("packing failed: " + t);
            return null;
        } finally {
            PACK_TIMING.record(System.nanoTime() - startedNanos, packedBytes, packedBuffers, LOG);
        }
    }

    /** Worker thread: hands a packed set to the render thread (merging with one it has not picked up yet). */
    public void publish(Packed p) {
        if (p == null || p.epoch != epoch) return;
        pending.publish(p, (old, incoming) -> {
            if (p.epoch != epoch) return old;
            if (old == null || old.epoch != p.epoch) { p.publishedNanos = System.nanoTime(); return p; }
            p.publishedNanos = old.publishedNanos == 0L ? System.nanoTime() : old.publishedNanos;
            if (old.snapshotStartedNanos != 0L) p.snapshotStartedNanos = p.snapshotStartedNanos == 0L ? old.snapshotStartedNanos : Math.min(p.snapshotStartedNanos, old.snapshotStartedNanos);
            for (int i = 0; i < p.data.length; i++)
                if (p.data[i] == null) p.data[i] = old.data[i];
            java.util.List<GpuPacker.BufferUpdate> merged = new java.util.ArrayList<>();
            for (GpuPacker.BufferUpdate update : old.updates)
                if (p.data[update.bufferIndex()] == null) merged.add(update);
            merged.addAll(p.updates);
            p.updates.clear();
            p.updates.addAll(merged);
            return p;
        });
    }

    /** Render thread: uploads whatever the worker published, deferring if a RenderPass is currently open. */
    public void uploadPending() {
        if (disabled || !ready || pending.peek() == null) return;
        dev.softraced.config.SoftracedConfig ext = dev.softraced.config.SoftracedConfig.active();
        if (!ext.enabled && !masterToggleBypass) return;
        if (ext.deferSsboOutsideRenderPass && !IrisBridge.canWriteNow()) return;
        if (!ext.deferSsboOutsideRenderPass && !com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) return;
        Packed p = pending.take();
        if (p != null && p.epoch == epoch && ready && !disabled) upload(p);
    }

    private void upload(Packed p) {
        if (p.snapshotStartedNanos != 0L) PIPELINE_TIMING.record(System.nanoTime() - p.snapshotStartedNanos);
        if (p.publishedNanos != 0L) QUEUE_TIMING.record(System.nanoTime() - p.publishedNanos);
        long startedNanos = System.nanoTime();
        long bytes = 0L;
        int buffers = 0;
        boolean firstUpload = !everUploaded;
        Packed deferred = applyUploadBudget(p);
        try {
            for (int i = 0; i < p.data.length; i++) {
                if (p.data[i] != null) {
                    bytes += p.data[i].remaining();
                    buffers++;
                    IrisBridge.write(lastHolder, i, p.data[i]);
                }
                for (GpuPacker.BufferUpdate update : p.updates) if (update.bufferIndex() == i) {
                    bytes += update.data().remaining();
                    buffers++;
                    IrisBridge.writeRange(lastHolder, i, update.offset(), update.data());
                }
            }
            if (buffers > 0) {
                everUploaded = true;
                if (firstUpload) LOG.info("Softraced SSBO upload submitted ({} buffers, {} bytes)", buffers, bytes);
                else if (dev.softraced.config.SoftracedConfig.active().logSsboUploads) LOG.info("Softraced SSBO upload submitted ({} buffers, {} bytes)", buffers, bytes);
            }
        } catch (Throwable t) {
            disableOnce("upload failed: " + t);
        } finally {
            UPLOAD_TIMING.record(System.nanoTime() - startedNanos, bytes, buffers, LOG);
            requeue(deferred);
        }
    }

    private boolean sizesMatch(ShaderStorageBufferHolder h) {
        ShaderIntegrationContract.Assessment contract = ShaderIntegrationContract.parse(
                PackFiles.read("shaders/softraced_integration.json").orElse(null));
        if (!contract.compatible()) { LOG.warn("Softraced shader contract rejected: {}", contract.reason()); return false; }
        if (contract.legacy()) {
            if (!dev.softraced.config.SoftracedConfig.active().acceptsLegacyShaderpack()) {
                LOG.info("Shader pack has no shaders/softraced_integration.json and legacy auto-detection is disabled (autoDetectShaderpack/irisBridgeStrictMode) - Softraced idle.");
                return false;
            }
            LOG.info("Legacy shader pack: optional capabilities are unknown; using legacy ABI gates.");
        }
        contract.missingOptionalCapabilities().forEach((name, fallback) -> LOG.info(
                "Shader pack does not declare optional capability '{}'; fallback: {}", name, fallback));
        int[] idx = {SrLayout.BUF_FACES, SrLayout.BUF_SHAPES, SrLayout.BUF_BRICK_INDEX, SrLayout.BUF_OCCUPANCY, SrLayout.BUF_BLOCK_IDS, SrLayout.BUF_SCENE, SrLayout.BUF_PALETTE};
        long[] want = {SrLayout.SIZE_FACES, SrLayout.SIZE_SHAPES, SrLayout.SIZE_BRICK_INDEX, SrLayout.SIZE_OCCUPANCY, SrLayout.SIZE_BLOCK_IDS, SrLayout.SIZE_SCENE, SrLayout.SIZE_PALETTE};
        for (int i = 0; i < idx.length; i++) {
            long got = IrisBridge.sizeOf(h, idx[i]);
            if (got < 0) { LOG.info("Active shader pack does not declare SSBO {} - Softraced idle (pack is not Softraced-enabled).", idx[i]); return false; }
            if (got != want[i]) { LOG.warn("SSBO {} is {} bytes in the pack, Softraced needs {} - pack/mod version mismatch (check that the pack option \"Wide Voxel Window\" matches wideWindow in config/softraced.json), Softraced idle.", idx[i], got, want[i]); return false; }
        }
        LOG.info("Softraced shaderpack integration detected.");
        return true;
    }

    private void disableOnce(String why) { if (!disabled) LOG.error("Softraced disabled: {}", why); disabled = true; }


    /** Applies the configured per-upload byte budget, returning the deferred remainder (or null). */
    private Packed applyUploadBudget(Packed p) {
        // ssboUploadBudgetKiB and the memoryBudgetMb staging cap; the tighter of the two wins.
        long budget = dev.softraced.config.SoftracedConfig.active().effectiveUploadBudgetBytes();
        if (budget == Long.MAX_VALUE || !everUploaded) return null;
        long used = 0L;
        int kept = 0;
        Packed rest = null;
        for (int i = 0; i < p.data.length; i++) {
            if (p.data[i] == null) continue;
            long len = p.data[i].remaining();
            if (kept > 0 && used + len > budget) {
                if (rest == null) rest = new Packed();
                rest.data[i] = p.data[i];
                p.data[i] = null;
            } else { used += len; kept++; }
        }
        java.util.Iterator<GpuPacker.BufferUpdate> it = p.updates.iterator();
        while (it.hasNext()) {
            GpuPacker.BufferUpdate u = it.next();
            long len = u.data().remaining();
            if (kept > 0 && used + len > budget) {
                if (rest == null) rest = new Packed();
                rest.updates.add(u);
                it.remove();
            } else { used += len; kept++; }
        }
        if (rest != null) { rest.epoch = p.epoch; rest.publishedNanos = p.publishedNanos; }
        return rest;
    }

    private void requeue(Packed rest) {
        if (rest == null) return;
        pending.publish(rest, (old, incoming) -> {
            if (old == null || old.epoch != rest.epoch) return rest;
            for (int i = 0; i < rest.data.length; i++) if (rest.data[i] != null && old.data[i] == null) old.data[i] = rest.data[i];
            for (GpuPacker.BufferUpdate u : rest.updates) if (old.data[u.bufferIndex()] == null) old.updates.add(u);
            return old;
        });
    }


    private boolean inactiveScenePublished;

    /**
     * Master toggle off: uploads only the scene SSBO with scene.enabled = false so the shader stops tracing.
     * Published once per disable transition (and again after the holder changes).
     */
    public void clearInactiveScenePublished() { inactiveScenePublished = false; }

    public void publishInactiveScene(SrEngine engine) {
        if (disabled || !ready || lastHolder == null) return;
        if (inactiveScenePublished) return;
        Packed p = new Packed();
        p.data[SrLayout.BUF_SCENE] = GpuPacker.scene(engine.scene);
        p.epoch = epoch;
        pending.publish(p);
        uploadPendingIgnoringMasterToggle();
        if (pending.peek() == null) inactiveScenePublished = true;
    }

    private void uploadPendingIgnoringMasterToggle() {
        boolean saved = masterToggleBypass;
        masterToggleBypass = true;
        try { uploadPending(); } finally { masterToggleBypass = saved; }
    }

    private boolean masterToggleBypass;

    private static int telemetryWindow() {
        return Math.max(10, Math.min(600, dev.softraced.config.SoftracedConfig.active().telemetrySamplingInterval));
    }

    private static int pct(int n, int p) { return Math.max(0, Math.min(n - 1, n * p / 100)); }

    private static boolean telemetryLogs() { return dev.softraced.config.SoftracedConfig.active().debugTelemetry; }
}
