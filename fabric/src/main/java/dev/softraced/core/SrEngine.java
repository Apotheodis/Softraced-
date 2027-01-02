package dev.softraced.core;

import java.io.Reader;
import java.io.StringReader;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Platform-independent brain of Softraced: world scanning into the voxel grid, block classification (opaque / translucent /
 * 3D-shaped), palette, light collection with per-chunk limit, stable light slots, handheld lights, custom .vox block models, .vox export.
 * Platform glue (Forge 1.20.1, Fabric 26.x) only supplies a WorldView + PlayerView and uploads the buffers.
 */
public final class SrEngine {
    public VoxelGrid grid = new VoxelGrid(SrLayout.WINDOW_X, SrLayout.WINDOW_Y, SrLayout.WINDOW_Z);
    public final BlockPalette palette = new BlockPalette();
    public final MaterialTable materials = new MaterialTable();
    public final SceneState scene = new SceneState();
    private final MovingWorldTracker movingWorlds = new MovingWorldTracker();
    private final Map<String, List<SceneState.LightRec>> movingWorldLocalLights = new HashMap<>();
    private final Map<Long, SceneState.LightRec> movingWorldLights = new LinkedHashMap<>();
    private boolean movingWorldLightsDirty;
    public SrConfig config = new SrConfig();

    private LightDefinitions lightDefs;
    private final Map<Object, Info> cache = new IdentityHashMap<>();
    // Used only by the legacy synchronous fallback; palette-backed worker views carry precomputed descriptions.
    private final IdentityHashMap<Object, BlockData> snapshotDescriptions = new IdentityHashMap<>();
    private final IdentityHashMap<BlockData, Info> snapshotInfoCache = new IdentityHashMap<>();
    private final IdentityHashMap<BlockData, GeometryInput> preparedGeometryCache = new IdentityHashMap<>();
    private long geometryPreparationTaskCount;
    private long parallelSnapshotScanTaskCount;
    private final ArrayDeque<ColumnSnapshot> pendingSnapshots = new ArrayDeque<>();
    private final ArrayDeque<PendingCapture> pendingCaptures = new ArrayDeque<>();
    // Timestamp of the oldest snapshot in the current pending batch and last completed batch.
    private long pendingSnapshotBatchStartedNanos;
    private long processedSnapshotBatchStartedNanos;
    private long snapshotGeneration;
    private volatile boolean asyncSnapshotProcessing;
    private static final int MAX_PENDING_SNAPSHOTS = 16;
    private record PendingCapture(WorldView world, int blockX, int blockZ, int originY, int top, long generation, boolean includeHalo) {}
    private final Map<String, Integer> paletteIds = new HashMap<>();
    private long paletteOverflowCount;
    private int lastLightCandidates, lastLightsSelected, lastLightPerChunkDropped, lastLightGlobalDropped, lastInvalidLights, lastLightRangeCulled;
    private final Map<String, VoxModel> models = new HashMap<>();
    private final Map<Long, SceneState.LightRec> worldLights = new HashMap<>();
    private int scanCursor, tickCounter;
    // Height range {minY, maxY} of the world lights an 8x8 column may hold (a superset). Columns that are not
    // listed hold none, so scans only look for stale lights inside this range.
    private final Map<Long, int[]> litColumns = new HashMap<>();
    private int columns() { return (SrLayout.WINDOW_X / 8) * (SrLayout.WINDOW_Z / 8); }

    public record CapacityDiagnostics(
            int lightCandidates, int lightsSelected, int lightPerChunkDropped, int lightGlobalDropped,
            int invalidLightCandidates, int lightRangeCulled, int lightSlotsUsed, int lightSlotCapacity,
            long paletteOverflow, int paletteEntries, int paletteCapacity,
            long shapeOverflow, int shapesUsed, int shapeCapacity,
            long droppedBricks, int bricksUsed, int brickCapacity) {}

    public CapacityDiagnostics capacityDiagnostics() {
        return new CapacityDiagnostics(lastLightCandidates, lastLightsSelected, lastLightPerChunkDropped,
                lastLightGlobalDropped, lastInvalidLights, lastLightRangeCulled,
                scene.activeLights(), scene.slots.length, paletteOverflowCount, Math.min(paletteIds.size(), SrLayout.MAX_PALETTE - 1),
                SrLayout.MAX_PALETTE - 1, grid.shapes.droppedRegistrations(),
                Math.max(0, grid.shapes.count() - 1), ShapeTable.MAX_SHAPES - 1,
                grid.droppedBricks(), grid.usedBricks(), SrLayout.MAX_SLOTS);
    }

    /** overflow = shape id placed into the block ABOVE when this block's outline is taller than 1 (fences, walls). */
    private record GeometryInput(int[] mask, int[] overflowMask) {}
    private static final GeometryInput EMPTY_GEOMETRY = new GeometryInput(null, null);
    private record Info(int id, int kind, SceneState.LightRec lightTemplate, int overflow, int[] spills) {
        Info(int id, int kind, SceneState.LightRec l) { this(id, kind, l, 0, null); }
        Info(int id, int kind, SceneState.LightRec l, int overflow) { this(id, kind, l, overflow, null); }
    }
    private static final class ParallelScanResult {
        final VoxelGrid.ParallelMutation mutation = new VoxelGrid.ParallelMutation();
        final List<Long> removeLights = new ArrayList<>();
        final List<SceneState.LightRec> addLights = new ArrayList<>();
        long columnKey, elapsedNanos, scannedBlocks;
        int lightMin = Integer.MAX_VALUE, lightMax = Integer.MIN_VALUE;
        RuntimeException failure;
    }
    /** Multi-block models: spills = {dx, dy, dz, shapeId, ...} for the cells of the model beyond the placed block (offsets 0..1 towards +X/+Y/+Z). */
    private int bigModels;

    // Rolling scan telemetry is deliberately allocation-free on the hot path.
    private static final System.Logger PERF_LOG = System.getLogger("Softraced/perf");
    private static final System.Logger LOG = System.getLogger("Softraced/engine");
    private static final AtomicBoolean PALETTE_COPY_LOGGED = new AtomicBoolean();
    private static final AtomicBoolean WORKER_CAPTURE_LOGGED = new AtomicBoolean();
    private static final int SCAN_METRIC_WINDOW = 600; // capacity; active window = SoftracedConfig.telemetrySamplingInterval
    private int scanMetricWindow() { return Math.max(10, Math.min(SCAN_METRIC_WINDOW, dev.softraced.config.SoftracedConfig.active().telemetrySamplingInterval)); }
    private final long[] scanLoopSamples = new long[SCAN_METRIC_WINDOW];
    private final long[] scanColumnSamples = new long[SCAN_METRIC_WINDOW];
    private final int[] scanColumnCounts = new int[SCAN_METRIC_WINDOW];
    private final int[] scanVisitedCounts = new int[SCAN_METRIC_WINDOW];
    private final long[] scanBlockCounts = new long[SCAN_METRIC_WINDOW];
    private final int[] scanCacheMissCounts = new int[SCAN_METRIC_WINDOW];
    private final long[] snapshotCaptureSamples = new long[SCAN_METRIC_WINDOW];
    private final long[] snapshotProcessingSamples = new long[SCAN_METRIC_WINDOW];
    private final int[] snapshotProcessedCounts = new int[SCAN_METRIC_WINDOW];
    private final int[] snapshotQueueHighWaterSamples = new int[SCAN_METRIC_WINDOW];
    private final AtomicLong snapshotCaptureNanosThisTick = new AtomicLong();
    private final AtomicLong snapshotProcessingNanosThisTick = new AtomicLong();
    private final AtomicInteger snapshotProcessedThisTick = new AtomicInteger();
    private final AtomicInteger snapshotQueueHighWater = new AtomicInteger();
    private int scanMetricSize;
    private long scanColumnNanosThisTick, scanBlocksThisTick;
    private int scanCacheMissesThisTick;

