# Softraced CPU multithreading

## Snapshot-based scan pipeline

The client thread is the only thread that reads live Minecraft world state. For each scheduled 8×8 column it captures a bounded immutable snapshot containing:
- primitive position/state-index data and opaque local state tokens (no BlockState, ClientLevel, block entity, or other Minecraft object is passed to workers);
- deep-copied BlockData descriptions, including collision boxes, face colours, and material values;
- a one-block west/north halo used by multi-block-model spill checks;
- the world-window generation used to reject stale work after dimension changes, window shifts, or resets.

The low-priority coordinator drains these snapshots while holding the shared engine lock. It prepares geometry and preclassifies each snapshot's unique immutable block descriptions before dispatch. When a batch contains distinct, 8-aligned 8×8 columns, the bounded CPU pool scans those columns concurrently in cache-local y/z/x order. Each worker owns its column's voxel bricks and local dirty-range/version counters; brick-slot allocation and recycling are synchronized, then the coordinator merges counters and light records after the workers join. Overlapping or unaligned batches retain the serial path. Full SSBO snapshots and incremental dirty-buffer payloads are then packed through the same bounded pool. Dirty face, shape, brick-index, occupancy, block-ID, and palette payloads are independent tasks; dirty ranges are claimed before dispatch, and uploaded-version counters advance only after the complete task batch succeeds. The render thread continues to own Iris/Oculus/Vitrail lifecycle calls and all graphics API uploads.

This moves the expensive pure engine work after world capture off the client/render thread without ever reading the live world from a worker. The snapshot queue defaults to 16 columns; Fabric and Vitrail allow a configured limit of 1–64, while Forge and NeoForge use a fixed limit of 16. Fabric/Vitrail mobile safe mode caps the queue at 8. When the queue is full, new scan columns are deferred and revisited by the rolling cursor.

## Worker policy

- Coordinator thread: daemon, below-normal priority, paced at 50 ms.
- CPU work pool: automatic sizing uses 1 worker on 1–4 available processors, 2 on 5–6, 3 on 7–8, and 4 on 9 or more. The configured cap can request 1–8 workers; Fabric/Vitrail mobile safe mode caps it at 1. Core workers stay warm for the process lifetime, while lifecycle gates prevent task submission when Softraced integration is inactive. Snapshot capture, immutable geometry preparation, aligned column scans, and independent full/dirty SSBO payloads use this same bounded pool; no nested worker-pool waits are introduced.
- Packing queue: the shared production pool is bounded at 128 tasks. Standalone/test pools default to 32. Saturation uses caller-runs backpressure only from the coordinator, never from the render thread.
- Snapshot queue: 16 columns by default; Fabric/Vitrail can configure 1–64, while Forge/NeoForge are fixed at 16. Fabric/Vitrail mobile safe mode caps the configured limit at 8.
- Snapshot descriptions are copied and deduplicated on the client thread. Worker jobs only receive Softraced-owned immutable values and opaque local tokens.
- A shared engine lock serializes snapshot capture, engine mutation, worker processing, and packing.
- A stop request retains ownership of an active coordinator until its current job exits; restart requests during that interval do not create a second coordinator. A queued job is skipped if stop was requested before the worker acquires the engine lock.
- Coordinator job failures are retained for diagnostics; fatal JVM `Error`s still terminate the worker and release its lifecycle state.
- Results from a previous window/world generation are discarded.
- Task result order is deterministic; failed packing tasks fail the batch rather than publishing partial SSBO data.
- Pool scheduling is automatic while an eligible Softraced lighting mode is active. The legacy `multiThread` JSON key is retained for compatibility but ignored. `SR_LIGHTING_MODE=0` stops scanning and SSBO uploads; BASIC and ReSTIR both use the CPU pipeline.

## Thread ownership invariants

| Operation | Thread |
| --- | --- |
| Minecraft world reads and BlockState-to-BlockData description | Client/game thread |
| Snapshot description classification and shape registration | Softraced coordinator worker under engine lock |
| Geometry preparation and immutable snapshot capture | Softraced CPU worker pool; worker inputs contain no live Minecraft state |
| Disjoint aligned snapshot scans and voxel-grid mutation | Softraced CPU worker pool under engine lock; per-column writes and dirty metadata merge after join |
| Full and dirty-range SSBO byte-buffer packing | Softraced CPU worker pool under engine lock; independent payloads execute concurrently |
| Iris/Oculus/Vitrail holder discovery and lifecycle | Render thread |
| SSBO / GPU buffer writes | Render thread |
| GPU compute execution | GPU / shader pipeline |

