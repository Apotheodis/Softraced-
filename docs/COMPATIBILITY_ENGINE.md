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
python3 scripts/softraced_compat_engine.py validate "Pack-Softraced.zip" --idempotency-check
```

`adapt --properties-only` injects only `shaders.properties`. `--family` forces an adapter.

## Pipeline

1. **Detection (`analyze`)**: family (`sildur_vibrant`, `bsl_family`,
   `complementary_family`, `chocapic_family`, `derivative_family`,
   `legacy_glsl120`, `unknown`), GLSL `#version` histogram, pipeline layout
   (root vs `world0`/`world-1`/`world1`, stage programs, occupied `deferred4_*`
   slots), `shaders.properties` newline style and EOF newline, declared
   `bufferObject.*`, `image.*`, `iris.features.*`, GLSL `std430` buffer bindings,
   and whether the pack already ships Softraced.
2. **Adapter registry (`PipelineAdapter`)**: each manifest selects the properties
   snippet, the dimension layout and the composite-stage files that receive the
   lighting hook. Adapters are matched in family order; `legacy_glsl120` and the
   generic adapter are fallbacks.
3. **Adaptation (`adapt`)**:
   - Refuses packs that already declare `bufferObject.2`–`8` with non-Softraced
     sizes, or bind their own `std430` storage blocks at bindings 2–8.
   - Leaves packs that already ship Softraced unchanged.
   - Injects the Softraced `shaders.properties` block through the existing
     CRLF/EOF-safe, marker-wrapped, idempotent `inject_softraced_properties`.
   - Renames the reserved GLSL identifier `packed` to `srPacked` outside
     `layout(...)`, comments and strings.
   - Inserts an inert, marker-wrapped hook (`// BEGIN SOFTRACED SOURCE` …
     `// END SOFTRACED SOURCE`) right after `#version` in the family's composite
     stage. The hook includes `softraced/sr_compat_hook.glsl` only when a
     G-buffer adapter defines `SR_COMPAT_COMPOSITE`, so the pack's own lighting
     is unchanged until that adapter exists.
   - Writes `shaders/softraced-compat.json` recording engine, family and adapter.
4. **Validation (`validate`)**: all seven SSBO slots `bufferObject.2`–`8` present
   with ABI sizes, `COMPUTE_SHADERS CUSTOM_IMAGES SSBO` declared, balanced and
   non-duplicated markers, no conflicting `image.sr_*` declarations, consistent
   line endings, trailing newline, and resolvable hook include.
   `--idempotency-check` re-runs `adapt` and requires identical archive contents.

## Current limits

- Complementary declares `bufferObject.3` (player vertex SSBO at binding 3), which
  collides with Softraced slot 3. Adaptation fails closed until the ABI or a
  relocation strategy handles it.
- Only Sildur's personal integration and native Derivative packs have G-buffer
  mappings. For other families the engine declares Softraced resources and uploads
  the seven SSBOs, but Softraced lighting is not composited into the image.
  A successful headless load is not visual compatibility proof.
