#!/usr/bin/env python3
"""Generate and verify docs/COMPATIBILITY_MATRIX.md from scripts/compatibility-matrix.json."""
from __future__ import annotations

import argparse
import collections
import json
import sys
from pathlib import Path

VALID_STATUSES = ("VERIFIED", "UNTESTED")
VALID_FAMILIES = ("sildur_vibrant", "complementary_family", "bsl_family", "chocapic_family",
                  "derivative_family", "legacy_glsl120", "unknown")
REQUIRED_FIELDS = (
    "id", "name", "family", "glslProfile", "ssboAbiStatus",
    "analysisStatus", "headlessRuntimeStatus", "visualStatus",
    "evidence", "nextStep",
)


def load_matrix(path: Path) -> dict:
    data = json.loads(path.read_text(encoding="utf-8"))
    validate_matrix(data)
    return data


def validate_matrix(data: dict) -> None:
    if data.get("schemaVersion") != 1:
        raise ValueError(f"Unsupported matrix schemaVersion: {data.get('schemaVersion')}")
    targets = data.get("targets")
    if not isinstance(targets, list) or len(targets) != 24:
        raise ValueError(f"Expected exactly 24 shaderpack targets, found {len(targets) if isinstance(targets, list) else type(targets)}")
    seen = set()
    for t in targets:
        for field in REQUIRED_FIELDS:
            if field not in t or not str(t[field]).strip():
                raise ValueError(f"Target {t.get('id', '?')} missing required field {field!r}")
        if t["id"] in seen:
            raise ValueError(f"Duplicate target id: {t['id']}")
        seen.add(t["id"])
        if t["family"] not in VALID_FAMILIES:
            raise ValueError(f"Target {t['id']} has unknown family {t['family']!r}")
        for st_field in ("analysisStatus", "headlessRuntimeStatus", "visualStatus"):
            if t[st_field] not in VALID_STATUSES:
                raise ValueError(f"Target {t['id']} has invalid {st_field}: {t[st_field]!r}")
        if t["headlessRuntimeStatus"] == "VERIFIED" and t["analysisStatus"] != "VERIFIED":
            raise ValueError(f"Target {t['id']} cannot be headless-runtime VERIFIED without analysisStatus VERIFIED")
        if t["visualStatus"] == "VERIFIED" and t["headlessRuntimeStatus"] != "VERIFIED":
            raise ValueError(f"Target {t['id']} cannot be visual VERIFIED without headlessRuntimeStatus VERIFIED")
        if any(t[f] == "VERIFIED" for f in ("analysisStatus", "headlessRuntimeStatus", "visualStatus")):
            if "not yet" in t["evidence"].lower() or "no archive tested" in t["evidence"].lower():
                raise ValueError(f"Target {t['id']} marked VERIFIED without real evidence")


