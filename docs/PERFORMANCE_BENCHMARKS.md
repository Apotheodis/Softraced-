# Softraced Performance Benchmarks

Status date: 2026-12-25. Source: `perf/photonics-restir-parity-presets`, branched from `origin/main` at `50cb214`.

This document records the opt-in ReSTIR quality presets, the memory budget of
each lighting mode, and the headless Minecraft results that were actually run.
It does **not** report GPU frame times. No desktop or mobile GPU was available
on the verification host, which renders with Mesa software rasterizers
(llvmpipe / Vulkan lavapipe) under Xvfb.

## 1. ReSTIR quality presets

`SR_RESTIR_PRESET` is declared in `pack/shaders/Settings.glsl` and shown in the
Softraced options screen. The default is `0` (Custom), which leaves every
existing option exactly as it was.

| Parameter | Mobile / Low-VRAM (`SR_RESTIR_PRESET=1`) | Default ReSTIR (`SR_RESTIR_PRESET=0`) | Photonics-Parity ReSTIR, opt-in (`SR_RESTIR_PRESET=2`) |
| --- | --- | --- | --- |
| `SR_LIGHTING_MODE` | 2 (RESTIR) | 2 (RESTIR) | 2 (RESTIR) |
| Initial candidates `SR_RESTIR_CANDIDATES` | 2 (adaptive budget still applies) | 4 (adaptive budget enabled) | 32 (adaptive budget disabled, fixed budget) |
| Spatial reuse rounds `SR_RESTIR_SPATIAL_ROUNDS` | 1 | 1 | 3 |
| Neighbours per round `SR_RESTIR_SPATIAL` | 1 | 2 | 5 |
| Spatial radius `SR_RESTIR_SPATIAL_RADIUS` | 8 px | 12 px | 10 px |
| Disocclusion samples `SR_RESTIR_DISOCC` | 1 | 2 | 2 (unchanged) |
| GI spatial neighbours `SR_RESTIR_GI_SPATIAL` | 1 | 2 | 2 (unchanged) |
| SVGF iterations `SR_SVGF_PASSES` | 2 | 3 | 5 |
| Extra images / SSBOs vs default ReSTIR | none | none | none |

Rules:

- Presets 1 and 2 are applied after the individual options and only when
  `SR_LIGHTING_MODE == 2`. OFF (`0`) and BASIC (`1`) ignore the preset, so their
  behaviour and allocations do not change.
- While a preset is 1 or 2, it overrides the individual ReSTIR/SVGF sliders.
  Set the preset back to Custom to use the sliders again.
- BASIC remains the default lighting mode (`SR_LIGHTING_MODE 1`) and the
  mobile-friendly path. The Mobile / Low-VRAM preset only reduces cost when the
  user has chosen RESTIR.
- Image and SSBO declarations in `shaders.properties` are unchanged and still
  gated by `SR_LIGHTING_MODE`.

Enable the parity preset from the shader options screen, or with a shaderpack
config override:

```properties
SR_LIGHTING_MODE=2
SR_RESTIR_PRESET=2
```

The Photonics-level configuration stays opt-in pending GPU profiling and visual
validation (ROADMAP.md section 11).

## 2. Memory budget (computed from `shaders.properties`)

Per-pixel image cost, derived from the declared formats and relative sizes.
MiB values use 1024² bytes.

| Image | Format | Size | Bytes / pixel |
| --- | --- | --- | --- |
| `sr_raw_dir`, `sr_raw_gi` | RGBA16F | 1.0 x 1.0 each | 8 + 8 |
| `sr_dir`, `sr_dirf`, `sr_gi`, `sr_moment` | RGBA16F | 2.0 x 1.0 each | 16 x 4 |
| `sr_material` | RGBA8 | 2.0 x 1.0 | 8 |
| `sr_gi_normal` (only when mode != 2) | RG16F | 2.0 x 1.0 | 8 |
| `sr_res` (only mode == 2) | RGBA32F | 2.0 x 1.0 | 32 |
| `sr_spatial_res` (only mode == 2) | RGBA32F | 1.0 x 1.0 | 16 |
| `sr_gres` | RGBA32F | 4.0 x 1.0 | 64 |

| Configuration | Bytes / pixel | 1280x720 | 1920x1080 |
| --- | --- | --- | --- |
| OFF (`SR_LIGHTING_MODE=0`) | 0 (no Softraced images declared) | 0 | 0 |
| BASIC (`SR_LIGHTING_MODE=1`) | 160 | 140.625 MiB | 316.406 MiB |
| Default ReSTIR | 200 | 175.781 MiB | 395.508 MiB |
| Mobile / Low-VRAM preset | 200 | 175.781 MiB | 395.508 MiB |
| Photonics-Parity preset | 200 | 175.781 MiB | 395.508 MiB |

SSBO upload observed in every runtime run below: 7 buffers, 8,220,720 bytes
(about 7.84 MiB), default 16-chunk window.

Notes:

- `sr_spatial_res` is the intermediate full-resolution `rgba32f` reservoir used
  between spatial rounds. It costs 31.64 MiB at 1080p. The existing validator
  requires it to be allocated whenever ReSTIR is enabled, and
  `shaders.properties` cannot compare numeric Settings options, so it is
  allocated for every ReSTIR configuration, including the default one-round
  path. The parity preset therefore adds **no** memory over default ReSTIR; the
  31.64 MiB is already part of the default ReSTIR budget.
