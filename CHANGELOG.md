# Changelog

All notable changes to **Softraced** are documented in this file.

## [Unreleased]

### Added
- **Moving-world transform and invalidation foundation (Sable / Valkyrien Skies prep):** added pure-core `MovingWorldFrame`, `MovingWorldTracker`, and `MovingWorldReference` across Fabric, Forge, NeoForge, and Vitrail (executed by `FeatureSelfTest`), plus `docs/MOVING_WORLD_COMPATIBILITY.md`. Covers unit-quaternion local/world transforms, antipodal double-cover stability, jitter suppression, deterministic geometry/history invalidation signals, dimension/unload cleanup, and namespace-scoped light transforms avoiding reserved handheld keys `-1..-4` (no SSBO ABI change or third-party dependencies yet).
- **Moving-world engine light hookup:** `SrEngine` now registers transformed moving-world emitters into the light selection pool across all four loaders, keeps stable reservation slots, and advances `SceneState.lightEpoch` on registration, movement, local-emitter shifts, dimension changes, removal, clear, and `onWorldChanged` so stale direct-light ReSTIR history is discarded. Identical repeated transforms preserve the epoch, and `MovingWorldReference` covers the new engine APIs in every loader.
- **Moving-world ReSTIR GI history reset:** moving-world registration, movement, local-emitter shifts, dimension changes, removal, clear, and `onWorldChanged` also pulse `srOrigin.w` via `SceneState.invalidateGiHistory()` and `GpuPacker`, so `Softraced_restir_gi.comp` skips stale temporal/spatial GI history for the next uploaded frame. Rotated moving-world geometry capture remains open.
- **Large-coordinate moving-world precision:** retain scene eye and light positions as doubles until subtracting the integer voxel-window origin, then convert to GPU floats; this preserves sub-block position detail for worlds around 20 million blocks from origin.
- **Per-fluid water IOR override:** `srWaterRefractiveIndex(uint blockId)` decodes per-fluid IOR from palette alpha (negative magnitude; `-1` keeps the global `WATER_REFRACT_IOR` fallback), and the water Fresnel/Snell path passes the interface block ID through `srWaterInterfaceReflectance`/`srWaterInterfaceTransmission` on both GPU and CPU (`VoxelTracer`, `PackedTracerMirror`). Beer-Lambert absorption remains per-fluid via palette RGB; `BlockPalette.setFluidRefractiveIndex` sets the override.
- **Animated/modded emitters:** changing modded/automatic emitter intensity advances `SceneState.lightEpoch` and keeps the latest intensity in the same slot; added `animatedLightChecks` regression tests across all four loaders.
- **Waterlogged fluid groundwork:** `ColumnSnapshot` captures embedded-fluid height, but a safe shape-aware voxel representation and tracer path are not implemented. Waterlogged fluid is not injected into the runtime voxel grid because the previous shared-palette path overwrote the block's material colour.
- **Software voxel raytracer:** per-fluid IOR plumbed through CPU `waterRefractDirection`/`waterInterfaceReflectance`/`waterInterfaceTransmission`, matching the GPU path; old 2-arg signatures kept as wrappers.
- **Water, stained-glass, and ice voxel reflections (`SR_WATER_WORLD_REFLECTIONS`):** enabled by default alongside `SR_WORLD_REFLECTIONS` in `program/Gbuffers/Water.frag` for above-water translucent surfaces across Overworld, Nether, and End (honoring `SR_REFLECTION_DISTANCE` and `SR_REFLECTION_QUALITY`, skipping SSR on voxel hits, and keeping SSR/sky fallback for misses, underwater views, or inactive mod states). Extended the same above-water voxel reflection path to Distant Horizons water in `program/DH/Water.frag` for Overworld and Nether, and added `validate_water_reflection_passes` in `scripts/validate_shaders.py` covering vanilla and DH water passes.
- **Voxel reflection quality control (`SR_REFLECTION_QUALITY`):** added `Fast` (`roughness <= 0.35`, `<= 32` blocks), `Balanced` (`roughness <= 0.60`, `<= 64` blocks), and `High` (default, full roughness and `SR_REFLECTION_DISTANCE`) across Overworld, Nether, and End `deferred6.fsh` passes and `sr_reflections.glsl`. Surfaces outside the active roughness limit fall back cleanly to SSR/sky with no extra image bindings.
- **Dense modded-emitter selection tests:** added overfull-chunk fairness checks in all four loaders' `FeatureSelfTest` confirming nearby, unusually bright, and saturated colored modded emitters survive per-chunk caps ahead of dimmer background lights.
- **Fresh-water ReSTIR GI endpoints:** ReSTIR GI fresh candidates now trace a combined water/opaque ray, reuse the first water interface for the bounded four-interface water path, and tag fresh water endpoints with a reserved non-reusable metadata marker. Water samples are excluded from temporal, spatial, and disocclusion reuse and from new reservoir payloads, while selected fresh water samples skip destination visibility because their path radiance already includes interface and absorption attenuation. Reusable receiver-independent water GI remains future work.

