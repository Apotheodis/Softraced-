#!/usr/bin/env python3
"""Compile active Softraced compute, reflection and armor-glint passes with glslangValidator."""

from __future__ import annotations

import json
import math
import pathlib
import re
import shutil
import struct
import subprocess
import tempfile


ROOT = pathlib.Path(__file__).resolve().parents[1]
SHADERS = ROOT / "pack" / "shaders"
PASSES = (
    "Softraced_trace.comp",
    "Softraced_restir_a.comp",
    "Softraced_restir_b.comp",
    "Softraced_restir_gi.comp",
    "Softraced_filter.comp",
    "Softraced_atrous.comp",
)
SOURCE_SUFFIXES = {".glsl", ".inc", ".comp", ".vert", ".frag"}
IRIS_SHADER_SUFFIXES = SOURCE_SUFFIXES | {".fsh", ".vsh", ".csh", ".tes", ".tcs"}


def validate_iris_preprocessor_conditions() -> None:
    """Reject valueless option macros used as numeric #if expressions."""
    source_roots = [SHADERS] + [
        ROOT / module / "packkit" / "shaders"
        for module in ("fabric", "forge", "neoforge", "vitrail")
    ]
    shader_files = [
        shader
        for source_root in source_roots if source_root.is_dir()
        for shader in source_root.rglob("*")
        if shader.is_file() and shader.suffix.lower() in IRIS_SHADER_SUFFIXES
    ]

    valueless_macros: set[str] = set()
    for shader in shader_files:
        for line in shader.read_text(encoding="utf-8").splitlines():
            define = re.match(r"^\s*#\s*define\s+([A-Za-z_]\w*)(?:\s+(.*?))?\s*(?://.*)?$", line)
            if define and not (define.group(2) or "").strip():
                valueless_macros.add(define.group(1))

    for shader in shader_files:
        for line_number, line in enumerate(shader.read_text(encoding="utf-8").splitlines(), 1):
            directive = re.match(r"^\s*#\s*(?:if|elif)\b(.*)$", line)
            if not directive:
                continue
            expression = directive.group(1)
            for macro in valueless_macros:
                for match in re.finditer(rf"(?<![A-Za-z0-9_]){re.escape(macro)}(?![A-Za-z0-9_])", expression):
                    prefix = expression[:match.start()]
                    if re.search(r"\bdefined\s*\(?\s*$", prefix):
                        continue
                    raise SystemExit(
                        f"{shader.relative_to(ROOT)}:{line_number} uses valueless macro {macro} as a numeric preprocessor expression; use #ifdef/#ifndef or defined()"
                    )

def validate_direct_reservoir_age_storage() -> None:
    """Mirror the direct reservoir's M + age/64 packing in rgba32f.z."""
    for samples in (0, 1, 4, 12, 20, 31, 44, 84, 156):
        for age in (0, 1, 31, 32, 48, 63):
            stored = float(samples) + float(age) / 64.0
            recovered = struct.unpack("!f", struct.pack("!f", stored))[0]
            decoded_m = math.floor(recovered + 1e-4)
            decoded_age = math.floor((recovered - decoded_m) * 64.0 + 0.5)
            if decoded_m != samples or decoded_age != age:
                raise SystemExit(f"Direct reservoir age metadata lost bits for M={samples}, age={age}")


def validate_gi_metadata_storage() -> None:
    """Mirror the shader's uintBitsToFloat/floatBitsToUint metadata channel."""
    for age in (0, 1, 31, 32, 48, 63):
        for samples in (0, 1, 20, 31):
            for sky, qx, qy, non_reusable in (
                (1, 42, 17, False),
                (1, 63, 63, True),
            ):
                payload = (sky << 23) | (samples << 18) | (qx << 12) | (qy << 6) | age
                bits = 0x40000000 | payload
                stored = struct.unpack("!f", struct.pack("!I", bits))[0]
                recovered = struct.unpack("!I", struct.pack("!f", stored))[0]
                decoded = recovered & 0x00FFFFFF
                if not math.isfinite(stored) or recovered != bits:
                    raise SystemExit(f"GI reservoir metadata lost bits for age={age}, M={samples}")
                if (decoded & 63) != age or ((decoded >> 18) & 31) != samples:
                    raise SystemExit(f"GI reservoir metadata decoded incorrectly for age={age}, M={samples}")
                if ((recovered >> 23) & 255) not in (128, 129):
                    raise SystemExit("GI reservoir metadata format tag is not a finite normal float")
                marker = (((decoded >> 23) & 1) == 1
                          and ((decoded >> 12) & 63) == 63 and ((decoded >> 6) & 63) == 63)
                if marker != non_reusable:
                    raise SystemExit("GI non-reusable sky+max-normal metadata marker is not distinguishable")