- The Mobile / Low-VRAM preset reduces shader work (candidates, neighbours,
  disocclusion and GI spatial samples, SVGF passes). It does not reduce
  allocated image memory. Adaptive allocation of `sr_spatial_res` remains open
  (ROADMAP.md section 11).

## 3. Static shader validation

- `python3 scripts/validate_shaders.py`: exit 0 (unchanged script).
- C preprocessor expansion of `Settings.glsl` for every combination of
  `SR_LIGHTING_MODE` 0/1/2 and `SR_RESTIR_PRESET` 0/1/2 resolved to the table in
  section 1. Modes 0 and 1 kept 4 / 1 / 2 / 12 / 3 for every preset. With the
  parity preset, explicit slider values (`SR_RESTIR_CANDIDATES=4`,
  `SR_SVGF_PASSES=3`) were overridden to 32 and 5; with Custom, slider values
  16 and 4 were kept.
- `glslangValidator -G` (SPIR-V) compiled 55 Softraced compute variants
  (trace, restir_a, restir_b rounds 1-3, restir_gi, filter, atrous passes 2-5)
  across default modes 0/1/2 and presets 1/2 in mode 2: 0 failures.

## 4. Headless Minecraft runtime results

JARs: `/workspace/softraced-artifacts/softraced-fabric-1.21.11-0.10.4.jar` and
`softraced-fabric-26.3-0.10.4.jar`. Pack: this branch's `pack/`.
Host: Xvfb, software rendering. "Wall" is the whole launch-to-exit time of the
smoke run, including startup and world load; it is not a frame time.

| Run | Mode / preset | Exit | Wall | Integration detected | SSBO upload | Iris 26.3 source-provider | Render-pass / no-image / disabled errors | Shader compile/link failures |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Fabric 1.21.11 + Iris 1.10.8 | BASIC (default) | 0 | 52 s | yes | 7 buffers, 8220720 bytes | n/a | 0 / 0 / 0 | 0 |
| Fabric 1.21.11 + Iris 1.10.8 | ReSTIR (default, Custom) | 0 | 51 s | yes | 7 buffers, 8220720 bytes | n/a | 0 / 0 / 0 | 0 |
| Fabric 1.21.11 + Iris 1.10.8 | ReSTIR + Mobile / Low-VRAM | 0 | 94 s | yes | 7 buffers, 8220720 bytes | n/a | 0 / 0 / 0 | 0 |
| Fabric 1.21.11 + Iris 1.10.8 | ReSTIR + Photonics Parity | 0 | 78 s | yes | 7 buffers, 8220720 bytes | n/a | 0 / 0 / 0 | 0 |
| Fabric 26.3 + Iris 1.12.3 (Vulkan) | BASIC (default) | 0 | 52 s | yes | 7 buffers, 8220720 bytes | yes | 0 / 0 / 0 | 0 |
| Fabric 26.3 + Iris 1.12.3 (Vulkan) | ReSTIR + Photonics Parity | 0 | 88 s | yes | 7 buffers, 8220720 bytes | yes | 0 / 0 / 0 | 0 |

Preset application was confirmed from Iris's patched shader dumps
(`run/patched_shaders`):

| Run | Candidate budget in `deferred4_b` | Neighbour loop in spatial rounds | Radius | Round 3 guard in `deferred4_e` | SVGF guard in `deferred4_k` |
| --- | --- | --- | --- | --- | --- |
| 1.21.11 default ReSTIR | `srAdaptiveCandidateCount(4, ...)` | 2 | 12 | `if (3 > 1) return;` | `if (5 > 3) return;` |
| 1.21.11 Mobile / Low-VRAM | `srAdaptiveCandidateCount(2, ...)` | 1 | 8 | `if (3 > 1) return;` | `if (5 > 2) return;` |
| 1.21.11 Photonics Parity | `candidateBudget = 32` | 5 | 10 | `if (3 > 3) return;` | `if (5 > 5) return;` |
| 26.3 Photonics Parity | `candidateBudget = 32` | 5 | 10 | `if (3 > 3) return;` | `if (5 > 5) return;` |

The parity runs also wrote `SR_SVGF_PASSES=3` in the config override, and the
dump still shows 5 SVGF passes, which confirms the preset overrides the slider.

CPU-side Softraced buffer packing, logged by the mod over 120 samples (CPU
metric only, affected by host load from concurrent runs):

| Run | p50 | p95 | p99 | avg |
| --- | --- | --- | --- | --- |
| 1.21.11 default ReSTIR | 74 us | 1097 us | 9854 us | 660 us |
| 1.21.11 Photonics Parity | 76 us | 1554 us | 4711 us | 449 us |
| 26.3 BASIC | 68 us | 2442 us | 15195 us | 893 us |
| 26.3 Photonics Parity | 53 us | 412 us | 4094 us | 230 us |

## 5. Not verified

- Real hardware GPU frame-time and pass-level profiling for default ReSTIR,
  Mobile / Low-VRAM and Photonics Parity: `[UNTESTED - requires desktop/mobile GPU]`.
- Visual quality comparison against Photonics: `[UNTESTED - requires desktop/mobile GPU]`.
- Mobile Java launchers (PojavLauncher / Zink / GL4ES) with the new presets:
  `[UNTESTED - requires mobile launcher]`. The presets do not change BASIC, which
  remains the default mode.
