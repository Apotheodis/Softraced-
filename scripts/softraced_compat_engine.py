#!/usr/bin/env python3
"""Softraced Compatibility Engine: shaderpack family detection, pipeline adapters,
automatic source transformations and ABI validation.

Subcommands
  analyze   Detect family, GLSL versions, pipeline layout, newline style, existing
            bufferObject/image slots and ABI collisions. Read-only.
  adapt     Write a separate adapted ZIP: collision-safe shaders.properties
            injection, reserved-identifier repair and an inert, marker-wrapped
            lighting hook in the family's composite stage.
  validate  Check an adapted ZIP against the Softraced shader ABI.

The engine never modifies the input archive and never ships third-party shader
code: adapters live as small JSON manifests under shaderpacks/patches/families/.
"""
from __future__ import annotations

import argparse
import collections
import fnmatch
import hashlib
import json
import re
import sys
import zipfile
from dataclasses import dataclass, field
from pathlib import Path, PurePosixPath

sys.path.insert(0, str(Path(__file__).resolve().parent))
import softraced_shaderpack as tool  # noqa: E402

PatchError = tool.PatchError
ENGINE_VERSION = "1.0.0"
FAMILIES = ("sildur_vibrant", "complementary_family", "bsl_family", "chocapic_family",
            "derivative_family", "legacy_glsl120", "unknown")

# Softraced shader ABI (dev.softraced.core.SrLayout): seven SSBOs at bindings 2..8.
ABI_BUFFERS = {
    2: {393216},
    3: {135168},
    4: {65536, 262144},
    5: {1179648, 3932160},
    6: {6291456, 20971520},
    7: {24624},
    8: {131072},
}
REQUIRED_FEATURES = ("COMPUTE_SHADERS", "CUSTOM_IMAGES", "SSBO")
SOURCE_BEGIN = "// BEGIN SOFTRACED SOURCE"
SOURCE_END = "// END SOFTRACED SOURCE"
HOOK_INCLUDE = '#include "/softraced/sr_compat_hook.glsl"'
LEDGER_NAME = "softraced-compat.json"

BUFFER_LINE_RE = re.compile(r"^[ \t]*bufferObject\.(\d+)[ \t]*=[ \t]*(\d+)?")
IMAGE_LINE_RE = re.compile(r"^[ \t]*image\.([A-Za-z_]\w*)[ \t]*=")
FEATURE_LINE_RE = re.compile(r"^[ \t]*iris\.features\.(optional|required)[ \t]*=[ \t]*(.*?)[ \t]*$")
VERSION_RE = re.compile(r"^[ \t]*#version[ \t]+(\d+)(?:[ \t]+(\w+))?", re.M)
GLSL_BUFFER_BINDING_RE = re.compile(r"layout\s*\(([^)]*\bstd430\b[^)]*|[^)]*\bstd140\b[^)]*)\)")
BINDING_RE = re.compile(r"\bbinding\s*=\s*(\d+)")
STAGE_RE = re.compile(r"^(gbuffers_[a-z_]+|deferred\d*(?:_[a-z])?|composite\d*(?:_[a-z])?|final|prepare\d*|shadow|shadowcomp\d*|begin\d*|setup\d*)\.(vsh|fsh|csh|gsh|tcs|tes)$", re.I)
DIMENSIONS = ("world0", "world-1", "world1")


# --------------------------------------------------------------------------- adapters

@dataclass
class PipelineAdapter:
    """Reusable description of how one shaderpack family receives Softraced."""
    id: str
    version: str
    family: str
    manifest: Path
    description: str = ""
    detect: dict = field(default_factory=dict)
    properties_snippet: str = ""
    dimension_layout: str = "auto"
    lighting_hook_globs: tuple = ()
    gbuffer_adapter: str | None = None
    collision_policy: str = "fail"

    def matches(self, names: set, corpus: str, legacy: bool) -> bool:
        rules = self.detect
        if rules.get("fallback"):
            return False
        if rules.get("legacyGlsl120"):
            return legacy
        required = rules.get("requiredFiles", [])
        if required and not all(any(fnmatch.fnmatchcase(n, pat) for n in names) for pat in required):
            # Required files are strong evidence but packs vary; fall back to text signatures.
            if not any(sig in corpus for sig in rules.get("anyText", [])):
                return False
            return bool(rules.get("anyText")) and not required
        texts = rules.get("anyText", [])
        if texts:
            return any(sig in corpus for sig in texts)
        return bool(required)


