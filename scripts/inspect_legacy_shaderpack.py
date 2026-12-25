#!/usr/bin/env python3
"""Inspect legacy Iris shaderpack stages without modifying the source archive."""
from __future__ import annotations

import argparse
import collections
import json
import re
import zipfile
from pathlib import Path

TOKENS = (
    "texture2D", "texture", "ftransform", "gl_FragColor", "gl_FragData",
    "gl_FragCoord", "gl_TexCoord", "gl_MultiTexCoord", "attribute", "varying",
    "sampler2D", "sampler2DShadow", "image2D", "buffer",
)
STAGE_RE = re.compile(r"^(?:gbuffers_|deferred|composite|final|prepare|shadow|begin|setup)", re.I)
PROPERTY_RE = re.compile(
    r"^(?:program[.]|texture[.]|colortex[.]|bufferObject[.]|image[.]|"
    r"iris[.]features[.]|shadow[.]|gbuffers[.]|blend[.]|alphaTest[.]|"
    r"screen[.]|sliders\b|drawBuffers\b|flip[.])",
    re.I,
)


def source_excerpt(text: str, max_lines: int = 100) -> list[str]:
    lines = text.splitlines()
    if len(lines) <= max_lines:
        return lines
    main = next((i for i, line in enumerate(lines) if re.search(r"\bvoid\s+main\s*\(", line)), None)
    if main is None:
        return lines[:max_lines]
    before = lines[:min(35, main)]
    after = lines[main:min(len(lines), main + max_lines - len(before))]
    return before + ["// ... omitted ..."] + after


def inspect(path: Path) -> dict:
    with zipfile.ZipFile(path) as archive:
        names = sorted(n for n in archive.namelist() if not n.endswith("/"))
        roots = sorted({n.split("/", 1)[0] for n in names if "/" in n and n.split("/", 1)[0].lower() == "shaders"})
        if not roots:
            raise ValueError("Archive has no shaders/ root")
        root = roots[0]
        shader_names = [n for n in names if n.startswith(root + "/")]
        text_files = {
            n: archive.read(n).decode("utf-8", errors="replace")
            for n in shader_names
            if n.lower().endswith((".fsh", ".vsh", ".gsh", ".csh", ".comp", ".glsl", ".properties"))
        }
        stage_files = [n for n in shader_names if STAGE_RE.match(n.rsplit("/", 1)[-1])]
        version_counts = collections.Counter()
        token_counts = collections.Counter()
        for name, text in text_files.items():
            if name.lower().endswith((".fsh", ".vsh", ".gsh", ".csh", ".comp", ".glsl")):
                version = re.search(r"^\s*#version\s+(.+)$", text, re.M)
                version_counts[version.group(1).strip() if version else "implicit/default"] += 1
                for token in TOKENS:
                    token_counts[token] += len(re.findall(r"(?<![A-Za-z0-9_])" + re.escape(token) + r"(?![A-Za-z0-9_])", text))
        properties = text_files.get(root + "/shaders.properties", "")
        raw_property_lines = properties.splitlines()
        property_lines = [
            f"{i + 1}: {line}" for i, line in enumerate(raw_property_lines)
            if PROPERTY_RE.match(line.strip()) or "colortex" in line.lower()
        ]
        buffer_object_declarations = [
            line.strip() for line in raw_property_lines
            if line.strip().lower().startswith("bufferobject.")
        ]
        compute_files = [
            n for n in shader_names if n.lower().endswith((".csh", ".comp"))
        ]
        explicit_versions = [
            int(match.group(1)) for text in text_files.values()
            for match in re.finditer(r"^[ ]*#version[ ]+([0-9]+)", text, re.M)
        ]
        legacy_fragment_only = (
            not compute_files
            and not buffer_object_declarations
            and (not explicit_versions or max(explicit_versions) <= 120)
        )
        pipeline_class = "legacy_fragment_glsl120" if legacy_fragment_only else "mixed_or_compute_pipeline"
        adapter_recommendation = (
            "Requires a dedicated fragment-stage adapter; do not inject the native compute/SSBO pipeline unchanged."
            if legacy_fragment_only else
            "Inspect compute and buffer interfaces before selecting an adapter."
        )
        pipeline_candidates = [
            n for n in text_files
            if n.lower().endswith((".fsh", ".vsh"))
            and STAGE_RE.match(n.rsplit("/", 1)[-1])
        ]
        priority = re.compile(
            r"(?:gbuffers_(?:terrain|block|entities|water|hand)|"
            r"deferred(?:[0-9]+)?|composite(?:[0-9]+)?|final|prepare)",
            re.I,
        )
        selected = [n for n in pipeline_candidates if priority.match(n.rsplit("/", 1)[-1])]
        selected = selected[:18]
        excerpts = {
            name: source_excerpt(text_files[name])
            for name in selected
        }
        return {
            "archive": path.name,
            "shaderRoot": root,
            "shaderFileCount": len(shader_names),
            "sourceFileCount": len(text_files),
            "computeFileCount": len(compute_files),
            "bufferObjectDeclarationCount": len(buffer_object_declarations),
            "bufferObjectDeclarations": buffer_object_declarations,
            "pipelineClass": pipeline_class,
            "adapterRecommendation": adapter_recommendation,
            "pipelineStageFiles": stage_files,
            "glslVersionCounts": dict(version_counts),
            "tokenCounts": dict(token_counts),
            "properties": property_lines,
            "pipelineSourceExcerpts": excerpts,
            "warning": "Static source inspection only; no shader compilation or visual compatibility is implied.",
        }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("archive", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    result = inspect(args.archive)
    rendered = json.dumps(result, indent=2)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered + "\n", encoding="utf-8")
    print(rendered)


if __name__ == "__main__":
    main()