    private void recordScanMetrics(long loopNanos, int columnsScanned, int columnsVisited) {
        int i = scanMetricSize++;
        scanLoopSamples[i] = Math.max(0L, loopNanos);
        scanColumnSamples[i] = Math.max(0L, scanColumnNanosThisTick);
        scanColumnCounts[i] = columnsScanned;
        scanVisitedCounts[i] = columnsVisited;
        scanBlockCounts[i] = scanBlocksThisTick;
        scanCacheMissCounts[i] = scanCacheMissesThisTick;
        snapshotCaptureSamples[i] = snapshotCaptureNanosThisTick.getAndSet(0L);
        snapshotProcessingSamples[i] = snapshotProcessingNanosThisTick.getAndSet(0L);
        snapshotProcessedCounts[i] = snapshotProcessedThisTick.getAndSet(0);
        snapshotQueueHighWater.accumulateAndGet(pendingSnapshots.size() + pendingCaptures.size(), Math::max);
        snapshotQueueHighWaterSamples[i] = snapshotQueueHighWater.getAndSet(0);
        scanColumnNanosThisTick = 0L;
        scanBlocksThisTick = 0L;
        scanCacheMissesThisTick = 0;
        final int window = scanMetricWindow();
        if (scanMetricSize < window) return;
        if (!dev.softraced.config.SoftracedConfig.active().debugTelemetry) { scanMetricSize = 0; return; }
        final int p50 = Math.min(window - 1, window * 50 / 100), p95 = Math.min(window - 1, window * 95 / 100), p99 = Math.min(window - 1, window * 99 / 100);
        long[] loop = java.util.Arrays.copyOf(scanLoopSamples, window);
        long[] column = java.util.Arrays.copyOf(scanColumnSamples, window);
        long[] blocks = java.util.Arrays.copyOf(scanBlockCounts, window);
        int[] columns = java.util.Arrays.copyOf(scanColumnCounts, window);
        int[] visited = java.util.Arrays.copyOf(scanVisitedCounts, window);
        int[] misses = java.util.Arrays.copyOf(scanCacheMissCounts, window);
        long[] capture = java.util.Arrays.copyOf(snapshotCaptureSamples, window);
        long[] processing = java.util.Arrays.copyOf(snapshotProcessingSamples, window);
        int[] processed = java.util.Arrays.copyOf(snapshotProcessedCounts, window);
        int[] queueHighWater = java.util.Arrays.copyOf(snapshotQueueHighWaterSamples, window);
        Arrays.sort(loop);
        Arrays.sort(column);
        Arrays.sort(blocks);
        Arrays.sort(columns);
        Arrays.sort(visited);
        Arrays.sort(misses);
        Arrays.sort(capture);
        Arrays.sort(processing);
        Arrays.sort(processed);
        Arrays.sort(queueHighWater);
        long loopAvg = 0L, columnAvg = 0L, blockAvg = 0L;
        long columnsAvg = 0L, visitedAvg = 0L, missesAvg = 0L;
        long captureAvg = 0L, processingAvg = 0L, processedAvg = 0L;
        for (int n = 0; n < window; n++) {
            loopAvg += loop[n]; columnAvg += column[n]; blockAvg += blocks[n];
            columnsAvg += columns[n]; visitedAvg += visited[n]; missesAvg += misses[n];
            captureAvg += capture[n]; processingAvg += processing[n]; processedAvg += processed[n];
        }
        PERF_LOG.log(System.Logger.Level.INFO,
                "World scan over {0} ticks: loop p50/p95/p99={1}/{2}/{3} us avg={4} us; column-work p50/p95/p99={5}/{6}/{7} us avg={8} us; avgScannedColumns={9}, avgVisitedColumns={10}, avgBlocks={11}, avgClassifyCacheMisses={12}, pendingSnapshots={13}, cpuQueueDepth={14}; capacity lights={15}/{16} candidates={17} dropped(chunk/global/invalid/range)={18}/{19}/{20}/{21}; palette={22}/{23} overflow={24}; shapes={25}/{26} overflow={27}; bricks={28}/{29} dropped={30}; main-thread palette-copy/capture-work/tick p50/p95/p99={31}/{32}/{33} us avg={34} us; worker snapshot-build/geometry/commit-work/tick p50/p95/p99={35}/{36}/{37} us avg={38} us; avgProcessedSnapshots={39}, queueHighWaterMax={40}",
                window,
                loop[p50] / 1000L, loop[p95] / 1000L, loop[p99] / 1000L, loopAvg / window / 1000L,
                column[p50] / 1000L, column[p95] / 1000L, column[p99] / 1000L, columnAvg / window / 1000L,
                columnsAvg / window, visitedAvg / window, blockAvg / window, missesAvg / window,
                pendingSnapshots.size() + pendingCaptures.size(), SrTaskPool.shared().queuedTaskCount(),
                scene.activeLights(), scene.slots.length, lastLightCandidates,
                lastLightPerChunkDropped, lastLightGlobalDropped, lastInvalidLights, lastLightRangeCulled,
                Math.min(paletteIds.size(), SrLayout.MAX_PALETTE - 1), SrLayout.MAX_PALETTE - 1, paletteOverflowCount,
                Math.max(0, grid.shapes.count() - 1), ShapeTable.MAX_SHAPES - 1, grid.shapes.droppedRegistrations(),
                grid.usedBricks(), SrLayout.MAX_SLOTS, grid.droppedBricks(),
                capture[p50] / 1000L, capture[p95] / 1000L, capture[p99] / 1000L, captureAvg / window / 1000L,
                processing[p50] / 1000L, processing[p95] / 1000L, processing[p99] / 1000L, processingAvg / window / 1000L,
                processedAvg / window, queueHighWater[window - 1]);
        scanMetricSize = 0;
    }

    // ------------------------------------------------------------------ pack / config data
    /** All arguments may be null. */
    public void loadPack(String packLightsJson, String userLightsJson) {
        lightDefs = null;
        try { if (packLightsJson != null) lightDefs = LightDefinitions.parse(new StringReader(packLightsJson)); } catch (RuntimeException e) { lightDefs = null; }
        try {
            if (userLightsJson != null) {
                var user = LightDefinitions.parse(new StringReader(userLightsJson));
                if (lightDefs == null) lightDefs = user; else lightDefs.putAll(user);
            }
        } catch (RuntimeException ignored) { }
        resetWorld();
    }

    private boolean configApplied;

    /** Loads config/softraced.json. The voxel window size (wideWindow) is only taken from the first load: it must match the shader pack's buffers, so changing it needs a restart. */
    public void setConfig(Reader json) {
        boolean wide = config.wideWindow;
        var overlay = config.overlay;
        config = SrConfig.parse(json);
        config.overlay = overlay;
        if (configApplied) config.wideWindow = wide;
        configApplied = true;
        applyLayout();
    }

    /** Entries of the settings screen (SettingsModel constants) currently controlled by the shader pack's own menu. */
    public java.util.Set<Integer> packControlled() {
        var r = new java.util.TreeSet<Integer>();
        for (String k : config.overlay.keySet()) { Integer id = switch (k) { case "perf" -> SettingsModel.PERF; case "trace" -> SettingsModel.TRACE; case "lights" -> SettingsModel.LIGHTS_PER_CHUNK;
            case "handheld" -> SettingsModel.HANDHELD; case "tint" -> SettingsModel.TINT; case "tex" -> SettingsModel.TEXTURES; case "lightingMode" -> null; default -> SettingsModel.SCAN; }; if (id != null) r.add(id); }
        return r;
    }

    /** Applies SR_MOD_* values of the active shader pack (empty map = pack has none: user config applies again). Returns how many settings the pack controls. */
    public int applyPackOptions(Map<String, String> o) {
        var ov = new HashMap<String, Integer>();
        Integer v;
        if ((v = PackOptions.asInt(o.get(PackOptions.PERF))) != null) ov.put("perf", Math.max(0, Math.min(2, v)));
        if ((v = PackOptions.asInt(o.get(PackOptions.LIGHTING_MODE))) != null) ov.put("lightingMode", Math.max(0, Math.min(2, v)));
        if ((v = PackOptions.asInt(o.get(PackOptions.TRACE))) != null) ov.put("trace", Math.max(16, Math.min(256, v)));
        if ((v = PackOptions.asInt(o.get(PackOptions.LIGHTS))) != null) ov.put("lights", Math.max(1, Math.min(100, v)));
        if ((v = PackOptions.asInt(o.get(PackOptions.SCAN))) != null) ov.put("scan", Math.max(1, Math.min(256, v)));
        if ((v = PackOptions.asBool(o.get(PackOptions.HANDHELD))) != null) ov.put("handheld", v);
        if ((v = PackOptions.asBool(o.get(PackOptions.TINT))) != null) ov.put("tint", v);
        if ((v = PackOptions.asBool(o.get(PackOptions.TEXTURES))) != null) ov.put("tex", v);
        boolean look = config.tintFoliage() ^ ov.getOrDefault("tint", config.tintFoliage ? 1 : 0) != 0 || config.textureColors() ^ ov.getOrDefault("tex", config.textureColors ? 1 : 0) != 0;
        config.overlay.clear();
        config.overlay.putAll(ov);
        if (look) resetWorld();                                   // block colours/materials are classified again
        return ov.size();
    }

    /** Applies settings made in the settings screen live. Returns true if a restart is needed for them to fully apply (window size). */
    public boolean applySettings(SrConfig edited) {
        boolean wide = config.wideWindow, tint = config.tintFoliage(), tex = config.textureColors();
        config.copySettingsFrom(edited);
        config.wideWindow = wide;
        if (tint != config.tintFoliage() || tex != config.textureColors()) resetWorld();
        return edited.wideWindow != wide;
    }

    /** (Re)creates the voxel grid if the configured window profile differs from the current one. */
    public void applyLayout() {
        if (SrLayout.wide() != config.wideWindow || grid.sizeX() != SrLayout.WINDOW_X) {
            SrLayout.setWide(config.wideWindow);
            grid = new VoxelGrid(SrLayout.WINDOW_X, SrLayout.WINDOW_Y, SrLayout.WINDOW_Z);
            cache.clear(); snapshotDescriptions.clear(); snapshotInfoCache.clear(); preparedGeometryCache.clear(); pendingSnapshots.clear(); pendingCaptures.clear(); snapshotGeneration++;
            worldLights.clear(); litColumns.clear(); scanCursor = 0; colActive = new boolean[0];
        }
    }

    /** Clears resource-pack and user models before rebuilding the active model set. */
    public void clearModels() {
        models.clear();
        bigModels = 0;
        cache.clear();
        snapshotInfoCache.clear();
        resetWorld();
    }

    /** Registers a custom 3D model for a block id (e.g. "minecraft:lantern"). Throws if larger than 16^3. */
    public void setModel(String blockKey, VoxModel m) {
        m.cellCounts();                                   // throws if larger than 2x2x2 blocks (32^3 voxels)
        boolean hadMultiBlockModels = bigModels > 0;
        models.put(blockKey, m);
        bigModels = 0;
        for (VoxModel v : models.values()) { int[] c = v.cellCounts(); if (c[0] * c[1] * c[2] > 1) bigModels++; }
        // A pending compact snapshot has no west/north spill halo. Invalidate it when
        // model registration changes whether the halo is required.
        if (hadMultiBlockModels != (bigModels > 0)) resetWorld();
        cache.clear(); snapshotInfoCache.clear();
    }

    private boolean originInit;

    /**
     * Vertical window position. The window is 128 blocks tall, but worlds can be taller (overworld 384, modded dimensions more),
     * so it follows the player: it only moves when the player leaves the middle part (hysteresis), clamped to the world's height range.
     */
    private int chooseOriginY(WorldView world, double eyeY) {
        int lo = Math.floorDiv(world.minY(), 8) * 8;
        int hi = Math.max(lo, Math.floorDiv(world.maxYExclusive() - SrLayout.WINDOW_Y, 8) * 8);
        int cur = grid.originY();
        if (originInit && cur >= lo && cur <= hi) {
            boolean ok = (eyeY >= cur + 32 || cur == lo) && (eyeY <= cur + SrLayout.WINDOW_Y - 32 || cur == hi);
            if (ok) return cur;
        }
        originInit = true;
        return Math.max(lo, Math.min(hi, Math.floorDiv((int) Math.floor(eyeY) - SrLayout.WINDOW_Y / 2, 8) * 8));
    }

    /** Number of tracked moving sub-levels/ships in the active dimension. */
    public int movingWorldCount() { return movingWorlds.size(); }

    /** Snapshot of the most recent world-space lights transformed from moving-world emitters. */
    public List<SceneState.LightRec> movingWorldLightSnapshot() { return List.copyOf(movingWorldLights.values()); }

