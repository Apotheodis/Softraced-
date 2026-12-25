import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import inspect_legacy_shaderpack as inspector


class LegacyShaderpackInspectorTests(unittest.TestCase):
    def test_reports_legacy_stage_and_glsl_signals(self):
        with tempfile.TemporaryDirectory() as directory:
            archive_path = Path(directory) / "fixture.zip"
            with zipfile.ZipFile(archive_path, "w") as archive:
                archive.writestr("shaders/shaders.properties",
                                 "program.deferred.enabled=true\ncolortex0Format=RGBA16F\n")
                archive.writestr("shaders/gbuffers_terrain.vsh",
                                 "#version 120\nattribute vec3 position;\nvoid main() { gl_Position = ftransform(); }\n")
                archive.writestr("shaders/gbuffers_terrain.fsh",
                                 "#version 120\nvoid main() { gl_FragColor = texture2D(tex, uv); }\n")
                archive.writestr("shaders/deferred.fsh",
                                 "#version 120\nvoid main() { gl_FragColor = texture2D(colortex0, uv); }\n")
            report = inspector.inspect(archive_path)
            self.assertEqual(report["shaderRoot"], "shaders")
            self.assertEqual(report["shaderFileCount"], 4)
            self.assertEqual(report["computeFileCount"], 0)
            self.assertEqual(report["bufferObjectDeclarationCount"], 0)
            self.assertEqual(report["pipelineClass"], "legacy_fragment_glsl120")
            self.assertIn("120", report["glslVersionCounts"])
            self.assertGreater(report["tokenCounts"]["texture2D"], 0)
            self.assertGreater(report["tokenCounts"]["ftransform"], 0)
            self.assertTrue(any("gbuffers_terrain" in name for name in report["pipelineSourceExcerpts"]))
            self.assertTrue(any("program.deferred.enabled" in line for line in report["properties"]))

    def test_rejects_archive_without_shader_root(self):
        with tempfile.TemporaryDirectory() as directory:
            archive_path = Path(directory) / "fixture.zip"
            with zipfile.ZipFile(archive_path, "w") as archive:
                archive.writestr("not-shaders/file.txt", "no shader root")
            with self.assertRaises(ValueError):
                inspector.inspect(archive_path)


if __name__ == "__main__":
    unittest.main()
