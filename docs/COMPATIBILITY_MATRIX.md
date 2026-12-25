# Softraced 24-Shaderpack Compatibility Matrix

Generated from `scripts/compatibility-matrix.json` by `scripts/compat_matrix.py`.
Do not hand-edit this table; update the JSON registry and re-run `python3 scripts/compat_matrix.py --write`.

## Summary

- **Total shaderpack targets:** 24
- **Analysis / ABI `[VERIFIED]`:** 22 / 24
- **Headless MC + Iris Runtime `[VERIFIED]`:** 21 / 24
- **Physical GPU Visual Lighting `[VERIFIED]`:** 0 / 24
- **SSBO ABI contract:** 2..8 (hardcoded in Java dev.softraced.core.SrLayout across Fabric, Forge, NeoForge)
- **Collision remapping:** Pack-side relocation of colliding shaderpack-owned SSBOs to free slots (9..15 Iris/OpenGL 4.3+, or 0..1 Oculus 0..8 compatible)
- **Honesty policy:** Headless Mesa llvmpipe world-entry & SSBO upload proof is NOT visual lighting proof. Visual lighting verification requires physical GPU inspection.

### Coverage by Family

| Family | Targets |
| --- | ---: |
| `sildur_vibrant` | 2 |
| `complementary_family` | 4 |
| `bsl_family` | 2 |
| `chocapic_family` | 4 |
| `derivative_family` | 2 |
| `legacy_glsl120` | 3 |
| `unknown` | 7 |

## 24-Shaderpack Matrix

