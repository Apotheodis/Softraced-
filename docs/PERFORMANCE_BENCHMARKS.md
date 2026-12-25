# Softraced Performance Benchmarks

Status date: 2026-12-25. Results below were recorded on the branches named in each section and later merged into `main`; the current `main` includes Waves 1–6 (see [ROADMAP.md](../ROADMAP.md#14-completed-waves--current-execution-status-2026-12-25)).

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

## 5. Wave 4: conditional `sr_spatial_res` allocation

`sr_spatial_res` is the full-resolution `rgba32f` intermediate reservoir between
spatial rounds. Round 1 writes it only when it is not the final round, and only
round 2 reads it. With one spatial round it is never read or written.

`shaders.properties` is preprocessed with the raw option values, before the
`Settings.glsl` preset overrides apply, so the allocation gate mirrors those
overrides explicitly:

```properties
#if SR_LIGHTING_MODE == 2
image.sr_res_image = sr_res RGBA RGBA32F FLOAT false true 2.0 1.0
#if SR_RESTIR_PRESET == 2 || (SR_RESTIR_PRESET != 1 && SR_RESTIR_SPATIAL_ROUNDS > 1)
image.sr_spatial_res_image = sr_spatial_res RGBA RGBA32F FLOAT false true 1.0 1.0
#endif
#endif
```

- Preset 2 (Photonics Parity) forces 3 rounds, so the image stays allocated.
- Preset 1 (Mobile / Low-VRAM) forces 1 round, so the image is skipped even if
  the rounds slider says 2 or 3.
- Preset 0 (Custom) follows the `SR_RESTIR_SPATIAL_ROUNDS` slider.

`Softraced_restir_b.comp` declares and touches `sr_spatial_res_image` only when
`SR_RESTIR_SPATIAL_ROUNDS > 1`, using the resolved (preset-overridden) value, so
the shader and the allocation always agree. Rounds 2 and 3 still compile when
only one round runs; their unreachable read of the intermediate image now
returns an empty reservoir instead of referencing the undeclared image.

The injected properties snippet and the Derivative 26.5 standalone patch use the
same gate, but only when both `SR_RESTIR_PRESET` and `SR_RESTIR_SPATIAL_ROUNDS`
are visible to that pack's properties preprocessor. Otherwise they keep the
previous unconditional allocation.

### Verified allocation delta (Iris `run/preprocessed.properties` and patched shader dumps)

| Configuration | Effective spatial rounds | `sr_spatial_res` allocated | Bytes / pixel | 1920x1080 | 1280x720 |
| --- | --- | --- | --- | --- | --- |
| BASIC (`SR_LIGHTING_MODE=1`) | n/a | no (unchanged) | 160 | 316.406 MiB | 140.625 MiB |
| Default ReSTIR, Custom, 1 round | 1 | no (was yes) | 184 (was 200) | 363.867 MiB (was 395.508 MiB) | 161.719 MiB (was 175.781 MiB) |
| Mobile / Low-VRAM preset | 1 | no (was yes) | 184 (was 200) | 363.867 MiB (was 395.508 MiB) | 161.719 MiB (was 175.781 MiB) |
| Custom, `SR_RESTIR_SPATIAL_ROUNDS=3` | 3 | yes | 200 | 395.508 MiB | 175.781 MiB |
| Photonics Parity preset | 3 | yes | 200 | 395.508 MiB | 175.781 MiB |

Savings for every one-round ReSTIR configuration: 16 bytes/pixel, which is
31.641 MiB at 1920x1080 and 14.062 MiB at 1280x720 (8.0% of the previousReSTIR image budget).

| Run | Exit | Wall | Integration detected | SSBO upload | `sr_spatial_res` in preprocessed properties | Declaration in spatial dumps | Shader compile/link failures |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Fabric 1.21.11 BASIC | 0 | 43 s | yes | 7 buffers, 8220720 bytes | no | no | 0 |
| Fabric 1.21.11 ReSTIR + Mobile / Low-VRAM | 0 | 89 s | yes | 7 buffers, 8220720 bytes | no | no | 0 |
| Fabric 1.21.11 ReSTIR + Photonics Parity | 0 | 93 s | yes | 7 buffers, 8220720 bytes | yes | yes | 0 |
| Fabric 1.21.11 ReSTIR Custom, 3 rounds | 0 | 69 s | yes | 7 buffers, 8220720 bytes | yes | yes | 0 |
| Fabric 26.3 BASIC | 0 | 53 s | yes | 7 buffers, 8220720 bytes | no | no | 0 |
| Fabric 26.3 ReSTIR + Mobile / Low-VRAM | 0 | 98 s | yes | 7 buffers, 8220720 bytes | no | no | 0 |
| Fabric 26.3 ReSTIR + Photonics Parity | 0 | 56 s | yes | 7 buffers, 8220720 bytes | yes | yes (rounds 1 and 2; round 3 does not reference it) | 0 |

All Fabric 26.3 runs logged `Iris 26.3 source-provider injection active`. The
26.3 logs also contain one startup `Failed to create backend OpenGL` /
`Couldn't find matching GLX visual` message before the Vulkan backend starts;
it appears in BASIC as well and is not a shader error.

## 6. Wave 4: lighting changes

- **GI sky occlusion (Roadmap A, opt-in, off by default):**
  `SR_GI_SKY_OCCLUSION` multiplies the cheap skylight term in `srShadeHit()` by
  a vertical `srTransmittance()` march of `SR_GI_DISTANCE` blocks. Covered hits
  lose open-sky indirect light, and skylight that passes through stained glass
  or water is tinted by that transmittance (Roadmap C coloured transmission).
  Default off keeps the previous image. Static validation and a headless Fabric
  1.21.11 ReSTIR run with the option enabled both passed (exit 0, 0 shader
  compile/link failures); the patched dumps contain the vertical march.
- **Multi-bounce energy conservation (Roadmap A):** extra GI bounces multiply
  throughput by `clamp(albedo, 0, 1)`, so a palette albedo above 1 cannot add
  energy. Multi-bounce remains off by default (`SR_GI_BOUNCES 1`).
- Visual quality of both changes is `[UNTESTED]` on physical GPUs.

## 7. Wave 5: Adjustable Lower-Resolution Lighting + Bilateral Upscaler

`SR_LOW_RES_LIGHTING` (enabled by default) and `SR_LIGHTING_SCALE` (`50`, `75`
default, `100`) scale all 11 Softraced compute dispatches (`workGroupsRender`)
across trace, ReSTIR direct/spatial/GI, temporal filter, and SVGF à-trous, then
reconstruct full-resolution lighting in `deferred5.fsh` via
`pack/shaders/softraced/sr_upscale.glsl` (2×2 depth- and normal-aware bilateral
upsampling with a 3×3 silhouette fallback, and a zero-overhead exact `texelFetch`
fast path when `SR_LIGHTING_SCALE == 100` or `SR_LOW_RES_LIGHTING` is off).

### Pixel-dispatch, ray-count, and active working-set bandwidth savings

Static image declarations in `shaders.properties` remain at full size to preserve
the 17-declaration / 16-active-image Iris & Oculus binding contract
(`scripts/validate_shaderpack_bindings.py`), while active compute threads, ray
dispatches, and per-frame read/write working-set bandwidth scale quadratically
by `(SR_LIGHTING_SCALE / 100)²`:

| Lighting Scale | Active Pixels (1920×1080) | Active Pixels (1280×720) | Compute Dispatches & Rays vs Native | Active Working-Set Bandwidth vs Native | Static Allocated VRAM (1080p, BASIC / ReSTIR-1r / Parity) |
| --- | --- | --- | --- | --- | --- |
| `50%` (Half-Res) | 960×540 (518,400 px) | 640×360 (230,400 px) | **25.0%** (4.00× fewer rays) | **-75.0%** | 316.41 / 363.87 / 395.51 MiB |
| `75%` (Balanced, **default**) | 1440×810 (1,166,400 px) | 960×540 (518,400 px) | **56.25%** (~1.78× fewer rays) | **-43.75%** | 316.41 / 363.87 / 395.51 MiB |
| `100%` (Native Full-Res) | 1920×1080 (2,073,600 px) | 1280×720 (921,600 px) | **100.0%** (1.00× baseline) | **0.0%** | 316.41 / 363.87 / 395.51 MiB |

### Wave 5 sequential headless Minecraft verification (5/5 passed, `-Xmx2G`)

| Run | Loader & Renderer | Mode & Scale | Exit | Wall | Patched `workGroupsRender` | SSBO Upload | Errors |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `f12111-basic-75` | Fabric 1.21.11 + Iris 1.10.8 | BASIC, 75% (default) | 0 | 59 s | `vec2(0.75, 0.75)` | 7 buffers, 8220720 bytes | 0 |
| `f12111-restir-75` | Fabric 1.21.11 + Iris 1.10.8 | ReSTIR, 75% (default) | 0 | 134 s | `vec2(0.75, 0.75)` | 7 buffers, 8220720 bytes | 0 |
| `f12111-restir-100` | Fabric 1.21.11 + Iris 1.10.8 | ReSTIR, 100% Native | 0 | 136 s | `vec2(1.0, 1.0)` | 7 buffers, 8220720 bytes | 0 |
| `f263-basic-75` | Fabric 26.3 + Iris 1.12.3 | BASIC, 75% (default) | 0 | 66 s | `vec2(0.75, 0.75)` | 7 buffers, 8220720 bytes (+ Iris 26.3 source-provider) | 0 |
| `f263-restir-75` | Fabric 26.3 + Iris 1.12.3 | ReSTIR, 75% (default) | 0 | 113 s | `vec2(0.75, 0.75)` | 7 buffers, 8220720 bytes (+ Iris 26.3 source-provider) | 0 |

Real GPU frame-time speedup and visual edge-quality comparison at 50% / 75% / 100% remain `[UNTESTED - requires desktop/mobile GPU]`.


## Wave 7A lighting and GPU shader performance (2026-12-25)

Shader-only changes, no new image bindings (16 active ReSTIR images retained):

- Sky/background early-out in `sr_upscale.glsl` (`depth >= 0.9999`) returns before bilateral reconstruction.
- Gradient-adaptive ReSTIR spatial radius uses two neighbour normal fetches and shrinks reuse near edges.
- Underwater caustics and `SR_VOLUMETRIC_FOG_LIGHT` are compiled out for BASIC and the Mobile / Low-VRAM preset.
- `SR_LOW_RES_LIGHTING` 0.75x default and `SR_RESTIR_PRESET` 1/2 remain compatible.

| Run | Loader | Mode | Exit | Wall | SSBO upload | Shader compile errors |
| --- | --- | --- | --- | --- | --- | --- |
| wave7a basic | Fabric 26.3 + Iris | BASIC (default mode 1) | 0 | 55 s | 7 buffers, 8220720 bytes | 0 |
| wave7a restir | Fabric 26.3 + Iris | RESTIR (`SR_LIGHTING_MODE=2`) | 0 | 115 s | 7 buffers, 8220720 bytes | 0 |

Headless Mesa llvmpipe timings are not GPU frame-time measurements. Physical GPU performance remains `[UNTESTED - requires desktop/mobile GPU]`.
