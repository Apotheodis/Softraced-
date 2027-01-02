# Softraced Development Roadmap

Softraced is intended to be a standalone replacement for Photonics. The
development work below is ordered to improve correctness before expanding
features or adding larger performance changes.

## 1. Foundation and compatibility

**Status: in progress**

- [x] Keep installation and game-directory discovery launcher-independent; do not hard-code a specific launcher's instance layout.
- [x] Add shared GLES/translation-layer detection to the Fabric 1.21.11 and 26.3 OpenGL timestamp adapters. MobileGL/MobileGlues/ANGLE contexts disable desktop timestamp queries without interrupting shader dispatch.
- [x] Audit all loader integrations for graphics capability assumptions and ensure unsupported optional profiling paths fail open. Fabric 1.21.11/26.3, Forge/Oculus, and NeoForge/Iris disable only optional desktop timing on GLES-backed contexts; Vitrail keeps its independent Vulkan path. Forge query-ring initialization now rolls back partially allocated IDs if allocation fails.
- [ ] Validate the actual shader pipeline on MobileGL and MobileGlues; CI and string-based capability tests do not establish rendering compatibility.
- [x] Define a launcher/runtime test matrix and repeatable pass criteria in `docs/MOBILE_RENDERER_TEST_MATRIX.md`.
- [ ] Execute the matrix on desktop OpenGL, MobileGL, and MobileGlues hardware; record actual logs and runtime outcomes before declaring support.

- [x] Add and verify Minecraft 1.21.11 support. The Fabric foundation profile
  compiles to Java 21 bytecode and is verified in CI using the Java 25 Loom
  build runtime.
- [x] Confirm loader integration and Gradle dependency compatibility. Forge,
  NeoForge, Fabric 26.3, Fabric 1.21.11, and Vitrail builds and self-tests run
  in CI.
- [x] Compile the active Softraced compute shaders in CI with `glslangValidator`.
  This catches GLSL syntax and declaration-order errors; graphics-driver and
  in-game validation are still required.
- [x] Replace legacy light-definition compatibility with the native Softraced
  format for both bundled pack lights and user overrides.

## 2. Rendering correctness

### ReSTIR direct lighting

- [x] Reject spatial and disocclusion reservoir candidates across current-frame material-class and linear-albedo boundaries (0.08 maximum-channel delta).

### ReSTIR GI

The current ReSTIR GI implementation is one-bounce. Improve it in stages:

1. [x] Validate and fix reservoir weights and normalization. GI M-cap storage now rescales W to preserve aggregate reuse weight.
2. [x] Complete temporal and spatial receiver validation: GI history reuse checks depth and normal, spatial/disocclusion reuse rejects receiver material-class and linear-albedo boundaries (0.08 maximum-channel delta), and the CPU reference now matches the shader's 0.85 normal threshold with boundary regressions. Runtime image/temporal-stability validation remains pending.
3. [x] Remove the arbitrary bounds from the area-to-solid-angle Jacobian. The shader and all four loader CPU references now preserve the exact positive ratio `(cosNew / distanceNew²) / (cosOld / distanceOld²)` and reject only degenerate or back-facing mappings. Regression cases explicitly retain raw factors of 16 and 4/49 so a future clamp is caught. Runtime scene-distribution measurement and image validation remain required.
4. [x] Reduce temporal GI ghosting by confidence-weighting temporal and reprojected spatial reservoirs with their source-pixel motion; runtime image validation remains pending.
5. [x] Add deterministic RGB energy checks for candidate-order invariance, linear radiance scaling, and the single-candidate reservoir estimator; tests run in all loader profiles. Runtime image/energy validation remains pending.
6. [x] Add a deterministic CPU reference comparing uniform and PDF-corrected power proposals; the mixed proposal retains a uniform floor and demonstrates lower variance on a synthetic colored-light set.
7. [x] Implement the PDF-corrected power proposal in the GPU light-sampling path. A compact per-scene CDF/PDF is packed into the existing light flags; ReSTIR direct and one-bounce blocklight RIS use the stored PDF. Runtime GPU profiling and visual validation remain pending.
8. [x] Add a deterministic CPU reference for receiver-dependent unshadowed RGB contribution (distance, range attenuation, and surface orientation), PDF normalization, estimator convergence, and comparison against the scene-wide proposal.
9. [x] Implement an experimental receiver-aware GPU proposal for the first ReSTIR direct candidate per pixel. It uses one streaming traversal with weighted-reservoir sampling plus an exact 10% uniform mixture; the selected candidate's exact mixture PDF corrects its RIS weight. Remaining candidates retain the scene-wide CDF proposal, and a compile-time switch plus degenerate fallback preserve the baseline.
10. [x] Extend the CPU reference to verify the streaming mixture's exact selected PDF, empirical sampling frequencies, active-slot gaps, and normalization. GLSL compilation and runtime visual/performance validation are still required.
11. Profile the receiver-aware GPU path against the current scene-wide CDF proposal before enabling it by default. Record GPU time, candidate count, active light count, and resolution; retain a low-cost fallback if the proposal overhead exceeds its variance benefit.
12. Add better importance sampling and indirect-light sampling.
13. [x] Implement receiver-material-aware ReSTIR GI candidate sampling: weight the reservoir proposal by the destination receiver's linear RGB albedo while keeping reservoir radiance unalbedoed for the existing single downstream composite multiply. Four-loader CPU references verify chromatic preference, white-albedo baseline parity, candidate-order invariance, and exact unbiased RGB expectation. GPU profiling and rendered-image validation remain pending.
14. Improve emissive surface handling.
15. [x] Improve disocclusion recovery (Wave 8A, `!33`): direct and GI ReSTIR detect disoccluded, zero-weight, reactive, and low-`M` pixels, widen the spatial search (1.45x direct, up to 24 px GI, normal-edge-clamped) with stratified ring taps while keeping depth, normal (>= 0.85), material-class, and 0.08 linear-albedo rejection `[VERIFIED SPIR-V + headless Fabric 26.3]`.
16. [x] Add fresh-only ReSTIR GI water-path endpoints bounded to four fluid interfaces. A combined water/opaque trace finds the first interface, the water path reuses that first hit, and a reserved metadata marker excludes water endpoints from temporal, spatial, disocclusion, and stored-reservoir reuse; selected fresh water samples skip destination visibility because path radiance already includes interface and absorption attenuation. Receiver-independent reusable water GI remains future work.