    /**
     * Registers or updates a moving sub-level/ship transform and its local light emitters.
     * Pass null for localLights to keep the previously registered emitters (an empty
     * collection removes them). Emitter coordinates are transformed through the tracked
     * frame with namespace-scoped keys, and geometry/history invalidation advances the
     * direct-light identity epoch so stale reservoirs are dropped.
     */
    public MovingWorldTracker.UpdateResult updateMovingWorld(MovingWorldFrame frame, Collection<SceneState.LightRec> localLights) {
        if (frame == null) throw new IllegalArgumentException("frame must not be null");
        MovingWorldTracker.UpdateResult result = movingWorlds.update(frame);
        if (result.reason() == MovingWorldTracker.Reason.DIMENSION_CHANGED) {
            // An implicit dimension switch invalidates every prior sub-level, including
            // one that happens to reuse the same id in the new dimension.
            movingWorldLocalLights.clear();
        }
        if (localLights != null) {
            List<SceneState.LightRec> copy = new ArrayList<>(localLights.size());
            for (SceneState.LightRec light : localLights) if (light != null) copy.add(light);
            if (copy.isEmpty()) movingWorldLocalLights.remove(frame.id);
            else movingWorldLocalLights.put(frame.id, List.copyOf(copy));
        }
        boolean lightsChanged = rebuildMovingWorldLights();
        applyMovingWorldLightsChange(result, lightsChanged);
        return result;
    }

    public MovingWorldTracker.UpdateResult removeMovingWorld(String id) {
        movingWorldLocalLights.remove(id);
        MovingWorldTracker.UpdateResult result = movingWorlds.remove(id);
        boolean lightsChanged = rebuildMovingWorldLights();
        applyMovingWorldLightsChange(result, lightsChanged);
        return result;
    }

    public MovingWorldTracker.UpdateResult onMovingWorldDimensionChange(String dimensionId) {
        movingWorldLocalLights.clear();
        MovingWorldTracker.UpdateResult result = movingWorlds.onDimensionChange(dimensionId);
        boolean lightsChanged = rebuildMovingWorldLights();
        applyMovingWorldLightsChange(result, lightsChanged);
        return result;
    }

    public MovingWorldTracker.UpdateResult clearMovingWorlds() {
        movingWorldLocalLights.clear();
        MovingWorldTracker.UpdateResult result = movingWorlds.clear();
        boolean lightsChanged = rebuildMovingWorldLights();
        applyMovingWorldLightsChange(result, lightsChanged);
        return result;
    }

    private void applyMovingWorldLightsChange(MovingWorldTracker.UpdateResult result, boolean lightsChanged) {
        if (lightsChanged) movingWorldLightsDirty = true;
        if (result.historyInvalidated() || lightsChanged) {
            scene.invalidateLightEpoch();
            scene.invalidateGiHistory();
        }
    }

    private boolean rebuildMovingWorldLights() {
        Map<Long, SceneState.LightRec> next = new LinkedHashMap<>();
        Set<String> active = new HashSet<>();
        for (MovingWorldFrame frame : movingWorlds.snapshot()) {
            active.add(frame.id);
            List<SceneState.LightRec> local = movingWorldLocalLights.get(frame.id);
            if (local == null || local.isEmpty()) continue;
            for (SceneState.LightRec light : movingWorlds.transformLights(frame.id, local)) next.put(light.key(), light);
        }
        movingWorldLocalLights.keySet().retainAll(active);
        boolean changed = next.size() != movingWorldLights.size();
        if (!changed) {
            for (Map.Entry<Long, SceneState.LightRec> entry : next.entrySet()) {
                if (!sameWorldLight(movingWorldLights.get(entry.getKey()), entry.getValue())) { changed = true; break; }
            }
        }
        movingWorldLights.clear();
        movingWorldLights.putAll(next);
        return changed;
    }

    private static boolean sameWorldLight(SceneState.LightRec a, SceneState.LightRec b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.key() == b.key()
                && Float.compare(a.x(), b.x()) == 0 && Float.compare(a.y(), b.y()) == 0 && Float.compare(a.z(), b.z()) == 0
                && Float.compare(a.radius(), b.radius()) == 0
                && Float.compare(a.r(), b.r()) == 0 && Float.compare(a.g(), b.g()) == 0 && Float.compare(a.b(), b.b()) == 0
                && Float.compare(a.intensity(), b.intensity()) == 0
                && a.handheld() == b.handheld() && a.traced() == b.traced();
    }

    /** Call when the player changes dimension/world: drops all cached voxels and lights. */
    public void onWorldChanged() {
        movingWorlds.clear();
        movingWorldLocalLights.clear();
        movingWorldLights.clear();
        movingWorldLightsDirty = true;
        scene.invalidateGiHistory();
        resetWorld();
        originInit = false;
    }

    public void resetWorld() {
        cache.clear(); snapshotDescriptions.clear(); snapshotInfoCache.clear(); pendingSnapshots.clear(); pendingCaptures.clear(); snapshotGeneration++;
        worldLights.clear(); litColumns.clear(); grid.clear(); grid.shapes.clear(); scanCursor = 0; colActive = new boolean[0]; colSwept = new boolean[0];
        colHookDirty = new boolean[0]; hookDirtyColumns = 0;
        movingWorldLightsDirty = true;
        scene.clearLights();
    }

    /** softraced_materials.json (per-block roughness/metallic overrides). */
    public void loadMaterials(String json) { materials.loadUser(json); resetWorld(); }

    public int lightDefinitionCount() { return lightDefs == null ? 0 : lightDefs.size(); }

    // ------------------------------------------------------------------ per tick
    public void tick(WorldView world, PlayerView p) {
        if (world != null) {
            boolean dimensionChanged = dimension.update(world.dimensionKey(), world.minY(), world.maxYExclusive(),
                    world.hasSkyLight(), world.hasCeiling(), world.ambientLight());
            if (dimensionChanged && lastDimensionSeen) onWorldChanged();
            lastDimensionSeen = true;
        }
        int ox = Math.floorDiv((int) Math.floor(p.x()) - SrLayout.WINDOW_X / 2, 8) * 8;
        int oz = Math.floorDiv((int) Math.floor(p.z()) - SrLayout.WINDOW_Z / 2, 8) * 8;
        int oy = chooseOriginY(world, p.eyeY());
        if (ox != grid.originX() || oy != grid.originY() || oz != grid.originZ()) {
            grid.shiftOrigin(ox, oy, oz);
            worldLights.values().removeIf(l -> !grid.contains((int) Math.floor(l.x()), (int) Math.floor(l.y()), (int) Math.floor(l.z())));
            // Snapshots captured for the previous window cannot be committed into the shifted grid.
            pendingSnapshots.clear(); pendingCaptures.clear(); snapshotGeneration++;
            colActive = new boolean[columns()];
            colSwept = new boolean[columns()];
            colHookDirty = new boolean[columns()]; hookDirtyColumns = 0;
            scene.assign(List.of()); scanCursor = 0; tickCounter = 0;
        }
        dev.softraced.config.SoftracedConfig ext = dev.softraced.config.SoftracedConfig.active();
        int scanBudget = ext.effectiveScanColumns(config.effScanColumns(SrLayout.wide()));
        int rad = config.effTraceRadius(SrLayout.WINDOW_X);
        boolean limited = rad < SrLayout.WINDOW_X / 2;                      // trace area smaller than the voxel window
        int cols = columns(), wcols = SrLayout.WINDOW_X / 8, px = (int) Math.floor(p.x()), pz = (int) Math.floor(p.z());
        if (colActive.length != cols) colActive = new boolean[cols];
        if (colSwept.length != cols) colSwept = new boolean[cols];
        if (colHookDirty.length != cols) { colHookDirty = new boolean[cols]; hookDirtyColumns = 0; }
        applyHookDirtySections();
        int scanned = 0, visited = 0;
        long scanStarted = System.nanoTime();
        // Immediate dirty-section notifications (Minecraft/Sodium hooks) are rescanned first, nearest to the
        // camera, within the same per-tick column and time budget. The periodic sweep below remains the fallback.
        while (hookDirtyColumns > 0 && scanned < scanBudget
                && (scanned == 0 || System.nanoTime() - scanStarted < config.scanBudgetNanos())) {
            int col = SrSectionPriority.nearestUnswept(null, colHookDirty, cols, wcols, ox, oz, px, pz);
            if (col < 0) { java.util.Arrays.fill(colHookDirty, false); hookDirtyColumns = 0; break; }
            int cx = ox + (col % wcols) * 8, cz = oz + (col / wcols) * 8;
            if (limited && Math.max(Math.abs(cx + 4 - px), Math.abs(cz + 4 - pz)) > rad) {
                colHookDirty[col] = false; hookDirtyColumns--;
                continue;
            }
            if (pendingQueueAtCapacity(ext)) {
                if (asyncSnapshotProcessing) break;
                processPendingSnapshots();
            }
            colHookDirty[col] = false; hookDirtyColumns--;
            scanned++;
            captureColumn(world, cx, cz);
            colActive[col] = true;
        }
        while (scanned < scanBudget && visited < cols
                && (scanned == 0 || System.nanoTime() - scanStarted < config.scanBudgetNanos())) {                    // out-of-area columns do not use up the scan budget
            // Camera-distance priority: within one sweep, extract the nearest column that has
            // not been visited yet. Per-frame budget is scanBudget plus the existing time cap.
            if (SrSectionPriority.allSwept(colSwept, cols)) java.util.Arrays.fill(colSwept, false);
            int col = SrSectionPriority.nearestUnswept(colSwept, null, cols, wcols, ox, oz, px, pz);
            if (col < 0) break;
            int cx = ox + (col % wcols) * 8, cz = oz + (col / wcols) * 8;
            if (limited && Math.max(Math.abs(cx + 4 - px), Math.abs(cz + 4 - pz)) > rad) {
                visited++;
                colSwept[col] = true;
                scanCursor++;
                if (colActive[col]) {
                    pendingSnapshots.removeIf(snapshot -> snapshot.blockX() == cx && snapshot.blockZ() == cz);
                    pendingCaptures.removeIf(capture -> capture.blockX() == cx && capture.blockZ() == cz);
                    clearColumn(cx, cz);
                    colActive[col] = false;
                }
                continue;
            }
            if (pendingQueueAtCapacity(ext)) {
                if (asyncSnapshotProcessing) break;
                processPendingSnapshots();
            }
            visited++;
            colSwept[col] = true;
            scanCursor++;
            captureColumn(world, cx, cz);
            colActive[col] = true;
            scanned++;
        }
        if (!asyncSnapshotProcessing) processPendingSnapshots(); // deterministic synchronous mode for core-only callers and tests
        recordScanMetrics(System.nanoTime() - scanStarted, scanned, visited);
        scene.eyeX = (float) p.x(); scene.eyeY = (float) p.eyeY(); scene.eyeZ = (float) p.z();

        if (tickCounter++ % ext.effectiveLightReselectTicks(config.lightReselectTicks()) == 0 || movingWorldLightsDirty) {          // re-select world lights (5x per second at full quality)
            movingWorldLightsDirty = false;
            int sourceLightCount = worldLights.size();
            Collection<SceneState.LightRec> pool = worldLights.values();
            if (!movingWorldLights.isEmpty()) {
                List<SceneState.LightRec> combined = new ArrayList<>(worldLights.size() + movingWorldLights.size());
                combined.addAll(worldLights.values());
                for (var l : movingWorldLights.values()) {
                    if (grid.contains((int) Math.floor(l.x()), (int) Math.floor(l.y()), (int) Math.floor(l.z()))) combined.add(l);
                }
                sourceLightCount = combined.size();
                pool = combined;
            }
            if (limited) {
                final int r = rad + 8;
                List<SceneState.LightRec> near = new ArrayList<>();
                for (var l : pool) if (Math.abs(l.x() - p.x()) <= r && Math.abs(l.z() - p.z()) <= r) near.add(l);
                pool = near;
            }
            LightSelector.Selection selection = LightSelector.selectDetailed(pool, config, p.x(), p.eyeY(), p.z());
            lastLightCandidates = sourceLightCount;
            lastLightRangeCulled = Math.max(0, sourceLightCount - selection.candidates());
            lastLightsSelected = selection.selected().size();
            lastLightPerChunkDropped = selection.perChunkDropped();
            lastLightGlobalDropped = selection.globalDropped();
            lastInvalidLights = selection.invalidCandidates();
            scene.assign(selection.selected());
        }
        SceneState.LightRec main = handheld(p, p.mainHand(), 0, -1L);
        SceneState.LightRec off = handheld(p, p.offHand(), 1, -2L);
        scene.setHandheld(0, main);
        scene.setHandheld(1, off);
        scene.setHandheld(2, glint(main, p, p.mainHandEnchanted(), 0, -3L));
        scene.setHandheld(3, glint(off, p, p.offHandEnchanted(), 1, -4L));
    }

