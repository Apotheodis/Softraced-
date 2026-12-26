from __future__ import annotations

import math
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SHADERS = ROOT / "pack" / "shaders"
PACKKIT_LOADERS = ("fabric", "forge", "neoforge", "vitrail")


def _smoothstep(edge0: float, edge1: float, x: float) -> float:
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * (3.0 - 2.0 * t)


def motion_history_confidence(motion_pixels: float) -> float:
    """Python mirror of srMotionHistoryConfidence in Softraced_pixel.inc."""
    if not math.isfinite(motion_pixels):
        return 0.0
    effective = max(motion_pixels - 0.35, 0.0)
    return max(0.0, min(1.0, math.exp(-0.035 * effective) * (1.0 - 0.45 * _smoothstep(4.0, 24.0, effective))))


def _active_images_for_mode(properties_text: str, mode: int, spatial_rounds: int = 1, preset: int = 0) -> list[str]:
    """Evaluate the SR_* preprocessor gates in shaders.properties to list active image declarations."""
    active: list[str] = []
    stack: list[bool] = [True]
    for raw in properties_text.splitlines():
        line = raw.strip()
        if line.startswith("#if "):
            cond = line[4:].strip()
            if cond == "SR_LIGHTING_MODE > 0":
                val = mode > 0
            elif cond == "SR_LIGHTING_MODE != 2":
                val = mode != 2
            elif cond == "SR_LIGHTING_MODE == 2":
                val = mode == 2
            elif "SR_RESTIR_SPATIAL_ROUNDS > 1" in cond:
                val = preset == 2 or (preset != 1 and spatial_rounds > 1)
            else:
                val = True
            stack.append(stack[-1] and val)
        elif line.startswith("#ifdef ") or line.startswith("#ifndef "):
            stack.append(stack[-1])
        elif line.startswith("#else"):
            if len(stack) > 1:
                stack[-1] = stack[-2] and (not stack[-1])
        elif line.startswith("#endif"):
            if len(stack) > 1:
                stack.pop()
        elif stack[-1] and line.startswith("image."):
            name = line.split("=")[0].strip().split(".", 1)[1]
            active.append(name)
    return active


class Wave8ATemporalAndBindingsTests(unittest.TestCase):
    def read(self, rel: str) -> str:
        return (SHADERS / rel).read_text(encoding="utf-8")

    def test_binding_budgets_for_basic_and_restir_profiles(self) -> None:
        props = self.read("shaders.properties")
        basic_images = _active_images_for_mode(props, mode=1)
        basic_sr = [name for name in basic_images if name.startswith("sr_")]
        restir_default = _active_images_for_mode(props, mode=2, spatial_rounds=1, preset=0)
        restir_multi = _active_images_for_mode(props, mode=2, spatial_rounds=3, preset=2)

        self.assertLessEqual(len(basic_sr), 8, f"BASIC/Mobile must stay <= 8 Softraced images, got {basic_sr}")
        self.assertNotIn("sr_gres_image", basic_sr, "BASIC mode must not allocate unused 4x RGBA32F sr_gres_image")
        self.assertNotIn("sr_res_image", basic_sr)
        self.assertNotIn("sr_spatial_res_image", basic_sr)
        self.assertIn("sr_gi_normal_image", basic_sr)

        self.assertLessEqual(len(restir_default), 16)
        self.assertLessEqual(len(restir_multi), 16)
        self.assertIn("sr_gres_image", restir_default)
        self.assertIn("sr_res_image", restir_default)
        self.assertNotIn("sr_gi_normal_image", restir_default)
        self.assertNotIn("sr_spatial_res_image", restir_default)
        self.assertIn("sr_spatial_res_image", restir_multi)

        for slot in range(2, 9):
            self.assertRegex(props, rf"(?m)^bufferObject\.{slot}\s*=\s*\d+$")

    def test_motion_confidence_curve_preserves_stationary_and_sheds_fast_pans(self) -> None:
        self.assertEqual(motion_history_confidence(0.0), 1.0)
        self.assertEqual(motion_history_confidence(0.35), 1.0)
        self.assertGreater(motion_history_confidence(1.0), 0.95)
        self.assertLess(motion_history_confidence(12.0), 0.65)
        self.assertLess(motion_history_confidence(24.0), 0.30)
        self.assertEqual(motion_history_confidence(float("nan")), 0.0)
        self.assertEqual(motion_history_confidence(float("inf")), 0.0)

    def test_disocclusion_recovery_and_metadata_reuse_in_direct_and_gi_restir(self) -> None:
        restir_b = self.read("program/Softraced_restir_b.comp")
        self.assertIn("bool disoccluded =", restir_b)
        self.assertIn("srMaterialIsReactive(receiverMaterialSignature)", restir_b)
        self.assertIn("if (own.M < 3.0) disoccluded = true;", restir_b)
        self.assertIn("srLoadSpatialRaw(q, even)", restir_b)
        self.assertIn("srResLoadSurfaceNormal(rawNeighbor", restir_b)
        self.assertIn("SrReconstructDepth(q, neighborDepth)", restir_b)
        self.assertIn("srMaterialSignatureMatches(receiverMaterialSignature, srMaterialCurrent(q))", restir_b)

        restir_gi = self.read("program/Softraced_restir_gi.comp")
        self.assertIn("bool isReactive = srMaterialIsReactive(receiverMaterialSignature);", restir_gi)
        self.assertIn("srResLoadSurfaceNormal(reservoir, valid)", restir_gi)
        self.assertIn("srMotionHistoryConfidence(motionPixels)", restir_gi)
        self.assertIn("if (!srMaterialSignatureMatches(receiverMaterialSignature, srMaterialCurrent(q))) continue;", restir_gi)

    def test_receiver_validity_and_camera_cut_guards(self) -> None:
        pixel_inc = self.read("program/Softraced_pixel.inc")
        for helper in ("bool srDepthIsValid(", "bool srNormalIsValid(", "float srMotionHistoryConfidence(", "bool SrReconstructDepth("):
            self.assertIn(helper, pixel_inc)

        filt = self.read("program/Softraced_filter.comp")
        self.assertIn("bool cameraCut =", filt)
        self.assertIn("srResLoadSurfaceNormal(reservoir, valid)", filt)
        self.assertIn("srMotionHistoryConfidence(motionPixels)", filt)
        self.assertIn("srDepthIsValid(historyDepth) && srDepthIsValid(expectedDepth)", filt)

        atrous = self.read("program/Softraced_atrous.comp")
        self.assertIn("srDepthIsValid(centerDir.a)", atrous)
        self.assertIn("srDepthIsValid(sampleDir.a)", atrous)
        self.assertIn("srNormalIsValid(N0)", atrous)
        self.assertIn("srNormalIsValid(N1)", atrous)

    def test_packkit_softraced_shaders_are_byte_identical(self) -> None:
        for loader in PACKKIT_LOADERS:
            packkit_dir = ROOT / loader / "packkit" / "shaders" / "softraced"
            self.assertTrue(packkit_dir.is_dir(), f"Missing packkit dir for {loader}")
            for file_path in sorted(packkit_dir.glob("*.glsl")):
                canonical = SHADERS / "softraced" / file_path.name
                self.assertTrue(canonical.is_file(), f"Missing canonical shader {canonical}")
                self.assertEqual(
                    file_path.read_bytes(),
                    canonical.read_bytes(),
                    f"{loader}/packkit/shaders/softraced/{file_path.name} diverged from pack/shaders/softraced/{file_path.name}",
                )


if __name__ == "__main__":
    unittest.main()
