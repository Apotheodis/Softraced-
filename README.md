<div align="center">

<img src="docs/assets/softraced-icon.png" alt="Softraced icon" width="120" />

# Softraced

**Software voxel ray tracing, ReSTIR direct lighting, and ReSTIR global illumination for Minecraft Java shader packs.**

[![GitLab Repository](https://img.shields.io/badge/GitLab-leonardo.devrkart%2Fsoftraced-FC6D26?logo=gitlab&logoColor=white)](https://gitlab.com/leonardo.devrkart/softraced)
[![License: LGPL-3.0-only](https://img.shields.io/badge/License-LGPL--3.0--only-blue.svg)](LICENSE)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1%20%E2%80%93%2026.4.1-62B47A?logo=minecraft&logoColor=white)](docs/COMPATIBILITY_MATRIX.md)
[![Loaders](https://img.shields.io/badge/Loaders-Fabric%20%C2%B7%20NeoForge%20%C2%B7%20Forge%20%C2%B7%20Vitrail-DBD0B4)](#verified-loader--target-matrix)
[![Shaders](https://img.shields.io/badge/Shaders-Iris%20%C2%B7%20Oculus%20%C2%B7%20Vitrail%20%C2%B7%20Euphoria%20Patches-8A2BE2)](docs/EUPHORIA_PATCHES.md)
[![Headless Verified](https://img.shields.io/badge/Headless%20Verified-Mesa%20llvmpipe-success)](#verification-status)

</div>

Softraced is a client-side Minecraft Java mod that gives compatible Iris, Oculus, and Vitrail shader packs a Minecraft-world integration layer. It scans nearby blocks, voxelizes the scene, selects and tracks light sources, and uploads scene data through shader-storage buffers (SSBOs) that the shader pack's GLSL compute pipeline traces against. No hardware ray-tracing units or vendor RT extensions are required.

Softraced is an independent project. It is **not affiliated with, endorsed by, or derived from** Photonics, Iris, Oculus, Sodium, Embeddium, Vitrail, or Euphoria Patches.

> **Project status:** experimental, version `0.9.0`. Builds, self-tests, and headless Minecraft runtime checks (Mesa llvmpipe under Xvfb) passed for all eight targets in the matrix below (Wave 6 for six targets; the Fabric 26.2 Vitrail and Iris targets in !29). Headless runtime proof is **not** visual-quality or hardware-GPU performance proof.

---

## Highlights

- **ReSTIR Direct Lighting + ReSTIR GI.** Temporal/spatial ReSTIR direct lighting and ReSTIR GI with world-space hit history, receiver depth/normal validation, and material/albedo-aware temporal, spatial, and disocclusion reuse. The GI integrand is currently one-bounce diffuse; opt-in `SR_GI_SKY_OCCLUSION` adds clamped multi-bounce albedo energy conservation.
- **Voxel World-Space Reflections.** Reflective materials in the Overworld, Nether, and End can trace against Softraced's uploaded voxel grid, with bounded ray distance and each dimension's existing screen-space/sky fallback. Nether voxel hits receive Nether fog. No extra image binding is required; physical-GPU image quality and cost still need validation.
- **Adjustable Lower-Resolution Lighting + Bilateral Upscaler (active by default).** `SR_LOW_RES_LIGHTING` with `SR_LIGHTING_SCALE` at `50%` / `75%` (Balanced, default) / `100%`, scaling all 11 Softraced compute dispatches and reconstructing full resolution with the depth- and normal-aware bilateral upscaler `sr_upscale.glsl` plus a 3×3 silhouette pinhole fallback.
- **Multi-Threading v2.** Lock-free `SrStagingHandoff`, zero-allocation per-thread scratch in `SrTaskPool`, core/mobile-aware worker caps, parallel cache-local scans for disjoint aligned voxel columns, and camera-distance prioritized dirty sections (`SrSectionPriority`).
- **Guarded Photonics-Style Hooks.** Bytecode-only Mixin plugins (never `Class.forName`) route Minecraft `LevelRenderer` / `ClientChunkCache`, Sodium / Embeddium `RenderSectionManager.scheduleRebuild`, and Iris / Oculus pipeline lifecycle events through the lock-free `SrHookRouter`.
- **Modded Dimensions & Emissive Blocks.** Dynamic `SrDimensionProfile` (build height, sky, ceiling) and dynamic `SrEmissiveColor` sampling from `BlockState.getLightEmission`, baked sprite colour, and `BlockColors` tint.
- **Jade-Style In-Game Settings Menu.** Live-searchable, categorized `SoftracedConfigScreen` (key `K`, `/softraced settings`) with atomic `config/softraced.json`; reachable from Fabric Mod Menu and from the Forge / NeoForge Mods screen, including Better ModList.
- **Softraced Compatibility Engine + First-Class Euphoria Patches Support.** `scripts/softraced_compat_engine.py` detects shaderpack families, adapts packs, and remaps colliding SSBOs; the dedicated `euphoria_patches` adapter (`--euphoria-safe`) was headless-verified with real EuphoriaPatcher `1.11.8-r5.10.1` and Complementary Unbound `r5.10.1`.
- **Mobile / Low-VRAM Presets.** Opt-in `SR_RESTIR_PRESET` (Mobile / Low-VRAM and Photonics Parity), conditional `sr_spatial_res` allocation (−31.64 MiB at 1080p for Mobile / 1-round presets), `mobileSafeMode`, and GLES translation-layer detection.
- **Immutable-Safe SSBO Uploads.** Range-validated uploads that detect immutable Iris SSBO storage and copy through a reusable mutable staging buffer (`glCopyBufferSubData`) instead of failing with `GL_INVALID_OPERATION`.
- **Temporary Aperture Icon.** `assets/softraced/icon.png` (512×512 RGBA) is wired into every loader's mod metadata.

## Verified Loader & Target Matrix

Evidence: the Wave 6 headless runtime logs recorded on 2026-12-25. Every Wave 6 run below exited `0`, submitted `Softraced SSBO upload submitted (7 buffers, 8220720 bytes)`, and logged `0` `GL_INVALID_OPERATION` and `0` mixin errors, on Mesa llvmpipe.

| Loader | Minecraft | Build JDK (bytecode) | Gradle wrapper | Shader loader (verified runtime) | Renderer (verified runtime) | Headless verified |
| --- | --- | --- | --- | --- | --- | --- |
| Fabric | 1.21.11 | 25 (21) | 9.9.0 | Iris 1.10.8 | Sodium 0.8.15 | Yes — Wave 6 |
| Fabric | 26.2 | 25 (25) | 9.9.0 | Iris 1.11.4 (`fabric/` `-Ptarget262=true`, OpenGL) | Sodium 0.9.2 | Yes — !29 |
| Fabric + Vitrail | 26.2 | 25 (25) | 9.9.0 | Vitrail 0.13.0-beta (native Vulkan) | Sodium 0.9.2 | Yes — !29 |
| Fabric | 26.3 | 25 (25) | 9.9.0 | Iris 1.12.3 | Sodium 0.9.4 | Yes — Wave 6 |
| Fabric | 26.4.1 | 25 (25) | 9.9.0 | Iris 1.12.5 | Sodium 0.9.4 | Yes — Wave 6 |
| NeoForge 21.1.268 | 1.21.1 | 21 (21) | 9.9.0 | Iris 1.8.14-beta.1 | Sodium 0.8.15 | Yes — Wave 6 |
| NeoForge 26.1.2.130 | 26.1.2 | 25 (25) | 9.9.0 | Iris 1.11.4 | Sodium 0.9.2 | Yes — Wave 6 |
| Forge 47.3.0 | 1.20.1 | 17 (17) | 8.8 | Oculus 1.8.0 | Embeddium 0.3.31 | Yes — Wave 6 |

**Fabric 26.2 note (!29).** Both 26.2 paths were verified headless with Fabric Loader 0.20.1, Fabric API 0.161.2+26.2, Sodium 0.9.2+mc26.2, and Mod Menu 20.0.5: exit `0`, shaderpack integration detected, dirty-section hooks active, and `Softraced SSBO upload submitted (7 buffers, 8220720 bytes)`. The Vitrail path ran on the Vulkan llvmpipe backend; the Iris path ran on OpenGL Mesa. Sodium 0.9.4+mc26.2 is not compatible with either path: it breaks Iris 1.11.4 and crashes Vitrail 0.13.0-beta during mixin application. The Vitrail module now includes Multi-Threading v2, modded dimensions and emissive colours, guarded Minecraft/Sodium hooks, and the Jade-style settings screen with Mod Menu.

## Architecture Overview

```mermaid
flowchart LR
    A[World / Chunks] --> B[Guarded Photonics-Style Hooks<br/>SrHookRouter + bytecode-only Mixin plugins]
    B --> C[Multi-Threading v2 Voxelizer<br/>SrTaskPool · SrStagingHandoff · SrSectionPriority]
    C --> D[Immutable-Safe SSBO Staging<br/>IrisBridge · OculusBridge · VitrailBridge]
    D --> E[GLSL / SPIR-V ReSTIR Direct + GI<br/>SVGF à-trous · 0.75x lighting + bilateral upscaler]
    E --> F[Iris / Oculus / Vitrail shader pipeline]
```

1. **Capture.** Only the client thread reads live world state; it captures immutable column snapshots.
2. **Voxelize.** Worker threads in `SrTaskPool` prepare geometry and pack dirty SSBO ranges, handing results back through `SrStagingHandoff`.
3. **Upload.** The loader bridge uploads on the render thread, using a staging-buffer copy when the shader loader allocated immutable storage.
4. **Trace and filter.** The shader pack runs Softraced compute passes (direct lighting, ReSTIR, GI, SVGF filtering, upscaling) against the seven-SSBO contract.
5. **Compatibility.** The offline Compatibility Engine adapts third-party packs, including Euphoria Patches output, to that contract.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full design.

## Quick Start

### Players

1. Install the loader and shader pipeline for your Minecraft version (see the matrix above).
2. Put the matching Softraced JAR in the instance's `mods` folder.
3. Install a Softraced-enabled shader pack: copy the contents of `pack/` into a shader-pack folder or zip them, and place it in `shaderpacks/`.
4. To use another pack, adapt it offline and install the separate output archive:

   ```sh
   python3 scripts/softraced_compat_engine.py analyze MyPack.zip
   python3 scripts/softraced_compat_engine.py adapt MyPack.zip --output MyPack-Softraced.zip
   python3 scripts/softraced_compat_engine.py validate MyPack-Softraced.zip --idempotency-check
   ```

5. Enable the pack, then press `K` or run `/softraced settings` to open the settings menu.

Softraced stays inactive when the selected pack does not declare and size-match the expected SSBO buffers. For Euphoria Patches, follow the install order in [docs/EUPHORIA_PATCHES.md](docs/EUPHORIA_PATCHES.md).

### Developers

```sh
cd forge    && ./gradlew clean selfTest build                    # Forge 1.20.1 (JDK 17)
cd neoforge && ./gradlew clean selfTest build                    # NeoForge 1.21.1 (JDK 21)
cd neoforge && ./gradlew clean selfTest build -Ptarget2612=true  # NeoForge 26.1.2 (JDK 25)
cd fabric   && ./gradlew clean selfTest build -Ptarget12111=true # Fabric 1.21.11 (JDK 25 runtime, bytecode 21)
cd fabric   && ./gradlew clean selfTest build                    # Fabric 26.3 (JDK 25)
cd fabric   && ./gradlew clean selfTest build -Ptarget2641=true  # Fabric 26.4.1 (JDK 25)
cd vitrail  && ./gradlew clean selfTest build                    # Fabric 26.2 + Vitrail (JDK 25)
cd fabric   && ./gradlew clean selfTest build -Ptarget262=true   # Fabric 26.2 + Iris 1.11.4 (JDK 25)
```

Static checks from the repository root:

```sh
python3 scripts/validate_shader_manifest_dispatch.py
python3 scripts/validate_shaderpack_bindings.py
python3 scripts/validate_shaders.py
python3 -m unittest discover -s scripts -p 'test_*.py'
python3 scripts/check_markdown_links.py
```

## Configuration & Commands

Configuration lives in `config/softraced.json`; see [docs/CONFIGURATION.md](docs/CONFIGURATION.md) for every key.

- `/softraced settings` — open the settings screen.
- `/softraced reload` — reload configuration and resource-pack-derived block data.
- `/softraced export [radius]` — export nearby voxels to `config/softraced_exports/` as a MagicaVoxel `.vox` file.

Light definitions use the native Softraced format in `shaders/softraced_lights.json`, with optional user overrides in `config/softraced_lights.json`. Legacy Photonics-style `ph_lights.json` definitions are not supported.

## Verification Status

- Wave 6 headless runs passed for Fabric 1.21.11, 26.3, 26.4.1, NeoForge 1.21.1, 26.1.2, and Forge 1.20.1 with the dirty-section hooks active and 7 SSBOs (8,220,720 bytes) uploaded.
- Fabric 26.2 headless runs (!29) passed for both Vitrail 0.13.0-beta (Vulkan llvmpipe) and Iris 1.11.4 (OpenGL) with Sodium 0.9.2, shaderpack integration detected, dirty-section hooks active, and 7 SSBOs (8,220,720 bytes) uploaded.
- The NeoForge immutable-SSBO fix reduced `GL_INVALID_OPERATION` log lines from 134 to 0 on 1.21.1 and from 101 to 0 on 26.1.2.
- Shaderpack compatibility: 21 of 24 matrix targets are headless verified; 0 of 24 have physical-GPU visual verification ([docs/COMPATIBILITY_MATRIX.md](docs/COMPATIBILITY_MATRIX.md)).
- Not verified: rendered image quality, frame times on physical desktop GPUs, mobile launchers and MobileGL/MobileGlues renderers, and interactive clicking through the settings GUI.

## Documentation

| Document | Contents |
| --- | --- |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | End-to-end systems architecture |
| [docs/COMPATIBILITY_ENGINE.md](docs/COMPATIBILITY_ENGINE.md) | Compatibility Engine design and adapters |
| [docs/COMPATIBILITY_MATRIX.md](docs/COMPATIBILITY_MATRIX.md) | 24-shaderpack compatibility matrix |
| [docs/CONFIGURATION.md](docs/CONFIGURATION.md) | Configuration keys and settings menu |
| [docs/EUPHORIA_PATCHES.md](docs/EUPHORIA_PATCHES.md) | Euphoria Patches install order and SSBO remapping |
| [docs/GPU_PROFILING.md](docs/GPU_PROFILING.md) | GPU pass profiling and log telemetry |
| [docs/MOBILE_RENDERER_COMPATIBILITY.md](docs/MOBILE_RENDERER_COMPATIBILITY.md) | Mobile launcher and renderer notes |
| [docs/MOBILE_RENDERER_TEST_MATRIX.md](docs/MOBILE_RENDERER_TEST_MATRIX.md) | Reproducible launcher/renderer test matrix |
| [docs/MODDED_DIMENSIONS_AND_LIGHTS.md](docs/MODDED_DIMENSIONS_AND_LIGHTS.md) | Modded dimensions and emissive blocks |
| [docs/MULTITHREADING.md](docs/MULTITHREADING.md) | CPU multithreading and upload benchmarks |
| [docs/PERFORMANCE_BENCHMARKS.md](docs/PERFORMANCE_BENCHMARKS.md) | Presets, memory budget, headless results |
| [docs/PERFORMANCE_OPTIMIZATION_AUDIT.md](docs/PERFORMANCE_OPTIMIZATION_AUDIT.md) | Performance optimization audit |
| [docs/PHOTONICS_FEATURE_PARITY.md](docs/PHOTONICS_FEATURE_PARITY.md) | Feature comparison notes against Photonics |
| [docs/RENDER_SCALING.md](docs/RENDER_SCALING.md) | Lower-resolution lighting and upscaling |
| [docs/SHADERPACK_INJECTION_ARCHITECTURE.md](docs/SHADERPACK_INJECTION_ARCHITECTURE.md) | Shaderpack injection architecture |
| [docs/SHADER_INTEGRATION_CONTRACT.md](docs/SHADER_INTEGRATION_CONTRACT.md) | SSBO and image binding contract |
| [docs/WATER_TRANSPORT.md](docs/WATER_TRANSPORT.md) | Water light transport notes |
| [shaderpacks/patches/README.md](shaderpacks/patches/README.md) | Declarative shaderpack patch tool |
| [ROADMAP.md](ROADMAP.md) | Roadmap and completed waves |
| [CHANGELOG.md](CHANGELOG.md) | Release notes |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Development setup and MR workflow |
| [SECURITY.md](SECURITY.md) | Vulnerability reporting |
| [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) | Community expectations |
| [LICENSE](LICENSE) | LGPL-3.0-only |

## Repository Layout

- `fabric/` — Fabric targets for 1.21.11, 26.3, and 26.4.1 (Iris), plus the 26.2 Iris profile in `fabric/src/262/` (`-Ptarget262=true`)
- `neoforge/` — NeoForge targets for 1.21.1 and 26.1.2 (Iris)
- `forge/` — Forge 1.20.1 (Oculus + Embeddium)
- `vitrail/` — Fabric 26.2 on Vitrail Shaders
- `pack/` — bundled shader pack and pack-side integration
- `shaderpacks/` — patch manifests, family adapters, and test packs
- `scripts/` — validators, Compatibility Engine, telemetry tools, and tests
- `.gitlab-ci.yml` — GitLab CI pipeline

## Launcher & Mobile Renderers

Softraced does not depend on a particular launcher. Android launchers using MobileGL/MobileGlues remain experimental; a successful build is not proof of mobile runtime support. When reporting a problem, include the launcher and version, Minecraft version, loader, shader pipeline and version, renderer, GPU/driver, Softraced and shader-pack versions, and a fresh `latest.log`.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Please follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## License & Attribution

Softraced mod sources are licensed under [LGPL-3.0-only](LICENSE). Shader-pack and third-party licensing may differ; see [pack/license.txt](pack/license.txt).

Softraced is an independent project and is not affiliated with, endorsed by, or derived from Photonics, Iris, Oculus, Sodium, Embeddium, Vitrail, Euphoria Patches, or their authors. Those names are used only to describe compatibility.