Multi-bounce indirect illumination should be added only after the
single-bounce implementation is visually and numerically stable.

### Temporal filtering

- [x] Improve motion-weighted history reuse (Wave 8A, `!33`): `srMotionHistoryConfidence` adds a 0.35 px sub-pixel deadzone and smooth fast-pan decay, plus a `cameraCut` guard `[VERIFIED]`.
- [x] Encode a reactive-history bit for wind-deformed foliage, simulated water displacement, block entities, entities, and transient particles; reject temporal direct, GI, and SVGF reuse for these surfaces when previous object-space geometry is unavailable.
- [x] Preserve receiver depth and normal validity (Wave 8A, `!33`): `srDepthIsValid` / `srNormalIsValid` reject NaN/Inf depths, zero-length normals, and sky pixels `[VERIFIED]`.
- [x] Reuse direct-reservoir metadata where it remains valid (Wave 8A, `!33`): packed world normals in `sr_res_image` are reused across light-epoch changes and spatial taps `[VERIFIED]`.
- [x] Remove unnecessary or stale image bindings (Wave 8A, `!33`): `image.sr_gres_image` is gated to `SR_LIGHTING_MODE == 2`, so BASIC/Mobile uses 8 Softraced images (<= 8) and ReSTIR stays at 15-16 (<= 16) `[VERIFIED]`.
- [x] Retain ping-ponged linear-albedo and material-code history; reject temporal reuse when either changes.
- [x] Complete three iterative à-trous filtering passes using temporal moments
  and variance-guided multi-scale weighting.
- [x] Reject current-frame material-class and linear-albedo boundaries in the
  initial spatial filter, its variance estimate, and both later à-trous passes.
- [x] Cache each pass's center-pixel material signature once per invocation to
  avoid refetching it for every spatial neighbor; candidate checks and thresholds
  remain unchanged.

## 3. Full SVGF filtering

- [x] Retain temporal luminance moments for direct and GI histories.
- [x] Use variance-guided multi-scale spatial weighting.
- [x] Add material/albedo history with per-frame ping-pong, material-code checks, and albedo-change rejection.
- [x] Add three iterative à-trous denoising passes at dilation 1, 2, and 4.
- Tune filter settings for low-, medium-, and high-performance hardware.
- Validate contact shadows and fine geometry.

## 4. Advanced global illumination

- Improve single-bounce sampling and energy stability.
- Introduce multi-bounce indirect illumination.
- Add Russian roulette path termination.
- Improve secondary-bounce sampling.
- Improve handling of colored indirect light.

## 5. Voxelization and materials

Improve the existing voxel representation with:

- More accurate block state handling.
  - [x] Match state-specific light definitions to canonical keys on Fabric 1.21.11.
- [x] Crossed-plane voxelization for common non-collidable plants.
- [x] State-aware tall and double-plant halves.
- Per-voxel material properties.
- [x] Colored glass transmission: use each block state's Minecraft map colour as a linear-RGB attenuation tint, so modded/custom glass variants retain their hue; retain the vanilla dye table only when a map colour is unavailable. CPU transmittance regression tests cover modded map-coloured glass and the dye fallback across all loaders.
- [x] Advance every axis tied at the same voxel boundary in opaque tracing, colored-glass transmittance, and 16³ partial-block traversal. Use a one-float-ULP tie bound and recompute block-boundary times from the original ray origin to avoid accumulated stepping error. CPU, packed-buffer mirror, and all shader-pack copies stay synchronized; edge/corner and distinct long-distance near-tie regressions run in all loader profiles.
- [x] Water transport: state-aware per-voxel fluid heights, bilinear flow-surface reconstruction from neighboring same-fluid cells, analytic ray/top-surface intersections, surface-normal Fresnel incidence, Beer-Lambert absorption, Snell refraction, total internal reflection, and a bounded four-interface GI path. Waterlogged solids retain their collision geometry. CPU, packed-buffer reference, and all shader copies use the same neighborhood rule without changing the SSBO ABI. ReSTIR GI keeps receiver visibility/transmittance out of reusable payloads; fresh four-interface water endpoints are marked non-reusable and excluded from temporal/spatial/disocclusion/stored-reservoir reuse, while receiver-independent reusable water endpoints remain a separate future estimator.
- Foliage and cutout handling.
- [x] State-aware vine face masks and lower/upper tall-seagrass masks.
- Emissive blocks and custom light sources.
- Animated block and entity updates.
- Better support for complex block geometry.
- [x] **Wave 9:** `VoxelShape`-aware partial-block light occlusion on all 4 loaders: solid-render blocks whose shape does not fill the cube are voxelized as partial geometry instead of full opaque occluders, cached per `BlockState`.
- `Custom .vox` models that retain individual voxel material properties rather
  than relying on averaged model colors in rendering paths.

## 6. Direct-light selection

Replace the brightness-and-distance-only light selection assumptions with a
combined importance metric covering:

- [x] Approximate unshadowed irradiance using emitted intensity, color, emitter
  size, distance attenuation, and a soft influence-range weighting.
