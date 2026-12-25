# Changelog

All notable changes to **Softraced** are documented in this file.

## [0.10.4] - 2026-12-25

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

### Fixed (Wave 6 Audit & Polish)
- **NeoForge `GL_INVALID_OPERATION in glBufferSubData`:** Replaced direct `glBufferSubData` on Iris's immutable SSBOs in `neoforge/.../IrisBridge.java` with bounds-checked immutable-storage detection and a reusable, capacity-doubling mutable staging buffer + `GL31C.glCopyBufferSubData` while preserving previous GL buffer bindings.
- **Forge `OculusBridge` Staging Reuse:** Upgraded `forge/.../OculusBridge.java` staging buffer to reuse capacity across uploads and validate `GL15C.glIsBuffer(stagingBuffer)` across context recreations.
- **Packkit Sync:** Synced `sr_lighting.glsl`, `sr_buffers.glsl`, and `sr_restir_gi.glsl` across all four loader `packkit/` directories (`fabric`, `forge`, `neoforge`, `vitrail`) with canonical `pack/shaders/softraced/`.
- **Test Discovery & CI Matrix Parity:** Added `scripts/tests/__init__.py` so `unittest discover -s scripts` runs all **157** Python tests (including the 21 Euphoria Patches tests), and added `neoforge_2612`, `fabric_2641`, and `validate_shader_manifest_dispatch.py` to `.gitlab-ci.yml`.
