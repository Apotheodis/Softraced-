# Softraced 24-Shaderpack Compatibility Matrix

Generated from `scripts/compatibility-matrix.json` by `scripts/compat_matrix.py`.
Do not hand-edit this table; update the JSON registry and re-run `python3 scripts/compat_matrix.py --write`.

## Summary

- **Total shaderpack targets:** 24
- **Analysis / ABI `[VERIFIED]`:** 12 / 24
- **Headless MC + Iris Runtime `[VERIFIED]`:** 9 / 24
- **Physical GPU Visual Lighting `[VERIFIED]`:** 0 / 24
- **SSBO ABI contract:** 2..8 (hardcoded in Java dev.softraced.core.SrLayout across Fabric, Forge, NeoForge)
- **Collision remapping:** Pack-side relocation of colliding shaderpack-owned SSBOs to free slots (9..15 Iris/OpenGL 4.3+, or 0..1 Oculus 0..8 compatible)
- **Honesty policy:** Headless Mesa llvmpipe world-entry & SSBO upload proof is NOT visual lighting proof. Visual lighting verification requires physical GPU inspection.

### Coverage by Family

| Family | Targets |
| --- | ---: |
| `sildur_vibrant` | 2 |
| `complementary_family` | 4 |
| `bsl_family` | 4 |
| `chocapic_family` | 4 |
| `derivative_family` | 2 |
| `legacy_glsl120` | 4 |
| `unknown` | 4 |

## 24-Shaderpack Matrix