- [x] Deterministic tie-breaking to keep equal-score selections stable.
- [x] Add deterministic CPU reference coverage for receiver contribution, distance/range attenuation, surface orientation, PDF normalization, and PDF-corrected estimator convergence. This does not yet change runtime sampling.
- Estimated contribution to the current pixel in the GPU proposal.
- Distance and attenuation in the GPU proposal.
- Surface orientation in the GPU proposal.
- Light visibility.
- Temporal stability.
- Light-source size.
- Emitted intensity.

### Receiver-aware GPU proposal implementation

The CPU reference is the correctness oracle; the runtime implementation must
remain PDF-corrected and must not add a per-frame CPU readback or expand the
existing scene SSBO layout without a demonstrated need.

Implementation requirements:

- Build the proposal from a cheap per-receiver proxy for unshadowed RGB
  contribution using the same range, attenuation, emitter-radius, and
  positive-`N·L` terms as the shader target.
- Keep a nonzero uniform mixture so every active light remains sampleable,
  including lights whose proxy target is zero or numerically invalid.
- Return the exact selected-light PDF and use it in the candidate weight.
  Never use the proxy score itself as the PDF or as an uncorrected multiplier.
- Preserve stable light-slot identity, temporal reservoir reuse, handheld
  scaling, and existing visibility/transmittance handling.
- [x] Add separate main/offhand enchantment-glint light contributions for held light-emitting block items; preserve native light color, use independent stable slots, and snapshot glint flags on the client thread.
- Bound work for the 512-slot maximum. Evaluate a tile/cluster proposal or
  another shared-work design before adopting a full per-pixel scan; avoid
  multiplying a 512-light scan by every candidate at every full-resolution pixel.
- Keep the current scene-wide PDF-corrected proposal available as a runtime
  fallback and A/B baseline until GPU measurements and image comparisons pass.

## 7. Performance and scalability

Softraced should scale across low-, medium-, and high-performance GPUs:

- Better sparse voxel-brick allocation.
- Faster incremental voxel updates.
- [x] Track independent dirty versions for face colours, shape masks, brick indices, occupancy, block IDs, and material palettes across all loaders; pack and submit only SSBOs whose source data changed.
- [x] Track dirty brick-index cells and whole voxel slots; coalesce them into bounded byte ranges for OpenGL, RenderPearl, and Vulkan uploads, with a 50% full-buffer fallback when the dirty span is broad. Face colours, shapes, and material palettes still use whole-buffer updates.
- [x] Add a deterministic full-buffer versus dirty-range voxel SSBO benchmark for 0–100% changed-slot workloads, mixing brick removals and retained-brick edits. It verifies byte-for-byte destination equivalence and reports packing/copy p50, total p95, bytes transferred, operation counts, and host-copy throughput; CI archives the CSV. This is a CPU/direct-buffer simulation, not a GPU-driver benchmark.
- [x] Asynchronous scene uploads: CPU snapshot preparation is queued off-thread; graphics API writes remain on the render thread.
- [x] Parallelize dirty SSBO packing across the bounded CPU worker pool for all five uploader source sets. Independent face, shape, brick-index, occupancy, block-ID, and palette payloads are prepared concurrently; dirty-range ownership is claimed before dispatch and uploaded versions are committed only after the complete task batch succeeds. Render-thread GPU writes remain unchanged. Runtime performance benefit still needs device captures.
- [x] Capture compact 8×8 immutable column snapshots when no multi-block model spill checks are registered; retain the 9×9 west/north halo when required. Preserve per-voxel fluid-height capture and worker-safe snapshot semantics in all four loader profiles.
- [x] Add a repeatable synthetic-world capture benchmark comparing compact and halo snapshots, including client-thread capture p50/p95, world-state reads, and exact per-cell primitive-array payload; this is a controlled microbenchmark, not a real-scene frame-time measurement.
- [x] Add rolling 120-tick snapshot-pipeline telemetry to all four loader cores: per-tick client-thread capture-work p50/p95/p99, per-tick CPU snapshot-processing p50/p95/p99, processed snapshots per tick, and pending-queue high-water mark. Counters are allocation-light and thread-safe; these are instrumentation outputs, not measured performance claims.
- [x] Add rolling 120-upload worker-publication-to-render-upload queue-delay telemetry to all five uploader source sets (including Fabric 1.21.11); merged pending batches retain the oldest publication timestamp. This measures CPU-side handoff delay, not GPU execution.
- [x] Add end-to-end oldest-snapshot-capture-to-render-upload-submission latency telemetry across all five uploader source sets. Preserve the oldest unconsumed processed-batch timestamp through throttled packing and pending-upload coalescing; report rolling p50/p95/p99 and mean.
- [ ] Collect representative in-game captures of snapshot capture, worker processing, queue depth, upload queue delay, capture-to-upload latency, frame time, and GPU pass time on desktop and target mobile renderers.
- Adaptive ray budgets.
  - [x] Add an opt-out A/B switch for adaptive direct ReSTIR candidate counts. The shader uses the full configured budget whenever reprojection, depth, normal, material/albedo, camera-cut, reservoir weight, or age validation fails. Only valid reusable history can reduce fresh candidates; the minimum is one and the configured maximum is preserved.
  - [x] Add matching CPU reference coverage for no-history/full-budget behavior, mature-history reduction, age-based recovery, candidate bounds, and invalid configuration across Fabric, Forge, NeoForge, and Vitrail.
  - [ ] Measure GPU pass time and image/variance quality against the fixed-candidate baseline before treating adaptive mode as a performance win or tuning its thresholds.