No worker task may call Minecraft world APIs, resource managers, OpenGL, Vulkan, RenderSystem, Iris, Oculus, or Vitrail APIs.

## Validation and remaining work

Core self-tests validate snapshot token isolation, deep copies of mutable geometry/material arrays, halo dimensions, generation tags, bounded task-pool construction, concurrent worker execution, deterministic result order, packed-buffer layouts, and full-versus-incremental dirty-packing behavior across Fabric, Forge, NeoForge, and Vitrail.

The Fabric test source set provides `./gradlew benchmarkColumnSnapshots`, a synthetic-world microbenchmark that compares compact 8×8 capture with the 9×9 halo layout. All four loader cores also emit rolling 120-tick snapshot-pipeline telemetry: per-tick client-thread capture-work p50/p95/p99, per-tick CPU snapshot-processing p50/p95/p99, average processed snapshots per tick, and the maximum pending-queue depth observed in the window. `SrEngine.parallelSnapshotScanTaskCount()` exposes the cumulative number of independent aligned scans dispatched to the pool. Capture and processing counters use atomic accumulation because capture and worker processing may run on different threads. The runtime values must be collected in actual scenes before making performance claims; no physical-GPU or in-game CPU speedup is claimed from Java compilation alone.

### CI dirty-SSBO packing benchmark

The Fabric 26.3 synthetic direct-buffer benchmark (benchmarkVoxelUploads, 6,144 slots, 15 iterations; historical GitHub Actions workflow run #878) measured these packing results:

| Changed slots | Dirty bytes saved vs full | Full pack p50 | Dirty pack p50 |
| ---: | ---: | ---: | ---: |
| 1% | 99.0% | 2.413 ms | 0.065 ms |
| 5% | 95.0% | 2.415 ms | 0.146 ms |
| 10% | 90.1% | 2.363 ms | 0.293 ms |
| 25% | 75.2% | 2.350 ms | 0.595 ms |
| 50% | 0.8% | 2.392 ms | 2.402 ms |
| 100% | 0.7% | 2.331 ms | 2.336 ms |

This confirms that dirty-range packing is especially effective for sparse updates. At high change density, fragmented ranges approach the full-buffer byte count and the CPU packing advantage disappears. These are synthetic CPU/direct-buffer measurements, not GPU timings or in-game frame-time results. Next performance work should compare aggregate dirty-byte fallback thresholds against real scene telemetry before changing the current policy. The synthetic benchmark reports capture p50/p95, world-state reads, captured cells, and the exact primitive payload of the per-cell `int[]` and `float[]` arrays. The byte count excludes JVM headers, object references, copied `BlockData`, and allocator effects; synthetic timings are not representative of Minecraft frame time.

All five uploader source sets (Fabric, Fabric 1.21.11, Forge, NeoForge, and Vitrail) also report a rolling 120-upload publication-to-render-upload queue-delay p50/p95/p99 and average. When pending batches are merged, the oldest publication timestamp is retained so the metric includes the wait experienced by the oldest carried update. This is CPU-side handoff latency ending when the render thread begins upload submission; it does not measure GPU execution or fence completion. The full snapshot pipeline's real-scene performance still needs measurement. They additionally report a rolling 120-sample oldest-snapshot-capture-to-render-upload-submission latency p50/p95/p99 and mean. The engine timestamps the first capture in a pending snapshot batch, carries that timestamp through completed worker processing and throttled packing, and preserves the oldest timestamp when packed updates are coalesced. This end-to-end metric includes snapshot processing, worker/packing delay, pending-upload wait, and CPU-side upload submission start; it does not measure GPU execution, GPU completion, or presentation latency. The capture timestamp is consumed only when a packed update is produced, so throttled/no-op preparation does not discard it. Capture time remains on the client thread; classification, shape rasterization, grid mutation, and packing move to workers. Record client-thread capture p50/p95/p99, worker processing p50/p95/p99, queue depth, frame-time p50/p95/p99, and end-to-end scan-to-upload latency on identical in-game scenes.

MobileGL/MobileGlues and Vulkan still require in-game testing. The renderer upload path remains on the render thread to preserve compatibility constraints.