def validate_shader_integration_contract() -> None:
    manifest_path = SHADERS / "softraced_integration.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("contract") != "org.softraced.shader-integration" or manifest.get("version") != "1.0.1":
        raise SystemExit("Unsupported Softraced shader integration contract identity/version")
    abi = manifest.get("abi", {})
    if abi.get("magic") != "0x53520001" or abi.get("ssboBindings") != {
        "faces": 2, "shapes": 3, "brickIndex": 4, "occupancy": 5,
        "blockIds": 6, "scene": 7, "palette": 8,
    }:
        raise SystemExit("Shader integration manifest has an incompatible scene magic or SSBO binding map")
    expected_capabilities = {
        "translucent_transmittance": "SR_CAP_TRANSLUCENT_TRANSMITTANCE",
        "restir_direct": "SR_CAP_RESTIR_DIRECT",
        "restir_gi": "SR_CAP_RESTIR_GI",
        "svgf": "SR_CAP_SVGF",
        "handheld_shadow_controls": "SR_CAP_HANDHELD_SHADOW_CONTROLS",
        "enchantment_glint_lighting": "SR_CAP_ENCHANTMENT_GLINT_LIGHTING",
    }
    optional = manifest.get("optionalCapabilities", {})
    if set(optional) != set(expected_capabilities):
        raise SystemExit("Shader integration manifest optional capability set is incomplete or unexpected")
    for key, macro in expected_capabilities.items():
        if optional[key].get("shaderMacro") != macro or not optional[key].get("fallback") or optional[key].get("enabled") is not True:
            raise SystemExit(f"Optional shader capability {key} needs its matching macro and safe fallback")
    layout = (ROOT / "fabric" / "src" / "main" / "java" / "dev" / "softraced" / "core" / "SrLayout.java").read_text(encoding="utf-8")
    java_constants = {
        "BUF_FACES": 2, "BUF_SHAPES": 3, "BUF_BRICK_INDEX": 4,
        "BUF_OCCUPANCY": 5, "BUF_BLOCK_IDS": 6, "BUF_SCENE": 7,
        "BUF_PALETTE": 8, "MAX_LIGHTS": 512, "SCENE_HEADER_VEC4": 3,
        "LIGHT_VEC4": 3, "MAX_PALETTE": 4096,
    }
    for name, expected in java_constants.items():
        match = re.search(r"public static final int " + name + r"\s*=\s*(\d+)", layout)
        if match is None or int(match.group(1)) != expected:
            raise SystemExit(f"SrLayout.{name} does not match shader integration ABI value {expected}")
    if "0x5352_0001" not in layout:
        raise SystemExit("Java SrLayout scene magic does not match shader integration ABI v1")
    shader_properties = (SHADERS / "shaders.properties").read_text(encoding="utf-8")
    for buffer_name, index in abi["ssboBindings"].items():
        declared = re.findall(r"^bufferObject\." + str(index) + r"\s*=\s*(\d+)\s*$", shader_properties, re.MULTILINE)
        expected_sizes = {
            profile["bufferBytes"][buffer_name]
            for profile in abi["profiles"].values()
        }
        if {int(value) for value in declared} != expected_sizes:
            raise SystemExit(f"Shader pack bufferObject.{index} sizes do not match the versioned manifest")
    settings_for_contract = (SHADERS / "Settings.glsl").read_text(encoding="utf-8")
    if "#define SR_LIGHTING_MODE 1" not in settings_for_contract or "#undef SOFTRACED_ENABLED" not in settings_for_contract or "#if SR_LIGHTING_MODE == 0" not in settings_for_contract or "#elif SR_LIGHTING_MODE == 1" not in settings_for_contract:
        raise SystemExit("The OFF/BASIC/RESTIR selector must own Softraced activation and compile-time feature gates")
    restir_for_contract = (SHADERS / "softraced" / "sr_restir.glsl").read_text(encoding="utf-8")
    def option_max(name: str) -> int:
        match = re.search(r"^#define " + name + r" [^\n]*\[([^]]+)\]", settings_for_contract, re.MULTILINE)
        if match is None:
            raise SystemExit(f"Missing bounded shader option {name}")
        return max(int(value) for value in match.group(1).split())
    mcap_match = re.search(r"#define SR_RESTIR_MCAP (\d+)", restir_for_contract)
    if mcap_match is None:
        raise SystemExit("Direct ReSTIR represented-sample cap has no explicit default")
    mcap = int(mcap_match.group(1))
    temporal_max = option_max("SR_RESTIR_CANDIDATES") + mcap
    spatial_round_max = (1 + option_max("SR_RESTIR_SPATIAL") + option_max("SR_RESTIR_DISOCC")) * mcap
    max_represented = max(temporal_max, spatial_round_max)
    if "float ownM = min(own.M, SR_RESTIR_MCAP)" not in (SHADERS / "program" / "Softraced_restir_b.comp").read_text(encoding="utf-8"):
        raise SystemExit("Direct ReSTIR must cap the current reservoir proportionally before each spatial merge")
    if max_represented != 156 or manifest.get("temporal", {}).get("directReservoirMaxRepresentedSamples") != max_represented or max_represented >= 256:
        raise SystemExit("Direct reservoir M bound must preserve exact float32 age/64 metadata encoding")
    canonical_buffers = (SHADERS / "softraced" / "sr_buffers.glsl").read_text(encoding="utf-8")
    required_macros = ["SR_CONTRACT_VERSION 1"] + [macro + " 1" for macro in expected_capabilities.values()]
    for macro in required_macros:
        if "#define " + macro not in canonical_buffers:
            raise SystemExit(f"Canonical shader buffer contract is missing {macro}")
    for module in ("fabric", "forge", "neoforge", "vitrail"):
        runtime_contract = (ROOT / module / "src" / "main" / "java" / "dev" / "softraced" / "core" / "ShaderIntegrationContract.java").read_text(encoding="utf-8")
        for capability in expected_capabilities:
            if '"' + capability + '"' not in runtime_contract:
                raise SystemExit(f"{module} runtime contract reader is missing optional capability {capability}")
        if "SUPPORTED_MAJOR = 1" not in runtime_contract or "0x53520001" not in runtime_contract or "manifest absent" not in runtime_contract or "expectedBindings" not in runtime_contract:
            raise SystemExit(f"{module} runtime contract reader must enforce v1 ABI and documented legacy handling")
        reference_test = (ROOT / module / "src" / "test" / "java" / "dev" / "softraced" / "core" / "ShaderIntegrationContractReference.java").read_text(encoding="utf-8")
        feature_test = (ROOT / module / "src" / "test" / "java" / "dev" / "softraced" / "core" / "FeatureSelfTest.java").read_text(encoding="utf-8")
        if "SSBO binding map" not in reference_test or "ShaderIntegrationContractReference.run()" not in feature_test:
            raise SystemExit(f"{module} runtime contract compatibility regression tests are not wired into self-tests")
        module_manifest = json.loads((ROOT / module / "packkit" / "shaders" / "softraced_integration.json").read_text(encoding="utf-8"))
        if module_manifest != manifest:
            raise SystemExit(f"{module} packkit integration manifest differs from the canonical shader contract")
        module_buffers = (ROOT / module / "packkit" / "shaders" / "softraced" / "sr_buffers.glsl").read_text(encoding="utf-8")
        for macro in required_macros:
            if "#define " + macro not in module_buffers:
                raise SystemExit(f"{module} packkit buffer contract is missing {macro}")
    for suffix, shader in zip("abcdefghijk", (
        "Softraced_trace.comp", "Softraced_restir_a.comp",
        "Softraced_restir_b.comp", "Softraced_restir_b.comp", "Softraced_restir_b.comp",
        "Softraced_restir_gi.comp", "Softraced_filter.comp",
        "Softraced_atrous.comp", "Softraced_atrous.comp", "Softraced_atrous.comp", "Softraced_atrous.comp",
    )):
        wrapper = (SHADERS / "world0" / f"deferred4_{suffix}.csh").read_text(encoding="utf-8")
        if f"/program/{shader}" not in wrapper:
            raise SystemExit(f"deferred4_{suffix}.csh does not include its declared contract stage")


def validate_reflection_passes(compiler: str, include_root: pathlib.Path, settings_original: str) -> None:
    """Compile deferred6.fsh for every dimension, lighting mode and world-reflection setting.

    Also checks the preprocessed source, so the voxel trace is compiled in exactly when Softraced
    lighting and SR_WORLD_REFLECTIONS are both enabled.
    """
    settings_copy = include_root / "Settings.glsl"
    trace_call = re.compile(r"worldHit\s*=\s*srTraceWorldReflectionForRoughness\s*\(")
    for lighting_mode in (0, 1, 2):
        for reflections in (True, False):
            settings, replacements = re.subn(
                r"(?m)^#define SR_LIGHTING_MODE \d+",
                f"#define SR_LIGHTING_MODE {lighting_mode}",
                settings_original,
                count=1,
            )
            if replacements != 1:
                raise SystemExit("Shader validation requires the SR_LIGHTING_MODE selector")
            settings, replacements = re.subn(
                r"(?m)^#define SR_WORLD_REFLECTIONS\b",
                "#define SR_WORLD_REFLECTIONS" if reflections else "#undef SR_WORLD_REFLECTIONS",
                settings,
                count=1,
            )
            if replacements != 1:
                raise SystemExit("Shader validation requires the SR_WORLD_REFLECTIONS option")
            quality_levels = (0, 1, 2) if (lighting_mode > 0 and reflections) else (2,)
            state = "on" if reflections else "off"
            for reflection_quality in quality_levels:
                quality_settings, replacements = re.subn(
                    r"(?m)^#define SR_REFLECTION_QUALITY \d+",
                    f"#define SR_REFLECTION_QUALITY {reflection_quality}",
                    settings,
                    count=1,
                )
                if replacements != 1:
                    raise SystemExit("Shader validation requires the SR_REFLECTION_QUALITY setting")
                settings_copy.write_text(quality_settings, encoding="utf-8")

                for dimension in ("world0", "world-1", "world1"):
                    source = (SHADERS / dimension / "deferred6.fsh").read_text(encoding="utf-8")
                    source = re.sub(r'(#\s*include\s+")/', r"\1", source)
                    source, replacements = re.subn(
                        r"(?m)^(#version [^\n]*\n)",
                        r"\1#extension GL_GOOGLE_include_directive : require\n",
                        source,
                        count=1,
                    )
                    if replacements != 1:
                        raise SystemExit(f"{dimension}/deferred6.fsh has no #version directive")
                    wrapper = include_root / f"__ci_mode{lighting_mode}_{dimension}_deferred6_{state}_q{reflection_quality}.frag"
                    wrapper.write_text(source, encoding="utf-8")

                    print(f"mode {lighting_mode}: compiling {dimension}/deferred6.fsh (world reflections {state}, quality {reflection_quality})", flush=True)
                    # glslang only resolves #include here when targeting SPIR-V, hence -G.
                    command = [compiler, "-G", "-S", "frag", f"-I{include_root}", "--auto-map-bindings", "--auto-map-locations"]
                    subprocess.run(
                        command + ["-o", str(wrapper.with_suffix(".spv")), str(wrapper)],
                        check=True,
                        cwd=ROOT,
                    )
                    # -E cannot be combined with -G, and preprocessing resolves #include without it.
                    preprocessed = subprocess.run(
                        [compiler, "-E", "-S", "frag", f"-I{include_root}", str(wrapper)],
                        check=True, cwd=ROOT, capture_output=True, text=True,
                    ).stdout
                    expected = lighting_mode > 0 and reflections
                    if bool(trace_call.search(preprocessed)) != expected:
                        raise SystemExit(
                            f"{dimension}/deferred6.fsh must {'' if expected else 'not '}trace voxel world reflections "
                            f"with lighting mode {lighting_mode}, world reflections {state}, quality {reflection_quality}"
                        )
    settings_copy.write_text(settings_original, encoding="utf-8")