| # | Shaderpack | Family | GLSL Profile | SSBO / Image ABI Status | Analysis | Headless MC | Visual | Next Engineering Step |
| ---: | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | **Softraced Bundled Pack (Native)** | `derivative_family` | GLSL 450 core + compute | Native 2..8 ABI (7 SSBOs, 0 collisions) | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Physical desktop GPU + MobileGL/MobileGlues visual and frame-time validation |
| 2 | **Derivative 26.5 (Standalone Patch)** | `derivative_family` | GLSL 450 core + compute | Native 2..8 ABI via patch manifest (0 collisions); gbuffers_line #version 450 compatibility rewritten to core so Mesa core-profile llvmpipe accepts the lines program | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 3 | **Sildur's Vibrant Shaders v2.02 (Extreme-VL / High / Med / Lite)** | `sildur_vibrant` | GLSL 120 / compatibility | 0 collisions; CRLF/EOF-safe properties injection + 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 4 | **Sildur's Enhanced Default** | `sildur_vibrant` | GLSL 120 | 0 collisions; sildur_vibrant adapter, CRLF-safe properties injection + 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 5 | **BSL Shaders v10.1.10** | `bsl_family` | GLSL 120 (#extension GL_ARB_shader_texture_lod) | 0 collisions; 7 SSBO ABI + SR_COMPAT_COMPOSITE hook wired in composite.fsh & program/composite.glsl | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Wire deferred4 compute stages to BSL G-buffer (depthtex0 + colortex1 normal) and validate visual lighting on physical GPU |
| 6 | **AstraLex Shaders (BSL Edit)** | `unknown` | GLSL 130 | 0 collisions; detected as unknown (no BSL signature), generic adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 7 | **CaptTatsu's Miniature Shader** | `legacy_glsl120` | GLSL 120 (program sources under program/*.fsh; no composite stage) | 0 collisions; 7 SSBO ABI verified; no composite pass, so the inert hook falls back to world0/world-1/world1 final.fsh | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Design a final-pass G-buffer composite adapter for packs without composite stages and validate visual lighting on physical GPU |
| 8 | **Solas Shader** | `unknown` | GLSL 130 + 430 compatibility compute | 0 SSBO collisions (custom images floodfill_img, floodfill_img_copy, voxel_img do not overlap Softraced images); generic adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a Solas G-buffer composite adapter (SR_COMPAT_COMPOSITE) and validate visual lighting on physical GPU |
| 9 | **Insanity Shader** | `bsl_family` | GLSL 120 | 0 collisions; BSL family adapter + composite hook | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 10 | **Mellow Shader** | `chocapic_family` | GLSL 400/430 compatibility | 0 SSBO collisions (custom images voxelImg_a, voxelImg_b); chocapic_family adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 11 | **Complementary Reimagined r5.10.1** | `complementary_family` | GLSL 130 / 430 + compute (voxelization SSBOs) | Upstream bufferObject.3 (playerVerticesBuffer) relocated to bufferObject.9 via --remap-ssbo (Iris/GL 4.3+); Softraced 2..8 ABI intact | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary G-buffer composite adapter (SR_COMPAT_COMPOSITE) and verify visual lighting on physical GPU |
| 12 | **Complementary Unbound r5.10.1** | `complementary_family` | GLSL 130 + 400/430 compatibility | bufferObject.3 collision (player-vertex SSBO, 5376 bytes) relocated to bufferObject.9 with --remap-ssbo; 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary G-buffer composite adapter (SR_COMPAT_COMPOSITE) and validate visual lighting on physical GPU |
| 13 | **Euphoria Patches 1.11.8 (EuphoriaPatcher mod, Complementary r5.10.1)** | `complementary_family` | GLSL 130 + 400/430 compatibility + compute (shadowcomp) | Generated pack inherits bufferObject.3 (playerVerticesBuffer, 5376 bytes); euphoria_patches adapter (collision_policy remap) relocates it to bufferObject.9 automatically, or to bufferObject.1 with --prefer-low-slots (Oculus 0..8); Softraced 2..8 ABI intact | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary/Euphoria G-buffer composite adapter and verify visual lighting, including Euphoria ACT and Photonics toggles, on a physical GPU |
| 14 | **Rethinking Voxels** | `complementary_family` | GLSL 130 + 430 compute | Pack SSBO bufferObject.0 (5000192 bytes) does not collide with Softraced 2..8; no remap required | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 15 | **Chocapic13 V9.1 (Extreme / High)** | `chocapic_family` | GLSL 120 | 0 collisions; chocapic_family adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 16 | **Bliss Shader** | `chocapic_family` | GLSL 120 + 330/430 compatibility compute | 0 SSBO collisions (custom images imgBlockData, imgLpv1, imgLpv2, imgVoxelMask do not overlap Softraced images) | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a Chocapic-family G-buffer composite adapter and validate visual lighting on physical GPU |
| 17 | **Kappa Shader v5.x** | `unknown` | GLSL 400 + 430/450 compatibility | 0 collisions; detected as unknown, generic adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 18 | **Nostalgia Shader v5.x** | `unknown` | GLSL 400/430 compatibility | 0 collisions; detected as unknown, generic adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |
| 19 | **MakeUp - Ultra Fast** | `legacy_glsl120` | GLSL 120 | 0 collisions; 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a legacy GLSL 120 G-buffer composite adapter and validate visual lighting on physical GPU |
| 20 | **Photon Shader** | `unknown` | GLSL 400/430 compatibility + compute | 0 SSBO collisions, but world0/deferred4_a.csh is occupied by Photon's own sky-SH compute (shared vec3[256][9]); Softraced deferred4_a stage collides with it | `[VERIFIED]` | `[UNTESTED]` | `[UNTESTED]` | Re-test Photon on a driver whose GL_MAX_COMPUTE_SHARED_MEMORY_SIZE accepts Photon's deferred4_a sky-SH program (36860 bytes); llvmpipe limit is 32768 |
| 21 | **SEUS Renewed v1.0.1** | `legacy_glsl120` | GLSL 120 (expected) | Expected 0 collisions; legacy GLSL 120 adapter fallback | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Supply a user-accepted official SEUS Renewed v1.0.1 archive, then analyze, adapt, and headless-test |
| 22 | **SEUS PTGI HRR 2.1 / 3** | `unknown` | GLSL 330+ / custom path-tracing buffers (expected) | Unknown until analyzed (uses custom GI buffers; verify slot conflicts) | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | User-supplied local SEUS PTGI archive for analyze + adapt; evaluate GI coexistence |
| 23 | **IterationT / IterationRP** | `unknown` | GLSL 330 / 330 compatibility | 0 collisions; generic adapter; gbuffers_line #version 330 compatibility rewritten to core | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | IterationRP remains paid/unavailable; validate IterationT visual lighting on a physical GPU |
| 24 | **Vanilla Plus Shader** | `chocapic_family` | GLSL 400 compatibility | 0 collisions; detected as chocapic_family | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Validate visual lighting on a physical GPU |

