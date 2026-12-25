#!/usr/bin/env python3
"""Tests for the Softraced Compatibility Engine (detection, adapters, collisions, ABI validation)."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import softraced_compat_engine as engine  # noqa: E402
import softraced_shaderpack as tool  # noqa: E402

REPO = Path(__file__).resolve().parents[1]
INCOMING = REPO / "shaderpacks" / "incoming"
SILDUR = INCOMING / "Sildur's Vibrant Shaders v2.02 Extreme-VL.zip"
SILDUR_FIX = INCOMING / "Sildurs-Vibrant-v2.02-Extreme-VL-Softraced-1.21.11-Personal-Fix2.zip"
DERIVATIVES = sorted(REPO.glob("Derivative-26.5-Softraced-Standalone*.zip"))
EXTERNAL = Path("/workspace/compat-engine/packs")


def make_zip(path: Path, files: dict) -> Path:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for name, data in files.items():
            z.writestr(name, data)
    return path


def contents(path: Path) -> dict:
    with zipfile.ZipFile(path) as z:
        return {n: z.read(n) for n in z.namelist() if not n.endswith("/")}


def synthetic(family: str, newline: str = "\n", extra_props: str = "", prefix: str = "") -> dict:
    nl = newline
    header = {
        "bsl_family": "/* BSL Shaders v10 Series by Capt Tatsu */",
        "complementary_family": "/* Complementary Shaders by EminGT */",
        "chocapic_family": "/* Chocapic13 Shaders */",
        "derivative_family": "/* Derivative Shaders */",
        "unknown": "/* Some Pack */",
        "legacy_glsl120": "/* Old Pack */",
    }[family]
    files = {
        prefix + "shaders/shaders.properties": nl.join(["# props", "iris.features.optional = FADE_VARIABLE", extra_props, ""]),
        prefix + "shaders/world0/composite.fsh": nl.join([header, "#version 120", '#include "/program/composite.glsl"', ""]),
        prefix + "shaders/world-1/composite.fsh": nl.join([header, "#version 120", ""]),
        prefix + "shaders/world1/composite.fsh": nl.join([header, "#version 120", ""]),
    }
    if family == "bsl_family":
        files[prefix + "shaders/lib/settings.glsl"] = "#define X 1\n"
    if family == "complementary_family":
        files[prefix + "shaders/lib/pipelineSettings.glsl"] = "// pipeline\n"
    if family == "derivative_family":
        files[prefix + "shaders/lib/Head/Common.inc"] = "// common\n"
    if family == "unknown":
        files[prefix + "shaders/world0/composite.fsh"] = nl.join([header, "#version 330 compatibility", ""])
        files[prefix + "shaders/world0/shadowcomp.csh"] = "#version 430\n"
    return files


class EngineTestCase(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def pack(self, name, files):
        return make_zip(self.root / name, files)


class RegistryTests(EngineTestCase):
    def test_registry_covers_every_family(self):
        adapters = engine.load_adapters(REPO)
        self.assertEqual({a.family for a in adapters}, set(engine.FAMILIES))
        for a in adapters:
            self.assertTrue((REPO / a.properties_snippet).is_file(), a.properties_snippet)
            self.assertTrue(a.lighting_hook_globs, a.id)

    def test_adapter_manifests_do_not_break_builtin_patch_discovery(self):
        patches = tool.builtins(REPO)
        self.assertTrue(patches)
        self.assertFalse(any("families" in p.parts for p in patches))


class DetectionTests(EngineTestCase):
    def detect(self, family, **kw):
        src = self.pack(family + ".zip", synthetic(family, **kw))
        return engine.analyze_pack(src, REPO)

    def test_detects_bsl(self):
        self.assertEqual(self.detect("bsl_family")["family"], "bsl_family")

    def test_detects_complementary(self):
        self.assertEqual(self.detect("complementary_family")["family"], "complementary_family")

    def test_detects_chocapic(self):
        self.assertEqual(self.detect("chocapic_family")["family"], "chocapic_family")

    def test_detects_derivative(self):
        self.assertEqual(self.detect("derivative_family")["family"], "derivative_family")

    def test_detects_unknown_modern_pack(self):
        self.assertEqual(self.detect("unknown")["family"], "unknown")

    def test_detects_legacy_glsl120(self):
        report = self.detect("legacy_glsl120")
        self.assertEqual(report["family"], "legacy_glsl120")
        self.assertTrue(report["legacyGlsl120"])

    def test_nested_shader_root_and_pipeline_layout(self):
        src = self.pack("nested.zip", synthetic("bsl_family", prefix="BSL_v10/"))
        report = engine.analyze_pack(src, REPO)
        self.assertEqual(report["shaderRoot"], "BSL_v10/shaders")
        self.assertEqual(report["pipeline"]["dimensionLayout"], "world")
        self.assertIn("composite", report["pipeline"]["stages"]["world0"])

    def test_newline_style_detection(self):
        self.assertEqual(self.detect("bsl_family", newline="\r\n")["newlineStyle"], "CRLF")
        self.assertEqual(self.detect("bsl_family", newline="\n")["newlineStyle"], "LF")

    @unittest.skipUnless(SILDUR.is_file(), "Sildur pack not present")
    def test_real_sildur_is_detected(self):
        report = engine.analyze_pack(SILDUR, REPO)
        self.assertEqual(report["family"], "sildur_vibrant")
        self.assertEqual(report["newlineStyle"], "CRLF")
        self.assertFalse(report["propertiesEndWithNewline"])
        self.assertTrue(report["legacyGlsl120"])
        self.assertEqual(report["abiCollisions"], [])

    @unittest.skipUnless(SILDUR_FIX.is_file(), "Sildur Softraced fix not present")
    def test_real_sildur_softraced_fix_is_integrated(self):
        report = engine.analyze_pack(SILDUR_FIX, REPO)
        self.assertEqual(report["family"], "sildur_vibrant")
        self.assertTrue(report["softracedIntegrated"])

    @unittest.skipUnless(bool(DERIVATIVES), "Derivative packs not present")
    def test_real_derivative_packs_are_detected(self):
        for path in DERIVATIVES:
            report = engine.analyze_pack(path, REPO)
            self.assertEqual(report["family"], "derivative_family", path.name)
            self.assertTrue(report["softracedIntegrated"], path.name)

    @unittest.skipUnless((EXTERNAL / "BSL_v10.1.10.zip").is_file(), "external BSL pack not present")
    def test_real_bsl_is_detected(self):
        report = engine.analyze_pack(EXTERNAL / "BSL_v10.1.10.zip", REPO)
        self.assertEqual(report["family"], "bsl_family")
        self.assertEqual(report["abiCollisions"], [])

    @unittest.skipUnless((EXTERNAL / "ComplementaryReimagined_r5.10.1.zip").is_file(), "external Complementary pack not present")
    def test_real_complementary_collision_is_detected(self):
        report = engine.analyze_pack(EXTERNAL / "ComplementaryReimagined_r5.10.1.zip", REPO)
        self.assertEqual(report["family"], "complementary_family")
        self.assertIn(3, [c["slot"] for c in report["abiCollisions"]])


class CollisionTests(EngineTestCase):
    def test_foreign_buffer_slot_is_a_collision(self):
        src = self.pack("c.zip", synthetic("bsl_family", extra_props="bufferObject.3 = 5376"))
        report = engine.analyze_pack(src, REPO)
        self.assertEqual([(c["kind"], c["slot"]) for c in report["abiCollisions"]], [("bufferObject", 3)])
        with self.assertRaises(engine.PatchError):
            engine.adapt_pack(src, self.root / "out.zip", REPO)
        self.assertFalse((self.root / "out.zip").exists())

    def test_glsl_binding_without_properties_is_a_collision(self):
        files = synthetic("chocapic_family")
        files["shaders/lib/data.glsl"] = "layout(std430, binding = 5) buffer Data { uint v[]; };\n"
        report = engine.analyze_pack(self.pack("g.zip", files), REPO)
        self.assertIn(("glslBinding", 5), [(c["kind"], c["slot"]) for c in report["abiCollisions"]])

    def test_matching_softraced_sizes_are_not_collisions(self):
        src = self.pack("m.zip", synthetic("bsl_family", extra_props="bufferObject.2 = 393216\nbufferObject.0 = 64"))
        self.assertEqual(engine.analyze_pack(src, REPO)["abiCollisions"], [])

    def test_slots_outside_abi_are_ignored(self):
        src = self.pack("o.zip", synthetic("bsl_family", extra_props="bufferObject.0 = 50855936\nbufferObject.9 = 12"))
        self.assertEqual(engine.analyze_pack(src, REPO)["abiCollisions"], [])


class AdaptationTests(EngineTestCase):
    def adapt(self, name, files, **kw):
        src = self.pack(name, files)
        out = self.root / ("out-" + name)
        result = engine.adapt_pack(src, out, REPO, **kw)
        return src, out, result

    def test_bsl_adaptation_passes_abi_validation(self):
        _, out, result = self.adapt("bsl.zip", synthetic("bsl_family", newline="\r\n"))
        self.assertEqual(result["family"], "bsl_family")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        data = contents(out)
        props = data["shaders/shaders.properties"]
        self.assertNotIn(b"\n", props.replace(b"\r\n", b""))
        self.assertTrue(props.endswith(b"\r\n"))
        for slot in range(2, 9):
            self.assertIn(f"bufferObject.{slot} = ".encode(), props)
        self.assertIn(b"program.world0/deferred4_a.enabled", props)
        self.assertIn(engine.SOURCE_BEGIN.encode(), data["shaders/world0/composite.fsh"])
        self.assertIn(b"\r\n// BEGIN SOFTRACED SOURCE\r\n", data["shaders/world0/composite.fsh"])
        self.assertIn("shaders/softraced/sr_compat_hook.glsl", data)

    def test_chocapic_and_legacy_and_unknown_adapt(self):
        for family in ("chocapic_family", "legacy_glsl120", "unknown"):
            _, out, result = self.adapt(family + ".zip", synthetic(family))
            self.assertEqual(result["family"], family)
            self.assertTrue(result["validation"]["ok"], (family, result["validation"]))

    def test_adaptation_is_idempotent(self):
        for family in ("bsl_family", "chocapic_family", "legacy_glsl120"):
            _, out, _ = self.adapt(family + ".zip", synthetic(family, newline="\r\n"))
            again = self.root / (family + "-again.zip")
            engine.adapt_pack(out, again, REPO)
            self.assertEqual(contents(out), contents(again), family)

    def test_missing_eof_newline_is_added(self):
        files = synthetic("bsl_family", newline="\r\n")
        files["shaders/shaders.properties"] = b"# props\r\nblend.composite.colortex0 = off"
        _, out, result = self.adapt("eof.zip", files)
        props = contents(out)["shaders/shaders.properties"]
        self.assertTrue(props.endswith(b"\n"))
        self.assertNotIn(b"\n", props.replace(b"\r\n", b""))
        self.assertTrue(result["validation"]["ok"])

    def test_existing_optional_features_are_merged_not_duplicated(self):
        _, out, _ = self.adapt("feat.zip", synthetic("bsl_family"))
        props = contents(out)["shaders/shaders.properties"].decode()
        lines = [l for l in props.splitlines() if l.startswith("iris.features.optional")]
        self.assertEqual(len(lines), 1)
        for feature in ("FADE_VARIABLE",) + engine.REQUIRED_FEATURES:
            self.assertIn(feature, lines[0])

    def test_reserved_packed_identifier_is_renamed_outside_layouts(self):
        files = synthetic("bsl_family")
        files["shaders/lib/p.glsl"] = "int packed = 1;\nlayout(std430, packed) buffer B { int x; };\n"
        _, out, result = self.adapt("packed.zip", files)
        text = contents(out)["shaders/lib/p.glsl"].decode()
        self.assertIn("int srPacked = 1;", text)
        self.assertIn("layout(std430, packed)", text)

    def test_properties_only_skips_source_hooks(self):
        _, out, _ = self.adapt("po.zip", synthetic("bsl_family"), properties_only=True)
        data = contents(out)
        self.assertNotIn(engine.SOURCE_BEGIN.encode(), data["shaders/world0/composite.fsh"])
        self.assertNotIn("shaders/softraced/sr_compat_hook.glsl", data)

    def test_source_archive_is_never_modified_and_output_must_differ(self):
        src = self.pack("keep.zip", synthetic("bsl_family"))
        before = src.read_bytes()
        engine.adapt_pack(src, self.root / "k-out.zip", REPO)
        self.assertEqual(before, src.read_bytes())
        with self.assertRaises(engine.PatchError):
            engine.adapt_pack(src, src, REPO)

    def test_hook_is_inserted_after_version_directive(self):
        text = "/* c */\r\n#version 120\r\nvoid main() {}\r\n"
        updated, changed = engine.inject_lighting_hook(text)
        self.assertTrue(changed)
        lines = updated.split("\r\n")
        self.assertEqual(lines[1], "#version 120")
        self.assertEqual(lines[2], engine.SOURCE_BEGIN)
        self.assertEqual(engine.inject_lighting_hook(updated), (updated, False))

    @unittest.skipUnless(SILDUR.is_file(), "Sildur pack not present")
    def test_real_sildur_adaptation_validates_and_is_idempotent(self):
        out = self.root / "sildur.zip"
        result = engine.adapt_pack(SILDUR, out, REPO)
        self.assertEqual(result["family"], "sildur_vibrant")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        props = contents(out)["shaders/shaders.properties"]
        self.assertNotIn(b"\n", props.replace(b"\r\n", b""))
        again = self.root / "sildur2.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(contents(out), contents(again))

    @unittest.skipUnless(bool(DERIVATIVES), "Derivative packs not present")
    def test_integrated_derivative_is_left_unchanged(self):
        for path in DERIVATIVES:
            out = self.root / ("d-" + path.name)
            result = engine.adapt_pack(path, out, REPO)
            before, after = contents(path), contents(out)
            self.assertEqual(set(before), set(after), path.name)
            for name in before:
                if name.endswith(("gbuffers_line.vsh", "gbuffers_line.fsh")):
                    expected = before[name].replace(b"#version 450 compatibility", b"#version 450 core", 1)
                    self.assertEqual(after[name], expected, name)
                else:
                    self.assertEqual(before[name], after[name], name)
            self.assertTrue(any("already-integrated" in str(a) for a in result["actions"]))

    @unittest.skipUnless((EXTERNAL / "BSL_v10.1.10.zip").is_file(), "external BSL pack not present")
    def test_real_bsl_adaptation_validates_and_is_idempotent(self):
        out = self.root / "bsl.zip"
        result = engine.adapt_pack(EXTERNAL / "BSL_v10.1.10.zip", out, REPO)
        self.assertTrue(result["validation"]["ok"], result["validation"])
        again = self.root / "bsl2.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(contents(out), contents(again))


class ValidationTests(EngineTestCase):
    def test_unadapted_pack_fails_validation(self):
        src = self.pack("raw.zip", synthetic("bsl_family"))
        report = engine.validate_pack(src, REPO)
        self.assertFalse(report["ok"])
        self.assertFalse(report["checks"]["sevenSsboSlots"])

    def test_wrong_ssbo_size_fails_validation(self):
        out = self.root / "bsl.zip"
        engine.adapt_pack(self.pack("bsl-src.zip", synthetic("bsl_family")), out, REPO)
        data = contents(out)
        data["shaders/shaders.properties"] = data["shaders/shaders.properties"].replace(
            b"bufferObject.7 = 24624", b"bufferObject.7 = 1")
        bad = make_zip(self.root / "bad.zip", data)
        report = engine.validate_pack(bad, REPO)
        self.assertFalse(report["ok"])
        self.assertFalse(report["checks"]["ssboSizesMatchAbi"])

    def test_missing_hook_target_fails_validation(self):
        out = self.root / "bsl.zip"
        engine.adapt_pack(self.pack("bsl-src.zip", synthetic("bsl_family")), out, REPO)
        data = contents(out)
        del data["shaders/softraced/sr_compat_hook.glsl"]
        report = engine.validate_pack(make_zip(self.root / "nohook.zip", data), REPO)
        self.assertFalse(report["ok"])
        self.assertFalse(report["checks"]["hookIncludeResolves"])

    def test_cli_exit_codes(self):
        src = self.pack("cli.zip", synthetic("bsl_family"))
        out = self.root / "cli-out.zip"
        self.assertEqual(engine.main(["analyze", str(src)]), 0)
        self.assertEqual(engine.main(["adapt", str(src), "--output", str(out)]), 0)
        self.assertEqual(engine.main(["validate", str(out), "--idempotency-check"]), 0)
        self.assertEqual(engine.main(["validate", str(src)]), 1)
        comp = self.pack("coll.zip", synthetic("bsl_family", extra_props="bufferObject.3 = 5376"))
        self.assertEqual(engine.main(["adapt", str(comp), "--output", str(self.root / "c.zip")]), 2)


class RemappingAndCompositeTests(EngineTestCase):
    def test_plan_ssbo_remapping_selects_first_free_slot(self):
        slots = {"buffers": {0: [50855936], 3: [5376]}, "images": {}, "features": {"optional": set(), "required": set()}}
        bindings = {0: ["lib/blockData.glsl"], 3: ["lib/playerVertices.glsl"]}
        plan = engine.plan_ssbo_remapping(slots, bindings, own_softraced=False)
        self.assertTrue(plan["abiBoundInJava"])
        self.assertEqual(plan["strategy"], "relocate-pack-ssbo")
        self.assertEqual([(m["fromSlot"], m["toSlot"], m["oculusCompatible"]) for m in plan["mappings"]], [(3, 9, False)])

        low_plan = engine.plan_ssbo_remapping(slots, bindings, own_softraced=False, prefer_low_slots=True)
        self.assertEqual([(m["fromSlot"], m["toSlot"], m["oculusCompatible"]) for m in low_plan["mappings"]], [(3, 1, True)])

    def test_remap_glsl_skips_comments_and_strings(self):
        src = (
            "// layout(std430, binding = 3) buffer Ignored {};\n"
            "/* layout(std430, binding = 3) */\n"
            "const char* s = \"layout(std430, binding = 3)\";\n"
            "layout(std430, binding = 3) buffer Real { vec4 v; };\n"
            "layout(std430, binding = 0) buffer Keep { vec4 k; };\n"
        )
        out, count = engine.remap_glsl_ssbo_bindings(src, {3: 9})
        self.assertEqual(count, 1)
        self.assertIn("layout(std430, binding = 9) buffer Real", out)
        self.assertIn("layout(std430, binding = 0) buffer Keep", out)
        self.assertIn("// layout(std430, binding = 3) buffer Ignored", out)

    def test_adapt_with_remap_ssbo_relocates_complementary_style_collision(self):
        files = synthetic("complementary_family", newline="\r\n", extra_props="bufferObject.0 = 50855936\r\nbufferObject.3 = 5376")
        files["shaders/lib/voxelization/SSBOs/playerVerticesBuffer.glsl"] = (
            "#extension GL_ARB_shader_storage_buffer_object : enable\n"
            "layout(std430, binding = 3) buffer playerVerticesBuffer { vec3 v[4]; };\n"
        )
        src = self.pack("comp-syn.zip", files)
        out = self.root / "comp-syn-out.zip"
        with self.assertRaises(engine.PatchError):
            engine.adapt_pack(src, out, REPO)
        result = engine.adapt_pack(src, out, REPO, remap_ssbo=True)
        self.assertTrue(result["validation"]["ok"], result["validation"])
        data = contents(out)
        props = data["shaders/shaders.properties"].decode()
        self.assertIn("bufferObject.9 = 5376", props)
        self.assertIn("bufferObject.3 = 135168", props)
        glsl = data["shaders/lib/voxelization/SSBOs/playerVerticesBuffer.glsl"].decode()
        self.assertIn("binding = 9", glsl)
        self.assertNotIn("binding = 3", glsl)
        again = self.root / "comp-syn-again.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(data, contents(again))

    @unittest.skipUnless((EXTERNAL / "ComplementaryReimagined_r5.10.1.zip").is_file(), "external Complementary pack not present")
    def test_real_complementary_remap_ssbo_validates_and_is_idempotent(self):
        out = self.root / "comp-real.zip"
        result = engine.adapt_pack(EXTERNAL / "ComplementaryReimagined_r5.10.1.zip", out, REPO, remap_ssbo=True)
        self.assertEqual(result["family"], "complementary_family")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        data = contents(out)
        self.assertIn(b"bufferObject.9 = 5376", data["shaders/shaders.properties"])
        self.assertIn(b"binding = 9", data["shaders/lib/voxelization/SSBOs/playerVerticesBuffer.glsl"])
        again = self.root / "comp-real2.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(data, contents(again))

    def test_hook_stays_after_leading_extension_directives(self):
        src = "#version 120\r\n\r\n#extension GL_ARB_shader_texture_lod : enable\r\n#define FSH\r\n"
        updated, changed = engine.inject_lighting_hook(src, define_composite=True)
        self.assertTrue(changed)
        self.assertLess(updated.index("#extension"), updated.index(engine.SOURCE_BEGIN))
        self.assertIn("#define SR_COMPAT_COMPOSITE", updated)

    def test_bsl_composite_call_injection_and_idempotency(self):
        files = synthetic("bsl_family", newline="\r\n")
        files["shaders/program/composite.glsl"] = (
            "#ifdef FSH\r\nvoid main() {\r\n    vec4 color = vec4(1.0);\r\n    /*DRAWBUFFERS:01*/\r\n    gl_FragData[0] = color;\r\n}\r\n#endif\r\n"
        )
        src = self.pack("bsl-cc.zip", files)
        out = self.root / "bsl-cc-out.zip"
        result = engine.adapt_pack(src, out, REPO)
        self.assertTrue(result["validation"]["ok"], result["validation"])
        data = contents(out)
        comp = data["shaders/program/composite.glsl"].decode()
        self.assertIn(engine.COMPOSITE_BEGIN, comp)
        self.assertIn("srCompatApplyLighting(color.rgb, texCoord, frameCounter, z0);", comp)
        self.assertIn(b"srCompatApplyLighting", data["shaders/softraced/sr_compat_hook.glsl"])
        again = self.root / "bsl-cc-again.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(data, contents(again))

    def test_ambiguous_composite_anchor_fails_closed(self):
        with self.assertRaises(engine.PatchError):
            engine.inject_composite_call("/*DRAWBUFFERS:01*/\n/*DRAWBUFFERS:01*/\n", "/*DRAWBUFFERS:01*/", "x();")

class LineProgramProfileTests(EngineTestCase):
    def test_line_stage_compatibility_profile_is_rewritten_to_core(self):
        files = synthetic("unknown")
        files["shaders/world0/gbuffers_line.vsh"] = "#version 330 compatibility\nvoid main() {}\n"
        files["shaders/world0/gbuffers_line.fsh"] = "#version 330 compatibility\nvoid main() {}\n"
        files["shaders/world0/gbuffers_terrain.vsh"] = "#version 330 compatibility\nvoid main() {}\n"
        src = self.pack("lines.zip", files)
        out = self.root / "lines-adapted.zip"
        result = engine.adapt_pack(src, out, REPO)
        adapted = contents(out)
        self.assertEqual(adapted["shaders/world0/gbuffers_line.vsh"].decode().splitlines()[0], "#version 330 core")
        self.assertEqual(adapted["shaders/world0/gbuffers_line.fsh"].decode().splitlines()[0], "#version 330 core")
        self.assertEqual(adapted["shaders/world0/gbuffers_terrain.vsh"].decode().splitlines()[0], "#version 330 compatibility")
        self.assertTrue(any(isinstance(a, dict) and "lineProgramCoreProfile" in a for a in result["actions"]))
        again = self.root / "lines-again.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(contents(out), contents(again))

    def test_integrated_pack_rewrites_only_line_stage_profile(self):
        files = synthetic("derivative_family")
        files["shaders/softraced_integration.json"] = "{}\n"
        files["shaders/world0/gbuffers_line.vsh"] = "#version 450 compatibility\nvoid main() {}\n"
        files["shaders/world0/composite.vsh"] = "#version 450 compatibility\nvoid main() {}\n"
        src = self.pack("integrated-lines.zip", files)
        report = engine.analyze_pack(src, REPO)
        self.assertTrue(report["softracedIntegrated"])
        out = self.root / "integrated-lines-adapted.zip"
        result = engine.adapt_pack(src, out, REPO)
        adapted = contents(out)
        self.assertEqual(adapted["shaders/world0/gbuffers_line.vsh"].decode().splitlines()[0], "#version 450 core")
        self.assertEqual(adapted["shaders/world0/composite.vsh"].decode().splitlines()[0], "#version 450 compatibility")
        self.assertTrue(any("line-stage compatibility profile rewritten to core" in str(a) for a in result["actions"]))

if __name__ == "__main__":
    unittest.main()
