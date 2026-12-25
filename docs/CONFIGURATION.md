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
| `emissiveBlockSync` | `true` | Automatic traced lights for emissive blocks without a definition. |
| `translucentBlockSync` | `true` | Glass, ice, and water are translucent. Off treats them as opaque. |
| `tintFoliage` | `false` | Grass/leaf tint. |
| `textureColors` | `false` | Resource-pack face colours and LabPBR data. |

Block entities are voxelized through their block states; there is no separate block-entity sync path. The section scan budget covers them.

### GPU & Performance

| Key | Default | Runtime effect |
| --- | --- | --- |
| `workerThreads` | `0` | CPU pool cap. `0` = automatic (`cores - 2`, clamped 1..4). Explicit values clamp to 1..8. |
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