### Fixed
- **Waterlogged block palette corruption:** waterlogged states no longer write fluid absorption into a palette entry shared with dry states of the same block type; added a cross-loader dry/waterlogged slab regression check.
- **Fresh-water ReSTIR GI compile and endpoint guards:** fixed `normalize(ivec3)` to `normalize(vec3(n))` and clamped bilinear surface hit distances non-negative in `srTraceWaterOrOpaque`; non-reusable water GI samples now store a far direction endpoint (`o + dir * 1.0e4`) matching sky misses so near-zero water hits cannot produce `NaN` or cosine bias.
- **Overworld voxel-reflection sky/sun exposure:** `world0/deferred6.fsh` now applies the same `64.0 * SUNLIGHT_INTENSITY` / `64.0 * SKYLIGHT_INTENSITY * 0.25` scaling and night moon-direction flip as `Softraced_trace.comp`, preventing darkened sunlit/skylit reflected voxels.

### Changed
- **Configurable voxel water optics:** voxel water-interface Fresnel and Snell refraction now follow the shaderpack's existing `WATER_REFRACT_IOR` setting. Integrations without that setting retain the 1.333 fallback; per-fluid IORs and hardware visual validation remain open.
- **CPU worker availability:** the bounded CPU pool keeps its configured worker set warm after first use, avoiding repeated worker creation during sustained active shaderpack sessions. Existing lifecycle gates still prevent scanning or upload work when integration is inactive or lighting mode is off.
- **World-space reflection coverage:** the bounded Softraced voxel-reflection path now runs in the bundled Overworld, Nether, and End shader passes. Existing screen-space/sky fallbacks remain active for misses and when Softraced lighting is off; Nether voxel hits receive Nether fog.
- **Repository reconciliation:** merged the GitLab `main` CI/build fixes into GitHub `main` (loader-specific Sodium selectors, jq-compatible version matching, Fabric JAR naming, Forge MixinGradle refmap delegation, and retained-byte snapshot budgeting), while keeping GitHub PR #1's four-loader overflow fixes and NeoForge hook-burst fallback.
- **Snapshot budget port:** Forge, NeoForge, and Vitrail now enforce the retained-byte snapshot budget helper (`wouldExceedPendingSnapshotBudget`) and cover it in their `CoreSelfTest` suites, matching Fabric. Admission uses subtraction-based comparisons to avoid signed-long overflow while retaining the empty-queue forward-progress exception.
- **Transmittance lookup reuse:** canonical and loader shader copies reuse the current voxel's brick slot, kind, and palette when checking water absorption, avoiding duplicate metadata-buffer lookups in each allocated-voxel step. Device profiling is still needed to quantify any GPU-time change.
- **GitHub Actions target parity:** the build workflow now builds, self-tests, and packages all eight loader targets (adds NeoForge 26.1.2, Fabric 26.4.1, and Fabric 26.2 Iris), verifies all eight JARs, and requires all eight artifacts in the release job.
- **Shader validation:** `scripts/validate_shaders.py` now compiles the `deferred6.fsh` reflection pass for the Overworld, Nether and End in every lighting mode, with world reflections on and off, and checks that the voxel trace is compiled in only when both are enabled.
- **Derivative archive:** restored `Derivative-26.5-Softraced-Standalone-0.10.1 (2).zip` because the shaderpack-tool workflow and compatibility-engine tests read it; the duplicate `(1).zip` variant remains removed.
- **Docs:** corrected the README shaderpack verification count to 21/24 and refreshed the ROADMAP validation-evidence section.

## [0.9.0] - 2026-12-26