- [x] Add opt-in 0.5x and 0.75x ReSTIR GI active-receiver scales while retaining full-resolution receiver/depth/normal/material validation, representative-pixel temporal and spatial reservoir mapping, and edge-aware full-resolution reconstruction. Full-screen compute dispatch is retained with early exits for inactive GI invocations; only active GI receiver work is reduced. Full resolution remains the default; four-loader CPU reference tests cover odd/even and 1-pixel dimensions. GPU timing and in-game image validation remain pending.
- [ ] Compare full-, 0.75x-, and 0.5x-resolution GI at identical scenes, sample budgets, camera paths, and renderer settings; record GPU pass/frame percentiles and image/variance differences before changing defaults.
- [x] Add a strict capture-analysis mode that requires matched 100%, 75%, and 50% variants, pins 100% as the baseline, rejects all metadata differences except GI scale, and reports paired ReSTIR GI and full-frame timing.
- [ ] Collect real target-device captures and paired image-quality/temporal-stability results; keep full resolution as the default until both performance and visual acceptance criteria pass.
- Better acceleration structures.
- [x] Skip unallocated 8×8×8 bricks during transmittance rays with tie-preserving DDA jumps; keep partial-block entry normals consistent and verify packed-reference parity across sparse corridors and diagonal boundaries.
- [x] Skip redundant receiver-visibility traversal when the selected ReSTIR GI sample is the fresh cosine sample already traced from the current receiver; reused samples remain visibility-validated, and occlusion fallback reuses the already-traced sample. GPU timing and in-game validation remain pending.
- [x] Disable Softraced compute passes while Minecraft renders an in-game GUI over the world, using a flag in the existing scene SSBO eye vector; resume on screen close without reallocating buffers. In-game validation remains pending.
- [x] Add the backend-neutral GPU pass timing collector and 120-sample
  per-pass percentile windows (p50/p95/p99, mean, min, max), with reference
  tests in every loader module. This is the aggregation foundation only; it
  does not emit GPU timings until a renderer query adapter is connected.
- [x] Add an Iris OpenGL GPU timer-query adapter for the Fabric 1.21.11
  profile. It wraps actual Iris compute dispatches, captures logical program
  names at Iris link time (independent of optional GL debug labels), and maps
  Softraced programs to voxel trace, ReSTIR direct/spatial/GI, and SVGF
  à-trous. It uses asynchronous timestamp-query polling and drops samples
  rather than waiting when the bounded query ring is full. CI validates
  compilation; the adapter still requires in-game GPU validation.
- [x] Implement separate Iris 1.12.3 / Minecraft 26.3 GPU pass-timing
  paths: OpenGL timestamp queries around Iris compute calls, plus native
  Vulkan timestamp writes inside Iris' actual direct/indirect dispatch
  command buffer. Both classify passes by logical program name, use bounded
  asynchronous query rings, and convert Vulkan ticks with the device period.
  CI and in-game runtime validation are still required.
- [x] Implement a Vitrail 26.2 native-Vulkan timestamp-query adapter. It
  brackets the actual `vkCmdDispatch` instruction in Vitrail's compute pass,  classifies the shader by its logical path, and asynchronously polls a bounded
  RenderPearl query pool. Device timestamp ticks are converted using the GPU's
  reported timestamp period. CI and in-game hook/query validation remain pending.
- [x] Add an Oculus 1.8.0 / Forge 1.20.1 OpenGL timestamp-query adapter foundation. It captures logical compute program names, brackets the actual compute dispatch method, and polls a bounded query ring asynchronously. CI and in-game hook/query validation remain pending.
- [x] Add a NeoForge 1.21.1 / Iris 1.8.14-beta.1 OpenGL timestamp-query adapter. Optional mixins capture Iris program names and bracket actual `ComputeProgram.dispatch(float,float)` calls; a bounded 96-pair ring polls results asynchronously and submits only completed GPU durations. CI compilation does not establish runtime mixin activation or valid GPU samples.
- [ ] Validate NeoForge/Iris and Oculus/Forge independently in-game. A backend without a safe dispatch hook must report profiling unavailable rather than substitute CPU submission durations.
- [x] Document a repeatable external GPU-capture protocol with warm-up, fixed
  camera/scene conditions, frame-time percentiles (p50/p95/p99), pass timing,
  active-light count, resolution, and hardware/driver metadata.
- [ ] Compare scene-wide and receiver-aware proposals at identical scenes,
  resolutions, and sample budgets. Report both GPU cost and estimator variance;
  a lower variance alone is not a performance win if total frame time regresses.
- [ ] Include camera movement and menu transitions in regression captures to
  detect the previously reported frame-time spikes; distinguish GPU pass time
  from CPU voxel scanning and upload time.
- [x] Add machine-readable GPU-capture and paired screenshot comparison tools with CI regression tests; collect actual target-device captures before interpreting the metrics.
- [x] Add a standard-library latest.log telemetry exporter with JSON/CSV output for completed GPU-pass query windows and CPU scan, snapshot, queue, packing, and upload summaries; preserve sample-window counts and units without inventing per-frame data.
- [x] Add an explicitly static-camera temporal image-change analyzer with paired sequence validation and CI tests; moving-camera flicker analysis remains unsupported.
- [x] Add camera-pose/scene-state metadata gating so camera-moving transitions are excluded from raw temporal-difference scoring rather than mislabeled as flicker.
- [ ] Validate the offline block-motion-compensated temporal diagnostic against representative camera pans, parallax, disocclusions, animated content, and real renderer captures before using it as an acceptance metric. Synthetic regressions now also stress in-plane camera rotation with spatially varying block vectors and two-depth parallax with distinct near/far shifts; these do not constitute depth-aware reprojection or real capture validation.
- [x] Require separate GPU vendor/model, graphics API, renderer/backend, driver, shader-pack build, loader, and Minecraft identity fields in every GPU capture CSV; A/B comparisons validate these fields by default.
- [ ] Record actual target-device benchmark captures with this metadata.
- [x] Memory-budget-aware history buffers (Wave 8B, `!34`): `memoryBudgetMb` (`[16, 256]` MiB) caps queued section snapshots and staged SSBO uploads with backpressure `[VERIFIED selfTest on 8/8 targets]`.
- [x] Separate low-, medium-, and high-performance quality presets (Wave 8B, !34; shader-option sync in Wave 8C): LOW / MEDIUM / HIGH / CUSTOM presets in SoftracedConfig and the settings screen on all 4 loaders; saving settings mirrors SR_LIGHTING_MODE, SR_RESTIR_PRESET, and SR_LIGHTING_SCALE into the active shader pack option file [VERIFIED selfTest].

