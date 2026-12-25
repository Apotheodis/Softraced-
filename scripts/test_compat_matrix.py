#!/usr/bin/env python3
"""Tests for scripts/compat_matrix.py and docs/COMPATIBILITY_MATRIX.md."""
from __future__ import annotations

import copy
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import compat_matrix  # noqa: E402

REPO = Path(__file__).resolve().parents[1]
REGISTRY = REPO / "scripts" / "compatibility-matrix.json"
DOC = REPO / "docs" / "COMPATIBILITY_MATRIX.md"


class CompatMatrixTests(unittest.TestCase):
    def test_registry_has_24_valid_targets_and_doc_is_in_sync(self):
        data = compat_matrix.load_matrix(REGISTRY)
        self.assertEqual(len(data["targets"]), 24)
        self.assertEqual(compat_matrix.main(["--check", "--registry", str(REGISTRY), "--output", str(DOC)]), 0)

    def test_rejects_wrong_target_count(self):
        data = json.loads(REGISTRY.read_text(encoding="utf-8"))
        bad = copy.deepcopy(data)
        bad["targets"] = bad["targets"][:23]
        with self.assertRaises(ValueError):
            compat_matrix.validate_matrix(bad)

    def test_rejects_verified_without_evidence(self):
        data = json.loads(REGISTRY.read_text(encoding="utf-8"))
        bad = copy.deepcopy(data)
        target = next(t for t in bad["targets"] if t["analysisStatus"] != "VERIFIED")
        target["analysisStatus"] = "VERIFIED"
        target["evidence"] = "No archive tested yet"
        with self.assertRaises(ValueError):
            compat_matrix.validate_matrix(bad)

    def test_rejects_visual_verified_without_runtime_verified(self):
        data = json.loads(REGISTRY.read_text(encoding="utf-8"))
        bad = copy.deepcopy(data)
        target = next(t for t in bad["targets"] if t["headlessRuntimeStatus"] != "VERIFIED")
        target["visualStatus"] = "VERIFIED"
        with self.assertRaises(ValueError):
            compat_matrix.validate_matrix(bad)


if __name__ == "__main__":
    unittest.main()