def validate_water_reflection_passes(compiler: str, include_root: pathlib.Path, settings_original: str) -> None:
    """Compile vanilla and Distant Horizons water passes for every lighting mode and water-reflection toggle."""
    settings_copy = include_root / "Settings.glsl"
    trace_call = re.compile(r"worldHit\s*=\s*srTraceWorldReflectionForRoughness\s*\(")
    targets = (
        ("world0", "gbuffers_water.fsh"),
        ("world-1", "gbuffers_water.fsh"),
        ("world1", "gbuffers_water.fsh"),
        ("world0", "dh_water.fsh"),
        ("world-1", "dh_water.fsh"),
    )
    for lighting_mode in (0, 1, 2):
        for water_reflections in (True, False):
            settings, replacements = re.subn(
                r"(?m)^#define SR_LIGHTING_MODE \d+",
                f"#define SR_LIGHTING_MODE {lighting_mode}",
                settings_original,
                count=1,
            )
            if replacements != 1:
                raise SystemExit("Shader validation requires the SR_LIGHTING_MODE selector")
            settings, replacements = re.subn(
                r"(?m)^#define SR_WATER_WORLD_REFLECTIONS\b",
                "#define SR_WATER_WORLD_REFLECTIONS" if water_reflections else "#undef SR_WATER_WORLD_REFLECTIONS",
                settings,
                count=1,
            )
            if replacements != 1:
                raise SystemExit("Shader validation requires the SR_WATER_WORLD_REFLECTIONS option")
            settings_copy.write_text(settings, encoding="utf-8")
            state = "on" if water_reflections else "off"
            for dimension, target in targets:
                source = (SHADERS / dimension / target).read_text(encoding="utf-8")
                source = re.sub(r'(#\s*include\s+")/', r"\1", source)
                source, replacements = re.subn(
                    r"(?m)^(#version [^\n]*\n)",
                    r"\1#extension GL_GOOGLE_include_directive : require\n",
                    source,
                    count=1,
                )
                if replacements != 1:
                    raise SystemExit(f"{dimension}/{target} has no #version directive")
                stem = target.removesuffix(".fsh")
                wrapper = include_root / f"__ci_mode{lighting_mode}_{dimension}_{stem}_water_{state}.frag"
                wrapper.write_text(source, encoding="utf-8")
                print(f"mode {lighting_mode}: compiling {dimension}/{target} (water reflections {state})", flush=True)
                defines = ["-DDISTANT_HORIZONS"] if target.startswith("dh_") else []
                command = [compiler, "-G", "-S", "frag", f"-I{include_root}", "--auto-map-bindings", "--auto-map-locations", *defines]
                subprocess.run(
                    command + ["-o", str(wrapper.with_suffix(".spv")), str(wrapper)],
                    check=True,
                    cwd=ROOT,
                )
                preprocessed = subprocess.run(
                    [compiler, "-E", "-S", "frag", f"-I{include_root}", *defines, str(wrapper)],
                    check=True, cwd=ROOT, capture_output=True, text=True,
                ).stdout
                expected = lighting_mode > 0 and water_reflections
                if bool(trace_call.search(preprocessed)) != expected:
                    raise SystemExit(
                        f"{dimension}/{target} must {'' if expected else 'not '}trace voxel world reflections "
                        f"with lighting mode {lighting_mode} and water reflections {state}"
                    )
    settings_copy.write_text(settings_original, encoding="utf-8")