def render_markdown(data: dict) -> str:
    targets = data["targets"]
    abi = data["abiContract"]
    analysis_v = sum(1 for t in targets if t["analysisStatus"] == "VERIFIED")
    runtime_v = sum(1 for t in targets if t["headlessRuntimeStatus"] == "VERIFIED")
    visual_v = sum(1 for t in targets if t["visualStatus"] == "VERIFIED")
    by_family = collections.Counter(t["family"] for t in targets)

    lines = [
        "# Softraced 24-Shaderpack Compatibility Matrix",
        "",
        "Generated from `scripts/compatibility-matrix.json` by `scripts/compat_matrix.py`.",
        "Do not hand-edit this table; update the JSON registry and re-run `python3 scripts/compat_matrix.py --write`.",
        "",
        "## Summary",
        "",
        f"- **Total shaderpack targets:** {len(targets)}",
        f"- **Analysis / ABI `[VERIFIED]`:** {analysis_v} / {len(targets)}",
        f"- **Headless MC + Iris Runtime `[VERIFIED]`:** {runtime_v} / {len(targets)}",
        f"- **Physical GPU Visual Lighting `[VERIFIED]`:** {visual_v} / {len(targets)}",
        f"- **SSBO ABI contract:** {abi['ssboSlots']}",
        f"- **Collision remapping:** {abi['remappingStrategy']}",
        f"- **Honesty policy:** {abi['runtimeEvidenceNote']}",
        "",
        "### Coverage by Family",
        "",
        "| Family | Targets |",
        "| --- | ---: |",
    ]
    for fam in VALID_FAMILIES:
        if by_family[fam]:
            lines.append(f"| `{fam}` | {by_family[fam]} |")

    lines.extend([
        "",
        "## 24-Shaderpack Matrix",
        "",
        "| # | Shaderpack | Family | GLSL Profile | SSBO / Image ABI Status | Analysis | Headless MC | Visual | Next Engineering Step |",
        "| ---: | --- | --- | --- | --- | --- | --- | --- | --- |",
    ])
    for idx, t in enumerate(targets, 1):
        lines.append(
            f"| {idx} | **{t['name']}** | `{t['family']}` | {t['glslProfile']} | {t['ssboAbiStatus']} "
            f"| `[{t['analysisStatus']}]` | `[{t['headlessRuntimeStatus']}]` | `[{t['visualStatus']}]` | {t['nextStep']} |"
        )

    lines.extend(["", "## Verified Evidence Log", ""])
    for t in targets:
        if t["analysisStatus"] == "VERIFIED" or t["headlessRuntimeStatus"] == "VERIFIED":
            lines.append(f"- **{t['name']}** (`{t['family']}`): {t['evidence']}.")

    lines.extend([
        "",
        "## Reproducing Verification",
        "",
        "```bash",
        "python3 scripts/compat_matrix.py --check",
        "python3 scripts/softraced_compat_engine.py analyze <ShaderPack.zip>",
        "python3 scripts/softraced_compat_engine.py adapt <ShaderPack.zip> --output <Adapted.zip> [--remap-ssbo]",
        "python3 scripts/softraced_compat_engine.py validate <Adapted.zip> --idempotency-check",
        "```",
        "",
        "## Minecraft 26.2 on Fabric",
        "",
        "| Target | Shader engine | Verified versions | Headless result |",
        "| --- | --- | --- | --- |",
        "| `vitrail/` | Vitrail Shaders 0.13.0-beta (native Vulkan) | Fabric Loader 0.20.1, Fabric API 0.161.2+26.2, Sodium 0.9.2+mc26.2, Mod Menu 20.0.5 | exit 0; shaderpack integration detected, dirty-section hooks active, SSBO upload submitted (7 buffers, 8,220,720 bytes) |",
        "| `fabric/` `-Ptarget262=true` | Iris 1.11.4+mc26.2 (OpenGL) | Fabric Loader 0.20.1, Fabric API 0.161.2+26.2, Sodium 0.9.2+mc26.2, Mod Menu 20.0.5 | exit 0; Iris pipeline lifecycle hook active, dirty-section hooks active, SSBO upload submitted (7 buffers, 8,220,720 bytes) |",
        "",
        "Iris does publish Fabric builds for Minecraft 26.2 (latest `1.11.4+26.2-fabric`, Modrinth, 2026-09-13). Sodium 0.9.4+mc26.2 is not compatible with either 26.2 path.",
        "",
    ])
    return "\n".join(lines)


def main(argv=None) -> int:
    repo = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description="Generate or verify docs/COMPATIBILITY_MATRIX.md")
    parser.add_argument("--registry", type=Path, default=repo / "scripts" / "compatibility-matrix.json")
    parser.add_argument("--output", type=Path, default=repo / "docs" / "COMPATIBILITY_MATRIX.md")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--write", action="store_true", help="Write docs/COMPATIBILITY_MATRIX.md from the JSON registry")
    group.add_argument("--check", action="store_true", help="Verify docs/COMPATIBILITY_MATRIX.md matches the JSON registry")
    args = parser.parse_args(argv)

    data = load_matrix(args.registry)
    rendered = render_markdown(data)
    if args.write:
        args.output.write_text(rendered, encoding="utf-8")
        print(f"Wrote {args.output} ({len(data['targets'])} targets)")
        return 0
    if not args.output.is_file():
        print(f"Missing {args.output}; run with --write", file=sys.stderr)
        return 1
    current = args.output.read_text(encoding="utf-8")
    if current != rendered:
        print(f"{args.output} is out of sync with {args.registry}; run with --write", file=sys.stderr)
        return 1
    print(f"OK: {args.output} matches {args.registry} ({len(data['targets'])} targets)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
