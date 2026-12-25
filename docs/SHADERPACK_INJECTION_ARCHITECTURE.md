# Softraced shaderpack injection architecture

## Goal

Integrate Softraced into the largest practical set of Iris/Oculus shaderpacks while preserving each pack's renderer and upstream archive. Prefer automatic runtime adapters for known pipeline families. When runtime adaptation is unavailable, produce a separate patched ZIP from a small declarative patch manifest.

## Integration tiers

1. **Native contract:** the pack declares org.softraced.shader-integration and the exact ABI. Validate its capabilities and resource sizes.
2. **Known pipeline adapter:** recognize a versioned pack layout, then inject resource declarations, compute wrappers, source includes and program conditions. Verify unique anchors, image formats, resource mappings and pass order before enabling uploads.
3. **Patch manifest:** use a narrow JSON patch to repair GLSL syntax or adapt a pack-specific layout, then add the matching adapter resources. Keep the original ZIP unchanged.
4. **Fail-safe:** unknown layouts, ambiguous anchors, missing resources or ABI mismatch disable Softraced uploads while preserving ordinary shaderpack rendering.

## Invariants

- Do not assume every pack shares one depth, normal, albedo or lighting layout.
- Never silently replace the shaderpack's deferred/composite program or reorder its passes.
- Allocate and validate all seven required SSBOs or none.
- Keep OFF mode idle and preserve the ordinary pack path when no adapter is active.
- Runtime injection must be a virtual/temporary overlay; do not edit a user's installed source ZIP in place.
- Keep third-party pack archives out of this repository unless redistribution is explicitly allowed.

## Evidence per adapter

Record exact pack version and SHA-256, game/loader/Iris-or-Oculus/renderer versions, detected signature, applied edits, shader compile result, SSBO creation and upload, visible direct/indirect lighting, stability, and a no-Softraced control. A headless world-entry test is not visual proof.

## Current technical boundary

The ABI uses seven SSBOs at bindings 2 through 8 and scene magic 0x53520001. The shaderpack owns image bindings and the deferred compute schedule (deferred4_a through deferred4_g in the bundled pack). Merely detecting Iris or injecting an include is insufficient. The first patch-tool milestone provides safe ZIP inspection, a patch ledger, conservative automatic GLSL repairs and custom patch manifests. Runtime source overlays and per-family pipeline adapters remain follow-on implementation work.


## Runtime injection point identified for Iris 26.3

Iris 26.3 constructs an IncludeGraph/IncludeProcessor from the shader directory, then creates a source-provider function that resolves and preprocesses each requested program before passing it into ProgramSet. It also parses shaders.properties early to construct buffer-object declarations and load their initial data. This gives two separate adapter boundaries: property/resource injection must occur before ShaderProperties is built, while source transformations can wrap the source-provider path. Adding brand-new program files or changing the pass list requires an earlier virtual-filesystem overlay; merely rewriting a source string cannot make Iris discover a program it did not enumerate. The mixin signatures and lifecycle differ by Iris/Oculus release and must be verified independently for each supported loader/version.