## 8. Standalone integration cleanup (completed)

The shader-pack and mod integration now use native Softraced lighting only.
Photonics shader modifiers, configuration, detection, fallback paths, and
legacy light-definition parsing have been removed. The bundled definitions
were migrated to `pack/shaders/softraced_lights.json`; custom definitions use
the same native JSON format.


## 9. Latest validation evidence (2026-12-27)

- [x] GitLab pipeline `3252974126` on `main` (`4d385484`) passed all eight loader builds and self-test suites, shader tooling, shader validation, and packaged-JAR verification: Forge 1.20.1, NeoForge 1.21.1, NeoForge 26.1.2, Fabric 26.3, Fabric 26.4.1, Fabric 26.2, Fabric 1.21.11, and Fabric + Vitrail 26.2.
- [x] Headless Minecraft client smoke tests passed for the five CI runtime targets (Forge 1.20.1, NeoForge 1.21.1, Fabric 26.3, Fabric 1.21.11, and Fabric + Vitrail 26.2), including single-player world entry. Wave 6 and `!29` runs additionally recorded headless runs for NeoForge 26.1.2, Fabric 26.4.1, and Fabric 26.2 Iris outside this workflow.
- [x] Fabric 1.21.11 loaded the bundled Softraced shader pack with Iris 1.10.8 and Sodium 0.8.x. Iris selected the pack and created the Overworld pipeline without shader preprocessor or shader compilation errors.
- [ ] Validate rendered image quality, GPU timings, and stability on physical desktop GPUs and on MobileGL/MobileGlues devices. The CI renderer is Mesa llvmpipe software rendering and is not a substitute for target-device validation.


## 10. Lighting improvements: next engineering priorities

Development direction for lighting quality. Existing checked items in sections
2–6 remain the baseline; none of the items below is complete until rendered
image and temporal-stability validation passes on real hardware.

### A. Global illumination

- [ ] Improve multi-bounce light transport.
- [x] Improve colored indirect illumination. Wave 7A: saturation-preserving, luminance-restoring coloured bounce in `sr_lighting.glsl` (`srShadeHit`). Headless/SPIR-V verified; physical-GPU visual validation still open.
- [x] Improve emissive-light sampling. Wave 7A: power-weighted (`pc * sqrt(pc)`) block-light RIS in `srShadeHit`, same weight for selection and estimator.
- [x] Reduce GI noise and light leaks. Wave 7A: `srSecondaryOrigin` normal-offset + thin-wall/corner voxel-boundary pull-back on secondary GI bounce and hit-surface shadow origins in `sr_trace.glsl`.
- [x] Improve ReSTIR temporal and spatial reuse. Wave 7A: gradient-adaptive spatial radius (tighter near normal edges) in `Softraced_restir_b.comp` and `Softraced_restir_gi.comp`; NaN/Inf/blow-up Jacobian and candidate-weight guards in `sr_restir_gi.glsl`.

### B. Shadows and ambient occlusion

- [x] More accurate contact shadows. Wave 7A: normal-weighted (`NdotV`) contact falloff on the Softraced AO term in `world0/deferred5.fsh`.
- [x] Better partial-block shadows. Wave 7A: first-segment midpoint probe in `srPartialHit` catches thin partial geometry inside the first sub-voxel step.
- [x] Improved translucent and colored shadows. Wave 7A: Beer-Lambert segment-length attenuation through stained glass / translucent voxels in `srTransmittance` (`srGlassBeerLambert`), using existing palette data and no new image bindings.
- [x] More stable temporal AO. Wave 7A: depth/normal-guided bilateral AO stabilization in `world0/deferred5.fsh`; upscaler normal exponent raised to 24 with NaN/Inf weight guards in `sr_upscale.glsl`.
- [x] Better fine-detail preservation. Wave 7A: bilateral AO and upscale reject neighbours across normal/depth edges, keeping fine geometry crisp.

### C. Reflections and transparency

- [x] Bounded voxel world-space reflections for reflective materials in the Overworld, Nether, and End in BASIC and RESTIR, with each dimension's existing screen-space/sky fallback retained for OFF, misses, and inactive-mod states. Nether voxel hits receive Nether fog. The 96-block default uses no extra image binding; physical-device image quality and frame cost remain to be measured.
- [ ] Better water reflections and refraction.
  - [x] Use the existing `WATER_REFRACT_IOR` setting for voxel water-interface Fresnel and Snell refraction, retaining a 1.333 fallback for integrations without the option. Full water reflection quality, ReSTIR estimator design, and physical-GPU validation remain open.
  - [x] Add `SR_WATER_WORLD_REFLECTIONS` (enabled by default with `SR_WORLD_REFLECTIONS`) in `program/Gbuffers/Water.frag` and `program/DH/Water.frag` so above-water water, stained glass, ice, and Overworld/Nether Distant Horizons water trace bounded voxel reflections with SSR/sky fallback. Compile validation and physical-GPU visual/cost validation remain open.
