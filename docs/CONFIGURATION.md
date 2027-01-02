# Softraced configuration (Fabric, Forge, and NeoForge)

Softraced stores user settings in `config/softraced.json`. The file is pretty-printed and written atomically (temporary file, then rename). A missing file is created with defaults. Corrupt JSON falls back to defaults without crashing. Existing `SrConfig` keys are preserved when the expanded options are saved.

Schema version key: `schemaVersion` (currently `3`). The older `configVersion` key remains for legacy migration.

## Opening the settings screen

- Press **K** (GLFW key `75`, configurable with `settingsKey`; `0` disables the key).
- Run `/softraced settings`.
- **Fabric (`1.21.11`, `26.3`, `26.4.1`) — Mod Menu:** Softraced → Configure. Mod Menu is optional (`suggests`); if absent, the `modmenu` entrypoint is never loaded.
- **Forge (`1.20.1`) & NeoForge (`1.21.1`, `26.1.2`) — Mods / Better ModList:** Softraced → Config via `ConfigScreenHandler.ConfigScreenFactory` (Forge) and `IConfigScreenFactory` (NeoForge).

The screen is Jade-inspired: title and live search, category tabs (**All**, **General**, **World Sync**, **Performance**, **Compatibility**), a scrollable option list (mouse wheel or scroll buttons), per-option **Reset**, and a footer with **Reset All**, **Cancel**, and **Save & Done**. Cancel discards unsaved edits. Save writes `config/softraced.json` and applies the values live. Options controlled by the active shader pack's own menu are shown disabled.

## Options

### General

| Key | Default | Runtime effect |
| --- | --- | --- |
| `enabled` | `true` | Master toggle. Off publishes an inactive scene and stops scanning and SSBO uploads. |
| `autoDetectShaderpack` | `true` | Off accepts only packs that ship `shaders/softraced_integration.json`. |
| `showStartupBanner` | `true` | Logs the initialization line. |
| `mobileSafeMode` | `false` | One CPU worker, half scan budget, pending queue capped at 8, doubled upload interval. |
| `perfMode` | `2` | CPU update budget: 0 full, 1 balanced, 2 low latency. |
| `wideWindow` | `false` | 512-wide voxel window. Requires a restart and the pack option. |
| `settingsKey` | `75` | GLFW key that opens the settings screen. |

### Voxel & World Sync

| Key | Default | Runtime effect |
| --- | --- | --- |
| `scanColumnsPerTick` | `4` | 8x8 columns rescanned per tick. |
| `dirtySectionRebuildLimit` | `16` | Section snapshots committed per processing pass; the rest stay queued. |
| `pendingSnapshotLimit` | `16` | Pending snapshot queue before scanning pauses. |
| `traceRadius` | `64` | Lighting trace radius in blocks. |
| `maxLightsPerChunk` | `8` | Traced lights per chunk column. |
| `maxLights` | `128` | Global block-light cap. |
| `lightReselectIntervalTicks` | `0` | Ticks between light re-selection. `0` follows `perfMode`. |
| `handheldLights` | `true` | Handheld / dynamic held lights. |
| `enchantedItemLightStrength` | `1.0` | Wave 9. Strength of the violet glint light from enchanted (glinting) held and offhand items, clamped to `0.0`-`2.0`. `0.0` disables enchanted-item glint light; `2.0` doubles it. Enchanted items without native emission (swords, tools) emit a faint glint light of their own. The native light of emissive held items (torches, glowstone, lava buckets) is never reduced. Independent of the quality preset. Configs written before Wave 9 load with the default `1.0`. |
| `emissiveBlockSync` | `true` | Automatic traced lights for emissive blocks without a definition. |
| `translucentBlockSync` | `true` | Glass, ice, and water are translucent. Off treats them as opaque. |
| `tintFoliage` | `false` | Grass/leaf tint. |
| `textureColors` | `false` | Resource-pack face colours and LabPBR data. |

Block entities are voxelized through their block states; there is no separate block-entity sync path. The section scan budget covers them.

### GPU & Performance

