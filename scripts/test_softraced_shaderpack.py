from __future__ import annotations
import re
import json
import tempfile
import unittest
import zipfile
from collections import OrderedDict
from pathlib import Path
import softraced_shaderpack as tool


class ShaderpackToolTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.source, self.output = self.root / "source.zip", self.root / "patched.zip"
        with zipfile.ZipFile(self.source, "w", compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr("Sample/shaders/shaders.properties", "# properties\n")
            z.writestr("Sample/shaders/world0/deferred4_b.csh", "#version 430 core\nint packed = 0;\n")
            z.writestr("Sample/shaders/lib/common.glsl", "vec4 helper(vec4 v) { return v; }\n")
            z.writestr("Sample/pack.mcmeta", "{}\n")
        self.patch = {
            "schemaVersion": 1, "id": "org.test.rename-packed", "version": "1.0.0",
            "match": {"requiredFiles": ["shaders.properties"], "textMode": "any",
                      "text": [{"glob": "**/*.csh", "identifier": "packed"}]},
            "operations": [{"type": "rename_glsl_identifier", "globs": ["**/*.csh"],
                           "from": "packed", "to": "srPacked", "minimumMatches": 1}]}

    def tearDown(self):
        self.temp.cleanup()

    def patch_file(self, patch=None):
        path = self.root / "patch.json"
        path.write_text(json.dumps(patch or self.patch), encoding="utf-8")
        return path

    def test_source_is_preserved_and_output_is_separate(self):
        original = self.source.read_bytes()
        result = tool.patch_archive(self.source, self.output, [self.patch_file()], self.root)
        self.assertEqual(original, self.source.read_bytes())
        self.assertEqual(result["applied"][0]["id"], self.patch["id"])
        with zipfile.ZipFile(self.output) as z:
            self.assertIn("srPacked", z.read("Sample/shaders/world0/deferred4_b.csh").decode())
            state = json.loads(z.read("Sample/shaders/softraced-patches.json"))
            self.assertEqual(state["patches"][0]["id"], self.patch["id"])


    def test_glsl_rename_preserves_layout_qualifiers_and_comments(self):
        source = (
            "int packed = 0; // packed stays in this comment\n"
            "layout(std430, packed) buffer A { int value; };\n"
            "layout ( packed ) uniform B { int value; };\n"
            "/* packed remains documented here */\n"
        )
        updated, count = tool.rename_glsl_identifier(source, "packed", "srPacked")
        self.assertEqual(count, 1)
        self.assertIn("int srPacked = 0; // packed stays in this comment", updated)
        self.assertIn("layout(std430, packed)", updated)
        self.assertIn("layout ( packed )", updated)
        self.assertIn("/* packed remains documented here */", updated)

    def test_glsl_rename_preserves_nested_layout_context(self):
        source = "layout(std430, packed) buffer A { int packed; };\n"
        updated, count = tool.rename_glsl_identifier(source, "packed", "srPacked")
        self.assertEqual(count, 1)
        self.assertIn("layout(std430, packed)", updated)
        self.assertIn("int srPacked;", updated)

    def test_patch_is_idempotent_even_after_match_signature_disappears(self):
        path = self.patch_file()
        tool.patch_archive(self.source, self.output, [path], self.root)
        second = self.root / "second.zip"
        result = tool.patch_archive(self.output, second, [path], self.root)
        self.assertEqual(result["applied"], [])
        self.assertEqual(result["alreadyApplied"][0]["id"], self.patch["id"])

    def test_auto_applies_matching_builtin_repairs(self):
        folder = self.root / "shaderpacks/patches/generic"; folder.mkdir(parents=True)
        patch = dict(self.patch); patch["id"] = "org.test.auto-packed"; patch["automatic"] = True
        (folder / "repair.json").write_text(json.dumps(patch), encoding="utf-8")
        result = tool.patch_archive(self.source, self.output, tool.builtins(self.root), self.root, automatic=True)
        self.assertEqual([x["id"] for x in result["applied"]], [patch["id"]])

    def test_auto_skips_nonmatching_profiles(self):
        folder = self.root / "shaderpacks/patches/generic"; folder.mkdir(parents=True)
        good = dict(self.patch); good["automatic"] = True
        bad = {"schemaVersion": 1, "id": "org.test.unmatched", "version": "1",
               "automatic": True, "match": {"text": [{"glob": "**/*.csh", "contains": "NEVER"}]},
               "operations": [{"type": "add_file", "path": "unused.glsl", "content": "// unused"}]}
        (folder / "a.json").write_text(json.dumps(good), encoding="utf-8")
        (folder / "b.json").write_text(json.dumps(bad), encoding="utf-8")
        result = tool.patch_archive(self.source, self.output, tool.builtins(self.root), self.root, automatic=True)
        self.assertEqual(result["notMatched"], [bad["id"]])

    def test_custom_patch_can_insert_and_add_file(self):
        patch = {"schemaVersion": 1, "id": "org.test.inject", "version": "1",
                 "match": {"requiredFiles": ["shaders.properties"]},
                 "operations": [
                     {"type": "insert_after", "globs": ["shaders.properties"],
                      "anchor": "# properties\n", "text": "# adapter marker\n"},
                     {"type": "add_file", "path": "softraced/adapter.glsl", "content": "#define SR_TEST 1\n"}]}
        files = OrderedDict([("Sample/shaders/shaders.properties", b"# properties\n")])
        changed, already = tool.apply_patch(files, "Sample/shaders", patch, self.root)
        self.assertFalse(already); self.assertEqual(changed, 2)

    def test_missing_anchor_fails_closed(self):
        patch = {"schemaVersion": 1, "id": "org.test.anchor", "version": "1",
                 "operations": [{"type": "insert_after", "globs": ["shaders.properties"],
                                 "anchor": "missing", "text": "insert"}]}
        files = OrderedDict([("Sample/shaders/shaders.properties", b"unrelated\n")])
        with self.assertRaises(tool.PatchError):
            tool.apply_patch(files, "Sample/shaders", patch, self.root)


    def test_replace_file_requires_exact_source_hash(self):
        replacement = self.root / "replacement.glsl"
        replacement.write_text("#version 430 core\\nvoid main() {}\\n", encoding="utf-8")
        expected = __import__("hashlib").sha256(b"old source\\n").hexdigest()
        patch = {"schemaVersion": 1, "id": "org.test.guarded-replace", "version": "1",
                 "operations": [{"type": "replace_file", "path": "world0/deferred4_b.csh",
                                 "source": str(replacement.relative_to(self.root)),
                                 "expectedSha256": expected}]}
        files = OrderedDict([("Sample/shaders/world0/deferred4_b.csh", b"old source\\n")])
        changed, already = tool.apply_patch(files, "Sample/shaders", patch, self.root)
        self.assertFalse(already)
        self.assertEqual(changed, 1)
        self.assertEqual(files["Sample/shaders/world0/deferred4_b.csh"], replacement.read_bytes())

    def test_replace_file_refuses_unknown_source_revision(self):
        replacement = self.root / "replacement.glsl"
        replacement.write_text("new source\\n", encoding="utf-8")
        patch = {"schemaVersion": 1, "id": "org.test.guarded-replace-fail", "version": "1",
                 "operations": [{"type": "replace_file", "path": "world0/deferred4_b.csh",
                                 "source": "replacement.glsl", "expectedSha256": "0" * 64}]}
        files = OrderedDict([("Sample/shaders/world0/deferred4_b.csh", b"changed upstream source\\n")])
        with self.assertRaises(tool.PatchError):
            tool.apply_patch(files, "Sample/shaders", patch, self.root)

    def test_replace_file_refuses_missing_target(self):
        replacement = self.root / "replacement.glsl"
        replacement.write_text("new source\\n", encoding="utf-8")
        import hashlib
        patch = {"schemaVersion": 1, "id": "org.test.guarded-replace-missing", "version": "1",
                 "operations": [{"type": "replace_file", "path": "world0/missing.csh",
                                 "source": "replacement.glsl",
                                 "expectedSha256": hashlib.sha256(b"old").hexdigest()}]}
        files = OrderedDict()
        with self.assertRaises(tool.PatchError):
            tool.apply_patch(files, "Sample/shaders", patch, self.root)

    def test_inspection_is_diagnostic_not_certification(self):
        report = tool.inspect_pack(self.source)
        self.assertEqual(report["shaderRoot"], "Sample/shaders")
        self.assertEqual(report["computeShaderCount"], 1)
        self.assertEqual(report["computeShaderFiles"], ["world0/deferred4_b.csh"])
        self.assertEqual(report["deferredComputeWrapperFiles"], ["world0/deferred4_b.csh"])
        self.assertEqual(report["compatibilitySignals"]["reserved_packed_identifier"], 1)
        self.assertIn("does not prove", report["warning"])

    def test_source_and_output_must_differ(self):
        with self.assertRaises(tool.PatchError):
            tool.patch_archive(self.source, self.source, [], self.root)

    def test_traversal_archive_path_is_rejected(self):
        bad = self.root / "bad.zip"
        with zipfile.ZipFile(bad, "w") as z: z.writestr("../outside", "x")
        with self.assertRaises(tool.PatchError): tool.inspect_pack(bad)

    def test_duplicate_archive_entries_are_rejected(self):
        bad = self.root / "duplicate.zip"
        with zipfile.ZipFile(bad, "w") as z:
            z.writestr("Sample/shaders/shaders.properties", "a")
            z.writestr("Sample/shaders/shaders.properties", "b")
        with self.assertRaises(tool.PatchError): tool.inspect_pack(bad)



SILDUR_SNIPPET = Path(__file__).resolve().parents[1] / "shaderpacks/patches/sildur/sildur-softraced-properties.snippet"
SILDUR_MANIFEST = Path(__file__).resolve().parents[1] / "shaderpacks/patches/sildur/sildur-properties-injection.json"
SILDUR_PACK = Path(__file__).resolve().parents[1] / "shaderpacks/incoming/Sildur's Vibrant Shaders v2.02 Extreme-VL.zip"
REPO = Path(__file__).resolve().parents[1]


class SildurPropertiesInjectionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.snippet = SILDUR_SNIPPET.read_text(encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def inject(self, text):
        return tool.inject_softraced_properties(text, self.snippet)

    def keys(self, text):
        found = []
        for line in tool.normalize_newlines(text).split("\n"):
            key = tool._properties_key(line)
            if key:
                found.append(key)
        return found

    def assert_declarations(self, text):
        norm = tool.normalize_newlines(text)
        self.assertEqual(len(re.findall(r"(?m)^\s*iris\.features\.optional\s*=", norm)), 1)
        features = re.search(r"(?m)^\s*iris\.features\.optional\s*=(.*)$", norm).group(1).split()
        for feature in ("COMPUTE_SHADERS", "CUSTOM_IMAGES", "SSBO"):
            self.assertEqual(features.count(feature), 1, feature)
        for index in range(2, 9):
            self.assertIn(f"bufferObject.{index}", self.keys(text))
        for image in ("image.sr_raw_dir_image", "image.sr_raw_gi_image", "image.sr_dir_image",
                      "image.sr_dirf_image", "image.sr_gi_image", "image.sr_moment_image",
                      "image.sr_material_image", "image.sr_atrous_dir_image", "image.sr_atrous_gi_image",
                      "image.sr_gi_normal_image", "image.sr_res_image", "image.sr_gres0_image",
                      "image.sr_gres1_image"):
            self.assertIn(image, self.keys(text))
        for prefix in ("program.", "program.world-1/", "program.world1/"):
            for stage in "abcdefg":
                self.assertIn(f"{prefix}deferred4_{stage}.enabled", self.keys(text))
        self.assertIn("bufferObject.6 = 6291456", norm)
        self.assertIn("bufferObject.6 = 20971520", norm)
        self.assertIn("#ifdef SOFTRACED_ENABLED", norm)

    def test_lf_injection_adds_every_declaration(self):
        updated, changed = self.inject("# properties\nuniform.int.framemod8=fmod(frameCounter, 8)\n")
        self.assertEqual(changed, 2)
        self.assert_declarations(updated)
        self.assertTrue(updated.startswith("iris.features.optional = COMPUTE_SHADERS CUSTOM_IMAGES SSBO\n"))
        self.assertNotIn("\r", updated)
        self.assertTrue(updated.endswith("\n"))

    def test_crlf_line_endings_are_preserved(self):
        source = "# properties\r\nuniform.int.framemod8=fmod(frameCounter, 8)\r\n"
        updated, changed = self.inject(source)
        self.assertEqual(changed, 2)
        self.assert_declarations(updated)
        self.assertNotIn("\n", updated.replace("\r\n", ""))
        self.assertEqual(updated.count("\r\n"), updated.count("\n"))
        self.assertIn("# properties\r\n", updated)

    def test_missing_eof_newline_is_repaired_without_joining_lines(self):
        for source, ending in (("a=1\r\nuniform.int.framemod8=fmod(frameCounter, 8)", "\r\n"),
                               ("a=1\nuniform.int.framemod8=fmod(frameCounter, 8)", "\n")):
            updated, _ = self.inject(source)
            norm = tool.normalize_newlines(updated)
            self.assertIn("uniform.int.framemod8=fmod(frameCounter, 8)\n", norm)
            self.assertNotIn("8)#", norm)
            self.assertTrue(updated.endswith(ending))
            self.assert_declarations(updated)
            if ending == "\r\n":
                self.assertNotIn("\n", updated.replace("\r\n", ""))

    def test_existing_optional_features_are_merged_not_duplicated(self):
        source = "# header\r\niris.features.optional = ENTITY_TRANSLUCENT CUSTOM_IMAGES\r\nfoo=bar\r\n"
        updated, _ = self.inject(source)
        norm = tool.normalize_newlines(updated)
        self.assertEqual(norm.count("iris.features.optional"), 1)
        self.assertIn("iris.features.optional = ENTITY_TRANSLUCENT CUSTOM_IMAGES COMPUTE_SHADERS SSBO\n", norm)
        self.assertTrue(norm.startswith("# header\n"))
        self.assert_declarations(updated)

    def test_existing_complete_optional_features_line_is_untouched(self):
        source = "iris.features.optional=SSBO COMPUTE_SHADERS CUSTOM_IMAGES\nfoo=bar\n"
        updated, _ = self.inject(source)
        self.assertTrue(updated.startswith("iris.features.optional=SSBO COMPUTE_SHADERS CUSTOM_IMAGES\n"))
        self.assertEqual(updated.count("iris.features.optional"), 1)

    def test_commented_optional_features_line_is_not_treated_as_declaration(self):
        source = "#iris.features.optional = SSBO\nfoo=bar\n"
        updated, _ = self.inject(source)
        self.assertTrue(updated.startswith("iris.features.optional = COMPUTE_SHADERS CUSTOM_IMAGES SSBO\n"))
        self.assertIn("#iris.features.optional = SSBO\n", updated)

    def test_injection_is_idempotent_for_crlf_and_lf(self):
        for source in ("a=1\r\nb=2", "a=1\nb=2\n", "iris.features.optional = SSBO\r\nb=2"):
            once, _ = self.inject(source)
            twice, changed = self.inject(once)
            self.assertEqual(changed, 0)
            self.assertEqual(once, twice)
            thrice, _ = self.inject(twice)
            self.assertEqual(twice, thrice)
            self.assertEqual(once.count(tool.PROPERTIES_BEGIN), 1)

    def test_block_already_present_without_markers_is_not_duplicated(self):
        block = self.snippet.split("\n", 2)[2].strip("\n")
        source = "iris.features.optional = COMPUTE_SHADERS CUSTOM_IMAGES SSBO\n\nfoo=bar\n\n" + block + "\n"
        updated, changed = self.inject(source)
        self.assertEqual(changed, 0)
        self.assertEqual(updated, source)
        self.assertEqual(updated.count("bufferObject.2 = 393216"), 1)

    def make_pack(self, properties, settings=b"Sildur's Vibrant Shaders\n"):
        source = self.root / "pack.zip"
        with zipfile.ZipFile(source, "w", compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr("shaders/shaders.properties", properties)
            z.writestr("shaders/shaders.settings", settings)
            z.writestr("shaders/composite1.fsh", "#version 120\n")
        return source

    def read_properties(self, archive):
        with zipfile.ZipFile(archive) as z:
            return z.read("shaders/shaders.properties").decode("utf-8")

    def test_manifest_patches_crlf_archive_and_second_apply_is_identical(self):
        source = self.make_pack(b"# sildur\r\nuniform.int.framemod8=fmod(frameCounter, 8)")
        original = source.read_bytes()
        output = self.root / "out.zip"
        result = tool.patch_archive(source, output, [SILDUR_MANIFEST], REPO)
        self.assertEqual(source.read_bytes(), original)
        self.assertEqual(result["applied"][0]["changedItems"], 2)
        props = self.read_properties(output)
        self.assert_declarations(props)
        self.assertNotIn("\n", props.replace("\r\n", ""))
        self.assertTrue(props.endswith("\r\n"))
        second = self.root / "out2.zip"
        again = tool.patch_archive(output, second, [SILDUR_MANIFEST], REPO)
        self.assertEqual(again["applied"], [])
        self.assertEqual(again["alreadyApplied"][0]["id"], "org.softraced.sildur.properties-injection")
        self.assertEqual(output.read_bytes(), second.read_bytes())

    def test_manifest_does_not_match_non_sildur_pack(self):
        source = self.make_pack(b"foo=bar\n", settings=b"// other pack\n")
        with self.assertRaises(tool.PatchError):
            tool.patch_archive(source, self.root / "out.zip", [SILDUR_MANIFEST], REPO)

    def test_reinjection_without_ledger_does_not_duplicate_keys(self):
        source = self.make_pack(b"foo=bar\r\nlast=1")
        output = self.root / "out.zip"
        tool.patch_archive(source, output, [SILDUR_MANIFEST], REPO)
        files, _ = tool.read_zip(output)
        del files["shaders/softraced-patches.json"]
        stripped = self.root / "stripped.zip"
        tool.write_zip(stripped, files, {})
        again = self.root / "again.zip"
        tool.patch_archive(stripped, again, [SILDUR_MANIFEST], REPO)
        before, after = self.read_properties(stripped), self.read_properties(again)
        self.assertEqual(before, after)
        self.assertEqual(after.count("iris.features.optional"), 1)
        self.assertEqual(after.count("bufferObject.2"), 1)

    @unittest.skipUnless(SILDUR_PACK.is_file(), "real Sildur pack not present")
    def test_real_sildur_properties_injection(self):
        with zipfile.ZipFile(SILDUR_PACK) as z:
            original = z.read("shaders/shaders.properties").decode("utf-8")
        self.assertIn("\r\n", original)
        self.assertFalse(original.endswith("\n"))
        output = self.root / "sildur-patched.zip"
        result = tool.patch_archive(SILDUR_PACK, output, [SILDUR_MANIFEST], REPO)
        self.assertEqual(result["applied"][0]["id"], "org.softraced.sildur.properties-injection")
        props = self.read_properties(output)
        self.assert_declarations(props)
        self.assertNotIn("\n", props.replace("\r\n", ""))
        self.assertTrue(props.endswith("\r\n"))
        # Every original line survives unchanged and in order.
        original_lines = tool.normalize_newlines(original).split("\n")
        patched_lines = tool.normalize_newlines(props).split("\n")
        cursor = iter(patched_lines)
        self.assertTrue(all(line in cursor for line in original_lines))
        with zipfile.ZipFile(SILDUR_PACK) as a, zipfile.ZipFile(output) as b:
            for name in a.namelist():
                if name != "shaders/shaders.properties":
                    self.assertEqual(a.read(name), b.read(name), name)
        second = self.root / "sildur-patched2.zip"
        tool.patch_archive(output, second, [SILDUR_MANIFEST], REPO)
        self.assertEqual(output.read_bytes(), second.read_bytes())

if __name__ == "__main__":
    unittest.main()
