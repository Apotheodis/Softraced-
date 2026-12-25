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