| Key | Default | Runtime effect |
| --- | --- | --- |
| `workerThreads` | `0` | CPU pool cap. `0` = automatic: 1 worker on 1–4 cores, 2 on 5–6, 3 on 7–8, and 4 on 9+. Explicit values clamp to 1..8; on Fabric/Vitrail, `mobileSafeMode` caps this at 1. |
| `uploadIntervalTicks` | `0` | Minimum ticks between voxel uploads. `0` follows `perfMode`. |
| `ssboUploadBudgetKiB` | `0` | Per-upload byte budget. `0` = unlimited. Excess buffers are deferred. |
| `deferSsboOutsideRenderPass` | `true` | On Minecraft 26.3, defer SSBO writes while a render pass is open. |
| `telemetrySamplingInterval` | `120` | Samples per rolling telemetry window (10..600). |

### Compatibility & Diagnostics

| Key | Default | Runtime effect |
| --- | --- | --- |
| `irisBridgeStrictMode` | `false` | Reject packs that omit the integration manifest. |
| `logSsboUploads` | `false` | Log every SSBO upload. The first upload is always logged. |
| `debugTelemetry` | `true` | Rolling scan, packing, upload, and pool telemetry. |
| `allowSourceProviderInjection` | `true` | Minecraft 26.3 only: wrap Iris shader source provider. |

Shader-pack lighting options (GI distance, lighting mode, ReSTIR presets) stay in the shader pack's own settings menu.
The bundled shader pack also exposes `SR_WORLD_REFLECTIONS` (enabled by default), `SR_REFLECTION_DISTANCE` (96 blocks by default), `SR_REFLECTION_QUALITY` (`0` = Fast: roughness `<= 0.35`, `<= 32` blocks; `1` = Balanced: roughness `<= 0.60`, `<= 64` blocks; `2` = High, default: all reflective surfaces up to `SR_REFLECTION_DISTANCE`), and `SR_WATER_WORLD_REFLECTIONS` (enabled by default, traces above-water water, stained glass, ice, and Distant Horizons water). The voxel reflection paths run in Overworld, Nether, and End in BASIC and RESTIR, and are skipped in OFF. If the voxel ray misses, exceeds the quality roughness cutoff, is underwater, or the mod is inactive, the pack's screen-space and sky reflection paths remain available.

## Quality presets

`qualityPreset` selects a one-click performance profile in the **GPU & Performance** category of the settings screen on Fabric, Forge, NeoForge, and Vitrail. The cycle order is **Low -> Medium -> High -> Custom -> Low**.

| Preset | `lightingScale` | `restirPreset` | Worker cap | `memoryBudgetMb` | Intended hardware |
| --- | --- | --- | --- | --- | --- |
| `LOW` | `50` (0.50x) | `0` BASIC / Lightweight | `1` | `32` | Mobile, iGPU, GL4ES, Zink |
| `MEDIUM` | `75` (0.75x) | `1` Balanced ReSTIR | `0` (automatic) | `64` | Balanced default |
| `HIGH` | `100` (1.00x) | `2` Photonics ReSTIR parity | `4` | `128` | Desktop high-end |
| `CUSTOM` | unchanged | unchanged | unchanged | unchanged | Any manual combination |

Applying `LOW`, `MEDIUM`, or `HIGH` rewrites the four coupled fields deterministically. Selecting `CUSTOM` keeps the current values. Editing `lightingScale`, `restirPreset`, the worker cap (`workerThreads` on Fabric/Vitrail, `cpuWorkers` on Forge/NeoForge), or `memoryBudgetMb` by hand switches the reported preset to `CUSTOM` without changing the other values. **Reset All** restores the `MEDIUM` defaults.

| Key | Default | Meaning |
| --- | --- | --- |
| `qualityPreset` | `MEDIUM` | `LOW`, `MEDIUM`, `HIGH`, or `CUSTOM`. |
| `lightingScale` | `75` | Lighting resolution targeted by the preset: `50`, `75`, or `100`. Other values snap to the nearest supported scale. |
| `restirPreset` | `1` | ReSTIR quality targeted by the preset: `0` BASIC / Lightweight, `1` Balanced ReSTIR, `2` Photonics ReSTIR parity. |
| `memoryBudgetMb` | `64` | Memory budget in MiB for queued section snapshots and staged SSBO uploads. Clamped to `[16, 256]`. |

The worker cap and `memoryBudgetMb` take effect in the mod runtime as soon as the config is saved.

### Preset -> shader pack option sync