### Changed
- **Version rebaseline:** the mod version is now `0.9.0` on all eight targets (Fabric 1.21.11, 26.2, 26.3, 26.4.1; Forge 1.20.1; NeoForge 1.21.1, 26.1.2; Vitrail 26.2). This is a version-label change only; no behavior changes. Release JAR names follow the new version (`softraced-<loader>-<mc>-0.9.0.jar`).
- **Included work:** this release carries everything previously shipped under `0.10.4`, including Waves 7A-8C:
  - Wave 7A (!31): lighting A-E upgrades (saturation-preserving coloured bounce, power-weighted emissive RIS, secondary-origin leak guards, gradient-adaptive ReSTIR spatial radius, Beer-Lambert coloured glass and shadows, underwater caustics, volumetric fog-light).
  - Wave 7B (!32): 21/24 shaderpacks headless-verified; `gbuffers_line` compatibility-profile rewrite to core.
  - Wave 8A (!33): adaptive disocclusion recovery, motion-weighted history confidence, depth/normal validity guards, direct-reservoir normal reuse, BASIC image gating.
  - Wave 8B (!34): LOW / MEDIUM / HIGH / CUSTOM quality presets and `memoryBudgetMb` staging backpressure on all 4 loaders.
  - Wave 8C (!35): `ShaderOptionSync` writes the saved preset into the active pack's Iris/Oculus/Vitrail options file on all 4 loaders.

### Added (Wave 9: VoxelShape Partial-Block Occlusion & Enchanted-Item Light Strength)
- **`enchantedItemLightStrength` (Fabric, Forge, NeoForge, Vitrail):** new `config/softraced.json` option, clamped to `[0.0, 2.0]`, default `1.0`; `0.0` disables enchanted-item glint light. Exposed as a - / value / + control (Fabric, Vitrail; steps of 0.1) or a step cycle (Forge, NeoForge; steps of 0.25) in `SoftracedConfigScreen`. Independent of the quality preset. Older config files without the key load with `1.0`.
- **Enchanted-item glint light:** the existing glint contribution of emissive held/offhand items is scaled by the strength, and enchanted items without native emission now emit a faint violet glint light scaled the same way. The native held light is never modified, so stronger emissive items keep their full light. Dropped item entities are not tracked as dynamic lights, so the setting applies to held and offhand items.
- **`VoxelShape`-aware partial-block light occlusion:** solid-render blocks whose occlusion/collision shape does not fill the cube (slabs, stairs, fences, walls, panes, trapdoors, carpets, lanterns, candles, pressure plates, buttons, modded partial blocks) are classified as partial geometry instead of full opaque occluders. Classification is cached per `BlockState` in the existing identity cache (no per-voxel shape queries or allocations). Leaves, glass, ice, water, lava, and full cubes are unchanged. The 7-buffer 8,220,720-byte SSBO ABI is unchanged.
- **Tests:** new deterministic checks in every loader's `SoftracedConfigSelfTest` (defaults, missing-key fallback, clamping, round trip, screen control) and `FeatureSelfTest` (0.0 / 1.0 / 2.0 glint scaling, partial vs full shape classification, identity-cache reuse).

## [0.10.4] - 2026-12-25

### Added (Wave 8C: Preset Shader-Option Sync)
- **Preset -> Shaderpack Sync (Fabric, Forge, NeoForge, Vitrail):** saving settings now mirrors the quality preset into the active shader pack's Iris/Oculus/Vitrail option file (shaderpacks/<pack>.txt) through the loader-independent ShaderOptionSync helper: restirPreset=0 writes SR_LIGHTING_MODE=1 (BASIC), restirPreset=1 writes SR_LIGHTING_MODE=2 + SR_RESTIR_PRESET=1, restirPreset=2 writes SR_LIGHTING_MODE=2 + SR_RESTIR_PRESET=2, and lightingScale (50/75/100) writes SR_LIGHTING_SCALE. Only those keys change; every other option, comment, and line ending is preserved. The write is atomic and idempotent, creates the options file when the pack has none, and fails open when no pack is active or the file is read-only. Changes apply on the next shader reload or pack load. Covered by new deterministic checks in all 4 loader SoftracedConfigSelfTest suites.
- **Docs:** ROADMAP.md checks off the Wave 8A temporal/binding items and the Wave 8B memory-budget and quality-preset items; docs/CONFIGURATION.md documents the preset sync.

### Added (Wave 8B, !34: Quality Presets & Memory Budget)
- LOW (0.50x, BASIC, 1 worker, 32 MiB), MEDIUM (0.75x, Balanced ReSTIR, automatic workers, 64 MiB), HIGH (1.00x, Photonics ReSTIR parity, 4 workers, 128 MiB), and CUSTOM presets in SoftracedConfig and the settings screen on all 4 loaders; manual edits of a coupled field switch to CUSTOM.
- memoryBudgetMb ([16, 256] MiB) backpressure for queued section snapshots and staged SSBO uploads in SrEngine / SrStagingHandoff.