    /**
     * Adds a distinct, lower-energy violet contribution without recolouring the item's native light.
     * Wave 9: scaled by {@code enchantedItemLightStrength} (0.0 disables it, 2.0 doubles it). An enchanted item with no
     * native handheld light (sword, tool, non-emissive block) emits a faint glint light of its own. The native held light in
     * slots 0/1 is never modified, so stronger emissive items (torches, glowstone, lava buckets) keep their full light.
     */
    private SceneState.LightRec glint(SceneState.LightRec source, PlayerView p, boolean enchanted, int hand, long key) {
        if (!enchanted) return null;
        float strength = dev.softraced.config.SoftracedConfig.clampEnchantedItemLightStrength(dev.softraced.config.SoftracedConfig.active().enchantedItemLightStrength);
        if (!(strength > 0f)) return null;
        if (source != null) {
            return new SceneState.LightRec(key, source.x(), source.y(), source.z(), source.radius(),
                    0.58f, 0.24f, 1.0f, source.intensity() * GLINT_RELATIVE_INTENSITY * strength, true, false);
        }
        if (!config.handheld() || p == null) return null;
        double side = hand == 0 ? 0.35 : -0.35;                          // same hand offsets as the native held light
        return new SceneState.LightRec(key, (float) (p.x() + p.lookX() * 0.6 - p.lookZ() * side), (float) (p.eyeY() - 0.2 + p.lookY() * 0.6),
                (float) (p.z() + p.lookZ() * 0.6 + p.lookX() * side), GLINT_BASE_RADIUS,
                0.58f, 0.24f, 1.0f, GLINT_BASE_INTENSITY * strength, true, false);
    }

    /** Relative intensity of the glint contribution next to an emissive held item (unchanged from earlier waves at strength 1.0). */
    static final float GLINT_RELATIVE_INTENSITY = 0.35f;
    /** Faint glint light for enchanted items without native emission: radius in blocks and intensity at strength 1.0. */
    static final float GLINT_BASE_RADIUS = 5f;
    static final float GLINT_BASE_INTENSITY = 7f;

    private SceneState.LightRec handheld(PlayerView p, BlockData held, int hand, long key) {
        if (!config.handheld() || held == null) return null;
        var t = templateFor(held);
        if (t == null) return null;
        double side = hand == 0 ? 0.35 : -0.35;                          // slightly left/right of the view
        return new SceneState.LightRec(key, (float) (p.x() + p.lookX() * 0.6 - p.lookZ() * side), (float) (p.eyeY() - 0.2 + p.lookY() * 0.6),
                (float) (p.z() + p.lookZ() * 0.6 + p.lookX() * side), t.radius(), t.r(), t.g(), t.b(), t.intensity(), true, false);
    }

    private boolean[] colActive = new boolean[0];
    private boolean[] colSwept = new boolean[0];
    public final SrDimensionProfile dimension = new SrDimensionProfile();
    private boolean lastDimensionSeen;

    /** Applies live dimension bounds and sky flags. Returns true when the dimension key changed. */
    public boolean applyDimension(WorldView world) {
        if (world == null) return false;
        boolean changed = dimension.update(world.dimensionKey(), world.minY(), world.maxYExclusive(),
                world.hasSkyLight(), world.hasCeiling(), world.ambientLight());
        if (changed && !dimension.key().isEmpty()) {
            // Caller may already have reset on ClientLevel identity change; resetting again is safe.
            onWorldChanged();
        }
        return changed;
    }

    /** Captures one 8x8 column snapshot (worker-side palette copy when async processing is active). */
    private void captureColumn(WorldView world, int cx, int cz) {
        int top = Math.min(grid.originY() + SrLayout.WINDOW_Y, world.maxYExclusive());
        top = Math.min(top, Math.max(world.minY(), dimension.maxYExclusive() == 0 ? world.maxYExclusive() : dimension.maxYExclusive()));
        long captureStarted = System.nanoTime();
        WorldView workerView = asyncSnapshotProcessing
                ? world.copyForWorker(cx, cz, grid.originY(), top, bigModels > 0,
                        state -> snapshotDescriptions.computeIfAbsent(state, world::describe)) : null;
        snapshotCaptureNanosThisTick.addAndGet(System.nanoTime() - captureStarted);
        if (pendingSnapshots.isEmpty() && pendingCaptures.isEmpty()) pendingSnapshotBatchStartedNanos = captureStarted;
        if (workerView != null) {
            if (PALETTE_COPY_LOGGED.compareAndSet(false, true)) LOG.log(System.Logger.Level.INFO, "Softraced immutable section palette copy active");
            pendingCaptures.addLast(new PendingCapture(workerView, cx, cz, grid.originY(), top, snapshotGeneration, bigModels > 0));
        } else {
            long synchronousCaptureStarted = System.nanoTime();
            ColumnSnapshot snapshot = ColumnSnapshot.capture(world, cx, cz, grid.originY(), top,
                    snapshotDescriptions, snapshotGeneration, bigModels > 0);
            snapshotCaptureNanosThisTick.addAndGet(System.nanoTime() - synchronousCaptureStarted);
            pendingSnapshots.addLast(snapshot);
        }
        snapshotQueueHighWater.accumulateAndGet(pendingSnapshots.size() + pendingCaptures.size(), Math::max);
    }

    // Columns flagged by hook notifications since they were last rescanned.
    private boolean[] colHookDirty = new boolean[0];
    private int hookDirtyColumns;
    private long hookRescannedColumns;
    private long hookOverflowFallbacks;

    /** Number of hook notification bursts that overflowed the queue and fell back to the periodic sweep. */
    public long hookOverflowFallbacks() { return hookOverflowFallbacks; }

    /** Number of column rescans triggered by Minecraft/Sodium dirty-section hooks. */
    public long hookRescannedColumns() { return hookRescannedColumns; }

    /**
     * Drains queued hook notifications into per-column dirty flags. Each dirty 16-wide section marks the
     * 8x8 columns it overlaps plus a one-column (8 block) halo, because light and shape edges cross columns.
     * Caller holds the engine lock (client tick).
     */
    public int applyHookDirtySections() {
        int cols = columns(), wcols = SrLayout.WINDOW_X / 8;
        if (colHookDirty.length != cols) { colHookDirty = new boolean[cols]; hookDirtyColumns = 0; }
        if (SrHookRouter.consumeOverflow()) {
            // Notification burst exceeded the bounded queue. Drop the queued remainder and rely on the
            // periodic camera-priority sweep, so bursts can never starve distant columns.
            while (SrHookRouter.pollSection() != null) { /* dropped: covered by the fallback sweep */ }
            hookOverflowFallbacks++;
        }
        int ox = grid.originX(), oz = grid.originZ(), oy = grid.originY();
        int marked = 0;
        Long key;
        while ((key = SrHookRouter.pollSection()) != null) {
            long k = key;
            int sx = SrHookRouter.unpackX(k) << 4, sy = SrHookRouter.unpackY(k) << 4, sz = SrHookRouter.unpackZ(k) << 4;
            if (sy + 16 <= oy - 8 || sy >= oy + SrLayout.WINDOW_Y + 8) continue;
            int cx0 = Math.floorDiv(sx - 8 - ox, 8), cx1 = Math.floorDiv(sx + 16 + 7 - ox, 8);
            int cz0 = Math.floorDiv(sz - 8 - oz, 8), cz1 = Math.floorDiv(sz + 16 + 7 - oz, 8);
            if (cx1 < 0 || cz1 < 0 || cx0 >= wcols || cz0 >= SrLayout.WINDOW_Z / 8) continue;
            cx0 = Math.max(cx0, 0); cz0 = Math.max(cz0, 0);
            cx1 = Math.min(cx1, wcols - 1); cz1 = Math.min(cz1, SrLayout.WINDOW_Z / 8 - 1);
            for (int z = cz0; z <= cz1; z++) for (int x = cx0; x <= cx1; x++) {
                int col = z * wcols + x;
                if (!colHookDirty[col]) { colHookDirty[col] = true; hookDirtyColumns++; marked++; }
            }
        }
        hookRescannedColumns += marked;
        return marked;
    }

    /** Empties a brick column that left the trace area (and forgets its lights). */
    private void clearColumn(int bx, int bz) {
        int top = grid.originY() + SrLayout.WINDOW_Y;
        for (int x = bx; x < bx + 8; x++) for (int z = bz; z < bz + 8; z++)
            for (int y = grid.originY(); y < top; y++) grid.setKind(x, y, z, 0, VoxelGrid.AIR);
        worldLights.values().removeIf(l -> l.x() >= bx && l.x() < bx + 8 && l.z() >= bz && l.z() < bz + 8);
    }