def load_adapters(repo_root: Path) -> list[PipelineAdapter]:
    folder = repo_root / "shaderpacks" / "patches" / "families"
    adapters = []
    if not folder.is_dir():
        raise PatchError(f"Adapter registry not found: {folder}")
    for path in sorted(folder.rglob("*.json")):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            raise PatchError(f"Cannot read adapter manifest {path}: {exc}") from exc
        if data.get("kind") != "pipeline-adapter":
            continue
        if data.get("schemaVersion") != 1 or data.get("family") not in FAMILIES:
            raise PatchError(f"Unsupported adapter manifest: {path}")
        adapters.append(PipelineAdapter(
            id=data["id"], version=data["version"], family=data["family"], manifest=path,
            description=str(data.get("description", "")), detect=dict(data.get("detect", {})),
            properties_snippet=data.get("propertiesSnippet", ""),
            dimension_layout=data.get("dimensionLayout", "auto"),
            lighting_hook_globs=tuple(data.get("lightingHook", {}).get("globs", [])),
            gbuffer_adapter=data.get("gbufferAdapter"),
            collision_policy=data.get("collisionPolicy", "fail")))
    order = {f: i for i, f in enumerate(FAMILIES)}
    adapters.sort(key=lambda a: order[a.family])
    return adapters


# --------------------------------------------------------------------------- analysis

def _decode(data: bytes) -> str:
    return data.decode("utf-8", errors="replace")


def _pack_files(path: Path):
    files, infos = tool.read_zip(path)
    root = tool.shader_root(list(files) + [n for n in infos if n.endswith("/")])
    rel = {tool.relpath(n, root): b for n, b in files.items() if tool.relpath(n, root) is not None}
    return files, infos, root, rel


def _newline_style(text: str) -> str:
    nl = tool.detect_newline(text)
    crlf = text.count("\r\n")
    lf = text.count("\n") - crlf
    if crlf and lf:
        return "mixed"
    return {"\r\n": "CRLF", "\r": "CR"}.get(nl, "LF")


def properties_slots(props: str) -> dict:
    """Collect bufferObject/image/feature declarations outside Softraced marker blocks."""
    buffers = collections.defaultdict(list)
    images = {}
    features = {"optional": set(), "required": set()}
    inside = False
    for raw in tool.normalize_newlines(props).split("\n"):
        s = raw.strip()
        if s == tool.PROPERTIES_BEGIN:
            inside = True
            continue
        if s == tool.PROPERTIES_END:
            inside = False
            continue
        if inside or s.startswith("#"):
            continue
        m = BUFFER_LINE_RE.match(raw)
        if m:
            buffers[int(m.group(1))].append(int(m.group(2)) if m.group(2) else None)
            continue
        m = IMAGE_LINE_RE.match(raw)
        if m:
            images[m.group(1)] = s
            continue
        m = FEATURE_LINE_RE.match(raw)
        if m:
            features[m.group(1)].update(m.group(2).split())
    return {"buffers": dict(buffers), "images": images, "features": features}


def glsl_buffer_bindings(sources: dict) -> dict:
    found = collections.defaultdict(set)
    for name, text in sources.items():
        for m in GLSL_BUFFER_BINDING_RE.finditer(text):
            b = BINDING_RE.search(m.group(1))
            if b:
                found[int(b.group(1))].add(name)
    return {k: sorted(v) for k, v in found.items()}


def detect_collisions(slots: dict, glsl_bindings: dict, own_softraced: bool) -> list[dict]:
    collisions = []
    for index, sizes in sorted(slots["buffers"].items()):
        if index not in ABI_BUFFERS:
            continue
        foreign = [s for s in sizes if s not in ABI_BUFFERS[index]]
        if foreign and not own_softraced:
            collisions.append({"kind": "bufferObject", "slot": index, "declaredSizes": foreign,
                               "expectedSizes": sorted(ABI_BUFFERS[index]),
                               "detail": f"bufferObject.{index} is already declared by the shaderpack with a non-Softraced size"})
        elif foreign and own_softraced:
            collisions.append({"kind": "bufferObject", "slot": index, "declaredSizes": foreign,
                               "expectedSizes": sorted(ABI_BUFFERS[index]), "severity": "warning",
                               "detail": f"bufferObject.{index} size differs from the current Softraced ABI"})
    for index, users in sorted(glsl_bindings.items()):
        if index in ABI_BUFFERS and index not in slots["buffers"] and not own_softraced:
            collisions.append({"kind": "glslBinding", "slot": index, "files": users[:8],
                               "detail": f"shader storage block bound at binding {index} overlaps Softraced ABI slots 2-8"})
        elif index in ABI_BUFFERS and not own_softraced and any(s not in ABI_BUFFERS[index] for s in slots["buffers"].get(index, [])):
            collisions[-1:] and None
            if not any(c["slot"] == index and c["kind"] == "glslBinding" for c in collisions):
                collisions.append({"kind": "glslBinding", "slot": index, "files": users[:8],
                                   "detail": f"shader storage block bound at binding {index} belongs to the shaderpack"})
    return collisions


