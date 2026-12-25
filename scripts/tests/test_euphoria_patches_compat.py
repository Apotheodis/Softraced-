#!/usr/bin/env python3
"""Tests for first-class Euphoria Patches (EuphoriaPatcher) compatibility support."""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import softraced_compat_engine as engine  # noqa: E402

REPO = SCRIPTS.parent
BASE_UNBOUND = Path("/tmp/softraced-wave4-packs/ComplementaryUnbound_r5.10.1.zip")
BASE_REIMAGINED = Path("/workspace/compat-engine/packs/ComplementaryReimagined_r5.10.1.zip")
GENERATED = Path("/workspace/euphoria-work/generated")
GEN_UNBOUND = GENERATED / "ComplementaryUnbound_r5.10.1 + EuphoriaPatches_1.11.8.zip"
GEN_REIMAGINED = GENERATED / "ComplementaryReimagined_r5.10.1 + EuphoriaPatches_1.11.8.zip"
GEN_FOLDER = Path("/workspace/euphoria-work/rt/gen/run/shaderpacks/ComplementaryUnbound_r5.10.1 + EuphoriaPatches_1.11.8")

EUPHORIA_ADAPTER = "org.softraced.adapter.euphoria-patches"
COMPLEMENTARY_ADAPTER = "org.softraced.adapter.complementary-family"


def make_zip(path: Path, files: dict) -> Path:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for name, data in files.items():
            z.writestr(name, data)
    return path


def contents(path: Path) -> dict:
    with zipfile.ZipFile(path) as z:
        return {n: z.read(n) for n in z.namelist() if not n.endswith("/")}


def complementary_like(euphoria: bool, collision: bool = True, root_license: bool = False) -> dict:
    props = ["# Complementary", "iris.features.optional = CUSTOM_IMAGES SSBO", "bufferObject.0 = 50855936"]
    if collision:
        props.append("bufferObject.3 = 5376")
    if euphoria:
        props += ["# Exclusive Euphoria Profiles thanks to the EP mod!", "    screen.EUPHORIA_SETTINGS=<empty> [EP_VERSION]"]
    files = {
        "shaders/shaders.properties": "\n".join(props) + "\n",
        "shaders/lib/pipelineSettings.glsl": "/* Complementary Shaders by EminGT */\n",
        "shaders/lib/shaderSettings/settingsFileDefines.glsl": (
            "//#define AAA_THIS_IS_A_EUPHORIA_PATCHES_SETTINGS_FILE\n"
            "//#define AAB_FOR_EUPHORIA_PATCHES_VERSION_1_8_0\n"),
        "shaders/lib/voxelization/SSBOs/playerVerticesBuffer.glsl":
            "layout(std430, binding = 3) buffer playerVerticesBuffer { vec3 v[4]; };\n"
            if collision else "// no player buffer\n",
        "shaders/world0/composite.fsh": "/* Complementary Shaders by EminGT */\n#version 130\nvoid main() {}\n",
        "shaders/world-1/composite.fsh": "#version 130\nvoid main() {}\n",
        "shaders/world1/composite.fsh": "#version 130\nvoid main() {}\n",
        "shaders/lib/common.glsl": "    #define COLORED_LIGHTING 0 //[128 192 256]\n    #define PHOTONICS_LIGHTING_MODE 1 //[0 1 2]\n",
    }
    if euphoria:
        files["shaders/lib/textRendering/new_Euphoria_Version.glsl"] = "// Euphoria\n"
        files["shaders/photonics/photonics.glsl"] = "// Photonics hooks\n"
        files["shaders/ph_lights.json"] = "{}\n"
        files["shaders/pack.json"] = json.dumps({"name": "Complementary + Euphoria Patches 1.11.8"})
    if root_license:
        files["EuphoriaPatchesLicense.txt"] = "license\n"
    return files


