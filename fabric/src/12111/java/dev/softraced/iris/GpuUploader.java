package dev.softraced.iris;

import dev.softraced.core.*;
import dev.softraced.client.SoftracedClient;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;

public final class GpuUploader {
    private static final QueueTiming QUEUE_TIMING = new QueueTiming();
    private static final PipelineTiming PIPELINE_TIMING = new PipelineTiming();

    /** CPU latency from oldest snapshot capture in a completed batch to render-thread upload submission. */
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
            if (telemetryLogs()) SoftracedClient.LOG.info("Snapshot capture-to-render-upload latency over {} uploads: p50={} ms, p95={} ms, p99={} ms, avg={} ms", sorted.length, sorted[pct(sorted.length, 50)] / 1_000_000L, sorted[pct(sorted.length, 95)] / 1_000_000L, sorted[pct(sorted.length, 99)] / 1_000_000L, sum / sorted.length / 1_000_000L);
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
            if (telemetryLogs()) SoftracedClient.LOG.info("Worker publish-to-render upload queue delay over {} uploads: p50={} us, p95={} us, p99={} us, avg={} us", sorted.length, sorted[pct(sorted.length, 50)] / 1000L, sorted[pct(sorted.length, 95)] / 1000L, sorted[pct(sorted.length, 99)] / 1000L, sum / sorted.length / 1000L);
            size = 0;
        }
    }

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

        synchronized void record(long nanos, long bytes, int buffers, org.slf4j.Logger logger) {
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


    private Object lastHolder;
    private final SrStagingHandoff<Packed> pending = new SrStagingHandoff<>();
    private volatile boolean ready, disabled, everUploaded;
    private volatile int epoch;
    private int seenEpoch = -1, ticksSinceFull = 1000, frame;
    private final long[] uploadedVersions = new long[6]; // faces, shapes, brick index, occupancy, block IDs, palette
    private boolean sentFull;
    private int originX, originY, originZ;

    public boolean isLive() { return everUploaded && !disabled; }
    public void invalidate() { inactiveScenePublished = false;  pending.clear(); everUploaded = false; ready = false; disabled = false; lastHolder = null; epoch++; }

    public boolean syncHolder() {
        Object holder = IrisBridge.holder();
        if (holder == null) { lastHolder = null; ready = false; everUploaded = false; return false; }
        if (holder != lastHolder) {
            lastHolder = holder;
            disabled = false;
            everUploaded = false;
            pending.clear();
            epoch++;
            ready = sizesMatch(holder);
            if (ready) SoftracedClient.LOG.info("Softraced shaderpack integration detected.");
        }
        return ready && !disabled;
    }

    public void tick(SrEngine engine) {
        if (!syncHolder()) return;
        uploadPending();
    }

    public Packed prepare(SrEngine engine) {
        if (!ready || disabled) return null;
        final int packingEpoch = epoch;
        long startedNanos = System.nanoTime();
        long packedBytes = 0L;
        int packedBuffers = 0;
        VoxelGrid grid = engine.grid;
        BlockPalette palette = engine.palette;
        SceneState scene = engine.scene;
        if (seenEpoch != epoch) { seenEpoch = epoch; java.util.Arrays.fill(uploadedVersions, -1L); ticksSinceFull = 1000; sentFull = false; }
        ticksSinceFull++;
        Packed packed = null;
        boolean dirty = palette.faceVersion() != uploadedVersions[0]
                || grid.shapes.version() != uploadedVersions[1]
                || grid.brickIndexVersion() != uploadedVersions[2]
                || grid.occupancyVersion() != uploadedVersions[3]
                || grid.blockIdVersion() != uploadedVersions[4]
                || palette.paletteVersion() != uploadedVersions[5];
        if (dirty && ticksSinceFull >= dev.softraced.config.SoftracedConfig.active().effectiveUploadMinTicks(engine.config.uploadMinTicks(SrLayout.wide()))) {
            packed = new Packed();
            
                for (GpuPacker.PreparedBuffer prepared : GpuPacker.packDirtyBuffers(grid, palette, uploadedVersions)) {
                    if (prepared.fullData() != null) packed.data[prepared.bufferIndex()] = prepared.fullData();
                    if (prepared.update() != null) packed.updates.add(prepared.update());
                    uploadedVersions[prepared.versionIndex()] = prepared.version();
                }
                originX = grid.originX(); originY = grid.originY(); originZ = grid.originZ();
            ticksSinceFull = 0; sentFull = true;
        }
        if (sentFull) {
            originX = grid.originX(); originY = grid.originY(); originZ = grid.originZ();
            if (packed == null) packed = new Packed();
            scene.originX = originX; scene.originY = originY; scene.originZ = originZ; scene.frame = frame++;
            packed.data[SrLayout.BUF_SCENE] = GpuPacker.scene(scene);
        }
        if (packed != null) for (ByteBuffer buffer : packed.data) if (buffer != null) {
            packedBuffers++;
            packedBytes += buffer.remaining();
        }
        if (packed != null) for (GpuPacker.BufferUpdate update : packed.updates) {
            packedBuffers++;
            packedBytes += update.data().remaining();
        }
        PACK_TIMING.record(System.nanoTime() - startedNanos, packedBytes, packedBuffers, SoftracedClient.LOG);
        if (packed != null) {

            packed.epoch = packingEpoch;

            packed.snapshotStartedNanos = engine.consumeProcessedSnapshotBatchStartedNanos();

        }
        return packed;
    }

    public void publish(Packed packed) {
        if (packed == null || packed.epoch != epoch) return;
        pending.publish(packed, (old, incoming) -> {
            if (packed.epoch != epoch) return old;
            if (old == null || old.epoch != packed.epoch) { packed.publishedNanos = System.nanoTime(); return packed; }
            packed.publishedNanos = old.publishedNanos == 0L ? System.nanoTime() : old.publishedNanos;
            if (old.snapshotStartedNanos != 0L) packed.snapshotStartedNanos = packed.snapshotStartedNanos == 0L ? old.snapshotStartedNanos : Math.min(packed.snapshotStartedNanos, old.snapshotStartedNanos);
            for (int i = 0; i < packed.data.length; i++)
                if (packed.data[i] == null) packed.data[i] = old.data[i];
            java.util.List<GpuPacker.BufferUpdate> merged = new java.util.ArrayList<>();
            for (GpuPacker.BufferUpdate update : old.updates)
                if (packed.data[update.bufferIndex()] == null) merged.add(update);
            merged.addAll(packed.updates);
            packed.updates.clear();
            packed.updates.addAll(merged);
            return packed;
        });
    }

    public void uploadPending() {
        if (!dev.softraced.config.SoftracedConfig.active().enabled && !masterToggleBypass) return;
        Packed packed = pending.take();
        if (packed != null && packed.epoch == epoch && ready && !disabled) upload(packed);
    }

    private void upload(Packed packed) {
        if (packed == null) return;
        if (packed.snapshotStartedNanos != 0L) PIPELINE_TIMING.record(System.nanoTime() - packed.snapshotStartedNanos);
        if (packed.publishedNanos != 0L) QUEUE_TIMING.record(System.nanoTime() - packed.publishedNanos);
        long startedNanos = System.nanoTime();
        long bytes = 0L;
        int buffers = 0;
        boolean firstUpload = !everUploaded;
        Packed deferred = applyUploadBudget(packed);
        try {
            for (int i = 0; i < packed.data.length; i++) {
                if (packed.data[i] != null) {
                    bytes += packed.data[i].remaining();
                    buffers++;
                    IrisBridge.write(lastHolder, i, packed.data[i]);
                }
                for (GpuPacker.BufferUpdate update : packed.updates) if (update.bufferIndex() == i) {
                    bytes += update.data().remaining();
                    buffers++;
                    IrisBridge.writeRange(lastHolder, i, update.offset(), update.data());
                }
            }
            if (buffers > 0) {
                everUploaded = true;
                if (firstUpload) SoftracedClient.LOG.info("Softraced SSBO upload submitted ({} buffers, {} bytes)", buffers, bytes);
                else if (dev.softraced.config.SoftracedConfig.active().logSsboUploads) SoftracedClient.LOG.info("Softraced SSBO upload submitted ({} buffers, {} bytes)", buffers, bytes);
            }
        } catch (Throwable t) {
            if (!disabled) SoftracedClient.LOG.error("Softraced upload failed", t); disabled = true;
        } finally {
            UPLOAD_TIMING.record(System.nanoTime() - startedNanos, bytes, buffers, SoftracedClient.LOG);
            requeue(deferred);
        }
    }

    private boolean sizesMatch(Object holder) {
        ShaderIntegrationContract.Assessment contract = ShaderIntegrationContract.parse(
                PackFiles.read("shaders/softraced_integration.json").orElse(null));
        if (!contract.compatible()) { SoftracedClient.LOG.warn("Softraced shader contract rejected: {}", contract.reason()); return false; }
        if (contract.legacy()) {
            if (!dev.softraced.config.SoftracedConfig.active().acceptsLegacyShaderpack()) {
                SoftracedClient.LOG.info("Shader pack has no shaders/softraced_integration.json and legacy auto-detection is disabled (autoDetectShaderpack/irisBridgeStrictMode) - Softraced idle.");
                return false;
            }
            SoftracedClient.LOG.info("Legacy shader pack: optional capabilities are unknown; using legacy ABI gates.");
        }
        contract.missingOptionalCapabilities().forEach((name, fallback) -> SoftracedClient.LOG.info(
                "Shader pack does not declare optional capability '{}'; fallback: {}", name, fallback));
        int[] indices = {SrLayout.BUF_FACES, SrLayout.BUF_SHAPES, SrLayout.BUF_BRICK_INDEX,
            SrLayout.BUF_OCCUPANCY, SrLayout.BUF_BLOCK_IDS, SrLayout.BUF_SCENE, SrLayout.BUF_PALETTE};
        long[] wanted = {SrLayout.SIZE_FACES, SrLayout.SIZE_SHAPES, SrLayout.SIZE_BRICK_INDEX,
            SrLayout.SIZE_OCCUPANCY, SrLayout.SIZE_BLOCK_IDS, SrLayout.SIZE_SCENE, SrLayout.SIZE_PALETTE};
        for (int i = 0; i < indices.length; i++) {
            long got = IrisBridge.sizeOf(holder, indices[i]);
            if (got < 0) return false;
            if (got != wanted[i]) return false;
        }
        return true;
    }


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
