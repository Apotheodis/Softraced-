# Softraced Compatibility Engine

The Compatibility Engine adapts existing Iris/Oculus shaderpacks to the Softraced
shader ABI without editing the original archive. It lives in
`scripts/softraced_compat_engine.py`; family adapters are small JSON manifests
under `shaderpacks/patches/families/`. No third-party shaderpack files are stored
in this repository.

## Commands

```bash
python3 scripts/softraced_compat_engine.py analyze "Pack.zip"
python3 scripts/softraced_compat_engine.py adapt "Pack.zip" --output "Pack-Softraced.zip"
python3 scripts/softraced_compat_engine.py adapt "Complementary.zip" --output "Complementary-Softraced.zip" --remap-ssbo
python3 scripts/softraced_compat_engine.py validate "Pack-Softraced.zip" --idempotency-check
```

- `adapt --properties-only` injects only `shaders.properties`.
- `adapt --family <family>` forces a specific adapter.
- `adapt --remap-ssbo` relocates colliding shaderpack-owned SSBOs off Softraced's Java-fixed ABI slots `2..8` to free slots (`9..15` by default for Iris/OpenGL 4.3+, or `--prefer-low-slots` to try `0..1` first for Oculus `0..8` compatibility).

## Java ABI vs Pack-Side SSBO Remapping

Softraced's Java loaders (`dev.softraced.core.SrLayout` across Fabric, Forge, and NeoForge)
hardcode seven SSBO binding indices `2..8` (`BUF_FACES=2`, `BUF_SHAPES=3`, `BUF_BRICK_INDEX=4`,
`BUF_OCCUPANCY=5`, `BUF_BLOCK_IDS=6`, `BUF_SCENE=7`, `BUF_PALETTE=8`).

Because Java binds `2..8` directly, Softraced's own SSBOs cannot be moved pack-side without
loader changes. Instead, `--remap-ssbo` relocates the **shaderpack's own colliding SSBOs**
(for example, Complementary Reimagined r5.10.1's `bufferObject.3 = 5376` / `playerVerticesBuffer`
at `layout(std430, binding = 3)`) to the first free non-ABI slot (e.g. `bufferObject.9` / `binding = 9`)
in both `shaders.properties` and GLSL `std430`/`std140` buffer declarations. This keeps
Softraced's canonical `2..8` ABI 100% intact across all loaders with zero Java changes.

- Slots `9..15` work on Iris / OpenGL 4.3+ (subject to `GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS`).
- Oculus enforces SSBO slots `0..8`; use `--remap-ssbo --prefer-low-slots` when `0` or `1` is free.
- Without `--remap-ssbo`, `adapt` continues to fail closed on any slot `2..8` collision.

## Pipeline

1. **Detection (`analyze`)**: family (`sildur_vibrant`, `bsl_family`,
   `complementary_family`, `chocapic_family`, `derivative_family`,
   `legacy_glsl120`, `unknown`), GLSL `#version` histogram, pipeline layout
   (root vs `world0`/`world-1`/`world1`, stage programs, occupied `deferred4_*`
   slots), `shaders.properties` newline style and EOF newline, declared
   `bufferObject.*`, `image.*`, `iris.features.*`, GLSL `std430`/`std140` buffer
   bindings, ABI collisions, and a deterministic `ssboRemapPlan`.
2. **Adapter registry (`PipelineAdapter`)**: each manifest selects the properties
   snippet, dimension layout, composite-stage hook targets, optional GLSL
   `gbufferAdapter` file, and optional `compositeCall` anchor injection.
3. **Adaptation (`adapt`)**:
   - Fails closed on `bufferObject.2`–`8` collisions unless `--remap-ssbo` is passed.
   - Leaves packs that already ship native Softraced unchanged.
   - Injects the Softraced `shaders.properties` block through the CRLF/EOF-safe,
     marker-wrapped, idempotent `inject_softraced_properties`.
   - Renames the reserved GLSL identifier `packed` to `srPacked` outside
     `layout(...)`, comments and strings.
   - Inserts a marker-wrapped hook (`// BEGIN SOFTRACED SOURCE` …
     `// END SOFTRACED SOURCE`) after `#version` and any leading `#extension`
     directives in the family's composite stage.
   - For families with a GLSL `gbufferAdapter` (e.g., `bsl_family` ->
     `shaderpacks/patches/families/bsl/bsl-composite-hook.glsl`), defines
     `SR_COMPAT_COMPOSITE`, installs `shaders/softraced/sr_compat_hook.glsl`,
     and inserts a marker-wrapped `// BEGIN SOFTRACED COMPOSITE` call before
     the unique drawbuffer anchor (`/*DRAWBUFFERS:01*/` in `program/composite.glsl`).
   - Writes `shaders/softraced-compat.json` recording engine, family, adapter,
     G-buffer adapter, and any applied SSBO remapping.
4. **Validation (`validate`)**: all seven SSBO slots `bufferObject.2`–`8` present
   with ABI sizes, zero foreign GLSL `std430`/`std140` bindings remaining in `2..8`,
   `COMPUTE_SHADERS CUSTOM_IMAGES SSBO` declared, balanced and non-duplicated
   properties/source/composite markers, no conflicting `image.sr_*` declarations,
   consistent line endings, trailing newline, and resolvable hook include.
   `--idempotency-check` re-runs `adapt` and requires byte-identical archive contents.

## Compatibility Matrix

See `docs/COMPATIBILITY_MATRIX.md` (generated and verified by `scripts/compat_matrix.py`
from `scripts/compatibility-matrix.json`) for the full 24-shaderpack
status table separating analysis/ABI, headless MC runtime, and physical-GPU visual proof.