### Added (Wave 8A, !33: Temporal Filtering, Disocclusion & Bindings)
- Adaptive disocclusion recovery in Softraced_restir_b.comp and Softraced_restir_gi.comp (wider, normal-edge-clamped spatial search with stratified ring taps), srMotionHistoryConfidence motion-weighted history reuse with a camera-cut guard, NaN/Inf/sky-safe depth and normal validity checks, and packed world-normal reuse from sr_res_image.
- image.sr_gres_image gated to ReSTIR mode: BASIC/Mobile uses 8 Softraced images, ReSTIR 15-16. All 4 packkit/ directories synced.

### Added (Wave 7B, !32: Shaderpack Matrix)
- 12 additional shaderpacks headless-verified (21/24 total). Compatibility engine rewrites gbuffers_line #version from compatibility to core, leaving already-integrated Derivative archives untouched.

### Added (Wave 7A, !31: Lighting & GPU Performance)
- Lighting A-E upgrades: saturation-preserving coloured bounce, power-weighted emissive RIS, secondary-origin leak guards, gradient-adaptive ReSTIR spatial radius, Beer-Lambert coloured glass and shadows, underwater caustics, and volumetric fog-light.

### Added
- **Six Verified Loader Targets:**
  - **Fabric** `1.21.11`, `26.3`, and `26.4.1` (`-Ptarget12111=true`, default, `-Ptarget2641=true`)
  - **NeoForge** `1.21.1` and `26.1.2` (default, `-Ptarget2612=true`)
  - **Forge** `1.20.1` (Oculus + Embeddium)
- **Adjustable Lower-Resolution Lighting + Bilateral Upscaler (Active by Default):**
  - `SR_LOW_RES_LIGHTING` (enabled by default) and `SR_LIGHTING_SCALE` (`50%` Half-Res, `75%` Balanced default, `100%` Native Full-Res) scaling all 11 Softraced compute dispatches (`workGroupsRender`) and upscaling via `/softraced/sr_upscale.glsl` (2×2 depth/normal bilateral upsampler + 3×3 silhouette pinhole fallback across Overworld, Nether, and End).
- **Photonics-Level Lighting Upgrades (A–E):**
  - SVGF variance-guided temporal clamping (`Softraced_filter.comp`), early-out emissive distance culling (`sr_lighting.glsl`), opt-in `SR_GI_SKY_OCCLUSION` + clamped multi-bounce albedo energy conservation, soft contact-shadow GI AO refinement (`world0/deferred5.fsh`), and roughness-aware blocklight Fresnel specular/sheen (`BlockLighting.glsl`).
  - Opt-in `SR_RESTIR_PRESET` (Mobile / Low-VRAM & Photonics Parity) with conditional `sr_spatial_res` allocation (`-31.64 MiB` at 1080p for 1-round / Mobile presets).
- **Multi-Threading v2 + Modded Dimensions & Emissive Blocks (All 3 Loaders):**
  - Lock-free `SrStagingHandoff`, zero-allocation per-thread scratch in `SrTaskPool`, core/mobile-aware worker capping, camera-distance prioritized `SrSectionPriority`, dynamic `SrDimensionProfile` (`minY`/`maxY`/sky/ceiling), and dynamic `SrEmissiveColor` via `BlockState.getLightEmission` + baked sprite color × `BlockColors` tinting.
- **Guarded Photonics-Style Hooks (All 3 Loaders):**
  - Bytecode-only Mixin plugins (never `Class.forName`) hooking Minecraft `LevelRenderer` / `ClientChunkCache`, Sodium / Embeddium `RenderSectionManager.scheduleRebuild`, and Iris / Oculus pipeline lifecycle via lock-free `SrHookRouter`.
- **Jade-Style Settings UI + Mod Menu / Better ModList Integration (All 3 Loaders):**
  - Atomic `config/softraced.json`, live-searchable categorized `SoftracedConfigScreen` (key `K`, `/softraced settings`, Fabric Mod Menu, Forge/NeoForge Mods & Better ModList).
- **First-Class Euphoria Patches Support & Compatibility Engine:**
  - Dedicated `euphoria_patches` adapter (`--euphoria-safe`, automatic `bufferObject.3` → `9` / `1` relocation), headless-verified with real `EuphoriaPatcher 1.11.8-r5.10.1` + Complementary Unbound `r5.10.1`.
  - Compatibility Engine (`scripts/softraced_compat_engine.py`) with 8 family adapters and 24-pack matrix (`9/24+` headless-verified).

