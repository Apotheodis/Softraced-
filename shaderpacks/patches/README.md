# Softraced shaderpack patch format

Softraced keeps upstream shaderpacks unchanged. The utility reads an existing ZIP and writes a separate patched ZIP. JSON patch manifests are small, reviewable, repeatable and testable.

## Quick start

Inspect a pack:

    python3 scripts/softraced_shaderpack.py inspect "MyShader.zip"

Apply matching built-in safe repairs:

    python3 scripts/softraced_shaderpack.py auto "MyShader.zip" --output "MyShader-Softraced.zip"

Apply a pack-specific patch:

    python3 scripts/softraced_shaderpack.py apply "MyShader.zip" \
      --patch "shaderpacks/patches/my-pack/fix.json" \
      --output "MyShader-Softraced.zip"

Create a starter patch:

    python3 scripts/softraced_shaderpack.py template "my-fix.json"

The first automatic repair renames uses of the reserved GLSL identifier packed to srPacked. The GLSL-aware operation preserves valid layout qualifiers such as layout(std430, packed), comments, and string literals. It repairs a known class of compiler errors; it does not add Softraced lighting to the shaderpack.

## Patch manifests

A manifest declares a stable id/version, source signatures, and ordered operations. Supported operations are rename_identifier, rename_glsl_identifier, replace_text, regex_replace, insert_before, insert_after, append_text, add_file, copy_file, and replace_file. Paths are relative to the pack's shaders directory. copy_file reads only from within this repository. replace_file also reads from this repository, but it requires the existing shader file to match an explicit SHA-256 before replacing it; if the pack has changed, the operation fails closed.

The patcher checks unique insertion anchors, fails closed when a pack does not match, records applied patch IDs in shaders/softraced-patches.json, and is idempotent. The source archive is never overwritten. Automatic patches must be conservative; behavior-changing adaptations remain pack-specific.

## Integration boundary

A syntactically repaired shaderpack is not necessarily Softraced-compatible. The current contract requires seven correctly sized SSBOs, scene ABI validation, and a scheduled deferred compute pipeline. A pack-specific adapter must map its actual depth, normal, material and lighting resources into that contract without replacing or reordering its original renderer. Inspect output is diagnostic only; compilation, buffer activation, visible lighting and stability need separate tests.

Retain the original pack, license and attribution. Do not redistribute third-party shaderpack archives unless their terms explicitly allow it.

## Compatibility Engine

`scripts/softraced_compat_engine.py` adds `analyze`, `adapt` and `validate` on top of this patch tool.
Family adapters are JSON manifests with `"kind": "pipeline-adapter"` under `shaderpacks/patches/families/`;
`auto` ignores them. See `docs/COMPATIBILITY_ENGINE.md`.
