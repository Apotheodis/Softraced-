from __future__ import annotations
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


if __name__ == "__main__":
    unittest.main()