    // ------------------------------------------------------------------ scanning
    public void scanColumn(WorldView world, int bx, int bz) {
        long columnStarted = System.nanoTime();
        int top = Math.min(grid.originY() + SrLayout.WINDOW_Y, world.maxYExclusive());
        boolean aligned = ((bx | bz) & 7) == 0;
        long columnKey = columnKey(bx, bz);
        int[] known = aligned ? litColumns.get(columnKey) : null;
        int staleMin = !aligned ? Integer.MIN_VALUE : known == null ? Integer.MAX_VALUE : known[0];
        int staleMax = !aligned ? Integer.MAX_VALUE : known == null ? Integer.MIN_VALUE : known[1];
        int lightMin = Integer.MAX_VALUE, lightMax = Integer.MIN_VALUE;
        ColumnSnapshot snapshot = world instanceof ColumnSnapshot s ? s : null;
        if (snapshot != null) {
            Info[] memo = new Info[snapshot.uniqueStateCount() + 1]; // index 0 is out-of-snapshot air
            scanSnapshot(snapshot, bx, bz, top, staleMin, staleMax, memo, null, null);
            scanBlocksThisTick += (long) (top - grid.originY()) * 64L;
            scanColumnNanosThisTick += System.nanoTime() - columnStarted;
            return;
        }
        for (int x = bx; x < bx + 8; x++) for (int z = bz; z < bz + 8; z++) {
            int prevOver = 0;                                                   // tall outline (fence/wall) spilling into this cell from below
            for (int y = grid.originY(); y < top; y++) {
                Object state = world.stateAt(x, y, z);
                Info info = info(world, state);
                int spill = 0;
                if (bigModels > 0 && info.kind() == VoxelGrid.AIR) spill = spillInto(world, x, y, z);   // part of a multi-block model whose origin is a neighbour
                if (prevOver != 0 && info.kind() == VoxelGrid.AIR) grid.setKind(x, y, z, prevOver, VoxelGrid.PARTIAL);
                else if (spill != 0) grid.setKind(x, y, z, spill, VoxelGrid.PARTIAL);
                else if (info.kind() == VoxelGrid.TRANSLUCENT && info.id() > 0
                        && palette.colorOpacity[info.id() * 4 + 3] < 0f)
                    grid.setFluid(x, y, z, info.id(), world.fluidHeightAt(x, y, z));
                else grid.setKind(x, y, z, info.id(), info.kind());
                prevOver = info.overflow();
                long key = (((long) x & 0x3FFFFFF) << 38) | (((long) z & 0x3FFFFFF) << 12) | ((long) (y - grid.originY()) & 0xFFF);
                if (info.lightTemplate() != null) {
                    var t = info.lightTemplate();
                    lightMin = Math.min(lightMin, y); lightMax = Math.max(lightMax, y);
                    worldLights.put(key, new SceneState.LightRec(key, x + 0.5f, y + 0.5f, z + 0.5f, t.radius(), t.r(), t.g(), t.b(), t.intensity(), false, t.traced()));
                } else if (y >= staleMin && y <= staleMax && !worldLights.isEmpty()) worldLights.remove(key);
            }
        }
        if (aligned) {
            if (lightMin <= lightMax) litColumns.put(columnKey, new int[]{lightMin, lightMax}); else litColumns.remove(columnKey);
        } else if (lightMin <= lightMax) {
            for (int x = bx >> 3; x <= (bx + 7) >> 3; x++) for (int z = bz >> 3; z <= (bz + 7) >> 3; z++)
                litColumns.merge(columnKey(x << 3, z << 3), new int[]{lightMin, lightMax},
                        (a, b) -> new int[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])});
        }
        scanBlocksThisTick += (long) (top - grid.originY()) * 64L;
        scanColumnNanosThisTick += System.nanoTime() - columnStarted;
    }

    /** Cache-local scan order for immutable snapshots: x is the dense state-array stride. */
    private void scanSnapshot(ColumnSnapshot snapshot, int bx, int bz, int top, int staleMin, int staleMax,
                              Info[] memo, VoxelGrid.ParallelMutation mutation, ParallelScanResult deferred) {
        boolean canSkipAir = bigModels == 0;
        int[] prevOver = new int[64];
        int[] skipThroughY = new int[64];
        Arrays.fill(skipThroughY, Integer.MIN_VALUE);
        int lightMin = Integer.MAX_VALUE, lightMax = Integer.MIN_VALUE;
        long columnKey = columnKey(bx, bz);
        if (deferred != null) deferred.columnKey = columnKey;
        for (int y = grid.originY(); y < top; y++) {
            for (int z = bz; z < bz + 8; z++) for (int x = bx; x < bx + 8; x++) {
                int ci = ((x - bx) << 3) | (z - bz);
                if (y <= skipThroughY[ci]) continue;
                if (canSkipAir && prevOver[ci] == 0 && ((y - grid.originY()) & 7) == 0
                        && snapshot.isAirLayer(y) && (y > staleMax || y + 7 < staleMin)
                        && grid.contains(x, y, z) && grid.isBrickEmptyAt(x, y, z)) {
                    skipThroughY[ci] = Math.min(top - 1, y + 7);
                    continue;
                }

                int stateId = snapshot.stateIndexAt(x, y, z);
                int memoIndex = stateId + 1;
                Info info = memo[memoIndex];
                if (info == null) memo[memoIndex] = info = infoForData(snapshot.describeIndex(stateId));
                int spill = 0;
                if (bigModels > 0 && info.kind() == VoxelGrid.AIR)
                    spill = spillInto(snapshot, x, y, z, memo);
                if (prevOver[ci] != 0 && info.kind() == VoxelGrid.AIR) {
                    if (mutation == null) grid.setKind(x, y, z, prevOver[ci], VoxelGrid.PARTIAL);
                    else grid.setKindParallel(mutation, x, y, z, prevOver[ci], VoxelGrid.PARTIAL);
                } else if (spill != 0) {
                    if (mutation == null) grid.setKind(x, y, z, spill, VoxelGrid.PARTIAL);
                    else grid.setKindParallel(mutation, x, y, z, spill, VoxelGrid.PARTIAL);
                } else if (info.kind() == VoxelGrid.TRANSLUCENT && info.id() > 0
                        && palette.colorOpacity[info.id() * 4 + 3] < 0f) {
                    float height = snapshot.fluidHeightAt(x, y, z);
                    if (mutation == null) grid.setFluid(x, y, z, info.id(), height);
                    else grid.setFluidParallel(mutation, x, y, z, info.id(), height);
                } else if (info.kind() == VoxelGrid.OPAQUE && info.id() > 0
                        && palette.colorOpacity[info.id() * 4 + 3] < 0f) {
                    float height = snapshot.fluidHeightAt(x, y, z);
                    if (mutation == null) grid.setWaterlogged(x, y, z, info.id(), height);
                    else grid.setWaterloggedParallel(mutation, x, y, z, info.id(), height);
                } else {
                    if (mutation == null) grid.setKind(x, y, z, info.id(), info.kind());
                    else grid.setKindParallel(mutation, x, y, z, info.id(), info.kind());
                }
                prevOver[ci] = info.overflow();
                long key = (((long) x & 0x3FFFFFF) << 38) | (((long) z & 0x3FFFFFF) << 12)
                        | ((long) (y - grid.originY()) & 0xFFF);
                if (info.lightTemplate() != null) {
                    var t = info.lightTemplate();
                    lightMin = Math.min(lightMin, y); lightMax = Math.max(lightMax, y);
                    SceneState.LightRec light = new SceneState.LightRec(key, x + 0.5f, y + 0.5f, z + 0.5f,
                            t.radius(), t.r(), t.g(), t.b(), t.intensity(), false, t.traced());
                    if (deferred == null) worldLights.put(key, light); else deferred.addLights.add(light);
                } else if (y >= staleMin && y <= staleMax) {
                    if (deferred == null) worldLights.remove(key);
                    else if (worldLights.containsKey(key)) deferred.removeLights.add(key);
                }
            }
        }
        if (deferred == null) {
            if (((bx | bz) & 7) == 0) {
                if (lightMin <= lightMax) litColumns.put(columnKey, new int[]{lightMin, lightMax});
                else litColumns.remove(columnKey);
            } else if (lightMin <= lightMax) {
                for (int cx = bx >> 3; cx <= (bx + 7) >> 3; cx++) for (int cz = bz >> 3; cz <= (bz + 7) >> 3; cz++)
                    litColumns.merge(columnKey(cx << 3, cz << 3), new int[]{lightMin, lightMax},
                            (a, b) -> new int[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])});
            }
        } else {
            deferred.lightMin = lightMin;
            deferred.lightMax = lightMax;
            deferred.scannedBlocks = (long) (top - grid.originY()) * 64L;
        }
    }

    private static long columnKey(int bx, int bz) { return ((long) (bx >> 3) << 32) | ((bz >> 3) & 0xFFFFFFFFL); }

    /** Shape id a multi-block model placed at (x-dx, y-dy, z-dz) puts into this (empty) cell, or 0. */
    private int spillInto(WorldView world, int x, int y, int z) {
        for (int dz = 0; dz <= 1; dz++) for (int dy = 0; dy <= 1; dy++) for (int dx = 0; dx <= 1; dx++) {
            if (dx + dy + dz == 0 || y - dy < world.minY()) continue;
            int[] sp = info(world, world.stateAt(x - dx, y - dy, z - dz)).spills();
            if (sp == null) continue;
            for (int k = 0; k < sp.length; k += 4) if (sp[k] == dx && sp[k + 1] == dy && sp[k + 2] == dz) return sp[k + 3];
        }
        return 0;
    }

    private int spillInto(ColumnSnapshot snapshot, int x, int y, int z, Info[] memo) {
        for (int dz = 0; dz <= 1; dz++) for (int dy = 0; dy <= 1; dy++) for (int dx = 0; dx <= 1; dx++) {
            if (dx + dy + dz == 0 || y - dy < snapshot.minY()) continue;
            int id = snapshot.stateIndexAt(x - dx, y - dy, z - dz) + 1;
            Info source = memo[id];
            if (source == null) memo[id] = source = infoForData(snapshot.describeIndex(id - 1));
            int[] sp = source.spills();
            if (sp == null) continue;
            for (int k = 0; k < sp.length; k += 4)
                if (sp[k] == dx && sp[k + 1] == dy && sp[k + 2] == dz) return sp[k + 3];
        }
        return 0;
    }

    private Info info(WorldView world, Object state) {
        if (world instanceof ColumnSnapshot snapshot) return infoForData(snapshot.describe(state));
        Info i = cache.get(state);
        if (i == null) { scanCacheMissesThisTick++; i = classify(world.describe(state)); cache.put(state, i); }
        return i;
    }

    private Info infoForData(BlockData data) {
        Info prepared = snapshotInfoCache.get(data);
        if (prepared == null) {
            scanCacheMissesThisTick++;
            prepared = classify(data, preparedGeometryCache.remove(data));
            snapshotInfoCache.put(data, prepared);
        }
        return prepared;
    }

    /**
     * Consumes immutable snapshots on the coordinator worker. The caller must hold the shared engine lock.
     * Worker capture reads only detached immutable palette copies and precomputed BlockData; no live world,
     * resource-manager, texture, or graphics API is reachable from these jobs.
     */
    public int processPendingSnapshots() {
        int processed = 0;
        long batchStartedNanos = pendingSnapshotBatchStartedNanos;
        List<PendingCapture> captures = new ArrayList<>(pendingCaptures);
        pendingCaptures.clear();
        if (!captures.isEmpty()) {
            long captureStarted = System.nanoTime();
            try {
                List<java.util.concurrent.Callable<ColumnSnapshot>> captureTasks = new ArrayList<>(captures.size());
                for (PendingCapture capture : captures) {
                    if (capture.generation() != snapshotGeneration || capture.originY() != grid.originY()
                            || !grid.contains(capture.blockX(), grid.originY(), capture.blockZ())) continue;
                    captureTasks.add(() -> ColumnSnapshot.capture(capture.world(), capture.blockX(), capture.blockZ(),
                            capture.originY(), capture.top(), new IdentityHashMap<>(), capture.generation(), capture.includeHalo()));
                }
                List<ColumnSnapshot> captured = SrTaskPool.shared().invokeAll(captureTasks);
                pendingSnapshots.addAll(captured);
                if (!captured.isEmpty() && WORKER_CAPTURE_LOGGED.compareAndSet(false, true))
                    LOG.log(System.Logger.Level.INFO, "Softraced worker-side section palette snapshot capture completed");
            } catch (RuntimeException failure) {
                for (int i = captures.size() - 1; i >= 0; i--) pendingCaptures.addFirst(captures.get(i));
                throw failure;
            } finally {
                snapshotProcessingNanosThisTick.addAndGet(System.nanoTime() - captureStarted);
            }
        }
        List<ColumnSnapshot> batch = new ArrayList<>(pendingSnapshots);
        pendingSnapshots.clear();
        IdentityHashMap<BlockData, Boolean> needed = new IdentityHashMap<>();
        for (ColumnSnapshot snapshot : batch) {
            if (snapshot.generation() != snapshotGeneration
                    || snapshot.originY() != grid.originY()
                    || !grid.contains(snapshot.blockX(), grid.originY(), snapshot.blockZ())) continue;
            for (BlockData data : snapshot.descriptions()) {
                if (!snapshotInfoCache.containsKey(data) && !preparedGeometryCache.containsKey(data)
                        && needsGeometryPreparation(data)) needed.put(data, Boolean.TRUE);
            }
        }

        // Geometry rasterization is pure over immutable BlockData. Prepare it in parallel,
        // then keep palette/shape-table/VoxelGrid mutation in the deterministic coordinator.
        long geometryStartedNanos = System.nanoTime();
        try {
            List<BlockData> descriptions = new ArrayList<>(needed.keySet());
            final int chunkSize = 2;
            List<java.util.concurrent.Callable<List<GeometryInput>>> tasks = new ArrayList<>((descriptions.size() + chunkSize - 1) / chunkSize);
            for (int start = 0; start < descriptions.size(); start += chunkSize) {
                final int from = start, to = Math.min(descriptions.size(), start + chunkSize);
                tasks.add(() -> {
                    List<GeometryInput> prepared = new ArrayList<>(to - from);
                    for (int i = from; i < to; i++) prepared.add(prepareGeometry(descriptions.get(i)));
                    return prepared;
                });
            }
            geometryPreparationTaskCount += tasks.size();
            List<List<GeometryInput>> chunks = SrTaskPool.shared().invokeAll(tasks);
            int index = 0;
            for (List<GeometryInput> chunk : chunks)
                for (GeometryInput geometry : chunk) preparedGeometryCache.put(descriptions.get(index++), geometry);
        } catch (RuntimeException failure) {
            for (int i = batch.size() - 1; i >= 0; i--) pendingSnapshots.addFirst(batch.get(i));
            throw failure;
        } finally {
            snapshotProcessingNanosThisTick.addAndGet(System.nanoTime() - geometryStartedNanos);
        }

        int commitLimit = dev.softraced.config.SoftracedConfig.active().dirtySectionRebuildLimit;
        int committed = 0;
        List<ColumnSnapshot> toProcess = new ArrayList<>();
        try {
            for (ColumnSnapshot snapshot : batch) {
                if (committed >= commitLimit) {
                    // Dirty-section rebuild limit reached: keep the rest queued (in order) for the next pass.
                    pendingSnapshots.addLast(snapshot);
                    continue;
                }
                committed++;
                if (snapshot.generation() != snapshotGeneration
                    || snapshot.originY() != grid.originY()
                    || !grid.contains(snapshot.blockX(), grid.originY(), snapshot.blockZ())) continue;
                toProcess.add(snapshot);
            }
            if (toProcess.size() > 1 && SrTaskPool.shared().workerCount() > 1 && disjointAlignedColumns(toProcess)) {
                List<java.util.concurrent.Callable<ParallelScanResult>> scanTasks = new ArrayList<>(toProcess.size());
                for (ColumnSnapshot snapshot : toProcess) {
                    ParallelScanResult result = new ParallelScanResult();
                    final Info[] preparedInfo;
                    try {
                        preparedInfo = prepareSnapshotInfo(snapshot);
                    } catch (RuntimeException failure) {
                        result.failure = failure;
                        scanTasks.add(() -> result);
                        continue;
                    }
                    scanTasks.add(() -> {
                        long started = System.nanoTime();
                        try {
                            int top = Math.min(grid.originY() + SrLayout.WINDOW_Y, snapshot.maxYExclusive());
                            int[] known = litColumns.get(result.columnKey = columnKey(snapshot.blockX(), snapshot.blockZ()));
                            int staleMin = known == null ? Integer.MAX_VALUE : known[0];
                            int staleMax = known == null ? Integer.MIN_VALUE : known[1];
                            scanSnapshot(snapshot, snapshot.blockX(), snapshot.blockZ(), top, staleMin, staleMax,
                                    preparedInfo, result.mutation, result);
                        } catch (RuntimeException failure) {
                            result.failure = failure;
                        } finally {
                            result.elapsedNanos = System.nanoTime() - started;
                        }
                        return result;
                    });
                }
                parallelSnapshotScanTaskCount += scanTasks.size();
                List<ParallelScanResult> results = SrTaskPool.shared().invokeAll(scanTasks);
                for (int i = 0; i < results.size(); i++) {
                    ParallelScanResult result = results.get(i);
                    ColumnSnapshot snapshot = toProcess.get(i);
                    grid.mergeParallelMutation(result.mutation);
                    snapshotProcessingNanosThisTick.addAndGet(result.elapsedNanos);
                    if (result.failure != null) {
                        clearColumn(snapshot.blockX(), snapshot.blockZ());
                        PERF_LOG.log(System.Logger.Level.WARNING,
                                "Failed to process voxel snapshot at {0},{1}; column will be retried",
                                snapshot.blockX(), snapshot.blockZ());
                        continue;
                    }
                    for (long key : result.removeLights) worldLights.remove(key);
                    for (SceneState.LightRec light : result.addLights) worldLights.put(light.key(), light);
                    if (result.lightMin <= result.lightMax)
                        litColumns.put(result.columnKey, new int[]{result.lightMin, result.lightMax});
                    else litColumns.remove(result.columnKey);
                    scanBlocksThisTick += result.scannedBlocks;
                    scanColumnNanosThisTick += result.elapsedNanos;
                    processed++;
                    snapshotProcessedThisTick.incrementAndGet();
                }
            } else {
                for (ColumnSnapshot snapshot : toProcess) {
                long processStarted = System.nanoTime();
                try {
                    scanColumn(snapshot, snapshot.blockX(), snapshot.blockZ());
                    processed++;
                    snapshotProcessedThisTick.incrementAndGet();
                } catch (RuntimeException failure) {
                    clearColumn(snapshot.blockX(), snapshot.blockZ());
                    PERF_LOG.log(System.Logger.Level.WARNING,
                            "Failed to process voxel snapshot at {0},{1}; column will be retried", snapshot.blockX(), snapshot.blockZ());
                } finally {
                    snapshotProcessingNanosThisTick.addAndGet(System.nanoTime() - processStarted);
                }
            }
            }
        } finally {
            preparedGeometryCache.clear();
        }
        if (pendingSnapshots.isEmpty() && pendingCaptures.isEmpty()) {
            if (processed > 0 && batchStartedNanos > 0L) processedSnapshotBatchStartedNanos = processedSnapshotBatchStartedNanos == 0L ? batchStartedNanos : Math.min(processedSnapshotBatchStartedNanos, batchStartedNanos);
            pendingSnapshotBatchStartedNanos = 0L;
        }
        return processed;
    }

    /** Returns and clears the oldest capture timestamp for the last fully processed batch. */
    public long consumeProcessedSnapshotBatchStartedNanos() {
        long started = processedSnapshotBatchStartedNanos;
        processedSnapshotBatchStartedNanos = 0L;
        return started;
    }

    public int pendingSnapshotCount() { return pendingSnapshots.size() + pendingCaptures.size(); }

    /** Conservative estimate for a queued capture that has not been materialized into a snapshot yet. */
    static final long ESTIMATED_PENDING_CAPTURE_BYTES = 2L * 1024L * 1024L;

    /** Heap bytes currently retained by queued section snapshots and pending captures. */
    public long pendingSnapshotBytes() {
        long bytes = (long) pendingCaptures.size() * ESTIMATED_PENDING_CAPTURE_BYTES;
        for (ColumnSnapshot snapshot : pendingSnapshots)
            bytes = saturatingAddNonNegative(bytes, snapshot.estimatedRetainedBytes());
        return bytes;
    }

    /** Adds non-negative retained-byte estimates without allowing a signed-long wraparound. */
    static long saturatingAddNonNegative(long left, long right) {
        long a = Math.max(0L, left);
        long b = Math.max(0L, right);
        return b > Long.MAX_VALUE - a ? Long.MAX_VALUE : a + b;
    }

    /**
     * Backpressure: the queue is full when it reaches the configured pending-snapshot limit (mobile-safe capped)
     * or when the queued section bytes plus one more section would exceed {@code memoryBudgetMb}.
     * An empty queue never reports full, so a single oversized section still makes forward progress.
     */
    public boolean pendingQueueAtCapacity(dev.softraced.config.SoftracedConfig ext) {
        int count = pendingSnapshots.size() + pendingCaptures.size();
        if (count >= ext.effectivePendingSnapshotLimit()) return true;
        if (count == 0) return false;
        long budget = ext.memoryBudgetBytes();
        long queued = pendingSnapshotBytes();
        return wouldExceedPendingSnapshotBudget(queued, ESTIMATED_PENDING_CAPTURE_BYTES, budget);
    }

    /**
     * Returns true when admitting one more capture would exceed the retained-memory budget.
     * The empty-queue exception is handled by pendingQueueAtCapacity so one section can always progress.
     */
    static boolean wouldExceedPendingSnapshotBudget(long queuedBytes, long nextBytes, long budgetBytes) {
        if (budgetBytes <= 0L) return false;
        long queued = Math.max(0L, queuedBytes);
        return queued >= budgetBytes || Math.max(0L, nextBytes) > budgetBytes - queued;
    }

    /** True after a detached section-palette snapshot has been built by the CPU worker pool. */
    public boolean hasCompletedWorkerCapture() { return WORKER_CAPTURE_LOGGED.get(); }
    /** Total immutable geometry-preparation tasks submitted to the bounded CPU pool. */
    public long geometryPreparationTaskCount() { return geometryPreparationTaskCount; }
    /** Total aligned snapshot scans dispatched as independent bounded CPU tasks. */
    public long parallelSnapshotScanTaskCount() { return parallelSnapshotScanTaskCount; }

    private Info[] prepareSnapshotInfo(ColumnSnapshot snapshot) {
        Info[] prepared = new Info[snapshot.uniqueStateCount() + 1];
        prepared[0] = infoForData(snapshot.describeIndex(-1));
        for (int id = 0; id < snapshot.uniqueStateCount(); id++)
            prepared[id + 1] = infoForData(snapshot.describeIndex(id));
        return prepared;
    }

    private static boolean disjointAlignedColumns(List<ColumnSnapshot> snapshots) {
        Set<Long> seen = new HashSet<>();
        for (ColumnSnapshot snapshot : snapshots) {
            if (((snapshot.blockX() | snapshot.blockZ()) & 7) != 0
                    || !seen.add(columnKey(snapshot.blockX(), snapshot.blockZ()))) return false;
        }
        return true;
    }

    /** Enables deferred snapshot processing when a coordinator worker is installed by the loader adapter. */
    public void setAsyncSnapshotProcessing(boolean enabled) { asyncSnapshotProcessing = enabled; }


    /** Light only: used for held items every tick, so it must not build geometry or touch the palette. */
    private SceneState.LightRec templateFor(BlockData d) { return d.air() ? null : lightFor(d); }

    private static final Map<String, float[]> DYES = Map.ofEntries(
            Map.entry("white", new float[]{.95f, .95f, .95f}), Map.entry("orange", new float[]{.85f, .45f, .1f}), Map.entry("magenta", new float[]{.7f, .2f, .7f}),
            Map.entry("light_blue", new float[]{.3f, .55f, .85f}), Map.entry("yellow", new float[]{.9f, .85f, .2f}), Map.entry("lime", new float[]{.45f, .8f, .15f}),
            Map.entry("pink", new float[]{.9f, .5f, .65f}), Map.entry("gray", new float[]{.3f, .3f, .3f}), Map.entry("light_gray", new float[]{.6f, .6f, .6f}),
            Map.entry("cyan", new float[]{.1f, .55f, .6f}), Map.entry("purple", new float[]{.5f, .2f, .75f}), Map.entry("blue", new float[]{.2f, .25f, .8f}),
            Map.entry("brown", new float[]{.45f, .3f, .15f}), Map.entry("green", new float[]{.25f, .45f, .15f}), Map.entry("red", new float[]{.8f, .15f, .15f}),
            Map.entry("black", new float[]{.08f, .08f, .08f}));

    /**
     * RGB attenuation tint for glass, in linear-light space. Prefer the block state's
     * actual Minecraft map colour so modded glass and custom dye variants do not
     * collapse to the vanilla name table. The table is only a fallback for adapters
     * that cannot provide a map colour.
     */
    /** Beer-Lambert absorption coefficients (inverse blocks), tinted by the fluid's linear map colour. */
    static float[] waterAbsorptionCoefficients(BlockData data) {
        float[] tint = data.mapColor() >= 0 ? linRgb(data.mapColor()) : new float[]{0.06f, 0.18f, 0.75f};
        float peak = Math.max(tint[0], Math.max(tint[1], tint[2]));
        if (!(peak > 1e-5f)) return new float[]{0.24f, 0.20f, 0.025f};
        return new float[]{
                0.025f + 0.22f * (1f - tint[0] / peak),
                0.025f + 0.22f * (1f - tint[1] / peak),
                0.025f + 0.22f * (1f - tint[2] / peak)
        };
    }

    /** Waterlogged solids keep their collision geometry; their embedded fluid is not a full fluid voxel. */
    private static boolean isWaterlogged(String stateKey) {
        return stateKey != null && (stateKey.contains("waterlogged=true") || stateKey.contains("fluidlogged=true"));
    }

    static float[] glassTransmissionColor(BlockData data, String path) {
        if (path.equals("tinted_glass")) return new float[]{.15f, .15f, .15f};
        if (data.mapColor() >= 0) return linRgb(data.mapColor());
        for (var entry : DYES.entrySet()) {
            if (path.startsWith(entry.getKey() + "_stained_glass")) return entry.getValue().clone();
        }
        return null;
    }

    /**
     * Light colour (sRGB 0..1, brightest channel = 1) of an emitter that has no light definition: average of its texture face colours
     * (or the map colour), saturation boosted a little so glowing blocks keep their hue; orange when nothing is known.
     */
    static float[] emitterColour(BlockData d) {
        double r = 0, g = 0, b = 0; int n = 0;
        int[] fc = d.faceColors();
        if (fc != null && fc.length == 6) for (int c : fc) { r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++; }
        else if (d.mapColor() >= 0) { r = (d.mapColor() >> 16) & 255; g = (d.mapColor() >> 8) & 255; b = d.mapColor() & 255; n = 1; }
        if (n == 0) return new float[]{1f, 0.57f, 0.3f};
        float fr = (float) (r / n / 255.0), fg = (float) (g / n / 255.0), fb = (float) (b / n / 255.0);
        float m = Math.max(fr, Math.max(fg, fb));
        if (m < 0.02f) return new float[]{1f, 0.57f, 0.3f};
        fr /= m; fg /= m; fb /= m;
        float lum = 0.3f * fr + 0.59f * fg + 0.11f * fb;
        fr = Math.max(0f, lum + (fr - lum) * 1.25f); fg = Math.max(0f, lum + (fg - lum) * 1.25f); fb = Math.max(0f, lum + (fb - lum) * 1.25f);
        m = Math.max(fr, Math.max(fg, fb));
        return new float[]{fr / m, fg / m, fb / m};
    }

    /** Any positive vanilla/Forge/Fabric light-emission value is a valid source, including weak modded emitters. */
    static boolean shouldCreateAutomaticEmitter(int emission) { return emission > 0; }

    int paletteIdFor(String key) {
        Integer known = paletteIds.get(key);
        if (known != null) return known;
        int id = paletteIds.size() + 1;
        if (id >= SrLayout.MAX_PALETTE) {
            id = SrLayout.MAX_PALETTE - 1;
            paletteOverflowCount++;
        }
        paletteIds.put(key, id);
        return id;
    }

    private boolean needsGeometryPreparation(BlockData d) {
        if (d == null || d.air() || models.containsKey(d.key())) return false;
        String path = d.key().substring(d.key().indexOf(':') + 1);
        boolean lava = path.contains("lava") || path.contains("molten");
        boolean water = !lava && d.fluid() && !isWaterlogged(d.stateKey());
        boolean glass = path.contains("glass") || path.equals("ice") || path.equals("frosted_ice");
        int kind = (glass || water) ? (dev.softraced.config.SoftracedConfig.active().translucentBlockSync ? VoxelGrid.TRANSLUCENT : VoxelGrid.OPAQUE) : (lava || d.opaqueCube()) ? VoxelGrid.OPAQUE : VoxelGrid.AIR;
        return kind == VoxelGrid.AIR
                && ((d.boxes() != null && !d.boxes().isEmpty())
                    || PlantVoxelizer.supports(d.key()) || CutoutVoxelizer.supports(d.key()));
    }

    /** Pure CPU geometry preparation. It deliberately does not mutate palettes, shape tables, or the voxel grid. */
    private GeometryInput prepareGeometry(BlockData d) {
        if (d == null || d.air() || models.containsKey(d.key())) return EMPTY_GEOMETRY;
        String path = d.key().substring(d.key().indexOf(':') + 1);
        boolean lava = path.contains("lava") || path.contains("molten");
        boolean water = !lava && d.fluid() && !isWaterlogged(d.stateKey());
        boolean glass = path.contains("glass") || path.equals("ice") || path.equals("frosted_ice");
        int kind = (glass || water) ? (dev.softraced.config.SoftracedConfig.active().translucentBlockSync ? VoxelGrid.TRANSLUCENT : VoxelGrid.OPAQUE) : (lava || d.opaqueCube()) ? VoxelGrid.OPAQUE : VoxelGrid.AIR;
        int[] mask = null, overflowMask = null;
        if (kind == VoxelGrid.AIR && d.boxes() != null && !d.boxes().isEmpty()) {
            mask = ShapeRaster.rasterize(d.boxes());
            List<double[]> up = new ArrayList<>();
            for (double[] box : d.boxes()) if (box[4] > 1.0001)
                up.add(new double[]{box[0], Math.max(0, box[1] - 1), box[2], box[3], box[4] - 1, box[5]});
            if (!up.isEmpty()) overflowMask = ShapeRaster.rasterize(up);
        } else if (kind == VoxelGrid.AIR && PlantVoxelizer.supports(d.key())) {
            mask = PlantVoxelizer.mask(d.stateKey());
        } else if (kind == VoxelGrid.AIR && CutoutVoxelizer.supports(d.key())) {
            mask = CutoutVoxelizer.mask(d.key(), d.stateKey());
        }
        return new GeometryInput(mask, overflowMask);
    }

    /** Light emitted by a block: its definition if there is one, else an automatic emitter from its emission level. */
    private SceneState.LightRec lightFor(BlockData d) {
        SceneState.LightRec light = null;
        if (lightDefs != null) {
            var l = lightDefs.lookup(d.key(), d.stateKey());
            if (l != null) light = new SceneState.LightRec(0, 0, 0, 0, l.radius(), l.r(), l.g(), l.b(), l.intensity(), false, l.traced());
        }
        // Emitters without a definition (modded lights, unlisted blocks): coloured from the block's own texture colours instead of
        // staying dark (the pack replaces the lightmap block light by the traced one) or turning orange.
        if (light == null && shouldCreateAutomaticEmitter(d.emission()) && dev.softraced.config.SoftracedConfig.active().emissiveBlockSync) {
            float[] ec = emitterColour(d);
            light = new SceneState.LightRec(0, 0, 0, 0, 1.0f, ec[0], ec[1], ec[2], d.emission() * d.emission() * 0.87f, false, true);
        }
        return light;
    }

    private Info classify(BlockData d) { return classify(d, null); }

    private Info classify(BlockData d, GeometryInput preparedGeometry) {

        if (d.air()) return new Info(0, VoxelGrid.AIR, null);
        String path = d.key().substring(d.key().indexOf(':') + 1);
        int id = paletteIdFor(d.key());

        boolean lava = path.contains("lava") || path.contains("molten");
        boolean water = !lava && d.fluid() && !isWaterlogged(d.stateKey());
        boolean glass = path.contains("glass") || path.equals("ice") || path.equals("frosted_ice");
        int kind = (glass || water) ? (dev.softraced.config.SoftracedConfig.active().translucentBlockSync ? VoxelGrid.TRANSLUCENT : VoxelGrid.OPAQUE) : (lava || d.opaqueCube()) ? VoxelGrid.OPAQUE : VoxelGrid.AIR;

        SceneState.LightRec light = lightFor(d);

        // colour
        float r = .5f, g = .5f, b = .5f, opacity = 1f;
        if (d.mapColor() >= 0) { r = lin(((d.mapColor() >> 16) & 255) / 255f); g = lin(((d.mapColor() >> 8) & 255) / 255f); b = lin((d.mapColor() & 255) / 255f); }
        if (water) {
            float[] absorption = waterAbsorptionCoefficients(d);
            r = absorption[0]; g = absorption[1]; b = absorption[2];
            opacity = -1f; // Negative alpha marks Beer-Lambert fluid absorption in the existing palette ABI.
        } else if (isWaterlogged(d.stateKey())) {
            float[] absorption = waterAbsorptionCoefficients(d);
            r = absorption[0]; g = absorption[1]; b = absorption[2];
            opacity = -1f; // Negative alpha marks Beer-Lambert fluid absorption in the existing palette ABI.
        } else if (kind == VoxelGrid.TRANSLUCENT) {
            opacity = path.equals("glass") || path.equals("glass_pane") ? 0f : .7f;
            float[] glassTint = glassTransmissionColor(d, path);
            if (glassTint != null) { r = glassTint[0]; g = glassTint[1]; b = glassTint[2]; }
            if (path.equals("tinted_glass")) opacity = .9f;
        }

        // GeometryInput was rasterized on independent CPU workers for immutable snapshots.
        // Shape IDs and palette entries are still registered here, in deterministic order.
        GeometryInput geometry = preparedGeometry == null ? prepareGeometry(d) : preparedGeometry;
        int[] mask = geometry.mask();
        int[] overflowMask = geometry.overflowMask();
        int[] spillsOut = null;
        VoxModel model = models.get(d.key());
        if (model != null) {
            float[] avg = {r, g, b};
            int[][] cells = model.toCells(avg);
            int[] cc = model.cellCounts();
            mask = cells[0];
            if (cells.length > 1) {
                int pid = id;
                java.util.ArrayList<Integer> sp = new java.util.ArrayList<>();
                for (int iz = 0; iz < cc[2]; iz++) for (int iy = 0; iy < cc[1]; iy++) for (int ix = 0; ix < cc[0]; ix++) {
                    if (ix + iy + iz == 0) continue;
                    int[] cm = cells[(iz * cc[1] + iy) * cc[0] + ix];
                    if (ShapeRaster.isEmpty(cm)) continue;
                    int sid = grid.shapes.register(pid, cm);
                    if (sid != 0) { sp.add(ix); sp.add(iy); sp.add(iz); sp.add(sid); }
                }
                if (!sp.isEmpty()) spillsOut = sp.stream().mapToInt(Integer::intValue).toArray();
            }
            r = avg[0]; g = avg[1]; b = avg[2];
        }
        float er = 0, eg = 0, eb = 0;
        if (light != null) { float k = Math.min(light.intensity() * 0.02f, 8f); er = light.r() * k; eg = light.g() * k; eb = light.b() * k; }
        palette.set(id, r, g, b, opacity, er, eg, eb);
        // per-face colours: glue-supplied (texture averages) wins, otherwise the built-in table
        int[] fc = config.textureColors() ? d.faceColors() : null;
        if (fc != null && fc.length == 6) for (int f = 0; f < 6; f++) palette.setFace(id, f, lin(((fc[f] >> 16) & 255) / 255f), lin(((fc[f] >> 8) & 255) / 255f), lin((fc[f] & 255) / 255f));
        else if (FaceColors.TABLE.containsKey(d.key())) {
            int[] t = FaceColors.TABLE.get(d.key());
            palette.setFaces(id, linRgb(t[0]), linRgb(t[1]), linRgb(t[2]));
        }
        float[] mat = materials.lookup(d.key(), path, kind == VoxelGrid.TRANSLUCENT, config.textureColors() ? d.material() : null);
        palette.setMaterial(id, mat[0], mat[1]);
        int tint = config.tintFoliage() ? tintFor(path) : -1;
        if (tint >= 0) applyTint(id, path, tint, config.textureColors() && fc != null || FaceColors.TABLE.containsKey(d.key()));
        int overflowId = 0;
        if (overflowMask != null && !ShapeRaster.isEmpty(overflowMask)) overflowId = grid.shapes.register(id, overflowMask);

        if (mask != null && !ShapeRaster.isEmpty(mask) && kind != VoxelGrid.TRANSLUCENT) {
            if (ShapeRaster.isFull(mask)) kind = VoxelGrid.OPAQUE;
            else {
                int sid = grid.shapes.register(id, mask);
                if (sid != 0) return new Info(sid, VoxelGrid.PARTIAL, light, overflowId, spillsOut);     // blockId of a PARTIAL voxel is its shape id
            }
        }
        return new Info(id, kind, light, 0, spillsOut);
    }

    /**
     * Non-collidable blocks that should still be voxelised from their visual outline (signs, heads, banners, torches...).
     * Cross-shaped plants are handled by {@link PlantVoxelizer}.
     */
    public static boolean wantsOutline(String key) {
        String p = key.substring(key.indexOf(':') + 1);
        return p.contains("sign") || p.contains("head") || p.contains("skull") || p.contains("banner") || p.contains("torch") || p.contains("lantern")
                || p.contains("candle") || p.contains("button") || p.equals("lever") || p.contains("pressure_plate") || p.contains("campfire") || p.contains("bell")
                || p.contains("rail") || p.contains("ladder") || p.contains("carpet") || p.contains("pot") || p.contains("chain") || p.contains("end_rod");
    }

    private static float[] linRgb(int c) { return new float[]{lin(((c >> 16) & 255) / 255f), lin(((c >> 8) & 255) / 255f), lin((c & 255) / 255f)}; }

    /** Fixed plains-like biome tint (sRGB) for grass and leaves; Minecraft's real per-biome colour is not sampled. -1 = not tinted. */
    static int tintFor(String path) {
        if (path.equals("grass_block") || path.equals("short_grass") || path.equals("tall_grass") || path.equals("fern") || path.equals("large_fern")
                || path.equals("sugar_cane")) return 0x79C05A;
        if (path.equals("oak_leaves") || path.equals("jungle_leaves") || path.equals("acacia_leaves") || path.equals("dark_oak_leaves")
                || path.equals("mangrove_leaves") || path.equals("vine") || path.equals("lily_pad")) return 0x59AE30;
        if (path.equals("birch_leaves")) return 0x80A755;
        if (path.equals("spruce_leaves")) return 0x619961;
        return -1;
    }

    /** Multiplies the (grey) texture colours by the tint; without texture data the tint itself becomes the colour. Grass blocks are tinted on top only. */
    private void applyTint(int id, String path, int tint, boolean haveFaces) {
        float[] t = linRgb(tint);
        palette.applyTint(id, t, path.equals("grass_block"), haveFaces);
    }

    private static float lin(float c) { return (float) Math.pow(c, 2.2); }

    // ------------------------------------------------------------------ .vox export
    /** Exports the (2r+1)^3 region around the centre as a MagicaVoxel model (block resolution; partial blocks become full voxels). */
    public byte[] exportVox(WorldView world, int cx, int cy, int cz, int radius) {
        int r = Math.max(1, Math.min(127, radius));
        VoxModel m = new VoxModel();
        m.sizeX = m.sizeY = m.sizeZ = 2 * r + 1;
        List<Integer> colors = new ArrayList<>();
        for (int x = -r; x <= r; x++) for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) {
            int wy = cy + y;
            if (wy < world.minY() || wy >= world.maxYExclusive()) continue;
            Info i = info(world, world.stateAt(cx + x, wy, cz + z));
            if (i.kind() == VoxelGrid.AIR) continue;
            int pid = i.kind() == VoxelGrid.PARTIAL ? grid.shapes.paletteId(i.id()) : i.id();
            int c = rgb(pid);
            int idx = colors.indexOf(c);
            if (idx < 0) { if (colors.size() < 255) { colors.add(c); idx = colors.size() - 1; } else idx = nearest(colors, c); }
            m.voxels.add(new int[]{x + r, z + r, y + r, idx + 1});          // MagicaVoxel is Z-up: vox Z = Minecraft Y
        }
        for (int i = 0; i < colors.size(); i++) m.palette[i] = 0xFF000000 | (((colors.get(i) & 255) << 16) | (colors.get(i) & 0xFF00) | ((colors.get(i) >> 16) & 255));   // ABGR
        return VoxFormat.write(m);
    }

    private int rgb(int pid) {
        int r = Math.round((float) Math.pow(Math.min(1, palette.colorOpacity[pid * 4]), 1 / 2.2) * 255), g = Math.round((float) Math.pow(Math.min(1, palette.colorOpacity[pid * 4 + 1]), 1 / 2.2) * 255),
            b = Math.round((float) Math.pow(Math.min(1, palette.colorOpacity[pid * 4 + 2]), 1 / 2.2) * 255);
        return (r << 16) | (g << 8) | b;
    }

    private static int nearest(List<Integer> colors, int c) {
        int best = 0; long bd = Long.MAX_VALUE;
        for (int i = 0; i < colors.size(); i++) {
            int o = colors.get(i);
            long dr = ((o >> 16) & 255) - ((c >> 16) & 255), dg = ((o >> 8) & 255) - ((c >> 8) & 255), db = (o & 255) - (c & 255);
            long d = dr * dr + dg * dg + db * db;
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }
}