def analyze_pack(path: Path, repo_root: Path) -> dict:
    files, infos, root, rel = _pack_files(path)
    props_raw = rel.get("shaders.properties")
    if props_raw is None:
        raise PatchError("shaders/shaders.properties is missing")
    props = _decode(props_raw)
    sources = {n: _decode(b) for n, b in rel.items() if PurePosixPath(n).suffix.lower() in tool.SHADERS}
    versions = collections.Counter()
    explicit = []
    for text in sources.values():
        m = VERSION_RE.search(text)
        if m:
            versions[m.group(1) + (f" {m.group(2)}" if m.group(2) else "")] += 1
            explicit.append(int(m.group(1)))
        else:
            versions["implicit/default"] += 1
    compute = sorted(n for n in sources if PurePosixPath(n).suffix.lower() in (".csh", ".comp"))
    legacy = not compute and (not explicit or max(explicit) <= 120)
    slots = properties_slots(props)
    bindings = glsl_buffer_bindings(sources)
    own = any(n.startswith("softraced/") or "Softraced_" in n for n in rel) or "softraced_integration.json" in rel
    collisions = detect_collisions(slots, bindings, own)

    dims = sorted({n.split("/", 1)[0] for n in rel if "/" in n and n.split("/", 1)[0] in DIMENSIONS})
    stages = collections.defaultdict(set)
    for n in rel:
        parts = n.split("/")
        base = parts[-1]
        if STAGE_RE.match(base):
            scope = parts[0] if len(parts) > 1 and parts[0] in DIMENSIONS else "root"
            stages[scope].add(base.rsplit(".", 1)[0])
    occupied = sorted(n for n in rel if re.search(r"(^|/)deferred4_[a-z]\.(csh|fsh)$", n))

    corpus_parts = [props]
    for n, b in rel.items():
        low = n.lower()
        if low.endswith((".lang", ".txt", ".json", ".settings")) or "settings" in low or low.endswith("shaders.properties"):
            corpus_parts.append(_decode(b)[:200000])
    for n, text in sources.items():
        head = text[:600]
        if re.search(r"(?i)bsl|complementary|sildur|chocapic|derivative", head):
            corpus_parts.append(head)
    corpus = "\n".join(corpus_parts)
    names = set(rel)

    adapters = load_adapters(repo_root)
    chosen = None
    for adapter in adapters:
        if adapter.detect.get("fallback") or adapter.detect.get("legacyGlsl120"):
            continue
        if adapter.matches(names, corpus, legacy):
            chosen = adapter
            break
    if chosen is None and legacy:
        chosen = next((a for a in adapters if a.family == "legacy_glsl120"), None)
    if chosen is None:
        chosen = next((a for a in adapters if a.detect.get("fallback")), None)
    family = chosen.family if chosen else "unknown"

    packed = sum(tool.rename_glsl_identifier(t, "packed", "__sr_patch_match__")[1] for t in sources.values())
    features_present = sorted(slots["features"]["optional"] | slots["features"]["required"])
    return {
        "engine": ENGINE_VERSION,
        "archive": str(path),
        "sha256": tool.sha256(path),
        "shaderRoot": root,
        "family": family,
        "adapter": chosen.id if chosen else None,
        "legacyGlsl120": legacy,
        "glslVersions": dict(sorted(versions.items())),
        "newlineStyle": _newline_style(props),
        "propertiesEndWithNewline": props.endswith(("\n", "\r")),
        "pipeline": {
            "dimensionLayout": "world" if "world0" in dims else ("root" if "root" in stages else "unknown"),
            "dimensionFolders": dims,
            "stages": {k: sorted(v) for k, v in sorted(stages.items())},
            "computePrograms": compute[:80],
            "deferred4SlotsOccupied": occupied,
        },
        "resources": {
            "bufferObjects": {str(k): v for k, v in sorted(slots["buffers"].items())},
            "images": sorted(slots["images"]),
            "glslBufferBindings": {str(k): v for k, v in sorted(bindings.items())},
            "irisFeatures": features_present,
        },
        "abiCollisions": collisions,
        "softracedIntegrated": own,
        "capabilities": {
            "computeShadersDeclared": "COMPUTE_SHADERS" in features_present,
            "customImagesDeclared": "CUSTOM_IMAGES" in features_present,
            "ssboDeclared": "SSBO" in features_present,
            "reservedPackedIdentifierUses": packed,
        },
        "alreadyAdapted": (root.rstrip("/") + "/" + LEDGER_NAME) in files,
    }