- [x] Colored glass light transmission. Wave 7A: spectral Beer-Lambert glass attenuation along shadow and GI transmittance rays.
- [x] Improved water caustics. Wave 7A: dual-octave animated underwater caustics in `world0/deferred5.fsh`, modulated by view depth and light direction; compiled out for BASIC and Mobile / Low-VRAM.
- [x] More accurate Fresnel effects. Wave 7A: roughness-aware Schlick Fresnel on the specular term in `world0/deferred5.fsh`. Water-interface dielectric Fresnel unchanged.
- [x] Better reflective material handling. Wave 7A: Schlick term scales with smoothness and metalness so smooth/metallic surfaces gain grazing response.

### D. Emissive and dynamic lighting

- [x] Stronger emissive surface integration. Wave 7A: bloom-safe self-emissive lift (`1 + 0.12 * (1 - exp(-lum))`) on GI hit emission.
- [x] More accurate colored block lighting. Wave 7A: coloured bounce chroma preservation plus Beer-Lambert tinted transmission.
- [x] Improved handheld and enchantment lighting. Wave 7A: handheld lights get a warm bias and softer tail in `srLightIrradiance`; enchantment glint gets a subtle spectral shimmer.
- [ ] Animated and modded light sources.
- [x] Better light-source importance sampling. Wave 7A: power-weighted block-light GI RIS.

### E. Atmospheric effects

- [ ] Volumetric lighting integration.
- [x] Better light scattering. Wave 7A: single-scattering coloured fog glow from Softraced block light and GI, distance- and height-attenuated and energy-bounded.
- [x] Improved fog illumination. Wave 7A: `SR_VOLUMETRIC_FOG_LIGHT` (default on for desktop RESTIR; forced off for BASIC and Mobile / Low-VRAM).
- [x] Better integration with existing shaderpack atmosphere. Wave 7A: fog glow is additive, capped at 0.18, skipped on sky and inactive-mod pixels, and toggleable.

Wave 7A verification: SPIR-V compute variants, binding budget (16 active ReSTIR images), 157 Python tests, `deferred5.fsh` SPIR-V compiles for BASIC/RESTIR and presets 0/1/2, and headless Fabric 26.3 BASIC + ReSTIR runs exited 0 with 7 SSBOs. Physical desktop/mobile GPU image quality remains open, so these checks record implemented and runtime-verified shader work, not target-device visual proof.

## 11. Performance engineering priorities

Prioritize these optimizations without sacrificing the lighting algorithms:

1. [ ] Adaptive GI resolution based on GPU timing. Opt-in 0.5x/0.75x GI receiver scales exist (section 7); driving the scale from measured GPU pass time is still open.
2. [ ] GPU pass-level profiling and bottleneck identification. Pass-timing adapters exist for every loader (section 7); collecting and analysing real device captures is still open.
3. [ ] Reduce unnecessary voxel traversal.
   - [x] Cache each water voxel's four bilinear surface corners and reuse them for surface intersection, in/out classification, and normals in the transmittance and water-interface DDA paths. This reduces each processed water voxel to one corner calculation per path; GLSL compilation and source-level cache checks pass, while physical-GPU timing remains unmeasured.
   - [x] Read each candidate water voxel's packed block ID once while assembling fluid corners, then reuse its fluid identity and encoded height. Reuse the source voxel's fallback height for all four corners; the shader validator checks this fetch path and physical-GPU timing remains unmeasured.
   - [x] Reuse the DDA's current slot for partial-shape and translucent block-ID loads, and pass cached water IDs into fluid-corner construction in transmittance and interface rays. The validator guards these paths; physical-GPU timing remains unmeasured.
4. [ ] Improve spatial reservoir reuse without introducing estimator bias.
5. [ ] Reduce GPU buffer transfers and synchronization.
6. [ ] Improve asynchronous CPU scene preparation.
7. [ ] Tune worker scheduling for low-core mobile processors.
8. [ ] Reduce temporal-history memory requirements where possible.

### Photonics-level ReSTIR parity configuration

The parity documentation (`docs/PHOTONICS_FEATURE_PARITY.md`) identifies a
high-quality configuration with 32 candidates, three spatial reuse rounds,
five neighbors per round, and five SVGF iterations. It remains opt-in pending
GPU profiling and visual validation.

- [x] Conditional allocation of `sr_spatial_res` merged in `!19` (Wave 4): skips the 31.64 MiB (1080p) intermediate spatial reservoir on Mobile / Low-VRAM and 1-round Custom ReSTIR while keeping it allocated for 2–3 spatial rounds and Photonics Parity (`[VERIFIED]` in Iris `preprocessed.properties` and headless MC).

## 12. Softraced Compatibility Engine architecture

Recommended development architecture for integrating Softraced into existing
Iris/Oculus/Vitrail shaderpacks (see `docs/SHADERPACK_INJECTION_ARCHITECTURE.md`):

1. **Shaderpack detection:** identify format, version, pipeline and capabilities.
2. **Compatibility analysis:** GLSL parsing, resource discovery and ABI inspection.
3. Two parallel adaptation paths:
   - **Automatic injection:** known pipeline adapters and runtime source transformations.
   - **Patch engine:** versioned manifests and isolated shaderpack patches.
4. **ABI and rendering validation:** seven SSBOs, shader compilation, pass ordering and lighting activation.
5. **Target: compatible Softraced shaderpack:** original rendering preserved, Softraced lighting integrated.

## 13. Next execution priorities

Recommended order:

1. [x] Fix the Sildur properties-injection problem (`!6`–`!10`, `[VERIFIED]` on headless MC).
2. [x] Retest with actual SSBO upload assertions (`7 buffers, 8220720 bytes`, `!10` + `!12` CI assertions, `[VERIFIED]`).
3. [x] Diagnose and fix the Iris 26.3 runtime timeout (`!9`, `Iris 26.3 source-provider injection active`, `[VERIFIED]` on BASIC & ReSTIR).
4. [x] Extend automatic source transformations to additional shaderpack families (`!11` Compatibility Engine + `!14` SSBO collision remapping & BSL composite hook, `[VERIFIED]`).
5. [x] Implement reusable pipeline adapters (7 family adapters under `shaderpacks/patches/families/`, `!11` / `!14`, `[VERIFIED]`).
6. [x] Expand the compatibility matrix across the 24 shaderpack targets (`!14` + `!19` Wave 4: `8/24` headless MC + Iris runtime verified in `docs/COMPATIBILITY_MATRIX.md`; remaining 16/24 and physical GPU visual proof still open).
7. [ ] Validate visual output and stability on physical desktop and mobile GPUs separately from headless compilation/runtime proof (`[UNTESTED - requires desktop/mobile GPU]`).

Successful compilation or a headless world-entry smoke test is not visual
compatibility proof. No shaderpack is newly certified as visually compatible
by this roadmap update.

## 14. Completed Waves & Current Execution Status (2026-12-25)

### Merged & Headless-Verified Milestones (`!1`–`!29`)

- [x] **Waves 1–3 (`!6`–`!14`):** Sildur properties-injection fix, Iris 26.3 source-provider injection & CI runtime assertions, Softraced Compatibility Engine (`scripts/softraced_compat_engine.py`), SSBO collision remapping (`--remap-ssbo`, Complementary Reimagined r5.10.1), BSL v10.1.10 `SR_COMPAT_COMPOSITE` hook, structured 24-pack compatibility matrix, and opt-in `SR_RESTIR_PRESET` (Mobile / Low-VRAM & Photonics Parity) `[VERIFIED]`.
- [x] **Jade-Style Settings UI + Mod Menu / Better ModList (`!15` NeoForge, `!16` Fabric, `!17` Forge):** Persistent `config/softraced.json` (atomic writes, clamping, corrupt-JSON recovery), searchable categorized `SoftracedConfigScreen`, optional Mod Menu (Fabric) and Mods / Better ModList (Forge & NeoForge) entrypoints `[VERIFIED headless; interactive GUI clicking UNTESTED]`.
- [x] **Wave 4 (`!19`):** Expanded headless shaderpack matrix (`8/24` base packs + Super Duper Vanilla), conditional `sr_spatial_res` VRAM gating (`-31.64 MiB` at 1080p for Mobile / 1-round ReSTIR), and opt-in `SR_GI_SKY_OCCLUSION` + clamped multi-bounce albedo `[VERIFIED]`.
- [x] **New Loader Targets — NeoForge `26.1.2` (`!20`) & Fabric `26.4.1` (`!22`):** Full Minecraft `26.1.2` (NeoForge `26.1.2.130`, Iris `1.11.4`, Sodium `0.9.2`) and Minecraft `26.4.1` (Fabric, Iris `1.12.5`, Sodium `0.9.4`, Mod Menu `22.0.0-rc.3`) ports built, self-tested, and headless-verified `[VERIFIED]`.
- [x] **Wave 5 (`!23` — Adjustable Lower-Res Lighting + Bilateral Upscaler & Lighting A–E):**
  - `SR_LOW_RES_LIGHTING` (active by default) + `SR_LIGHTING_SCALE` (`50%` / `75%` default / `100%`) scaling all 11 compute dispatches with depth/normal bilateral upscaling (`/softraced/sr_upscale.glsl`) and 3×3 silhouette pinhole fallback across Overworld, Nether, and End `[VERIFIED on headless Fabric 1.21.11 & 26.3]`.
  - Lighting A–E upgrades: SVGF variance-guided temporal clamping (`Softraced_filter.comp`), early-out emissive distance culling (`sr_lighting.glsl`), soft contact-shadow GI AO refinement (`world0/deferred5.fsh`), and roughness-aware blocklight Fresnel specular/sheen (`BlockLighting.glsl`) `[VERIFIED SPIR-V + headless MC; visual comparison vs Photonics UNTESTED on hardware GPU]`.
- [x] **First-Class Euphoria Patches Support (`!24`):** Dedicated `euphoria_patches` adapter (`--euphoria-safe`, automatic `bufferObject.3` relocation) headless-verified with real `EuphoriaPatcher 1.11.8-r5.10.1` + Complementary Unbound `r5.10.1` (0 mixin conflicts, 0 GLSL errors, 7 SSBOs uploaded) `[VERIFIED]`.
- [x] **Cross-Loader Multi-Threading v2 + Modded Dimensions/Emissives + Guarded Photonics-Style Hooks (`!18`/`!21` Forge `1.20.1`, `!25` NeoForge `1.21.1`/`26.1.2`, `!26` Fabric `1.21.11`/`26.3`/`26.4.1`):** Lock-free `SrStagingHandoff`, zero-alloc per-thread scratch in `SrTaskPool`, `SrSectionPriority`, dynamic `SrDimensionProfile`, dynamic `SrEmissiveColor`, and bytecode-guarded Mixins for Minecraft, Sodium/Embeddium, and Iris/Oculus via `SrHookRouter` `[VERIFIED across all 6 loader targets]`.
- [x] **Wave 6 (Full-Repo Audit, Immutable SSBO Fix & Release Polish):** Fixed NeoForge `IrisBridge.writeRange` `GL_INVALID_OPERATION in glBufferSubData` via reusable staging buffer + `glCopyBufferSubData`, upgraded Forge `OculusBridge` staging reuse, synced all 4 `packkit/` directories with Wave 4/5 shaders, fixed `scripts/tests/` discovery (all 157 Python tests), added `neoforge_2612` & `fabric_2641` to `.gitlab-ci.yml`, and published `CHANGELOG.md` `[VERIFIED]`.