Since Wave 8C, saving or applying settings in the Softraced settings screen also syncs the preset directly into the active shader pack's Iris/Oculus/Vitrail option file, `shaderpacks/<active pack>.txt` (Fabric, Forge/Oculus, NeoForge, and Vitrail). Only `SR_LIGHTING_MODE`, `SR_RESTIR_PRESET`, and `SR_LIGHTING_SCALE` are updated; every other option in that file stays untouched.

| Saved `restirPreset` | Saved `lightingScale` | Written shader options |
| --- | --- | --- |
| `0` (LOW / BASIC) | `50` | `SR_LIGHTING_MODE=1`, `SR_LIGHTING_SCALE=50` (`SR_RESTIR_PRESET` left as the player set it, since BASIC ignores it) |
| `1` (MEDIUM / Balanced ReSTIR) | `75` | `SR_LIGHTING_MODE=2`, `SR_RESTIR_PRESET=0`, `SR_LIGHTING_SCALE=75` |
| `2` (HIGH / Photonics parity) | `100` | `SR_LIGHTING_MODE=2`, `SR_RESTIR_PRESET=2`, `SR_LIGHTING_SCALE=100` |
| `CUSTOM` | any | Uses the saved `restirPreset` and `lightingScale` with the same mapping |

The synced values take effect on the next shader reload or pack load (for example `F3+R`, toggling shaders, or reselecting the pack). The sync is idempotent and atomic, creates the options file if the pack has none yet, and fails open: if no shader pack is active, or the options file is read-only, settings are still saved and the pack file is left unchanged. Editing the same options later in the shader pack's own menu overrides the synced values until settings are saved again. `SR_LIGHTING_SCALE` only changes the resolution while the pack option `SR_LOW_RES_LIGHTING` is enabled (the default).

The mod and shader pack use different preset numbers: Softraced `restirPreset=1` (Balanced) maps to pack `SR_RESTIR_PRESET=0` (Custom, using the balanced individual defaults). Pack value `1` means Mobile / Low-VRAM. The bundled shader pack defaults to `SR_LIGHTING_MODE=1` (BASIC); the mod's MEDIUM config value is written to the active pack only when settings are saved, then takes effect after shader reload.

### Backward compatibility

A `softraced.json` written before this option existed has no `qualityPreset`. On load it is classified as `MEDIUM` when its coupled values equal the defaults, otherwise as `CUSTOM`, and no existing value is rewritten. A stored named preset whose coupled values were edited by hand in the file loads as `CUSTOM`. Unknown preset names load as `CUSTOM`. Fabric and Vitrail write `schemaVersion` `4`.

### Memory-budget backpressure

- **Section queue:** scanning pauses (asynchronous mode) or drains the queue (synchronous mode) when the pending snapshot queue reaches its configured limit, or when the bytes retained by queued section snapshots and pending captures would exceed `memoryBudgetMb`. An empty queue is never blocked, so one oversized section still makes progress. The budget also derives a queued-section cap of `memoryBudgetMb / 2 MiB` (LOW 16, MEDIUM 32, HIGH 64), which only tightens the existing pending-snapshot limit.
- **Upload staging:** each render-thread upload submits only the staged SSBO payloads that fit within `memoryBudgetMb` and requeues the rest for the next upload. At least one payload is uploaded per pass so a single oversized buffer cannot stall. On Fabric and Vitrail the effective per-upload budget is the smaller of `ssboUploadBudgetKiB` (when non-zero) and `memoryBudgetMb`. The first upload after a pack load is not split.

## Partial-block light occlusion (Wave 9)

Block classification during chunk-section snapshotting is `VoxelShape`-aware on all four loaders. A block is stored as a full opaque light occluder only when the loader reports it as solid-render **and** its occlusion shape (falling back to the collision shape) fills the whole 1x1x1 cube. Solid-render slabs, stairs, fences, fence gates, walls, iron bars, panes, trapdoors, carpets, chains, lanterns, candles, pressure plates, buttons, and modded blocks whose shape does not fill the cube are voxelized from their shape boxes as partial geometry, so raytraced light passes through their empty part instead of being blocked as if they were full cubes. Double slabs and other full-shape states stay solid. Leaves, glass, ice, water, and lava keep their previous classification. The decision is made once per `BlockState` and stored in the existing per-state identity cache, so the per-voxel snapshot loop performs no `VoxelShape` queries and no allocations. If a shape cannot be read, the previous solid classification is kept. This option is automatic and has no config key.