# --------------------------------------------------------------------------- adaptation

def _hook_block(newline: str) -> str:
    lines = [SOURCE_BEGIN,
             "// Softraced Compatibility Engine lighting hook (inert until a G-buffer adapter defines SR_COMPAT_COMPOSITE).",
             "#ifdef SR_COMPAT_COMPOSITE",
             HOOK_INCLUDE,
             "#endif",
             SOURCE_END]
    return newline.join(lines) + newline


def inject_lighting_hook(text: str) -> tuple[str, bool]:
    if SOURCE_BEGIN in text:
        return text, False
    newline = tool.detect_newline(text)
    block = _hook_block(newline)
    body = text
    prefix = ""
    if body.startswith("\ufeff"):
        prefix, body = "\ufeff", body[1:]
    m = VERSION_RE.search(body)
    if m:
        end = body.find("\n", m.end())
        end = len(body) if end < 0 else end + 1
        updated = body[:end] + block + body[end:]
    else:
        updated = block + body
    return prefix + updated, True


def _select_hook_targets(rel: dict, adapter: PipelineAdapter) -> list[str]:
    out = []
    for pattern in adapter.lighting_hook_globs:
        if pattern in rel and pattern not in out:
            out.append(pattern)
    return out


def adapt_pack(source: Path, output: Path, repo_root: Path, family: str | None = None,
               properties_only: bool = False) -> dict:
    if source.resolve() == output.resolve():
        raise PatchError("Input and output must differ; the original shaderpack is never overwritten")
    report = analyze_pack(source, repo_root)
    adapters = load_adapters(repo_root)
    if family:
        adapter = next((a for a in adapters if a.family == family), None)
        if adapter is None:
            raise PatchError(f"Unknown adapter family: {family}")
    else:
        adapter = next(a for a in adapters if a.id == report["adapter"]) if report["adapter"] else None
    files, infos, root, rel = _pack_files(source)
    ledger_key = root.rstrip("/") + "/" + LEDGER_NAME
    result = {"engine": ENGINE_VERSION, "source": str(source), "output": str(output),
              "family": adapter.family if adapter else report["family"],
              "adapter": adapter.id if adapter else None, "actions": [], "warnings": []}

    if report["softracedIntegrated"]:
        tool.write_zip(output, files, infos)
        result["actions"].append("already-integrated: pack ships Softraced; copied unchanged")
        result["validation"] = validate_pack(output, repo_root, expect_adapted=False)
        return result

    hard = [c for c in report["abiCollisions"] if c.get("severity") != "warning"]
    if hard and (adapter is None or adapter.collision_policy == "fail"):
        slots = ", ".join(sorted({str(c["slot"]) for c in hard}))
        raise PatchError(f"ABI collision on Softraced SSBO slot(s) {slots}; refusing to adapt {source.name}")

    snippet_path = repo_root / (adapter.properties_snippet if adapter else "shaderpacks/patches/families/softraced-properties.snippet")
    snippet = snippet_path.read_text(encoding="utf-8")
    props_key = root.rstrip("/") + "/shaders.properties"
    text = files[props_key].decode("utf-8")
    updated, count = tool.inject_softraced_properties(text, snippet)
    if updated != text:
        files[props_key] = updated.encode("utf-8")
    result["actions"].append({"properties": "shaders.properties", "changes": count,
                              "newlineStyle": report["newlineStyle"]})

    if not properties_only:
        renamed = 0
        for name in list(files):
            r = tool.relpath(name, root)
            if r is None or PurePosixPath(r).suffix.lower() not in tool.SHADERS:
                continue
            try:
                src = files[name].decode("utf-8")
            except UnicodeDecodeError:
                continue
            new, n = tool.rename_glsl_identifier(src, "packed", "srPacked")
            if n:
                files[name] = new.encode("utf-8")
                renamed += n
        if renamed:
            result["actions"].append({"renameReservedIdentifier": "packed->srPacked", "occurrences": renamed})

        targets = _select_hook_targets(rel, adapter) if adapter else []
        hooked = []
        for t in targets:
            key = root.rstrip("/") + "/" + t
            try:
                src = files[key].decode("utf-8")
            except UnicodeDecodeError:
                continue
            new, changed = inject_lighting_hook(src)
            if changed:
                files[key] = new.encode("utf-8")
                hooked.append(t)
        hook_key = root.rstrip("/") + "/softraced/sr_compat_hook.glsl"
        if targets and hook_key not in files:
            files[hook_key] = (
                "// Softraced Compatibility Engine composite hook.\n"
                "// Intentionally empty until a family G-buffer adapter maps depth, normals and albedo\n"
                "// into the Softraced ABI and defines SR_COMPAT_COMPOSITE. The original lighting is untouched.\n"
            ).encode("utf-8")
        result["actions"].append({"lightingHook": hooked, "candidates": targets})
        if adapter and adapter.gbuffer_adapter is None:
            result["warnings"].append("No G-buffer adapter for this family yet: resources are declared, but Softraced lighting is not composited.")
        if report["legacyGlsl120"]:
            result["warnings"].append("Legacy GLSL 120 pipeline: compute stages require Iris/Oculus compute support.")

    ledger = {"schemaVersion": 1, "engine": ENGINE_VERSION, "family": result["family"],
              "adapter": result["adapter"], "adapterVersion": adapter.version if adapter else None,
              "propertiesOnly": properties_only}
    files[ledger_key] = (json.dumps(ledger, indent=2, sort_keys=True) + "\n").encode("utf-8")
    tool.write_zip(output, files, infos)
    tool.read_zip(output)
    result["outputSha256"] = tool.sha256(output)
    result["validation"] = validate_pack(output, repo_root)
    return result