- [x] **Wave 7A (!31) Lighting & GPU Performance:** lighting A-E upgrades (coloured bounce, power-weighted emissive RIS, GI leak guards, gradient-adaptive ReSTIR radius, Beer-Lambert coloured glass/shadows, underwater caustics, volumetric fog-light) with 60 SPIR-V variants and headless Fabric 26.3 BASIC/ReSTIR [VERIFIED].
- [x] **Wave 7B (!32) Shaderpack Matrix:** 21/24 shaderpacks headless-verified; gbuffers_line compatibility-profile rewrite to core for Mesa core-profile llvmpipe [VERIFIED].
- [x] **Wave 8A (!33) Temporal Filtering, Disocclusion Recovery & Binding Audit:** adaptive disocclusion recovery, motion-weighted history confidence, depth/normal validity guards, direct-reservoir normal reuse, BASIC image gating [VERIFIED].
- [x] **Wave 8B (!34) Quality Presets & Memory-Budget Staging:** LOW/MEDIUM/HIGH/CUSTOM presets and memoryBudgetMb backpressure across all 4 loaders [VERIFIED].
- [x] **Wave 8C Preset Shader-Option Sync:** ShaderOptionSync writes the saved preset into the active pack's Iris/Oculus/Vitrail options file on all 4 loaders, preserving every other option and failing open when no pack is active or the file is read-only.
- [x] **Wave 9 VoxelShape Partial-Block Occlusion & Enchanted-Item Light Strength:** partial/thin solid-render blocks no longer act as full opaque light occluders; new `enchantedItemLightStrength` (`0.0`-`2.0`, default `1.0`) scales enchanted held/offhand glint light on all 4 loaders. Mod version stays `0.9.0`.

### Remaining Open Items (Hardware / External Dependencies)

- [ ] **Hardware GPU Visual & Frame-Time Profiling:** Physical desktop OpenGL/Vulkan and mobile launcher (PojavLauncher / Zink / GL4ES / MobileGLUES) frame-time captures and side-by-side visual comparisons against Photonics `[UNTESTED - requires desktop/mobile GPU]`.
- [ ] **Remaining 3/24 Shaderpack Targets:** Headless MC + Iris runtime is `[VERIFIED]` for 21/24 packs in `docs/COMPATIBILITY_MATRIX.md`. Still open: Photon v1.4 (deferred4_a shared memory 36860/32768 on llvmpipe, including the unadapted archive), SEUS Renewed v1.0.1 (official download gated by EULA acceptance), and SEUS PTGI HRR (Patreon). Physical GPU visual validation remains open for every pack.
- [ ] **Interactive In-Game GUI & Modded World Testing:** Manual click-through of `SoftracedConfigScreen` and in-game testing with third-party modded dimensions and modded emissive blocks (unit-tested and headless startup-verified; full modded pack testing open).
- [ ] **Sable / Valkyrien Skies Compatibility:** Add optional, guarded moving-world support for Sable sub-levels and Valkyrien Skies ships. Capture block geometry and light sources in the correct transformed frame; invalidate section data and ReSTIR history on movement, rotation, dimension change, and unload. Record tested loader/Minecraft/mod versions and verify static and moving light emitters in-game.
  - [x] Pure-core moving-world transform and invalidation foundation (`MovingWorldFrame`, `MovingWorldTracker`, `MovingWorldReference`, documented in [docs/MOVING_WORLD_COMPATIBILITY.md](docs/MOVING_WORLD_COMPATIBILITY.md)) across Fabric, Forge, NeoForge, and Vitrail with no SSBO ABI change or third-party dependencies.
  - [x] Engine moving-world light hookup (`SrEngine.updateMovingWorld`/`removeMovingWorld`/`onMovingWorldDimensionChange`/`clearMovingWorlds`, merged selection pool, `SceneState.invalidateLightEpoch()` on history invalidation) across all four loaders with reference tests.
  - [x] Moving-world ReSTIR GI history reset pulse (`SceneState.invalidateGiHistory()`, `GpuPacker` writes `srOrigin.w`, `Softraced_restir_gi.comp` skips stale GI history) across all four loaders with reference tests.
  - [x] Pure rotated-box AABB and overlapped-brick helpers with reference tests in all four loaders; these helpers do not capture runtime block geometry or update `VoxelGrid`.
  - [x] Capture embedded fluid height in immutable waterlogged block snapshots.
  - [ ] Store waterlogged fluid data independently from block palette/material state and trace it through shape-compatible geometry; the current runtime intentionally does not inject the unsafe shared-palette representation.

## Fabric 26.2 (Vitrail + Iris)

- [x] Bring `vitrail/` (Fabric 26.2 + Vitrail 0.13.0-beta) to Wave 5/6 parity and verify it on a headless Minecraft 26.2 Vulkan runtime with the bundled shaderpack.
- [x] Add `fabric/` `-Ptarget262=true` for Iris 1.11.4+mc26.2 and verify it on a headless Minecraft 26.2 OpenGL runtime with the bundled shaderpack.

- [x] **Fabric 26.2 — Vitrail + Iris (`!29`):** `vitrail/` (Vitrail 0.13.0-beta, Vulkan) brought to Wave 5/6 parity (Multi-Threading v2, modded dimensions/emissives, guarded Minecraft/Sodium hooks, Jade-style settings + Mod Menu, synced packkit, aperture icon), with the Vitrail render-pass upload crash fixed and tessellation made optional in the bundled pack. New `fabric/` `-Ptarget262=true` profile for Iris 1.11.4+mc26.2 (OpenGL). Both verified headless on Minecraft 26.2 with Sodium 0.9.2: exit 0, integration detected, 7 SSBOs (8,220,720 bytes) `[VERIFIED]`. Sodium 0.9.4+mc26.2 is incompatible with both 26.2 paths.
