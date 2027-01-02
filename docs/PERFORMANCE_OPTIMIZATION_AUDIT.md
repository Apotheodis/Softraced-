# Performance optimization audit

This audit separates low-risk allocation and invalidation fixes from changes that require GPU-driver measurements or broader uploader redesign.

## Implemented

- **Conditional column halo:** ordinary 8×8 column snapshots omit the one-block neighbour halo; the 9×9 capture is retained when multi-block models need spill checks. The snapshot remains immutable and Minecraft-object-free on worker threads. (Merged with the water transport work.)
- **Shape deduplication:** shape masks use compact content-addressed keys. The key stores a cached array hash and compares the full mask, so collisions cannot merge different shapes. This avoids constructing a large `Arrays.toString` representation for every registration.
- **Window-shift scratch reuse:** the sparse voxel grid retains its previous-index, shifted-index, used-slot, and retained-slot scratch arrays. Whole-brick origin shifts no longer allocate those arrays on every movement.
- **Tint upload invalidation:** biome tint mutations now go through `BlockPalette.applyTint`, incrementing palette and face-colour versions. Incremental uploads therefore observe changes to both SSBO payloads.
- **Parallel voxel snapshot scans:** distinct aligned 8×8 columns are preclassified on the coordinator and then scanned concurrently in cache-local y/z/x order. Workers own their column bricks and collect local dirty metadata; brick allocation/recycling stays synchronized, and versions/light records merge after join. Overlapping or unaligned batches use the serial path.

## Preserved constraints

- Keep the existing per-buffer dirty-range uploader and its merge behavior. Do not replace it with full-buffer uploads merely to simplify version tracking.
- Do not change SSBO bindings, strides, buffer sizes, palette IDs, or shader ABI for these optimizations.
- Keep Fabric, Forge, NeoForge, and Vitrail implementations and offline tests in parity.

## Deferred pending measurement or separate design

- Further dirty-range coalescing and upload batching should be driven by measured bytes uploaded, call count, and frame-time impact on actual renderers.
- More aggressive object pooling should be evaluated against retained-memory cost and thread ownership before adoption.
- ReSTIR water reflection/refraction needs a receiver-independent proposal and correct reservoir weighting; it must not place receiver-dependent visibility or endpoints in reusable reservoir payloads.
- MobileGL and MobileGlues performance/compatibility remain unverified until real-device captures are available.

## Validation

CI covers shader compilation, offline CPU/packed-buffer parity tests, and the supported loader build profiles. The parallel scan has been compile-checked across all four loader cores, but no in-game CPU speedup has been measured. CI does not certify runtime rendering, mobile GPU performance, thermal behavior, or driver-specific synchronization.