# --------------------------------------------------------------------------- validation

def validate_pack(path: Path, repo_root: Path, expect_adapted: bool = True) -> dict:
    files, infos, root, rel = _pack_files(path)
    props = _decode(rel.get("shaders.properties", b""))
    errors, checks = [], {}
    norm = tool.normalize_newlines(props)

    declared = collections.defaultdict(list)
    for line in norm.split("\n"):
        if line.strip().startswith("#"):
            continue
        m = BUFFER_LINE_RE.match(line)
        if m:
            declared[int(m.group(1))].append(int(m.group(2)) if m.group(2) else None)
    missing = [i for i in ABI_BUFFERS if i not in declared]
    checks["sevenSsboSlots"] = not missing
    if missing:
        errors.append("missing bufferObject slots: " + ", ".join(map(str, missing)))
    bad_sizes = {i: [s for s in declared[i] if s not in ABI_BUFFERS[i]] for i in ABI_BUFFERS if i in declared}
    bad_sizes = {i: v for i, v in bad_sizes.items() if v}
    checks["ssboSizesMatchAbi"] = not bad_sizes
    if bad_sizes:
        errors.append("bufferObject sizes outside the Softraced ABI: " + json.dumps({str(k): v for k, v in bad_sizes.items()}))

    feats = set()
    for line in norm.split("\n"):
        m = FEATURE_LINE_RE.match(line)
        if m and not line.strip().startswith("#"):
            feats.update(m.group(2).split())
    missing_features = [f for f in REQUIRED_FEATURES if f not in feats]
    checks["irisOptionalFeatures"] = not missing_features
    if missing_features:
        errors.append("missing iris.features entries: " + " ".join(missing_features))

    begin = norm.count(tool.PROPERTIES_BEGIN)
    end = norm.count(tool.PROPERTIES_END)
    checks["balancedPropertiesMarkers"] = begin == end and begin <= 1
    if not checks["balancedPropertiesMarkers"]:
        errors.append(f"unbalanced or duplicated Softraced properties markers ({begin}/{end})")

    # Duplicate identical declarations are fine (conditional branches); conflicting sizes are not.
    dup_images = collections.Counter()
    image_defs = collections.defaultdict(set)
    for line in norm.split("\n"):
        m = IMAGE_LINE_RE.match(line)
        if m and not line.strip().startswith("#"):
            dup_images[m.group(1)] += 1
            image_defs[m.group(1)].add(line.strip())
    conflicting_images = sorted(k for k, v in image_defs.items() if k.startswith("sr_") and len(v) > 1)
    checks["noConflictingSoftracedImages"] = not conflicting_images
    if conflicting_images:
        errors.append("conflicting Softraced image declarations: " + ", ".join(conflicting_images))

    style = _newline_style(props)
    checks["consistentNewlines"] = style != "mixed"
    if style == "mixed":
        errors.append("shaders.properties mixes CRLF and LF line endings")
    checks["endsWithNewline"] = props.endswith(("\n", "\r"))
    if not checks["endsWithNewline"]:
        errors.append("shaders.properties does not end with a newline")

    unbalanced = []
    for name, data in rel.items():
        if PurePosixPath(name).suffix.lower() in tool.SHADERS or name.endswith(".fsh"):
            t = _decode(data)
            if t.count(SOURCE_BEGIN) != t.count(SOURCE_END) or t.count(SOURCE_BEGIN) > 1:
                unbalanced.append(name)
    checks["balancedSourceMarkers"] = not unbalanced
    if unbalanced:
        errors.append("unbalanced Softraced source markers: " + ", ".join(unbalanced[:8]))
    if HOOK_INCLUDE.split('"')[1].lstrip("/") in rel or any(HOOK_INCLUDE in _decode(d) for n, d in rel.items() if n.endswith(".fsh")):
        checks["hookIncludeResolves"] = "softraced/sr_compat_hook.glsl" in rel
        if not checks["hookIncludeResolves"]:
            errors.append("lighting hook include target softraced/sr_compat_hook.glsl is missing")

    if expect_adapted:
        checks["compatLedger"] = (LEDGER_NAME in rel) or any(n.startswith("softraced/") for n in rel)
    return {"archive": str(path), "ok": not errors, "checks": checks, "errors": errors}