def main() -> None:
    validate_iris_preprocessor_conditions()
    validate_shader_integration_contract()
    validate_gi_metadata_storage()
    validate_direct_reservoir_age_storage()
    compiler = shutil.which("glslangValidator")
    if compiler is None:
        raise SystemExit("glslangValidator is required; install the glslang-tools package")

    gi_source = (SHADERS / "program" / "Softraced_restir_gi.comp").read_text(encoding="utf-8")
    lighting_source = (SHADERS / "softraced" / "sr_lighting.glsl").read_text(encoding="utf-8")
    reservoir_source = (SHADERS / "softraced" / "sr_restir_gi.glsl").read_text(encoding="utf-8")
    settings_source = (SHADERS / "Settings.glsl").read_text(encoding="utf-8")
    core_attributes = (SHADERS / "lib/Head/CoreAttributes.inc").read_text(encoding="utf-8")
    if not re.search(r"(?m)^\s*vec3\s+srTransformNormal\s*\(\s*vec3\s+n\s*\)\s*\{\s*return\s+modelViewMatrix\[0\]\.xyz\s*\*\s*n\.x\s*\+\s*modelViewMatrix\[1\]\.xyz\s*\*\s*n\.y\s*\+\s*modelViewMatrix\[2\]\.xyz\s*\*\s*n\.z;", core_attributes):
        raise SystemExit("Iris core-profile attributes must provide the explicit column-based normal transform")
    common_source = (SHADERS / "lib/Head/Common.inc").read_text(encoding="utf-8")
    if "mat3(modelViewMatrix)" in core_attributes or "mat3(m)" in common_source:
        raise SystemExit("Iris shadow transforms must not construct mat3 from a transformed uniform expression")
    if re.search(r"\bnormalMatrix\b", core_attributes, re.IGNORECASE):
        raise SystemExit("Iris-reserved normalMatrix identifier must not be redeclared")
    atrous_source = (SHADERS / "program" / "Softraced_atrous.comp").read_text(encoding="utf-8")
    if "#define SR_RESTIR_GI_MCAP 20" not in settings_source or "#define SR_RESTIR_GI_MAX_AGE 32" not in settings_source or "#define SR_SVGF_PASSES 3" not in settings_source:
        raise SystemExit("ReSTIR GI history cap and SVGF pass count must have documented shader-pack defaults")
    for option in ("SR_MOD_MAIN_HAND_SHADOW 1", "SR_MOD_OFF_HAND_SHADOW 1", "SR_MOD_GLINT_LIGHTING 1", "SR_MOD_GLINT_STRENGTH 4.0"):
        if f"#define {option}" not in settings_source:
            raise SystemExit(f"Missing handheld/glint option default: {option}")
    restir_direct = (SHADERS / "softraced" / "sr_restir.glsl").read_text(encoding="utf-8")
    glint_source = (SHADERS / "program" / "Gbuffers" / "ArmorGlint.frag").read_text(encoding="utf-8")
    glint_vertex = (SHADERS / "program" / "Gbuffers" / "ArmorGlint.vert").read_text(encoding="utf-8")
    trace_source = (SHADERS / "program" / "Softraced_trace.comp").read_text(encoding="utf-8")
    if "vec3 srDirectBasic(" not in lighting_source or "int pick = srSampleLight(pdf)" not in lighting_source:
        raise SystemExit("BASIC must use the one-sample scene-CDF software tracer, not the full-light ReSTIR scan")
    if "#if SR_LIGHTING_MODE == 0" not in trace_source or "vec3 direct = vec3(0.0); // OFF: no software ray tracing." not in trace_source:
        raise SystemExit("OFF mode must not execute a Softraced direct ray")
    if "#elif SR_LIGHTING_MODE == 1" not in trace_source or "srDirectBasic(local, N, 1, SR_LIGHT_SCALE, handheld)" not in trace_source:
        raise SystemExit("BASIC must dispatch the independent one-sample software voxel tracer")
    if "#elif SR_LIGHTING_MODE == 2" not in trace_source or "srDirect(local, N, SR_DIRECT_SAMPLES" not in trace_source:
        raise SystemExit("RESTIR mode must retain its higher-quality direct-light path")
    mode2_gate = settings_source.split("#if SR_LIGHTING_MODE == 2", 1)[1].split("#endif", 1)[0]
    for macro in ("SR_GI_ENABLED", "SR_REPLACE_GI", "SR_RESTIR", "SR_RESTIR_GI"):
        if f"#define {macro}" not in mode2_gate:
            raise SystemExit(f"RESTIR mode must enable {macro}")
        if re.search(rf"(?m)^#define {macro}(?:\s|$)", settings_source.split("#if SR_LIGHTING_MODE == 2", 1)[0]):
            raise SystemExit(f"{macro} must not be enabled outside RESTIR mode")
    if "srDirectBasic(local, N, 1," not in trace_source:
        raise SystemExit("BASIC sample count must remain fixed at one for mobile-friendly cost")
    if "bool srLightCastsShadow(int slot, SrLight l)" not in lighting_source:
        raise SystemExit("Handheld shadow policy must distinguish stable main/offhand slots")
    if "srLightCastsShadow(pick, l)" not in lighting_source or "srLightCastsShadow(sel, l)" not in lighting_source:
        raise SystemExit("SIMPLE direct and GI block-light paths must use the handheld shadow policy")
    if "srLightCastsShadow(int(r.y), l)" not in restir_direct:
        raise SystemExit("ReSTIR direct visibility must use the handheld shadow policy")
    if "srSampleLight(" not in glint_source or "SR_MOD_GLINT_STRENGTH" not in glint_source:
        raise SystemExit("Armor enchantment glint must receive configurable Softraced dynamic lighting")
    if "glintViewPos" not in glint_vertex or "glintViewNormal" not in glint_vertex:
        raise SystemExit("Armor glint vertex shader must provide position and normal for lighting")
    for module in ("fabric", "forge", "neoforge", "vitrail"):
        module_lighting = (ROOT / module / "packkit" / "shaders" / "softraced" / "sr_lighting.glsl").read_text(encoding="utf-8")
        if "vec3 srDirectBasic(" not in module_lighting:
            raise SystemExit(f"{module} packkit is missing the independent BASIC software tracer")
        module_restir = (ROOT / module / "packkit" / "shaders" / "softraced" / "sr_restir.glsl").read_text(encoding="utf-8")
        module_gi = (ROOT / module / "packkit" / "shaders" / "softraced" / "sr_restir_gi.glsl").read_text(encoding="utf-8")
        if "bool srLightCastsShadow(int slot, SrLight l)" not in module_lighting or "srLightCastsShadow(int(r.y), l)" not in module_restir:
            raise SystemExit(f"{module} packkit is missing per-hand ReSTIR/direct shadow policy")
        if "float age;" not in module_restir or "o.age > float(SR_RESTIR_MAX_AGE)" not in module_restir:
            raise SystemExit(f"{module} packkit is missing direct reservoir age expiry")
        if "fract(v.z) * 64.0" not in module_restir or "clamp(r.age, 0.0, 63.0) / 64.0" not in module_restir:
            raise SystemExit(f"{module} packkit direct reservoir age encoding differs from ABI v1")
        if "float age;" not in module_gi or "floatBitsToUint(b.w)" not in module_gi or "0x40000000u" not in module_gi:
            raise SystemExit(f"{module} packkit is missing lossless GI reservoir age metadata")
        if ("float srGiTarget(SrGiRes r, vec3 pos, vec3 N, vec3 receiverAlbedo)" not in module_gi
                or "srGiContribution(r, pos, N) * max(receiverAlbedo, vec3(0.0))" not in module_gi):
            raise SystemExit(f"{module} packkit is missing the receiver-material-aware ReSTIR GI target")
        if ("bool nonReusable;" not in module_gi or "SR_GI_NON_REUSABLE_Q" not in module_gi
                or "srGiPackMetaWithFlags" not in module_gi):
            raise SystemExit(f"{module} packkit is missing the non-reusable water GI metadata marker")
        if "srWaterRefractedPathRadianceFromFirst" not in module_lighting or "srTraceWaterOrOpaque" not in module_lighting:
            raise SystemExit(f"{module} packkit is missing bounded water-aware ReSTIR GI fresh sampling")
    # Receiver albedo changes the candidate distribution, not the stored radiance.
    # All candidate classes and final normalization must use the same destination target.
    gi_material_target_calls = (
        "srGiTarget(own, local, N, receiverMaterialSignature.rgb)",
        "srGiTarget(t, local, N, receiverMaterialSignature.rgb)",
        "srGiTarget(n, local, N, receiverMaterialSignature.rgb)",
        "srGiTarget(acc.y, local, N, receiverMaterialSignature.rgb)",
    )
    if any(call not in gi_source for call in gi_material_target_calls):
        raise SystemExit("Fresh, temporal, spatial, disocclusion, and final GI normalization must use receiver albedo")
    if gi_source.count("vec4 receiverMaterialSignature = srMaterialCurrent(px);") != 1:
        raise SystemExit("ReSTIR GI must capture one destination receiver material signature before reservoir reuse")
    deferred5 = (SHADERS / "world0" / "deferred5.fsh").read_text(encoding="utf-8")
    if "sceneData += SrFetchGI(texel).rgb * SR_GI_BRIGHTNESS;" not in deferred5 or "sceneData *= albedo;" not in deferred5:
        raise SystemExit("Receiver albedo must remain a single downstream composite multiply, not be baked into stored GI radiance")
    for macro in ("SR_ATROUS_READ_SCRATCH", "SR_ATROUS_WRITE_SCRATCH"):
        if macro not in atrous_source:
            raise SystemExit(f"SVGF ping-pong implementation is missing {macro}")
    if "if (SR_ATROUS_PASS > SR_SVGF_PASSES) return;" not in atrous_source:
        raise SystemExit("SVGF must skip passes beyond the configured iteration count")
    if "bool copyOnly = (SR_SVGF_PASSES == 2 && SR_ATROUS_PASS == 3)" not in atrous_source or "(SR_SVGF_PASSES == 4 && SR_ATROUS_PASS == 5)" not in atrous_source:
        raise SystemExit("SVGF must runtime-finalize even iteration counts without an extra filter")
    for dimension in ("world0", "world-1", "world1"):
        expected = {"h": ("SR_ATROUS_WRITE_SCRATCH", "SR_ATROUS_PASS 2", "SR_ATROUS_RADIUS 2"),
                    "i": ("SR_ATROUS_READ_SCRATCH", "SR_ATROUS_PASS 3", "SR_ATROUS_RADIUS 4"),
                    "j": ("SR_ATROUS_WRITE_SCRATCH", "SR_ATROUS_PASS 4", "SR_ATROUS_RADIUS 8"),
                    "k": ("SR_ATROUS_READ_SCRATCH", "SR_ATROUS_PASS 5", "SR_ATROUS_RADIUS 16")}
        for suffix, tokens in expected.items():
            wrapper = (SHADERS / dimension / f"deferred4_{suffix}.csh").read_text(encoding="utf-8")
            if any(token not in wrapper for token in tokens) or "SR_ATROUS_COPY_ONLY" in wrapper:
                raise SystemExit(f"{dimension}/deferred4_{suffix}.csh has an invalid ping-pong stage")
    if "#define SR_SVGF_PASSES 3" not in settings_source or "[1 2 3 4 5]" not in settings_source:
        raise SystemExit("SVGF must preserve the three-pass default and expose 1-5 iterations")
    schedule = (SHADERS / "shaders.properties").read_text(encoding="utf-8")
    # shaders.properties sees raw option values, so any comparison of the rounds slider must also
    # account for the SR_RESTIR_PRESET overrides (preset 1 forces 1 round, preset 2 forces 3 rounds).
    spatial_gate = "#if SR_RESTIR_PRESET == 2 || (SR_RESTIR_PRESET != 1 && SR_RESTIR_SPATIAL_ROUNDS > 1)"
    for match in re.finditer(r"(?m)^\s*#(?:if|elif)\b.*(?:SR_SVGF_PASSES|SR_RESTIR_SPATIAL_ROUNDS).*(?:<=|>=|<|>|==|!=).*$", schedule):
        if match.group(0).strip() != spatial_gate:
            raise SystemExit("Shader properties must not compare Settings.glsl numeric options unless the ReSTIR preset overrides are mirrored")
    gated = re.search(re.escape(spatial_gate) + r"\s*\n\s*image\.sr_spatial_res_image =", schedule)
    if "image.sr_spatial_res_image =" not in schedule or not gated:
        raise SystemExit("ReSTIR spatial reservoir image must be declared behind the multi-round spatial reuse gate")
    if schedule.count("image.sr_spatial_res_image =") != 1:
        raise SystemExit("ReSTIR spatial reservoir image must be declared exactly once")
    trace_source = (SHADERS / "program" / "Softraced_trace.comp").read_text(encoding="utf-8")
    if "return srCosineHemisphere(Ng);" not in lighting_source or "float gcos = dot(Ng, gRayDir);" not in trace_source:
        raise SystemExit("ReSTIR GI initial reservoir weight must match its geometric-normal cosine proposal PDF")
    if "vec3 faceWeights = abs(N);" not in lighting_source or "albedo /= max(faceWeightSum, 1e-6);" not in lighting_source:
        raise SystemExit("GI edge/corner shading must blend participating voxel-face albedos by normalized hit-normal weights")
    if "if (dot(N, N) < 0.5) return vec3(0.0);" not in lighting_source or "N = normalize(N);" not in lighting_source:
        raise SystemExit("GI hit shading must reject degenerate normals and normalize edge/corner hit normals")
    if "hitPos = o + dir * h.t;" not in lighting_source or "hitPos = o + dir * 1.0e4;" not in lighting_source or "vec3 gRayOrigin = local + Ng * 0.02;" not in trace_source or "normalize(gHit - gRayOrigin)" not in trace_source:
        raise SystemExit("ReSTIR GI sample hit positions and proposal PDF must use the exact offset ray origin")
    if "temporalConfidence" in gi_source or "sourceConfidence" in gi_source:
        raise SystemExit("ReSTIR GI must not fade accepted reservoir energy with uncorrected motion heuristics")
    if "vec3 Ng = srGiGeometricNormal(px, N);" not in gi_source or "srTransmittance(local + Ng * 0.02, visibilityEnd)" not in gi_source:
        raise SystemExit("ReSTIR GI selected-path visibility must offset from the destination receiver along its geometric normal")
    if "vec3 srGiGeometricNormal(ivec2 px, vec3 N)" not in gi_source or "#ifdef SR_GI_NORMALMAP" not in gi_source or "vec3 gw = normalize(mat3(gbufferModelViewInverse) * gv);" not in gi_source:
        raise SystemExit("ReSTIR GI must reconstruct the geometric normal when normal mapping is enabled")
    if "return false;" not in lighting_source or "all(equal(h.normal, ivec3(0)))" not in lighting_source or "gSampleValid ? 1.0 : 0.0" not in trace_source:
        raise SystemExit("ReSTIR GI must reject zero-normal opaque self-hits instead of encoding them as sky samples")
    transmittance_source = (SHADERS / "softraced" / "sr_trace.glsl").read_text(encoding="utf-8")
    transmittance_start = transmittance_source.index("vec3 srTransmittance(")
    transmittance_end = transmittance_source.index("\n}\n#endif", transmittance_start)
    transmittance_body = transmittance_source[transmittance_start:transmittance_end]
    transmittance_requirements = (
        "bool endpointVoxel = v == v0 || v == vEnd;",
        "kind = srKind(v, slot);",
        "if (kind == SR_KIND_OPAQUE && !endpointVoxel)",
        "if (kind == SR_KIND_PARTIAL && !endpointVoxel)",
        "if (kind == SR_KIND_TRANSLUCENT)",
        "if (!endpointVoxel && cellPalette.colorOpacity.a >= 0.0)",
        "bool waterVoxel = inside && kind == SR_KIND_TRANSLUCENT && cellPalette.colorOpacity.a < 0.0;",
        "if (waterStart || waterEnd)",
    )
    if (
        any(requirement not in transmittance_body for requirement in transmittance_requirements)
        or transmittance_body.count("srSlotOf(v)") != 1
        or transmittance_body.count("srKind(v, slot)") != 1
        or transmittance_body.count("srBlockIdAtSlot(v, slot)") < 2
        or "srBlockId(v)" in transmittance_body
        or transmittance_body.count("srFluidSurfaceCorners(v, cellBlockId)") != 1
        or "cellBlockId = srBlockIdAtSlot(v, slot);" not in transmittance_body
        or "srFluidSurfaceIntersection(fluidCorners, v" not in transmittance_body
        or "srFluidSurfaceNormal(fluidCorners, v" not in transmittance_body
        or transmittance_body.count("srWaterAtCorners(v,") != 2
    ):
        raise SystemExit("Water absorption must retain endpoint segments, exclude endpoint blockers, reuse voxel metadata, and cache fluid corners per voxel")
    trace_start = transmittance_source.index("SrHit srTrace(")
    trace_end = transmittance_source.index("\n}", trace_start)
    trace_body = transmittance_source[trace_start:trace_end]
    if trace_body.count("srSlotOf(v)") != 1 or "srPartialHit(srBlockIdAtSlot(v, slot)" not in trace_body:
        raise SystemExit("Opaque tracing must reuse the current DDA slot when reading a partial-block shape ID")
    interface_start = transmittance_source.index("SrWaterInterfaceHit srTraceWaterInterface(")
    interface_end = transmittance_source.index("\nfloat srWaterInterfaceReflectance", interface_start)
    interface_body = transmittance_source[interface_start:interface_end]
    if (
        interface_body.count("srFluidSurfaceCorners(v,") != 2
        or "srFluidSurfaceCorners(v, currentBlockId)" not in interface_body
        or "srFluidSurfaceCorners(v, nextBlockId)" not in interface_body
        or "srFluidSurfaceIntersection(currentFluidCorners, v" not in interface_body
        or "srFluidSurfaceNormal(currentFluidCorners, v" not in interface_body
        or "srWaterAt(v," in interface_body
    ):
        raise SystemExit("Water-interface DDA must reuse each voxel's fluid corners for its surface tests and normal")
    water_data_start = transmittance_source.index("bool srWaterBlockId(")
    water_data_end = transmittance_source.index("\nbool srWaterVoxel", water_data_start)
    water_data_body = transmittance_source[water_data_start:water_data_end]
    corner_start = transmittance_source.index("float srFluidCornerHeight(")
    corner_end = transmittance_source.index("\nvec4 srFluidSurfaceCorners", corner_start)
    corner_body = transmittance_source[corner_start:corner_end]
    corners_start = corner_end + 1
    corners_end = transmittance_source.index("\nfloat srFluidSurfaceHeight", corners_start)
    corners_body = transmittance_source[corners_start:corners_end]
    if (
        water_data_body.count("srSlotOf(v)") != 1
        or water_data_body.count("srKind(v, slot)") != 1
        or "srBlockIdAtSlot(v, slot)" not in water_data_body
        or corner_body.count("srWaterBlockId(") != 2
        or "srBlockId(" in corner_body
        or "srFluidHeightFromBlockId(neighborBlockId)" not in corner_body
        or "uint fluidId = blockId & 0xFFFu;" not in corners_body
        or "fallbackHeight" not in corners_body
    ):
        raise SystemExit("Fluid corner construction must reuse each water voxel's packed block ID and source fallback height")
    if "float srWaterInterfaceReflectance(float cosTheta, bool enteringWater, uint blockId)" not in transmittance_source or "if (sinT2 >= 1.0) return 1.0;" not in transmittance_source or "0.5 * (rs * rs + rp * rp)" not in transmittance_source or "return 1.0 - srWaterInterfaceReflectance(cosTheta, enteringWater, blockId);" not in transmittance_source:
        raise SystemExit("Water interfaces must use unpolarized dielectric Fresnel reflectance and preserve total internal reflection")
    if "bool insideWater = srWaterAt(v0, a + d * 1e-5);" not in transmittance_source or "firstWaterState" in transmittance_source:
        raise SystemExit("Water-medium state must be initialized at the ray origin so side-entry Fresnel transmission is not skipped")
    if "any(notEqual(finalHit.normal, ivec3(0)))" not in lighting_source or "any(notEqual(reflectedHit.normal, ivec3(0)))" not in lighting_source or "any(notEqual(cappedHit.normal, ivec3(0)))" not in lighting_source:
        raise SystemExit("Water-refraction GI branches must not shade zero-normal opaque self-hits as arbitrary block faces")
    if "acc.M = own.M;" not in gi_source or "own.M > 0.0 && own.W > 0.0" not in gi_source:
        raise SystemExit("Invalid fresh GI self-hits must not seed the reservoir represented sample count")
    if "srTransmittance(o, hitPos)" in lighting_source or "srTransmittance(o, o + dir * maxDist)" in lighting_source:
        raise SystemExit("ReSTIR GI reservoirs must store outgoing radiance without source-receiver visibility baked in")
    if "#define SR_GI_BOUNCES 1 " not in settings_source:
        raise SystemExit("Multi-bounce GI is experimental and must stay off (1 bounce) by default")
    if "throughput /= survive;" not in lighting_source:
        raise SystemExit("GI Russian roulette must compensate surviving paths by their survival probability")
    if "srGiSoftClampW" in gi_source or "clamp(J, 0.1, 10.0)" in reservoir_source:
        raise SystemExit("ReSTIR GI must not hard-clamp reservoir weights or area Jacobians")
    if "float storedW = W;" not in gi_source:
        raise SystemExit("ReSTIR GI M-cap must preserve the normalized reservoir weight")
    if "float age;" not in reservoir_source or "0x40000000u" not in reservoir_source or "floatBitsToUint(b.w)" not in reservoir_source or "(q.x << 12u)" not in reservoir_source or "(meta & 63u)" not in reservoir_source:
        raise SystemExit("GI reservoir age must be packed losslessly in the existing 32-bit metadata channel")
    if "t.age += 1.0;" not in gi_source or "n.age += 1.0;" not in gi_source or "SR_RESTIR_GI_MAX_AGE" not in gi_source:
        raise SystemExit("GI temporal and reprojected spatial reservoirs must age and expire")
    if ("!t.nonReusable" not in gi_source or gi_source.count("n.nonReusable") < 2
            or "acc.y.nonReusable" not in gi_source
            or "srGiPackMetaWithFlags(mStore, acc.y.hitNormal, acc.y.age, acc.y.nonReusable)" not in gi_source):
        raise SystemExit("ReSTIR GI must reject non-reusable water samples from all reuse paths and preserve their marker")
    if ("gWaterPath" not in trace_source
            or "srGiPackMetaWithFlags(gInitialM, gHitNormal, 0.0, gWaterPath)" not in trace_source):
        raise SystemExit("ReSTIR GI trace pass must flag bounded water-path endpoints as non-reusable")
    if ("SrTraceWaterHit srTraceWaterOrOpaque(" not in transmittance_source
            or "srTraceWaterOrOpaque(o, dir, maxDist)" not in lighting_source
            or "srWaterRefractedPathRadianceFromFirst" not in lighting_source):
        raise SystemExit("ReSTIR GI must trace the first bounded water interface and reuse its endpoint for path radiance")
    combined_start = transmittance_source.index("SrTraceWaterHit srTraceWaterOrOpaque(")
    combined_end = transmittance_source.index("\n// 0 = opaque;", combined_start)
    combined_body = transmittance_source[combined_start:combined_end]
    if ("normalize(n)" in combined_body
            or "normalize(vec3(n))" not in combined_body
            or "float hitT = max(surfaceT, 0.0);" not in combined_body):
        raise SystemExit("Combined water/opaque tracer must normalize face normals as vec3 and clamp surface hit distances non-negative")
    gisample_start = lighting_source.index("bool srGISampleN(")
    gisample_end = lighting_source.index("\nvoid srGISample(", gisample_start)
    gisample_body = lighting_source[gisample_start:gisample_end]
    if "hitPos = o + dir * 1.0e4;" not in gisample_body or "hitPos = o + dir * trace.water.t;" in gisample_body:
        raise SystemExit("Non-reusable water GI endpoints must store a far direction hit point to avoid near-zero NaN or cosine bias")
    overworld_d6 = (SHADERS / "world0" / "deferred6.fsh").read_text(encoding="utf-8")
    nether_d6 = (SHADERS / "world-1" / "deferred6.fsh").read_text(encoding="utf-8")
    end_d6 = (SHADERS / "world1" / "deferred6.fsh").read_text(encoding="utf-8")
    reflections_helper = (SHADERS / "softraced" / "sr_reflections.glsl").read_text(encoding="utf-8")
    if ("64.0 * SUNLIGHT_INTENSITY" not in overworld_d6
            or "64.0 * SKYLIGHT_INTENSITY" not in overworld_d6
            or "worldSunVector.y > 0.0 ? worldSunVector : -worldSunVector" not in overworld_d6):
        raise SystemExit("Overworld voxel reflections must match Softraced sun/sky exposure scaling and night moon direction")
    for dim_name, dim_source in (("Overworld", overworld_d6), ("Nether", nether_d6), ("End", end_d6)):
        if ("SR_WORLD_REFLECTIONS" not in dim_source
                or '#include "/softraced/sr_reflections.glsl"' not in dim_source
                or "srTraceWorldReflectionForRoughness(" not in dim_source
                or "material.roughness" not in dim_source):
            raise SystemExit(f"{dim_name} deferred6.fsh must wire roughness-aware bounded voxel world-space reflections")
    if ("srActive()" not in reflections_helper
            or "SR_REFLECTION_DISTANCE" not in reflections_helper
            or "SR_REFLECTION_QUALITY" not in reflections_helper
            or "srReflectionMaxDistance()" not in reflections_helper
            or "srReflectionMaxRoughness()" not in reflections_helper
            or "!(roughness <= srReflectionMaxRoughness())" not in reflections_helper):
        raise SystemExit("Voxel reflection helper must gate on srActive(), bound distance, and enforce roughness quality limits")
    if "#define SR_REFLECTION_QUALITY 2" not in settings_source or "[0 1 2]" not in settings_source:
        raise SystemExit("Settings.glsl must expose SR_REFLECTION_QUALITY with Fast/Balanced/High values [0 1 2]")
    for shader_path in (SHADERS / "program" / "Gbuffers" / "Water.frag",
                        SHADERS / "program" / "DH" / "Water.frag"):
        water_frag = shader_path.read_text(encoding="utf-8")
        if ("#define SR_WATER_WORLD_REFLECTIONS" not in settings_source
                or "defined SR_WATER_WORLD_REFLECTIONS" not in water_frag
                or "srTraceWorldReflectionForRoughness(" not in water_frag
                or "if (isEyeInWater == 0)" not in water_frag
                or "if (!worldHit)" not in water_frag
                or "64.0 * SUNLIGHT_INTENSITY" not in water_frag
                or "64.0 * SKYLIGHT_INTENSITY" not in water_frag):
            raise SystemExit(f"{shader_path.relative_to(ROOT)} must gate above-water voxel reflections behind SR_WATER_WORLD_REFLECTIONS with matching Overworld sky scaling")
    if "bool cameraCut =" not in gi_source or "if (!cameraCut && prevClip.w" not in gi_source:
        raise SystemExit("GI temporal reuse must reset after camera cuts")
    direct_pass = (SHADERS / "program" / "Softraced_restir_a.comp").read_text(encoding="utf-8")
    if "bool cameraCut =" not in direct_pass or "if (!cameraCut && prevClip.w" not in direct_pass:
        raise SystemExit("Direct ReSTIR temporal reuse must reset after camera cuts")
    if "SR_RESTIR_MAX_AGE 32" not in settings_source or "prev.age < float(SR_RESTIR_MAX_AGE)" not in direct_pass or "prev.age + 1.0" not in direct_pass:
        raise SystemExit("Direct ReSTIR temporal reuse must age reservoirs and reject expired history")
    if "bool srResMerge(" not in restir_direct or "o.age > float(SR_RESTIR_MAX_AGE)" not in restir_direct:
        raise SystemExit("Direct ReSTIR spatial reuse must reject expired reservoirs")
    if "fract(v.z) * 64.0" not in restir_direct or "clamp(r.age, 0.0, 63.0) / 64.0" not in restir_direct:
        raise SystemExit("Canonical direct reservoir age encoding differs from ABI v1")
    spatial_pass = (SHADERS / "program" / "Softraced_restir_b.comp").read_text(encoding="utf-8")
    if "sameSurface" not in direct_pass or "history.a > 0.0" not in direct_pass or "abs(history.a - expectedDepth) <= max(0.1, 0.02 * expectedDepth)" not in direct_pass or "dot(prev.surfaceNormal, N) >= 0.85" not in direct_pass or "srMaterialMatches(pq, even, px)" not in direct_pass:
        raise SystemExit("Direct ReSTIR temporal history must validate depth, normal, material, and valid reprojection")
    if "float(SR_RESTIR_SPATIAL_RADIUS)" not in spatial_pass or "float(SR_RESTIR_DISOCC_RADIUS)" not in spatial_pass or "if (own.M < 3.0)" not in spatial_pass:
        raise SystemExit("Direct ReSTIR spatial and disocclusion searches must honor their configured radii and low-history gate")
    if "srResMerge(r, srLoadSpatial(q, even)" not in spatial_pass:
        raise SystemExit("Sequential direct ReSTIR neighbors must pass through the age-aware reservoir merge")
    final_round_guard = (
        "2 - SR_RESTIR_SPATIAL_ROUND" in spatial_pass
        or "!(SR_RESTIR_SPATIAL_ROUND - 3)" in spatial_pass
        or "SR_RESTIR_SPATIAL_ROUND == 3" in spatial_pass
        or "SR_RESTIR_SPATIAL_ROUND >= 3 && !(SR_RESTIR_SPATIAL_ROUND > 3)" in spatial_pass
    )
    if "sr_spatial_res_image" not in spatial_pass or not final_round_guard:
        raise SystemExit("Direct ReSTIR rounds must ping-pong through an intermediate reservoir image")
    if "if (SR_RESTIR_SPATIAL_ROUND > SR_RESTIR_SPATIAL_ROUNDS) return;" not in spatial_pass:
        raise SystemExit("Optional ReSTIR spatial dispatches must skip rounds beyond the configured count")
    if "layout (rgba32f) uniform image2D sr_spatial_res_image;" not in spatial_pass:
        raise SystemExit("ReSTIR spatial reservoir storage must be declared for optional dispatches")
    if not re.search(r"#if SR_RESTIR_SPATIAL_ROUNDS > 1\s*\nlayout \(rgba32f\) uniform image2D sr_spatial_res_image;", spatial_pass):
        raise SystemExit("ReSTIR spatial reservoir declaration must be compiled out when only one spatial round runs")
    if "#elif SR_SPATIAL_RES_AVAILABLE" not in spatial_pass or "&& SR_SPATIAL_RES_AVAILABLE" not in spatial_pass:
        raise SystemExit("ReSTIR spatial reservoir loads and stores must be guarded when the image is not allocated")
    if "ownSelected" not in spatial_pass or "r.age = own.age" not in spatial_pass:
        raise SystemExit("Direct ReSTIR spatial reuse must preserve the selected reservoir's temporal age")
    if "#define SR_RESTIR_SPATIAL_ROUNDS 1" not in settings_source or "[1 2 3]" not in settings_source:
        raise SystemExit("Direct ReSTIR must expose one to three sequential spatial rounds")
    if "[4 8 10 12 16 20 24]" not in settings_source:
        raise SystemExit("Direct ReSTIR spatial radius options must include the Photonics 10-pixel radius")
    spatial_schedule = (SHADERS / "shaders.properties").read_text(encoding="utf-8")
    if "image.sr_spatial_res_image =" not in spatial_schedule or "deferred4_d.enabled" not in spatial_schedule or "deferred4_e.enabled" not in spatial_schedule:
        raise SystemExit("Direct ReSTIR intermediate image and optional spatial dispatches must be declared")

    buffers_source = (SHADERS / "softraced" / "sr_buffers.glsl").read_text(encoding="utf-8")
    if "srEye.w > 0.5" not in buffers_source:
        raise SystemExit("Softraced shader passes must honor the GUI-active flag in the scene SSBO")

    # The loader-specific packkits ship their own shader templates. Keep every copy in sync
    # with the canonical pack so trace optimizations and GUI behavior cannot regress by loader.
    canonical_trace = (SHADERS / "softraced" / "sr_trace.glsl").read_bytes()
    for module in ("fabric", "forge", "neoforge", "vitrail"):
        trace_template = ROOT / module / "packkit" / "shaders" / "softraced" / "sr_trace.glsl"
        if not trace_template.is_file() or trace_template.read_bytes() != canonical_trace:
            raise SystemExit(f"{module} packkit sr_trace.glsl differs from the canonical tracer")
        template = ROOT / module / "packkit" / "shaders" / "softraced" / "sr_buffers.glsl"
        if not template.is_file() or "srEye.w > 0.5" not in template.read_text(encoding="utf-8"):
            raise SystemExit(f"{module} packkit must honor the GUI-active flag in the scene SSBO")

    with tempfile.TemporaryDirectory(prefix="softraced-glsl-") as temp:
        include_root = pathlib.Path(temp)
        for source in SHADERS.rglob("*"):
            if not source.is_file() or source.suffix not in SOURCE_SUFFIXES:
                continue
            destination = include_root / source.relative_to(SHADERS)
            destination.parent.mkdir(parents=True, exist_ok=True)
            text = source.read_text(encoding="utf-8")
            # Iris uses pack-rooted include paths; glslang resolves ordinary include paths.
            text = re.sub(r'(#\s*include\s+")/', r"\1", text)
            destination.write_text(text, encoding="utf-8")

        settings_copy = include_root / "Settings.glsl"
        settings_original = settings_copy.read_text(encoding="utf-8")
        for lighting_mode in (0, 1, 2):
            settings_mode, mode_replacements = re.subn(
                r"(?m)^#define SR_LIGHTING_MODE \d+",
                f"#define SR_LIGHTING_MODE {lighting_mode}",
                settings_original,
                count=1,
            )
            if mode_replacements != 1:
                raise SystemExit("Shader validation requires the SR_LIGHTING_MODE selector")
            for shader in PASSES:
                variants = [("", "")]
                if shader == "Softraced_atrous.comp":
                    variants = [
                        ("_history_to_scratch_r2", "#define SR_ATROUS_WRITE_SCRATCH\n#define SR_ATROUS_PASS 2\n#define SR_ATROUS_RADIUS 2\n"),
                        ("_scratch_to_history_r4", "#define SR_ATROUS_READ_SCRATCH\n#define SR_ATROUS_PASS 3\n#define SR_ATROUS_RADIUS 4\n"),
                        ("_history_to_scratch_r8", "#define SR_ATROUS_WRITE_SCRATCH\n#define SR_ATROUS_PASS 4\n#define SR_ATROUS_RADIUS 8\n"),
                        ("_scratch_to_history_r16", "#define SR_ATROUS_READ_SCRATCH\n#define SR_ATROUS_PASS 5\n#define SR_ATROUS_RADIUS 16\n"),
                    ]
                if shader == "Softraced_restir_b.comp":
                    variants = [
                        (f"_round{round_index}_of_{round_count}",
                         f"#define SR_RESTIR_SPATIAL_ROUND {round_index}\n", round_count)
                        for round_count in (1, 2, 3)
                        for round_index in range(1, round_count + 1)
                    ]
                else:
                    variants = [(suffix, defines, None) for suffix, defines in variants]
                resolution_variants = (
                    [(100, ""), (75, "_scale75"), (50, "_scale50")]
                    if shader in ("Softraced_trace.comp", "Softraced_restir_gi.comp", "Softraced_filter.comp")
                    else [(100, "")]
                )
                for suffix, defines, round_count in variants:
                    for gi_scale, scale_suffix in resolution_variants:
                        scaled_settings, replacements = re.subn(
                            r"(?m)^#define SR_GI_RENDER_SCALE \d+",
                            f"#define SR_GI_RENDER_SCALE {gi_scale}",
                            settings_mode,
                            count=1,
                        )
                        if replacements != 1:
                            raise SystemExit("Shader validation requires the SR_GI_RENDER_SCALE setting")
                        if round_count is not None:
                            scaled_settings, replacements = re.subn(
                                r"(?m)^#define SR_RESTIR_SPATIAL_ROUNDS \d+",
                                f"#define SR_RESTIR_SPATIAL_ROUNDS {round_count}",
                                scaled_settings,
                                count=1,
                            )
                            if replacements != 1:
                                raise SystemExit("Shader validation requires the SR_RESTIR_SPATIAL_ROUNDS setting")
                        settings_copy.write_text(scaled_settings, encoding="utf-8")
                        wrapper = include_root / "program" / f"__ci_mode{lighting_mode}_{shader}{suffix}{scale_suffix}"
                        wrapper.write_text(
                            "#version 430 core\n"
                            "#extension GL_GOOGLE_include_directive : require\n"
                            "#define SOFTRACED_ENABLED\n"
                            "#define IS_OVERWORLD\n"
                            "#define TAA_ENABLED\n"
                            + defines
                            + f'#include "program/{shader}"\n',
                            encoding="utf-8",
                        )
                        output = wrapper.with_suffix(".spv")
                        print(f"mode {lighting_mode}: compiling {shader}{suffix}{scale_suffix}", flush=True)
                        subprocess.run(
                            [
                                compiler, "-G", "-S", "comp", f"-I{include_root}",
                                "--auto-map-bindings", "--auto-map-locations",
                                "-o", str(output), str(wrapper),
                            ],
                            check=True,
                            cwd=ROOT,
                        )
    
        settings_copy.write_text(settings_original, encoding="utf-8")
        validate_reflection_passes(compiler, include_root, settings_original)
        validate_water_reflection_passes(compiler, include_root, settings_original)
        # Compile the armor-glint shaders too: they share the voxel tracer and SSBO lighting path.
        for stage, source in (("vert", "ArmorGlint.vert"), ("frag", "ArmorGlint.frag")):
            wrapper = include_root / ("__ci_armor_glint." + stage)
            shader_source = (include_root / "program" / "Gbuffers" / source).read_text(encoding="utf-8")
            core_attributes_source = (include_root / "lib" / "Head" / "CoreAttributes.inc").read_text(encoding="utf-8")
            shader_source = shader_source.replace('#include "lib/Head/CoreAttributes.inc"', core_attributes_source)
            settings_source_for_glint = (include_root / "Settings.glsl").read_text(encoding="utf-8")
            lighting_source_for_glint = (include_root / "softraced" / "sr_lighting.glsl").read_text(encoding="utf-8")
            trace_source_for_glint = (include_root / "softraced" / "sr_trace.glsl").read_text(encoding="utf-8")
            buffers_source_for_glint = (include_root / "softraced" / "sr_buffers.glsl").read_text(encoding="utf-8")
            trace_source_for_glint = trace_source_for_glint.replace('#include "softraced/sr_buffers.glsl"', buffers_source_for_glint)
            lighting_source_for_glint = lighting_source_for_glint.replace('#include "softraced/sr_trace.glsl"', trace_source_for_glint)
            shader_source = shader_source.replace('#include "Settings.glsl"', settings_source_for_glint)
            shader_source = shader_source.replace('#include "softraced/sr_lighting.glsl"', lighting_source_for_glint)
            wrapper.write_text(
                "#version 450 compatibility\n"
                "#extension GL_GOOGLE_include_directive : require\n"
                "#define IS_OVERWORLD\n"
                + shader_source,
                encoding="utf-8",
            )
            print("Compiling armor glint " + stage, flush=True)
            subprocess.run([compiler, "-S", stage, f"-I{include_root}", str(wrapper)], check=True, cwd=ROOT)


if __name__ == "__main__":
    main()
