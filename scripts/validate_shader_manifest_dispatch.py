#!/usr/bin/env python3
"""Validate that the machine-readable Softraced dispatch manifest matches pack wrappers."""
from __future__ import annotations

import json
import sys
from pathlib import Path

DIMENSIONS = ("world0", "world-1", "world1")
MANIFEST_COPIES = (
    Path("pack/shaders/softraced_integration.json"),
    Path("fabric/packkit/shaders/softraced_integration.json"),
    Path("forge/packkit/shaders/softraced_integration.json"),
    Path("neoforge/packkit/shaders/softraced_integration.json"),
    Path("vitrail/packkit/shaders/softraced_integration.json"),
)


def validate(repo: Path) -> list[str]:
    errors: list[str] = []
    manifest_path = repo / MANIFEST_COPIES[0]
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("contract") != "org.softraced.shader-integration":
        errors.append("unexpected manifest contract ID")
    if manifest.get("version") != "1.0.1":
        errors.append(f"expected manifest version 1.0.1, found {manifest.get('version')!r}")

    entries = manifest.get("dispatch", {}).get("entrypointFiles", [])
    declared: set[str] = set()
    for entry in entries:
        wrapper = entry.get("wrapper", "")
        shader = entry.get("shader", "")
        if not wrapper or not shader:
            errors.append(f"dispatch entry missing wrapper or shader: {entry}")
            continue
        if wrapper in declared:
            errors.append(f"duplicate dispatch wrapper: {wrapper}")
        declared.add(wrapper)
        source_path = repo / "pack/shaders/program" / shader
        if not source_path.is_file():
            errors.append(f"missing compute source: {source_path}")
        for dimension in entry.get("dimensions", []):
            wrapper_path = repo / "pack/shaders" / dimension / wrapper
            if not wrapper_path.is_file():
                errors.append(f"missing {dimension} wrapper: {wrapper_path}")
                continue
            text = wrapper_path.read_text(encoding="utf-8")
            include = f'#include "/program/{shader}"'
            if include not in text:
                errors.append(f"{wrapper_path} does not include {shader}")
            for macro, value in entry.get("defines", {}).items():
                expected = f"#define {macro}" if value is True else f"#define {macro} {value}"
                if expected not in text:
                    errors.append(f"{wrapper_path} missing {expected}")

    expected = {f"deferred4_{letter}.csh" for letter in "abcdefghijk"}
    if declared != expected:
        errors.append(f"dispatch wrappers differ: missing={sorted(expected - declared)}, extra={sorted(declared - expected)}")
    for dimension in DIMENSIONS:
        folder = repo / "pack/shaders" / dimension
        actual = {p.name for p in folder.glob("deferred4_*.csh")}
        if actual != expected:
            errors.append(f"{dimension} wrappers differ: missing={sorted(expected - actual)}, extra={sorted(actual - expected)}")

    canonical = manifest_path.read_bytes()
    for copy in MANIFEST_COPIES[1:]:
        path = repo / copy
        if not path.is_file() or path.read_bytes() != canonical:
            errors.append(f"manifest copy is missing or differs: {path}")

    properties = (repo / "pack/shaders/shaders.properties").read_text(encoding="utf-8")
    if "SVGF scratch reuses raw radiance images after deferred4_g consumes them." not in properties:
        errors.append("SVGF scratch lifetime comment does not identify deferred4_g")
    return errors


def main() -> int:
    repo = Path(__file__).resolve().parents[1]
    errors = validate(repo)
    if errors:
        print("\n".join(f"ERROR: {error}" for error in errors), file=sys.stderr)
        return 1
    print("Softraced dispatch manifest matches all deferred4_a-k wrappers and all five manifest copies.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