| # | Shaderpack | Family | GLSL Profile | SSBO / Image ABI Status | Analysis | Headless MC | Visual | Next Engineering Step |
| ---: | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | **Softraced Bundled Pack (Native)** | `derivative_family` | GLSL 450 core + compute | Native 2..8 ABI (7 SSBOs, 0 collisions) | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Physical desktop GPU + MobileGL/MobileGlues visual and frame-time validation |
| 2 | **Derivative 26.5 (Standalone Patch)** | `derivative_family` | GLSL 450 core + compute | Native 2..8 ABI via patch manifest (0 collisions) | `[VERIFIED]` | `[UNTESTED]` | `[UNTESTED]` | Run headless Fabric 1.21.11 + Iris runtime test on patched Derivative 26.5 archive |
| 3 | **Sildur's Vibrant Shaders v2.02 (Extreme-VL / High / Med / Lite)** | `sildur_vibrant` | GLSL 120 / compatibility | 0 collisions; CRLF/EOF-safe properties injection + 7 SSBO ABI verified | `[VERIFIED]` | `[UNTESTED]` | `[UNTESTED]` | Port Sildur G-buffer adapter into declarative family hook and prove on headless Fabric 1.21.11 + Iris |
| 4 | **Sildur's Enhanced Default** | `sildur_vibrant` | GLSL 120 (expected) | Expected 0 collisions (no upstream SSBOs) | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive, verify Sildur family detection, adapt and test on headless Iris |
| 5 | **BSL Shaders v10.1.10** | `bsl_family` | GLSL 120 (#extension GL_ARB_shader_texture_lod) | 0 collisions; 7 SSBO ABI + SR_COMPAT_COMPOSITE hook wired in composite.fsh & program/composite.glsl | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Wire deferred4 compute stages to BSL G-buffer (depthtex0 + colortex1 normal) and validate visual lighting on physical GPU |
| 6 | **AstraLex Shaders (BSL Edit)** | `bsl_family` | GLSL 120 (BSL-derived, expected) | Expected 0 collisions; inherits BSL composite pipeline | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive to confirm BSL family detection and unique /*DRAWBUFFERS:01*/ anchor |
| 7 | **CaptTatsu's Miniature Shader** | `legacy_glsl120` | GLSL 120 (program sources under program/*.fsh; no composite stage) | 0 collisions; 7 SSBO ABI verified; no composite pass, so the inert hook falls back to world0/world-1/world1 final.fsh | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Design a final-pass G-buffer composite adapter for packs without composite stages and validate visual lighting on physical GPU |
| 8 | **Solas Shader** | `unknown` | GLSL 130 + 430 compatibility compute | 0 SSBO collisions (custom images floodfill_img, floodfill_img_copy, voxel_img do not overlap Softraced images); generic adapter | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a Solas G-buffer composite adapter (SR_COMPAT_COMPOSITE) and validate visual lighting on physical GPU |
| 9 | **Insanity Shader** | `bsl_family` | GLSL 120 (BSL-derived, expected) | Expected 0 collisions | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive and test BSL family adapter on headless Iris |
| 10 | **Mellow Shader** | `bsl_family` | GLSL 120 / compatibility (expected) | Unknown until analyzed | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive, confirm family detection, adapt and test on headless Iris |
| 11 | **Complementary Reimagined r5.10.1** | `complementary_family` | GLSL 130 / 430 + compute (voxelization SSBOs) | Upstream bufferObject.3 (playerVerticesBuffer) relocated to bufferObject.9 via --remap-ssbo (Iris/GL 4.3+); Softraced 2..8 ABI intact | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary G-buffer composite adapter (SR_COMPAT_COMPOSITE) and verify visual lighting on physical GPU |
| 12 | **Complementary Unbound r5.10.1** | `complementary_family` | GLSL 130 + 400/430 compatibility | bufferObject.3 collision (player-vertex SSBO, 5376 bytes) relocated to bufferObject.9 with --remap-ssbo; 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary G-buffer composite adapter (SR_COMPAT_COMPOSITE) and validate visual lighting on physical GPU |
| 13 | **Euphoria Patches 1.11.8 (EuphoriaPatcher mod, Complementary r5.10.1)** | `complementary_family` | GLSL 130 + 400/430 compatibility + compute (shadowcomp) | Generated pack inherits bufferObject.3 (playerVerticesBuffer, 5376 bytes); euphoria_patches adapter (collision_policy remap) relocates it to bufferObject.9 automatically, or to bufferObject.1 with --prefer-low-slots (Oculus 0..8); Softraced 2..8 ABI intact | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build Complementary/Euphoria G-buffer composite adapter and verify visual lighting, including Euphoria ACT and Photonics toggles, on a physical GPU |
| 14 | **Rethinking Voxels** | `complementary_family` | GLSL 430+ compute (heavy voxel SSBOs, expected) | Likely multiple SSBO collisions; inspect with analyze + --remap-ssbo | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Run analyze to inventory all bufferObject.* slots and verify free-slot availability |
| 15 | **Chocapic13 V9.1 (Extreme / High)** | `chocapic_family` | GLSL 130 / 330 compatibility (expected) | Expected 0 collisions (synthetic chocapic_family adapter unit-tested) | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze real Chocapic13 V9.1 archive, adapt, and run headless Iris test |
| 16 | **Bliss Shader** | `chocapic_family` | GLSL 120 + 330/430 compatibility compute | 0 SSBO collisions (custom images imgBlockData, imgLpv1, imgLpv2, imgVoxelMask do not overlap Softraced images) | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a Chocapic-family G-buffer composite adapter and validate visual lighting on physical GPU |
| 17 | **Kappa Shader v5.x** | `chocapic_family` | GLSL 330 / 430 (expected) | Unknown until analyzed | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive to determine whether Chocapic or dedicated family adapter is needed |
| 18 | **Nostalgia Shader v5.x** | `chocapic_family` | GLSL 330 / 430 (expected) | Unknown until analyzed | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive and check bufferObject/image/deferred4 layout |
| 19 | **MakeUp - Ultra Fast** | `legacy_glsl120` | GLSL 120 | 0 collisions; 7 SSBO ABI verified | `[VERIFIED]` | `[VERIFIED]` | `[UNTESTED]` | Build a legacy GLSL 120 G-buffer composite adapter and validate visual lighting on physical GPU |
| 20 | **Photon Shader** | `unknown` | GLSL 400/430 compatibility + compute | 0 SSBO collisions, but world0/deferred4_a.csh is occupied by Photon's own sky-SH compute (shared vec3[256][9]); Softraced deferred4_a stage collides with it | `[VERIFIED]` | `[UNTESTED]` | `[UNTESTED]` | Relocate Softraced compute stages away from Photon's deferred4_a sky-SH program (stage-slot remap) and re-test on headless Iris |
| 21 | **SEUS Renewed v1.0.1** | `legacy_glsl120` | GLSL 120 (expected) | Expected 0 collisions; legacy GLSL 120 adapter fallback | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive with legacy_glsl120 adapter and test on headless Iris |
| 22 | **SEUS PTGI HRR 2.1 / 3** | `unknown` | GLSL 330+ / custom path-tracing buffers (expected) | Unknown until analyzed (uses custom GI buffers; verify slot conflicts) | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | User-supplied local analyze + adapt verification; evaluate GI coexistence |
| 23 | **IterationT / IterationRP** | `unknown` | GLSL 330 / 430 (expected) | Unknown until analyzed | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive and determine generic vs custom family adapter |
| 24 | **Vanilla Plus Shader** | `legacy_glsl120` | GLSL 120 (expected) | Expected 0 collisions | `[UNTESTED]` | `[UNTESTED]` | `[UNTESTED]` | Analyze archive, adapt with legacy_glsl120 adapter, and test on headless Iris |

## Verified Evidence Log

- **Softraced Bundled Pack (Native)** (`derivative_family`): Fabric 1.21.11 + Iris 1.10.8 & Fabric 26.3 + Iris 26.3 (BASIC + ReSTIR), 0 compile errors, 7 SSBOs uploaded (8,220,720 bytes).
- **Derivative 26.5 (Standalone Patch)** (`derivative_family`): Verified via shaderpacks/patches/derivative/derivative-26.5-softraced-standalone-0.10.1.json & engine already-integrated check.
- **Sildur's Vibrant Shaders v2.02 (Extreme-VL / High / Med / Lite)** (`sildur_vibrant`): Real archive analyzed, adapted, and idempotency-validated in unit suite; personal G-buffer integration reference exists.
- **BSL Shaders v10.1.10** (`bsl_family`): Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (50s), 0 GLSL compile/link errors, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes), idempotent.
- **CaptTatsu's Miniature Shader** (`legacy_glsl120`): Miniature Shader 2.19 (Modrinth, sha256 5f224e90...) analyzed, adapted with legacy_glsl120 adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (91s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Solas Shader** (`unknown`): Solas Shader V3.10 (Modrinth, sha256 4e0bc081...) analyzed as unknown family (no BSL signature), adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (105s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Complementary Reimagined r5.10.1** (`complementary_family`): Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium with --remap-ssbo: exit 0 (75s), 0 GLSL compile/link errors, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes), idempotent.
- **Complementary Unbound r5.10.1** (`complementary_family`): Complementary Unbound r5.10.1 (Modrinth, sha256 1e0f191d...) analyzed as complementary_family, adapted with --remap-ssbo (3->9), idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (85s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Euphoria Patches 1.11.8 (EuphoriaPatcher mod, Complementary r5.10.1)** (`complementary_family`): EuphoriaPatcher 1.11.8-r5.10.1-fabric (Modrinth) generated folder packs from untouched Complementary Unbound r5.10.1 (sha256 1e0f191d...) and Complementary Reimagined r5.10.1 (sha256 f4044091...) on headless Fabric 1.21.11 + Iris 1.10.8 + Sodium + Softraced 0.10.4: exit 0, base zip hashes unchanged, 0 mixin conflicts. Both generated packs detected as profile euphoria_patches, adapted without --remap-ssbo (3->9), ABI validation and idempotency passed. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium + EuphoriaPatcher + Softraced loading the adapted Unbound Euphoria pack: exit 0, 0 GLSL compile/link errors, 0 mixin conflicts, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8220720 bytes). See docs/EUPHORIA_PATCHES.md.
- **Bliss Shader** (`chocapic_family`): Bliss v2.1.2 Chocapic13 edit (Modrinth, sha256 f41db92a...) analyzed as chocapic_family, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (93s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **MakeUp - Ultra Fast** (`legacy_glsl120`): MakeUp - Ultra Fast 9.6b (Modrinth, sha256 c5c864c7...) analyzed as legacy_glsl120, adapted, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 (77s), 0 GLSL compile/link errors, Softraced shaderpack integration detected, Softraced SSBO upload submitted (7 buffers, 8,220,720 bytes).
- **Photon Shader** (`unknown`): Photon v1.4 (Modrinth, sha256 da0929b3...) analyzed as unknown family, adapted with generic adapter, idempotency-validated. Headless Fabric 1.21.11 + Iris 1.10.8 + Sodium: exit 0 but pipeline failed: deferred4_a link error 'Too much shared memory used (36860/32768)' and Iris disabled shaders; Softraced integration was not detected.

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