class EuphoriaTestCase(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()


class AdapterManifestTests(EuphoriaTestCase):
    def test_manifest_declares_remap_policy_and_signatures(self):
        data = json.loads((SCRIPTS / "compat_adapters" / "euphoria_patches.json").read_text())
        self.assertEqual(data["kind"], "pipeline-adapter")
        self.assertEqual(data["profile"], "euphoria_patches")
        self.assertEqual(data["collision_policy"], "remap")
        self.assertEqual(data["collisionPolicy"], "remap")
        self.assertEqual(data["family"], "complementary_family")
        self.assertIsNone(data["gbufferAdapter"])
        self.assertIn("screen.EUPHORIA_SETTINGS", data["detect"]["anyText"])
        self.assertEqual(data["coexistence"]["softracedLightingComposite"], "inert")

    def test_profile_adapter_loaded_separately_from_family_registry(self):
        profiles = engine.load_profile_adapters(REPO)
        self.assertIn(EUPHORIA_ADAPTER, [a.id for a in profiles])
        self.assertNotIn(EUPHORIA_ADAPTER, [a.id for a in engine.load_adapters(REPO)])
        self.assertEqual(next(a for a in profiles if a.id == EUPHORIA_ADAPTER).collision_policy, "remap")


class DetectionTests(EuphoriaTestCase):
    def test_synthetic_euphoria_pack_is_detected_as_profile(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        report = engine.analyze_pack(src, REPO)
        self.assertEqual(report["adapter"], EUPHORIA_ADAPTER)
        self.assertEqual(report["profile"], "euphoria_patches")
        self.assertEqual(report["family"], "complementary_family")
        self.assertTrue(report["euphoriaPatches"]["patched"])
        self.assertEqual(report["euphoriaPatches"]["workflow"], "generated-euphoria-pack")

    def test_base_complementary_with_commented_placeholders_is_not_euphoria(self):
        src = make_zip(self.root / "base.zip", complementary_like(euphoria=False))
        report = engine.analyze_pack(src, REPO)
        self.assertEqual(report["adapter"], COMPLEMENTARY_ADAPTER)
        self.assertIsNone(report["profile"])
        self.assertFalse(report["euphoriaPatches"]["patched"])
        self.assertTrue(report["euphoriaPatches"]["baseComplementary"])
        self.assertEqual(report["euphoriaPatches"]["workflow"], "unpatched-base-complementary")

    def test_archive_name_and_root_license_are_markers(self):
        files = complementary_like(euphoria=False)
        named = make_zip(self.root / "ComplementaryUnbound_r5.10.1 + EuphoriaPatches_1.11.8.zip", files)
        self.assertEqual(engine.analyze_pack(named, REPO)["profile"], "euphoria_patches")
        licensed = make_zip(self.root / "other.zip", complementary_like(euphoria=False, root_license=True))
        self.assertEqual(engine.analyze_pack(licensed, REPO)["profile"], "euphoria_patches")

    def test_non_complementary_pack_named_euphoria_is_not_profile(self):
        files = {
            "shaders/shaders.properties": "iris.features.optional = SSBO\n",
            "shaders/world0/composite.fsh": "/* Some Pack */\n#version 330 compatibility\n",
            "shaders/world0/shadowcomp.csh": "#version 430\n",
        }
        src = make_zip(self.root / "EuphoriaPatches-lookalike.zip", files)
        self.assertIsNone(engine.analyze_pack(src, REPO)["profile"])

    @unittest.skipUnless(BASE_UNBOUND.is_file(), "base Complementary Unbound not cached")
    def test_real_base_unbound_stays_complementary(self):
        report = engine.analyze_pack(BASE_UNBOUND, REPO)
        self.assertEqual(report["adapter"], COMPLEMENTARY_ADAPTER)
        self.assertIsNone(report["profile"])
        self.assertTrue(report["euphoriaPatches"]["baseComplementary"])

    @unittest.skipUnless(BASE_REIMAGINED.is_file(), "base Complementary Reimagined not cached")
    def test_real_base_reimagined_stays_complementary(self):
        report = engine.analyze_pack(BASE_REIMAGINED, REPO)
        self.assertEqual(report["adapter"], COMPLEMENTARY_ADAPTER)
        self.assertIsNone(report["profile"])

    @unittest.skipUnless(GEN_UNBOUND.is_file(), "generated Euphoria Unbound pack not present")
    def test_real_generated_unbound_detected_and_inspected(self):
        report = engine.analyze_pack(GEN_UNBOUND, REPO)
        self.assertEqual(report["profile"], "euphoria_patches")
        self.assertIn(3, [c["slot"] for c in report["abiCollisions"]])
        self.assertEqual([(m["fromSlot"], m["toSlot"]) for m in report["ssboRemapPlan"]["mappings"]], [(3, 9)])
        self.assertEqual(report["pipeline"]["deferred4SlotsOccupied"], [])
        co = report["euphoriaPatches"]["coexistence"]
        self.assertEqual(co["softracedLightingComposite"], "inert")
        self.assertTrue(co["photonics"]["hooksPresent"])

    @unittest.skipUnless(GEN_FOLDER.is_dir(), "generated Euphoria folder not present")
    def test_generated_folder_is_accepted_directly(self):
        report = engine.analyze_pack(GEN_FOLDER, REPO)
        self.assertEqual(report["sourceKind"], "directory")
        self.assertEqual(report["profile"], "euphoria_patches")
        if GEN_UNBOUND.is_file():
            zipped = engine.analyze_pack(GEN_UNBOUND, REPO)
            self.assertEqual(report["resources"], zipped["resources"])
            self.assertEqual(report["abiCollisions"], zipped["abiCollisions"])


class AdaptationTests(EuphoriaTestCase):
    def test_euphoria_adapter_remaps_ssbo_without_flag(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        out = self.root / "out.zip"
        result = engine.adapt_pack(src, out, REPO)
        self.assertEqual(result["profile"], "euphoria_patches")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        remap = next(a["ssboRemapping"] for a in result["actions"] if isinstance(a, dict) and "ssboRemapping" in a)
        self.assertEqual((remap[0]["fromSlot"], remap[0]["toSlot"]), (3, 9))
        data = contents(out)
        props = data["shaders/shaders.properties"].decode()
        self.assertIn("bufferObject.9 = 5376", props)
        self.assertIn("bufferObject.3 = 135168", props)
        self.assertIn("binding = 9", data["shaders/lib/voxelization/SSBOs/playerVerticesBuffer.glsl"].decode())
        ledger = json.loads(data["shaders/softraced-compat.json"])
        self.assertEqual(ledger["profile"], "euphoria_patches")
        self.assertTrue(any("inert" in w for w in result["warnings"]))

    def test_prefer_low_slots_targets_oculus_range(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        out = self.root / "low.zip"
        result = engine.adapt_pack(src, out, REPO, prefer_low_slots=True)
        remap = next(a["ssboRemapping"] for a in result["actions"] if isinstance(a, dict) and "ssboRemapping" in a)
        self.assertEqual(remap[0]["toSlot"], 1)
        self.assertTrue(remap[0]["oculusCompatible"])
        self.assertTrue(result["validation"]["ok"], result["validation"])

    def test_adaptation_is_idempotent(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        out = self.root / "out.zip"
        engine.adapt_pack(src, out, REPO)
        again = self.root / "again.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(contents(out), contents(again))
        self.assertEqual(engine.analyze_pack(out, REPO)["profile"], "euphoria_patches")

    def test_lighting_hook_stays_inert(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        out = self.root / "out.zip"
        engine.adapt_pack(src, out, REPO)
        data = contents(out)
        hook = data["shaders/world0/composite.fsh"].decode()
        self.assertIn(engine.SOURCE_BEGIN, hook)
        self.assertNotIn("#define SR_COMPAT_COMPOSITE", hook)
        hook_glsl = data["shaders/softraced/sr_compat_hook.glsl"].decode()
        code = [ln for ln in hook_glsl.splitlines() if ln.strip() and not ln.strip().startswith("//")]
        self.assertEqual(code, [], "inert hook must contain comments only")

    def test_euphoria_safe_refuses_base_and_preserves_hash(self):
        src = make_zip(self.root / "ComplementaryUnbound_r5.10.1.zip", complementary_like(euphoria=False))
        before = engine.tool.sha256(src)
        out = self.root / "base-out.zip"
        with self.assertRaises(engine.PatchError) as ctx:
            engine.adapt_pack(src, out, REPO, euphoria_safe=True)
        self.assertIn("--euphoria-safe", str(ctx.exception))
        self.assertFalse(out.exists())
        self.assertEqual(engine.tool.sha256(src), before)

    def test_euphoria_safe_allows_generated_pack(self):
        src = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        out = self.root / "out.zip"
        result = engine.adapt_pack(src, out, REPO, euphoria_safe=True)
        self.assertTrue(result["validation"]["ok"], result["validation"])

    def test_base_without_flag_keeps_existing_fail_closed_behavior(self):
        src = make_zip(self.root / "base.zip", complementary_like(euphoria=False))
        with self.assertRaises(engine.PatchError) as ctx:
            engine.adapt_pack(src, self.root / "o.zip", REPO)
        self.assertIn("--remap-ssbo", str(ctx.exception))
        result = engine.adapt_pack(src, self.root / "o2.zip", REPO, remap_ssbo=True)
        self.assertEqual(result["adapter"], COMPLEMENTARY_ADAPTER)
        self.assertTrue(any("base Complementary" in w for w in result["warnings"]))

    def test_cli_euphoria_safe_exit_code(self):
        src = make_zip(self.root / "base.zip", complementary_like(euphoria=False))
        rc = engine.main(["adapt", str(src), "--output", str(self.root / "o.zip"), "--euphoria-safe"])
        self.assertEqual(rc, 2)
        patched = make_zip(self.root / "patched.zip", complementary_like(euphoria=True))
        rc = engine.main(["adapt", str(patched), "--output", str(self.root / "p.zip"), "--euphoria-safe"])
        self.assertEqual(rc, 0)

    def test_folder_input_adapt_and_output_inside_folder_rejected(self):
        folder = self.root / "ComplementaryUnbound_r5.10.1 + EuphoriaPatches_1.11.8"
        for name, data in complementary_like(euphoria=True).items():
            target = folder / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(data)
        out = self.root / "folder-out.zip"
        result = engine.adapt_pack(folder, out, REPO)
        self.assertEqual(result["profile"], "euphoria_patches")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        self.assertFalse((folder / "shaders" / "softraced-compat.json").exists())
        with self.assertRaises(engine.PatchError):
            engine.adapt_pack(folder, folder / "inside.zip", REPO)

    @unittest.skipUnless(GEN_UNBOUND.is_file(), "generated Euphoria Unbound pack not present")
    def test_real_generated_unbound_adapts_validates_idempotent(self):
        out = self.root / "real.zip"
        result = engine.adapt_pack(GEN_UNBOUND, out, REPO, euphoria_safe=True)
        self.assertEqual(result["profile"], "euphoria_patches")
        self.assertTrue(result["validation"]["ok"], result["validation"])
        data = contents(out)
        self.assertIn(b"bufferObject.9 = 5376", data["shaders/shaders.properties"])
        again = self.root / "real2.zip"
        engine.adapt_pack(out, again, REPO)
        self.assertEqual(data, contents(again))

    @unittest.skipUnless(GEN_REIMAGINED.is_file(), "generated Euphoria Reimagined pack not present")
    def test_real_generated_reimagined_adapts(self):
        out = self.root / "reim.zip"
        result = engine.adapt_pack(GEN_REIMAGINED, out, REPO)
        self.assertEqual(result["profile"], "euphoria_patches")
        self.assertTrue(result["validation"]["ok"], result["validation"])


if __name__ == "__main__":
    unittest.main()
