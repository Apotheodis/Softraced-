#!/usr/bin/env python3
"""Guard the Iris 16-image limit and Softraced's packed ReSTIR GI history layout."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
properties = (root / "pack/shaders/shaders.properties").read_text(encoding="utf-8")
image_lines = [line.strip() for line in properties.splitlines() if re.match(r"\s*image\.", line)]
assert "image.sr_gres_image = sr_gres RGBA RGBA32F FLOAT false true 4.0 1.0" in properties
assert len(image_lines) == 17, f"Expected 17 declarations including the non-ReSTIR normal fallback, got {len(image_lines)}"
active_restir_images = [line for line in image_lines if "sr_gi_normal_image" not in line]
assert len(active_restir_images) == 16, f"ReSTIR path must stay within Iris's 16-image limit, got {len(active_restir_images)}"
assert not any("sr_gres0_image" in line or "sr_gres1_image" in line for line in image_lines)

trace = (root / "pack/shaders/program/Softraced_trace.comp").read_text(encoding="utf-8")
gi = (root / "pack/shaders/program/Softraced_restir_gi.comp").read_text(encoding="utf-8")
for name, source in (("trace", trace), ("GI", gi)):
    assert "uniform image2D sr_gres_image" in source, f"{name} pass does not bind the packed GI reservoir image"
    assert "srPA1(ivec2 p)" in source and "srPB1(ivec2 p)" in source, f"{name} pass is missing the A/B second-record coordinates"
    assert "sr_gres0_image" not in source and "sr_gres1_image" not in source, f"{name} pass still references the old split images"

for path in (root / "pack/shaders").rglob("*"):
    if path.suffix not in {".comp", ".glsl", ".fsh", ".vsh", ".csh"}:
        continue
    text = path.read_text(encoding="utf-8", errors="ignore")
    assert "sr_gres0_image" not in text and "sr_gres1_image" not in text, f"Stale GI image reference in {path}"

print("Iris image budget: 16 active ReSTIR images (17 declarations including the disabled normal fallback)")
print("ReSTIR GI reservoir packing: both vec4 records share one 4x-width RGBA32F image")
