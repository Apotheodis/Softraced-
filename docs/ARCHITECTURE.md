# Softraced Architecture

This document describes how Softraced moves world data from Minecraft into a shader pack's compute pipeline. Loader-specific code lives in adapters; the scene logic lives in `dev.softraced.core`, which is mirrored across `fabric/`, `neoforge/`, `forge/`, and `vitrail/`.

```mermaid
flowchart TD
    W[Minecraft client world] --> H[Dirty-section hooks<br/>SrHookRouter]
    W --> S[Client-thread column snapshots]
    H --> S
    S --> P[Multi-Threading v2 workers<br/>SrTaskPool + SrSectionPriority]
    P --> K[Packed SSBO ranges<br/>SrStagingHandoff]
    K --> U[Loader bridge upload<br/>IrisBridge / OculusBridge / VitrailBridge]
    U --> G[7 SSBOs in the shader pack]
    G --> R[ReSTIR direct + ReSTIR GI compute passes]
    R --> F[SVGF a-trous filtering]
    F --> X[Lower-res bilateral upscaler<br/>sr_upscale.glsl]
    X --> O[Shader pack composite output]
    CE[Compatibility Engine<br/>+ Euphoria Patches adapter] -. adapts offline .-> G
```

## 1. World capture

Only the client thread reads live Minecraft world state. For each scheduled column it captures a bounded immutable snapshot (positions, state indices, block descriptions, colours, materials, and a halo for multi-block spill checks) tagged with a window generation so stale work is dropped after dimension changes or window shifts. See [MULTITHREADING.md](MULTITHREADING.md).

The voxel window is 256 × 128 × 256 by default, with an optional 512 × 128 × 512 wide window that must be enabled in both the mod and the pack and requires a restart.

## 2. Guarded Photonics-style hooks

Dirty-section notifications come from bytecode-only Mixin plugins (`SoftracedFabricMixinPlugin`, `SoftracedNeoForgeMixinPlugin`, `SoftracedMixinPlugin` on Forge). The plugins inspect target bytecode and never call `Class.forName`, so a missing or renamed optional target (Sodium, Embeddium, Iris, Oculus) disables only that hook.

Hooked sources:

- Minecraft `LevelRenderer` and `ClientChunkCache` (section and block changes, chunk loads and drops)
- Sodium / Embeddium `RenderSectionManager.scheduleRebuild`
- Iris / Oculus pipeline lifecycle (level begin)

All sources funnel into the lock-free `SrHookRouter`, which marks sections dirty for rescanning. At runtime the mod logs `Softraced dirty-section hooks active: ...` with per-source counters.

These hooks and the Multi-Threading v2 classes are present in the Fabric (including the 26.2 Iris profile), NeoForge, Forge, and Vitrail modules. On Vitrail, the Sodium terrain hook does not drain SSBO uploads, because doing so inside Vitrail's open Vulkan render pass crashed the client; the client tick performs the upload instead (!29).

## 3. Multi-Threading v2 voxelizer

- `SrTaskPool`: bounded worker pool with zero-allocation per-thread scratch (`BatchScratch`) and core/mobile-aware worker caps.
- `SrSectionPriority`: orders dirty sections by camera distance so nearby geometry updates first.
- `SrStagingHandoff`: lock-free handoff of packed results from workers to the render thread.
- `SrDimensionProfile`: dynamic `minY`/`maxY`, sky, and ceiling for vanilla and modded dimensions.
- `SrEmissiveColor`: emissive colour from `BlockState.getLightEmission`, baked sprite colour, and `BlockColors` tint.

Minecraft world access and graphics uploads stay on their owning threads. See [MULTITHREADING.md](MULTITHREADING.md) and [MODDED_DIMENSIONS_AND_LIGHTS.md](MODDED_DIMENSIONS_AND_LIGHTS.md).

## 4. Immutable-safe SSBO staging

Each loader bridge uploads dirty ranges on the render thread:

- `fabric/.../iris/IrisBridge.java` and the 1.21.11 variant
- `neoforge/.../neoforge/IrisBridge.java`
- `forge/.../forge/OculusBridge.java`
- `vitrail/.../vitrail/VitrailBridge.java` (Vulkan path)

Iris can allocate pack SSBOs as immutable storage (`glBufferStorage` without `GL_DYNAMIC_STORAGE_BIT`). A direct `glBufferSubData` into such a buffer raises `GL_INVALID_OPERATION`. The NeoForge bridge validates the range, detects immutable storage, copies through a reusable capacity-doubling mutable staging buffer with `glCopyBufferSubData`, and restores previous buffer bindings. The Forge `OculusBridge` reuses staging capacity across uploads and checks `glIsBuffer` across context recreation.

Small dirty spans use bounded contiguous range updates; large spans fall back to a full-buffer upload.

## 5. SSBO contract

Softraced owns SSBO slots 2..8 (seven buffers, 8,220,720 bytes in the verified default window), defined by `SrLayout` and `sr_buffers.glsl`. A pack is treated as Softraced-enabled only when it declares and size-matches these buffers. Packs that already use those slots are adapted offline by relocating the pack's own buffers. See [SHADER_INTEGRATION_CONTRACT.md](SHADER_INTEGRATION_CONTRACT.md).

## 6. Lighting pipeline

- Three exclusive pack lighting modes: **OFF**, **BASIC** (one-sample direct voxel tracing), and **RESTIR**.
- Overworld reflective materials may use a bounded Softraced voxel-world ray before falling back to the pack's screen-space/sky reflection. The toggle is `SR_WORLD_REFLECTIONS`; OFF bypasses this voxel reflection path.
- ReSTIR direct lighting with light-identity-validated history.
- ReSTIR GI with world-space hit history. The integrand is one-bounce diffuse; opt-in `SR_GI_SKY_OCCLUSION` adds clamped multi-bounce albedo energy conservation.
- Temporal accumulation validated by depth, normal, material, and albedo, with motion-weighted history and neighbourhood clipping.
- Three SVGF à-trous stages, with variance-guided temporal clamping added in Wave 5.
- Lower-resolution lighting: `SR_LOW_RES_LIGHTING` (on by default) and `SR_LIGHTING_SCALE` (`50%` / `75%` default / `100%`) scale the compute dispatches; `sr_upscale.glsl` reconstructs full resolution with a 2×2 depth/normal bilateral filter and a 3×3 silhouette pinhole fallback. See [RENDER_SCALING.md](RENDER_SCALING.md).

## 7. Compatibility Engine and Euphoria Patches

`scripts/softraced_compat_engine.py` analyzes a shaderpack archive, detects its family, applies the matching adapter, remaps colliding SSBOs (`--remap-ssbo`), and validates the result, optionally with an idempotency check. The `euphoria_patches` adapter handles packs generated by EuphoriaPatcher, relocating the inherited `bufferObject.3` automatically (`--euphoria-safe`). See [COMPATIBILITY_ENGINE.md](COMPATIBILITY_ENGINE.md), [EUPHORIA_PATCHES.md](EUPHORIA_PATCHES.md), and [COMPATIBILITY_MATRIX.md](COMPATIBILITY_MATRIX.md).

## 8. Configuration

`config/softraced.json` is written atomically. The Jade-style `SoftracedConfigScreen` is opened with `K`, `/softraced settings`, Fabric Mod Menu, or the Forge / NeoForge Mods screen (including Better ModList). See [CONFIGURATION.md](CONFIGURATION.md).

## 9. Verification boundary

Headless verification runs Minecraft under Xvfb with Mesa llvmpipe. It proves loading, mixin application, shader compilation, hook activation, and SSBO uploads. It does not prove visual quality or hardware GPU performance.