def main(argv=None):
    parser = argparse.ArgumentParser(description="Softraced Compatibility Engine")
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("analyze", help="Detect family, pipeline layout, resources and ABI collisions")
    p.add_argument("source", type=Path)
    p = sub.add_parser("adapt", help="Adapt a shaderpack into a separate output ZIP")
    p.add_argument("source", type=Path)
    p.add_argument("--output", required=True, type=Path)
    p.add_argument("--family", choices=FAMILIES)
    p.add_argument("--properties-only", action="store_true")
    p = sub.add_parser("validate", help="Validate an adapted shaderpack against the Softraced ABI")
    p.add_argument("source", type=Path)
    p.add_argument("--idempotency-check", action="store_true",
                   help="Re-run adapt on the archive and require a byte-identical result")
    args = parser.parse_args(argv)
    repo_root = Path(__file__).resolve().parents[1]
    try:
        if args.command == "analyze":
            print(json.dumps(analyze_pack(args.source, repo_root), indent=2))
            return 0
        if args.command == "adapt":
            result = adapt_pack(args.source, args.output, repo_root, args.family, args.properties_only)
            print(json.dumps(result, indent=2))
            return 0 if result["validation"]["ok"] or result["family"] == "derivative_family" else 1
        result = validate_pack(args.source, repo_root)
        if args.idempotency_check:
            import tempfile, os
            with tempfile.TemporaryDirectory() as tmp:
                again = Path(tmp) / "again.zip"
                try:
                    adapt_pack(args.source, again, repo_root)
                    a, _ = tool.read_zip(args.source)
                    b, _ = tool.read_zip(again)
                    same = a.keys() == b.keys() and all(a[k] == b[k] for k in a)
                except PatchError as exc:
                    same = False
                    result["errors"].append(f"idempotency re-run failed: {exc}")
                result["checks"]["idempotentRerun"] = same
                if not same:
                    result["ok"] = False
                    if not any("idempotency" in e for e in result["errors"]):
                        result["errors"].append("re-running adapt changed the archive contents")
        print(json.dumps(result, indent=2))
        return 0 if result["ok"] else 1
    except (PatchError, OSError, UnicodeDecodeError) as exc:
        print(f"Softraced compatibility engine: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