### Added (Fabric 26.2: Vitrail + Iris)
- **Fabric 26.2 + Iris (`fabric/` `-Ptarget262=true`):** Iris 1.11.4+mc26.2 still uses the OpenGL SSBO API of Iris 1.10.x, so the profile pairs the shared 26.x client, Multi-Threading v2, modded dimensions/emissives, Jade-style `SoftracedConfigScreen` + Mod Menu 20.0.5, and guarded hooks with the OpenGL Iris adapter, the Iris 1.10-style profiling mixins, and a 26.2 `ClientChunkCache` hook (`replaceWithPacketData(int, int, FriendlyByteBuf, Map, Consumer)`). Settings key polling uses `InputConstants.isKeyDown(Window, int)` on 26.2.
- **Fabric 26.2 + Vitrail (`vitrail/`) Wave 5/6 parity:** Multi-Threading v2 (`SrStagingHandoff`, `SrTaskPool`, `SrSectionPriority`), modded dimensions and emissive colours, guarded Minecraft/Sodium hooks behind `SoftracedFabricMixinPlugin`, Jade-style settings screen + Mod Menu, synced packkit, and the temporary aperture icon.
- **CI:** `fabric_262` build job; `verify_loader_jars` checks the 26.2 Iris JAR, the Vitrail hook configs, and the icon.

### Fixed (Fabric 26.2)
- **Vitrail render-pass crash:** the Sodium terrain hook drained SSBO uploads inside Vitrail's open Vulkan render pass; `VitrailBridge` ends that pass before its transfer, so Vitrail crashed with `Cannot submit a renderpass if one hasn't been started!`. On Vitrail the terrain hook no longer drains uploads; the client tick does.
- **Bundled pack rejected by Vitrail:** `iris.features.required` listed `TESSELLATION_SHADERS`, which Vitrail 0.13.0-beta does not serve, so nothing was drawn. Tessellation is now optional (`iris.features.optional`), and Iris keeps using it where available.
- **Vitrail Sodium range:** kept at `>=0.9.0 <=0.9.2`; Sodium 0.9.4+mc26.2 crashes Vitrail 0.13.0-beta and is rejected by Iris 1.11.4.

### Repository Presentation & Hygiene

- Rewrote `README.md` as a centered flagship overview with the temporary aperture icon, shields.io badges, highlights, a verified loader/target matrix, a Mermaid architecture overview, player and developer quick starts, and a documentation index.
- Added `docs/ARCHITECTURE.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `.editorconfig`, `.gitattributes`, GitLab issue templates (bug report, feature request, shaderpack compatibility), and a default merge request template.
- Upgraded `CONTRIBUTING.md` with the per-target JDK/Gradle matrix, shader validators, the Python test suite, the Markdown link check, and the headless Minecraft verification gate.
- Added `scripts/check_markdown_links.py`, which checks relative links, images, and anchors in tracked Markdown files.
- Removed the committed runtime log `latest.log` and the unreferenced third-party `Photonics-0.3.4-neoforge-1.21.1-fixed-with-restir.jar` (Photonics, All-Rights-Reserved) from the repository root. Both Derivative 26.5 shaderpack ZIPs stay at the root because CI and the Compatibility Engine tests read them there.
- Extended `.gitignore` for logs, heap dumps, Python caches, and IDE files; replaced stale `github.com/DissipateIn/Softraced` links in Markdown with this GitLab project or plain historical references.

### Fixed (Wave 6 Audit & Polish)
- **NeoForge `GL_INVALID_OPERATION in glBufferSubData`:** Replaced direct `glBufferSubData` on Iris's immutable SSBOs in `neoforge/.../IrisBridge.java` with bounds-checked immutable-storage detection and a reusable, capacity-doubling mutable staging buffer + `GL31C.glCopyBufferSubData` while preserving previous GL buffer bindings.
- **Forge `OculusBridge` Staging Reuse:** Upgraded `forge/.../OculusBridge.java` staging buffer to reuse capacity across uploads and validate `GL15C.glIsBuffer(stagingBuffer)` across context recreations.
- **Packkit Sync:** Synced `sr_lighting.glsl`, `sr_buffers.glsl`, and `sr_restir_gi.glsl` across all four loader `packkit/` directories (`fabric`, `forge`, `neoforge`, `vitrail`) with canonical `pack/shaders/softraced/`.
- **Test Discovery & CI Matrix Parity:** Added `scripts/tests/__init__.py` so `unittest discover -s scripts` runs all **157** Python tests (including the 21 Euphoria Patches tests), and added `neoforge_2612`, `fabric_2641`, and `validate_shader_manifest_dispatch.py` to `.gitlab-ci.yml`.