## Verified Evidence Log

- **Softraced Bundled Pack (Native)** (`derivative_family`): Fabric 1.21.11 + Iris 1.10.8 & Fabric 26.3 + Iris 26.3 (BASIC + ReSTIR), 0 compile errors, 7 SSBOs uploaded (8,220,720 bytes).
- **Derivative 26.5 (Standalone Patch)** (`derivative_family`): Derivative 26.5 Softraced Standalone 0.10.1 (local archive, sha256 85a0bb76...) is already Softraced-integrated. Unmodified archive on headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (37s) but Iris disabled shaders: lines program '#version 450 compatibility' rejected by Mesa core profile ('the compatibility profile is not supported'). After engine line-stage rewrite to '#version 450 core': headless Fabric 1.21.11 + Iris 1.10.8 + Sodium exit 0 (38s), 0 fatal shader compile errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Sildur's Vibrant Shaders v2.02 (Extreme-VL / High / Med / Lite)** (`sildur_vibrant`): Sildur's Vibrant Shaders v2.02 Extreme-VL (Modrinth, sha256 4a76bc0c...) analyzed as sildur_vibrant, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (38s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Sildur's Enhanced Default** (`sildur_vibrant`): Sildur's Enhanced Default v1.21 Fancy (Modrinth, sha256 59c7574f...) analyzed as sildur_vibrant, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (43s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **BSL Shaders v10.1.10** (`bsl_family`): Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (50s), 0 GLSL compile/link errors, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes), idempotent.
- **AstraLex Shaders (BSL Edit)** (`unknown`): AstraLex V93.0 (Modrinth, sha256 70b6d812...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (55s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **CaptTatsu's Miniature Shader** (`legacy_glsl120`): Miniature Shader 2.19 (Modrinth, sha256 5f224e90...) analyzed, adapted with legacy_glsl120 adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (91s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Solas Shader** (`unknown`): Solas Shader V3.10 (Modrinth, sha256 4e0bc081...) analyzed as unknown family (no BSL signature), adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (105s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Insanity Shader** (`bsl_family`): Insanity Shader Universal v1.650 (Modrinth, sha256 ed0ece75...) analyzed as bsl_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (100s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Mellow Shader** (`chocapic_family`): Mellow v3.5.1 (Modrinth, sha256 6bc01807...) analyzed as chocapic_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (158s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Complementary Reimagined r5.10.1** (`complementary_family`): Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium with --remap-ssbo: exit 0 (75s), 0 GLSL compile/link errors, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes), idempotent.
- **Complementary Unbound r5.10.1** (`complementary_family`): Complementary Unbound r5.10.1 (Modrinth, sha256 1e0f191d...) analyzed as complementary_family, adapted with --remap-ssbo (3->9), idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (85s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Euphoria Patches 1.11.8 (EuphoriaPatcher mod, Complementary r5.10.1)** (`complementary_family`): EuphoriaPatcher 1.11.8-r5.10.1-fabric (Modrinth) generated folder packs from untouched Complementary Unbound r5.10.1 (sha256 1e0f191d...) and Complementary Reimagined r5.10.1 (sha256 f4044091...) on headless Fabric 1.21.11 + Iris 1.10.8 + Sodium + Softraced 0.10.4: exit 0, base zip hashes unchanged, 0 mixin conflicts. Both generated packs detected as profile euphoria_patches, adapted without --remap-ssbo (3->9), ABI validation and idempotency passed. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium + EuphoriaPatcher + Softraced loading the adapted Unbound Euphoria pack: exit 0, 0 GLSL compile/link errors, 0 mixin conflicts, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8220720 bytes). See docs/EUPHORIA_PATCHES.md.
- **Rethinking Voxels** (`complementary_family`): Rethinking Voxels r0.1-beta9 (Modrinth, sha256 a8cd9d43...) analyzed as complementary_family, adapted without --remap-ssbo (pack bufferObject.0 only), idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (87s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Chocapic13 V9.1 (Extreme / High)** (`chocapic_family`): Chocapic13 V9.1 Extreme PBRtest2 (CurseForge CDN file 3221724, sha256 1e238a9d...) analyzed as chocapic_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (41s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Bliss Shader** (`chocapic_family`): Bliss v2.1.2 Chocapic13 edit (Modrinth, sha256 f41db92a...) analyzed as chocapic_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (93s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Kappa Shader v5.x** (`unknown`): Kappa Shader v5.3 (Modrinth, sha256 7748c788...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (50s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **Nostalgia Shader v5.x** (`unknown`): Nostalgia Shader v5.1 (Modrinth, sha256 7d7211af...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (42s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..
- **MakeUp - Ultra Fast** (`legacy_glsl120`): MakeUp - Ultra Fast 9.6b (Modrinth, sha256 c5c864c7...) analyzed as legacy_glsl120, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (77s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Photon Shader** (`unknown`): Photon v1.4 (Modrinth, sha256 da0929b3...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium on the adapted pack: exit 0 (35s) but pipeline failed: deferred4_a link error 'Too much shared memory used (36860/32768)' and Iris disabled shaders; Softraced integration was not detected. The same failure occurs on the unadapted Photon v1.4 archive (exit 0, 37s, identical deferred4_a shared-memory link error), so this is Photon's own sky-SH compute on Mesa llvmpipe, not a Softraced stage overlay..
- **IterationT / IterationRP** (`unknown`): IterationT 3.2.0 (CurseForge CDN file 6825/165, sha256 c0735d5f...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. First adapted archive failed headless: lines program '#version 330 compatibility' rejected by Mesa core profile. After engine line-stage rewrite to core: headless Fabric 1.21.11 + Iris 1.10.8 + Sodium exit 0 (45s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes). IterationRP itself is paid (Afdian subscription; texture-packs.com states it is not available for free) and was not downloaded..
- **Vanilla Plus Shader** (`chocapic_family`): Vanilla Plus v3.3 (Modrinth, sha256 d14c6f03...) analyzed as chocapic_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (38s), 0 fatal GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes)..

## Reproducing Verification

```bash
python3 scripts/compat_matrix.py --check
python3 scripts/softraced_compat_engine.py analyze <ShaderPack.zip>
python3 scripts/softraced_compat_engine.py adapt <ShaderPack.zip> --output <Adapted.zip> [--remap-ssbo]
python3 scripts/softraced_compat_engine.py validate <Adapted.zip> --idempotency-check
```

## Minecraft 26.2 on Fabric

| Target | Shader engine | Verified versions | Headless result |
| --- | --- | --- | --- |
| `vitrail/` | Vitrail Shaders 0.13.0-beta (native Vulkan) | Fabric Loader 0.20.1, Fabric API 0.161.2+26.2, Sodium 0.9.2+mc26.2, Mod Menu 20.0.5 | exit 0; shaderpack integration detected, dirty-section hooks active, SSBO upload submitted (7 buffers, 8,220,720 bytes) |
| `fabric/` `-Ptarget262=true` | Iris 1.11.4+mc26.2 (OpenGL) | Fabric Loader 0.20.1, Fabric API 0.161.2+26.2, Sodium 0.9.2+mc26.2, Mod Menu 20.0.5 | exit 0; Iris pipeline lifecycle hook active, dirty-section hooks active, SSBO upload submitted (7 buffers, 8,220,720 bytes) |

Iris does publish Fabric builds for Minecraft 26.2 (latest `1.11.4+26.2-fabric`, Modrinth, 2026-09-13). Sodium 0.9.4+mc26.2 is not compatible with either 26.2 path.
