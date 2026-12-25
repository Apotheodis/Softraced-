#!/usr/bin/env python3
"""Softraced Compatibility Engine: shaderpack family detection, pipeline adapters,
SSBO collision remapping, automatic source transformations and ABI validation.

Subcommands
  analyze   Detect family, GLSL versions, pipeline layout, newline style, existing
            bufferObject/image slots, ABI collisions and deterministic SSBO remap plan.
  adapt     Write a separate adapted ZIP: optional pack-side SSBO slot relocation
            (--remap-ssbo), collision-safe shaders.properties injection, reserved-
            identifier repair and family lighting/composite hooks.
  validate  Check an adapted ZIP against the Softraced shader ABI.

The engine never modifies the input archive and never ships third-party shader
code: adapters live as small JSON manifests under shaderpacks/patches/families/.

Euphoria Patches (EuphoriaPatcher) support
  Profile adapters under scripts/compat_adapters/ (for example euphoria_patches.json)
  are matched before the family adapters. EuphoriaPatcher writes the patched pack as a
  FOLDER ("Complementary<Style>_rX + EuphoriaPatches_Y"), so analyze/adapt/validate also
  accept a shaderpack directory. --euphoria-safe refuses to adapt an unpatched base
  Complementary archive so EuphoriaPatcher's base verification keeps passing.
"""
from __future__ import annotations

import argparse
import collections
import hashlib
import os
import tempfile
import zipfile
import fnmatch
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path, PurePosixPath

sys.path.insert(0, str(Path(__file__).resolve().parent))
import softraced_shaderpack as tool  # noqa: E402

PatchError = tool.PatchError
ENGINE_VERSION = "1.1.0"
FAMILIES = ("sildur_vibrant", "complementary_family", "bsl_family", "chocapic_family",
            "derivative_family", "legacy_glsl120", "unknown")

# Softraced shader ABI (dev.softraced.core.SrLayout): seven SSBOs hardcoded in Java at bindings 2..8.
ABI_BUFFERS = {
    2: {393216},
    3: {135168},
    4: {65536, 262144},
    5: {1179648, 3932160},
    6: {6291456, 20971520},
    7: {24624},
    8: {131072},
}
# Preferred free slots when relocating a shaderpack's own colliding SSBO off 2..8.
# Iris allows 0..12+ (bounded by GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS); Oculus allows 0..8.
REMAP_CANDIDATE_SLOTS = (9, 10, 11, 12, 13, 14, 15, 0, 1)
OCULUS_MAX_SSBO_SLOT = 8
REQUIRED_FEATURES = ("COMPUTE_SHADERS", "CUSTOM_IMAGES", "SSBO")
SOURCE_BEGIN = "// BEGIN SOFTRACED SOURCE"
SOURCE_END = "// END SOFTRACED SOURCE"
COMPOSITE_BEGIN = "// BEGIN SOFTRACED COMPOSITE"
COMPOSITE_END = "// END SOFTRACED COMPOSITE"
HOOK_INCLUDE = '#include "/softraced/sr_compat_hook.glsl"'
LEDGER_NAME = "softraced-compat.json"

BUFFER_LINE_RE = re.compile(r"^([ \t]*bufferObject\.)(\d+)([ \t]*=[ \t]*(\d+)?)")
IMAGE_LINE_RE = re.compile(r"^[ \t]*image\.([A-Za-z_]\w*)[ \t]*=")
FEATURE_LINE_RE = re.compile(r"^[ \t]*iris\.features\.(optional|required)[ \t]*=[ \t]*(.*?)[ \t]*$")
VERSION_RE = re.compile(r"^[ \t]*#version[ \t]+(\d+)(?:[ \t]+(\w+))?", re.M)
EXTENSION_LINE_RE = re.compile(r"^[ \t]*#extension\b")
GLSL_BUFFER_BINDING_RE = re.compile(r"layout\s*\(([^)]*\b(?:std430|std140)\b[^)]*)\)")
BINDING_RE = re.compile(r"(\bbinding\s*=\s*)(\d+)")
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
    composite_call: dict | None = None
    collision_policy: str = "fail"
    profile: str | None = None
    priority: int = 0
    raw: dict = field(default_factory=dict)

    def matches(self, names: set, corpus: str, legacy: bool, archive_name: str = "",
                root_files: set | None = None) -> bool:
        rules = self.detect
        if rules.get("fallback"):
            return False
        if self.profile:
            return self._matches_profile(rules, names, corpus, archive_name, root_files or set())
        if rules.get("legacyGlsl120"):
            return legacy
        required = rules.get("requiredFiles", [])
        if required and not all(any(fnmatch.fnmatchcase(n, pat) for n in names) for pat in required):
            if not any(sig in corpus for sig in rules.get("anyText", [])):
                return False
            return bool(rules.get("anyText")) and not required
        texts = rules.get("anyText", [])
        if texts:
            return any(sig in corpus for sig in texts)
        return bool(required)

    def _matches_profile(self, rules: dict, names: set, corpus: str, archive_name: str,
                         root_files: set) -> bool:
        """Profile adapters (e.g. euphoria_patches) need the base family marker AND one
        profile-specific marker. Base Complementary ships commented-out Euphoria placeholders
        (AAA_THIS_IS_A_EUPHORIA_PATCHES_SETTINGS_FILE), so plain 'EUPHORIA_PATCHES' text is
        deliberately not a signature."""
        required = rules.get("requiredFiles", [])
        if required and not all(any(fnmatch.fnmatchcase(n, pat) for n in names) for pat in required):
            return False
        if any(any(fnmatch.fnmatchcase(n, pat) for n in names) for pat in rules.get("anyFiles", [])):
            return True
        if any(sig in corpus for sig in rules.get("anyText", [])):
            return True
        if any(rf in root_files for rf in rules.get("rootFiles", [])):
            return True
        compact = re.sub(r"[^a-z0-9]", "", archive_name.lower())
        return any(sig.lower() in compact for sig in rules.get("archiveNameContains", []))


def _read_adapter(path: Path) -> PipelineAdapter | None:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise PatchError(f"Cannot read adapter manifest {path}: {exc}") from exc
    if data.get("kind") != "pipeline-adapter":
        return None
    if data.get("schemaVersion") != 1 or data.get("family") not in FAMILIES:
        raise PatchError(f"Unsupported adapter manifest: {path}")
    policy = data.get("collisionPolicy", data.get("collision_policy", "fail"))
    return PipelineAdapter(
        id=data["id"], version=data["version"], family=data["family"], manifest=path,
        description=str(data.get("description", "")), detect=dict(data.get("detect", {})),
        properties_snippet=data.get("propertiesSnippet", ""),
        dimension_layout=data.get("dimensionLayout", "auto"),
        lighting_hook_globs=tuple(data.get("lightingHook", {}).get("globs", [])),
        gbuffer_adapter=data.get("gbufferAdapter"),
        composite_call=dict(data["compositeCall"]) if data.get("compositeCall") else None,
        collision_policy=policy,
        profile=data.get("profile"),
        priority=int(data.get("priority", 0)),
        raw=data)


def load_profile_adapters(repo_root: Path) -> list[PipelineAdapter]:
    """Optional profile adapters (scripts/compat_adapters/*.json), highest priority first."""
    folder = repo_root / "scripts" / "compat_adapters"
    adapters = []
    if folder.is_dir():
        for path in sorted(folder.glob("*.json")):
            adapter = _read_adapter(path)
            if adapter is not None and adapter.profile:
                adapters.append(adapter)
    adapters.sort(key=lambda a: (-a.priority, a.id))
    return adapters


def load_adapters(repo_root: Path) -> list[PipelineAdapter]:
    folder = repo_root / "shaderpacks" / "patches" / "families"
    adapters = []
    if not folder.is_dir():
        raise PatchError(f"Adapter registry not found: {folder}")
    for path in sorted(folder.rglob("*.json")):
        adapter = _read_adapter(path)
        if adapter is not None and not adapter.profile:
            adapters.append(adapter)
    order = {f: i for i, f in enumerate(FAMILIES)}
    adapters.sort(key=lambda a: order[a.family])
    return adapters


# --------------------------------------------------------------------------- analysis

def _decode(data: bytes) -> str:
    return data.decode("utf-8", errors="replace")


DIRECTORY_PACK_TIME = (1980, 1, 1, 0, 0, 0)


def directory_pack_entries(path: Path) -> list[tuple[str, Path]]:
    entries = []
    for dirpath, dirnames, filenames in os.walk(path):
        dirnames.sort()
        for fn in sorted(filenames):
            full = Path(dirpath) / fn
            if full.is_symlink():
                raise PatchError(f"Symbolic links are not supported: {full}")
            entries.append((full.relative_to(path).as_posix(), full))
    return sorted(entries)


def directory_pack_sha256(path: Path) -> str:
    h = hashlib.sha256()
    for name, full in directory_pack_entries(path):
        h.update(name.encode("utf-8") + b"\0" + hashlib.sha256(full.read_bytes()).digest())
    return h.hexdigest()


def zip_directory_pack(path: Path, output: Path) -> None:
    """Pack a shaderpack folder (EuphoriaPatcher writes folders) into a deterministic ZIP."""
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
        for name, full in directory_pack_entries(path):
            info = zipfile.ZipInfo(name, DIRECTORY_PACK_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            archive.writestr(info, full.read_bytes())


def _pack_files(path: Path):
    if path.is_dir():
        with tempfile.TemporaryDirectory() as tmp:
            packed = Path(tmp) / "folder-pack.zip"
            zip_directory_pack(path, packed)
            files, infos = tool.read_zip(packed)
    else:
        files, infos = tool.read_zip(path)
    root = tool.shader_root(list(files) + [n for n in infos if n.endswith("/")])
    rel = {tool.relpath(n, root): b for n, b in files.items() if tool.relpath(n, root) is not None}
    return files, infos, root, rel


def _pack_sha256(path: Path) -> str:
    return directory_pack_sha256(path) if path.is_dir() else tool.sha256(path)


def _archive_root_files(files: dict, root: str) -> set:
    """File names stored beside the shaders/ folder (pack root), e.g. EuphoriaPatchesLicense.txt."""
    prefix = root.rstrip("/")
    prefix = prefix[: -len("shaders")] if prefix.endswith("shaders") else prefix + "/"
    out = set()
    for name in files:
        if name.startswith(prefix):
            rest = name[len(prefix):]
            if rest and "/" not in rest:
                out.add(rest)
    return out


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
            buffers[int(m.group(2))].append(int(m.group(4)) if m.group(4) else None)
            continue
        m = IMAGE_LINE_RE.match(raw)
        if m:
            images[m.group(1)] = s
            continue
        m = FEATURE_LINE_RE.match(raw)
        if m:
            features[m.group(1)].update(m.group(2).split())
    return {"buffers": dict(buffers), "images": images, "features": features}


def _iter_glsl_code_spans(text: str):
    """Yield (is_code, segment) tuples splitting GLSL source into code vs comments/strings."""
    i, n = 0, len(text)
    code_start = 0
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            if i > code_start:
                yield True, text[code_start:i]
            end = text.find("\n", i + 2)
            end = n if end < 0 else end + 1
            yield False, text[i:end]
            i = code_start = end
        elif ch == "/" and nxt == "*":
            if i > code_start:
                yield True, text[code_start:i]
            end = text.find("*/", i + 2)
            end = n if end < 0 else end + 2
            yield False, text[i:end]
            i = code_start = end
        elif ch == '"':
            if i > code_start:
                yield True, text[code_start:i]
            j = i + 1
            while j < n:
                if text[j] == "\\" and j + 1 < n:
                    j += 2
                    continue
                if text[j] == '"':
                    j += 1
                    break
                j += 1
            yield False, text[i:j]
            i = code_start = j
        else:
            i += 1
    if code_start < n:
        yield True, text[code_start:n]


def glsl_buffer_bindings(sources: dict) -> dict:
    found = collections.defaultdict(set)
    for name, text in sources.items():
        for is_code, seg in _iter_glsl_code_spans(text):
            if not is_code:
                continue
            for m in GLSL_BUFFER_BINDING_RE.finditer(seg):
                b = BINDING_RE.search(m.group(1))
                if b:
                    found[int(b.group(2))].add(name)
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
            if not any(c["slot"] == index and c["kind"] == "glslBinding" for c in collisions):
                collisions.append({"kind": "glslBinding", "slot": index, "files": users[:8],
                                   "detail": f"shader storage block bound at binding {index} belongs to the shaderpack"})
    return collisions


def plan_ssbo_remapping(slots: dict, glsl_bindings: dict, own_softraced: bool,
                        prefer_low_slots: bool = False) -> dict:
    """Build a deterministic pack-side SSBO relocation plan for collisions on ABI slots 2..8.

    Softraced's Java loaders (dev.softraced.core.SrLayout) hardcode SSBO bindings 2..8.
    Relocating the shaderpack's OWN colliding SSBO(s) to free slots preserves Softraced's
    canonical 2..8 ABI across Fabric, Forge, and NeoForge without modifying Java code.
    """
    collisions = [c for c in detect_collisions(slots, glsl_bindings, own_softraced)
                  if c.get("severity") != "warning"]
    colliding_slots = sorted({c["slot"] for c in collisions})
    if not colliding_slots:
        return {
            "abiFixedRange": [2, 8],
            "abiBoundInJava": True,
            "strategy": "none",
            "mappings": [],
            "unresolvable": [],
        }
    occupied = set(ABI_BUFFERS) | set(slots["buffers"]) | set(glsl_bindings)
    candidates = (0, 1, 9, 10, 11, 12, 13, 14, 15) if prefer_low_slots else REMAP_CANDIDATE_SLOTS
    mappings = []
    unresolvable = []
    for old_slot in colliding_slots:
        target = next((c for c in candidates if c not in occupied), None)
        if target is None:
            unresolvable.append(old_slot)
            continue
        occupied.add(target)
        mappings.append({
            "fromSlot": old_slot,
            "toSlot": target,
            "declaredSizes": sorted({s for s in slots["buffers"].get(old_slot, []) if s is not None}),
            "glslFiles": list(glsl_bindings.get(old_slot, [])),
            "targetScope": "shaderpack-owned-ssbo",
            "irisCompatible": True,
            "oculusCompatible": target <= OCULUS_MAX_SSBO_SLOT,
        })
    return {
        "abiFixedRange": [2, 8],
        "abiBoundInJava": True,
        "strategy": "relocate-pack-ssbo",
        "mappings": mappings,
        "unresolvable": unresolvable,
    }


def remap_properties_ssbo_slots(props: str, mapping: dict[int, int]) -> tuple[str, int]:
    """Rewrite bufferObject.<old> -> bufferObject.<new> outside Softraced marker blocks."""
    if not mapping:
        return props, 0
    lines = props.splitlines(keepends=True)
    inside = False
    rewrites = 0
    out = []
    for line in lines:
        stripped = line.strip()
        if stripped == tool.PROPERTIES_BEGIN:
            inside = True
            out.append(line)
            continue
        if stripped == tool.PROPERTIES_END:
            inside = False
            out.append(line)
            continue
        if not inside and not stripped.startswith("#"):
            m = BUFFER_LINE_RE.match(line)
            if m:
                old_slot = int(m.group(2))
                if old_slot in mapping:
                    new_slot = mapping[old_slot]
                    line = f"{m.group(1)}{new_slot}{line[m.end(2):]}"
                    rewrites += 1
        out.append(line)
    return "".join(out), rewrites


def remap_glsl_ssbo_bindings(text: str, mapping: dict[int, int]) -> tuple[str, int]:
    """Rewrite binding = <old> -> binding = <new> inside GLSL std430/std140 layout qualifiers."""
    if not mapping:
        return text, 0
    rewrites = 0
    parts = []

    def _replace_layout(match: re.Match) -> str:
        nonlocal rewrites
        inner = match.group(1)

        def _replace_binding(bm: re.Match) -> str:
            nonlocal rewrites
            old_slot = int(bm.group(2))
            if old_slot in mapping:
                rewrites += 1
                return f"{bm.group(1)}{mapping[old_slot]}"
            return bm.group(0)

        new_inner = BINDING_RE.sub(_replace_binding, inner)
        return match.group(0)[:match.start(1) - match.start(0)] + new_inner + match.group(0)[match.end(1) - match.start(0):]

    for is_code, seg in _iter_glsl_code_spans(text):
        if is_code and ("std430" in seg or "std140" in seg):
            parts.append(GLSL_BUFFER_BINDING_RE.sub(_replace_layout, seg))
        else:
            parts.append(seg)
    return "".join(parts), rewrites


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
    # An archive adapted by this engine ships softraced-compat.json + sr_compat_hook.glsl; it is not native-integrated.
    if LEDGER_NAME in rel and not ("softraced_integration.json" in rel or any("Softraced_" in n for n in rel)):
        own = False
    collisions = detect_collisions(slots, bindings, own)
    remap_plan = plan_ssbo_remapping(slots, bindings, own)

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
    root_files = _archive_root_files(files, root)
    for adapter in load_profile_adapters(repo_root):
        if adapter.matches(names, corpus, legacy, path.name, root_files):
            chosen = adapter
            break
    for adapter in adapters:
        if chosen is not None:
            break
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
        "sha256": _pack_sha256(path),
        "shaderRoot": root,
        "family": family,
        "adapter": chosen.id if chosen else None,
        "profile": chosen.profile if chosen else None,
        "sourceKind": "directory" if path.is_dir() else "zip",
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
        "ssboRemapPlan": remap_plan,
        "softracedIntegrated": own,
        "capabilities": {
            "computeShadersDeclared": "COMPUTE_SHADERS" in features_present,
            "customImagesDeclared": "CUSTOM_IMAGES" in features_present,
            "ssboDeclared": "SSBO" in features_present,
            "reservedPackedIdentifierUses": packed,
        },
        "alreadyAdapted": (root.rstrip("/") + "/" + LEDGER_NAME) in files,
        "euphoriaPatches": euphoria_report(path, files, root, rel, props, sources, family, chosen),
    }


# --------------------------------------------------------------------------- Euphoria Patches

EUPHORIA_PROFILE = "euphoria_patches"


def _define_default(texts: list[str], name: str):
    """Return the last literal default of '#define NAME <int>' (shader option) or None."""
    rx = re.compile(r"^[ \t]*#define[ \t]+" + re.escape(name) + r"[ \t]+(-?\d+)\b", re.M)
    value = None
    for text in texts:
        for m in rx.finditer(text):
            value = int(m.group(1))
    return value


def euphoria_report(path: Path, files: dict, root: str, rel: dict, props: str, sources: dict,
                    family: str, chosen) -> dict:
    profiles = [a for a in load_profile_adapters(Path(__file__).resolve().parents[1])
                if a.profile == EUPHORIA_PROFILE]
    profile_adapter = profiles[0] if profiles else None
    patched = bool(chosen is not None and chosen.profile == EUPHORIA_PROFILE)
    base = (not patched) and family == "complementary_family"
    markers = []
    if profile_adapter is not None:
        rules = profile_adapter.detect
        markers = sorted(n for n in rel for pat in rules.get("anyFiles", []) if fnmatch.fnmatchcase(n, pat))
        markers += sorted(_archive_root_files(files, root) & set(rules.get("rootFiles", [])))
        markers += [sig for sig in rules.get("anyText", []) if sig in props]
    texts = [props] + [sources[n] for n in sorted(sources)]
    colored = _define_default(texts, "COLORED_LIGHTING")
    photonics_mode = _define_default(texts, "PHOTONICS_LIGHTING_MODE")
    photonics_files = sorted(n for n in rel if n.startswith("photonics/") or n in ("ph_lights.json", "realtime.properties"))
    coexistence = {
        "softracedLightingComposite": "inert" if not (chosen and chosen.gbuffer_adapter) else "active",
        "advancedColoredLighting": {
            "option": "COLORED_LIGHTING",
            "default": colored,
            "enabledByDefault": bool(colored),
            "actMacros": sorted({m for t in texts for m in re.findall(r"\bACT_[A-Z0-9_]+\b", t)})[:24],
        },
        "photonics": {
            "hooksPresent": bool(photonics_files),
            "hookFiles": photonics_files[:12],
            "lightingModeDefault": photonics_mode,
            "note": "Photonics lighting only activates when the Photonics mod defines PHOTONICS; Softraced does not composite its own lighting into this pack.",
        },
        "doubleLightingRisk": "none-from-softraced" if not (chosen and chosen.gbuffer_adapter) else "review",
    }
    if patched:
        workflow = "generated-euphoria-pack"
        recommendation = ("Adapt this generated Euphoria Patches pack; the euphoria_patches adapter "
                          "relocates colliding pack SSBOs automatically (collision_policy remap).")
    elif base:
        workflow = "unpatched-base-complementary"
        recommendation = ("Do not adapt this base Complementary archive when EuphoriaPatcher is installed: "
                          "EuphoriaPatcher verifies the base archive. Let EuphoriaPatcher generate the "
                          "'Complementary... + EuphoriaPatches_...' pack and adapt that instead.")
    else:
        workflow = "not-euphoria"
        recommendation = ""
    return {
        "patched": patched,
        "baseComplementary": base,
        "workflow": workflow,
        "markers": markers,
        "profileAdapter": profile_adapter.id if profile_adapter else None,
        "recommendation": recommendation,
        "coexistence": coexistence,
    }


def euphoria_base_guard(report: dict, repo_root: Path) -> str | None:
    info = report.get("euphoriaPatches") or {}
    if info.get("baseComplementary"):
        for adapter in load_profile_adapters(repo_root):
            if adapter.profile == EUPHORIA_PROFILE:
                return adapter.raw.get("basePackGuard", {}).get("reason") or info.get("recommendation")
        return info.get("recommendation")
    return None


# --------------------------------------------------------------------------- adaptation

def _hook_block(newline: str, define_composite: bool = False) -> str:
    if define_composite:
        lines = [SOURCE_BEGIN,
                 "// Softraced Compatibility Engine lighting hook (active family G-buffer composite adapter).",
                 "#ifndef SR_COMPAT_COMPOSITE",
                 "#define SR_COMPAT_COMPOSITE",
                 "#endif",
                 "#ifdef SR_COMPAT_COMPOSITE",
                 HOOK_INCLUDE,
                 "#endif",
                 SOURCE_END]
    else:
        lines = [SOURCE_BEGIN,
                 "// Softraced Compatibility Engine lighting hook (inert until a G-buffer adapter defines SR_COMPAT_COMPOSITE).",
                 "#ifdef SR_COMPAT_COMPOSITE",
                 HOOK_INCLUDE,
                 "#endif",
                 SOURCE_END]
    return newline.join(lines) + newline


def inject_lighting_hook(text: str, define_composite: bool = False) -> tuple[str, bool]:
    if SOURCE_BEGIN in text:
        return text, False
    newline = tool.detect_newline(text)
    block = _hook_block(newline, define_composite=define_composite)
    body = text
    prefix = ""
    if body.startswith("\ufeff"):
        prefix, body = "\ufeff", body[1:]
    m = VERSION_RE.search(body)
    if m:
        end = body.find("\n", m.end())
        insert_at = len(body) if end < 0 else end + 1
        # Keep any leading #extension directives before injected GLSL declarations.
        scan = insert_at
        last_ext_end = None
        while scan < len(body):
            next_nl = body.find("\n", scan)
            line_end = len(body) if next_nl < 0 else next_nl + 1
            raw_line = body[scan:line_end]
            stripped = raw_line.strip()
            if not stripped or stripped.startswith("//"):
                scan = line_end
                continue
            if EXTENSION_LINE_RE.match(raw_line):
                last_ext_end = line_end
                scan = line_end
                continue
            break
        if last_ext_end is not None:
            insert_at = last_ext_end
        updated = body[:insert_at] + block + body[insert_at:]
    else:
        updated = block + body
    return prefix + updated, True


def inject_composite_call(text: str, anchor: str, snippet: str) -> tuple[str, bool]:
    """Insert a marker-wrapped composite call right before a unique anchor line."""
    if COMPOSITE_BEGIN in text:
        return text, False
    count = text.count(anchor)
    if count == 0:
        return text, False
    if count > 1:
        raise PatchError(f"Ambiguous composite anchor {anchor!r} ({count} matches)")
    idx = text.index(anchor)
    line_start = text.rfind("\n", 0, idx)
    line_start = 0 if line_start < 0 else line_start + 1
    indent_match = re.match(r"[ \t]*", text[line_start:idx])
    indent = indent_match.group(0) if indent_match else ""
    newline = tool.detect_newline(text)
    block = newline.join([
        f"{indent}{COMPOSITE_BEGIN}",
        f"{indent}#ifdef SR_COMPAT_COMPOSITE",
        f"{indent}{snippet}",
        f"{indent}#endif",
        f"{indent}{COMPOSITE_END}",
    ]) + newline
    return text[:line_start] + block + text[line_start:], True


# Packs with no composite stage (for example CaptTatsu's Miniature Shader, whose pipeline ends at
# final) still get the inert lighting hook on their final pass so a later G-buffer adapter has an
# anchor. Only used when none of the adapter's composite targets exist.
FINAL_HOOK_FALLBACKS = ("world0/final.fsh", "world-1/final.fsh", "world1/final.fsh", "final.fsh")


def _select_hook_targets(rel: dict, adapter: PipelineAdapter) -> list[str]:
    out = []
    for pattern in adapter.lighting_hook_globs:
        if pattern in rel and pattern not in out:
            out.append(pattern)
    if not out:
        for pattern in FINAL_HOOK_FALLBACKS:
            if pattern in rel and pattern not in out:
                out.append(pattern)
    return out


LINE_PROFILE_RE = re.compile(
    r"(?m)^([ \t]*#version[ \t]+\d+)[ \t]+compatibility\b"
)
LINE_STAGE_RE = re.compile(r"(^|/)gbuffers_line\.(vsh|fsh)$", re.I)


def rewrite_line_program_core_profile(files: dict, root: str) -> list[str]:
    """Iris leaves gbuffers_line on the compatibility profile.

    Mesa core-profile contexts (headless llvmpipe) then reject that program with
    "the compatibility profile is not supported" and Iris disables the pack.
    Rewriting only the line-stage #version profile to core keeps the program
    compilable; Iris still rewrites compatibility builtins in that stage.
    """
    changed = []
    for name, data in list(files.items()):
        rel = tool.relpath(name, root)
        if rel is None or not LINE_STAGE_RE.search(rel):
            continue
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError:
            continue
        new, count = LINE_PROFILE_RE.subn(r"\1 core", text, count=1)
        if count:
            files[name] = new.encode("utf-8")
            changed.append(rel)
    return sorted(changed)


def adapt_pack(source: Path, output: Path, repo_root: Path, family: str | None = None,
               properties_only: bool = False, remap_ssbo: bool = False,
               prefer_low_slots: bool = False, euphoria_safe: bool = False) -> dict:
    if source.resolve() == output.resolve():
        raise PatchError("Input and output must differ; the original shaderpack is never overwritten")
    if source.is_dir() and output.resolve().is_relative_to(source.resolve()):
        raise PatchError("Output must not be written inside the input shaderpack folder")
    report = analyze_pack(source, repo_root)
    adapters = load_adapters(repo_root) + load_profile_adapters(repo_root)
    if family:
        adapter = next((a for a in adapters if a.family == family and not a.profile), None)
        if adapter is None:
            raise PatchError(f"Unknown adapter family: {family}")
    else:
        adapter = next(a for a in adapters if a.id == report["adapter"]) if report["adapter"] else None
    euphoria = report.get("euphoriaPatches") or {}
    if euphoria_safe:
        guard = euphoria_base_guard(report, repo_root)
        if guard:
            raise PatchError(f"--euphoria-safe: refusing to adapt unpatched base Complementary pack {source.name}: {guard}")
    files, infos, root, rel = _pack_files(source)
    ledger_key = root.rstrip("/") + "/" + LEDGER_NAME
    result = {"engine": ENGINE_VERSION, "source": str(source), "output": str(output),
              "family": adapter.family if adapter else report["family"],
              "adapter": adapter.id if adapter else None,
              "profile": adapter.profile if adapter else None,
              "actions": [], "warnings": []}
    if euphoria.get("baseComplementary"):
        result["warnings"].append(
            "Unpatched base Complementary pack: if EuphoriaPatcher is installed, keep this archive untouched "
            "and adapt the generated 'Complementary... + EuphoriaPatches_...' pack instead (--euphoria-safe enforces this).")
    if euphoria.get("patched"):
        co = euphoria["coexistence"]
        result["euphoriaPatches"] = euphoria
        result["warnings"].append(
            "Euphoria Patches pack: Softraced lighting hook stays inert (no G-buffer adapter), so Euphoria's "
            f"Advanced Colored Lighting (COLORED_LIGHTING default {co['advancedColoredLighting']['default']}) and "
            f"Photonics hooks (PHOTONICS_LIGHTING_MODE default {co['photonics']['lightingModeDefault']}) are not double-applied.")

    if report["softracedIntegrated"]:
        line_profile = rewrite_line_program_core_profile(files, root)
        if source.is_dir() and not line_profile:
            zip_directory_pack(source, output)
        else:
            tool.write_zip(output, files, infos)
        if line_profile:
            result["actions"].append({"lineProgramCoreProfile": line_profile})
            result["actions"].append("already-integrated: pack ships Softraced; line-stage compatibility profile rewritten to core")
        else:
            result["actions"].append("already-integrated: pack ships Softraced; copied unchanged")
        result["validation"] = validate_pack(output, repo_root, expect_adapted=False)
        return result

    props_key = root.rstrip("/") + "/shaders.properties"
    text = files[props_key].decode("utf-8")
    applied_remap = []

    hard = [c for c in report["abiCollisions"] if c.get("severity") != "warning"]
    if hard:
        allow_remap = remap_ssbo or (adapter is not None and adapter.collision_policy == "remap")
        if not allow_remap:
            slots_str = ", ".join(sorted({str(c["slot"]) for c in hard}))
            planned = ", ".join(f"{m['fromSlot']}->{m['toSlot']}" for m in report["ssboRemapPlan"]["mappings"])
            hint = f" (re-run with --remap-ssbo to relocate pack SSBOs: {planned})" if planned else ""
            raise PatchError(f"ABI collision on Softraced SSBO slot(s) {slots_str}; refusing to adapt {source.name}{hint}")

        sources_map = {n: _decode(b) for n, b in rel.items() if PurePosixPath(n).suffix.lower() in tool.SHADERS}
        plan = plan_ssbo_remapping(properties_slots(text), glsl_buffer_bindings(sources_map), False,
                                   prefer_low_slots=prefer_low_slots)
        if plan["unresolvable"]:
            raise PatchError(f"Cannot relocate colliding SSBO slot(s) {plan['unresolvable']}: no free SSBO slots available")
        slot_map = {m["fromSlot"]: m["toSlot"] for m in plan["mappings"]}
        text, prop_rewrites = remap_properties_ssbo_slots(text, slot_map)
        files[props_key] = text.encode("utf-8")
        glsl_rewrites = 0
        remapped_files = []
        for name in list(files):
            r = tool.relpath(name, root)
            if r is None or PurePosixPath(r).suffix.lower() not in tool.SHADERS:
                continue
            try:
                src = files[name].decode("utf-8")
            except UnicodeDecodeError:
                continue
            new_src, n = remap_glsl_ssbo_bindings(src, slot_map)
            if n:
                files[name] = new_src.encode("utf-8")
                glsl_rewrites += n
                remapped_files.append(r)
        applied_remap = plan["mappings"]
        result["actions"].append({
            "ssboRemapping": applied_remap,
            "propertiesRewrites": prop_rewrites,
            "glslRewrites": glsl_rewrites,
            "glslFiles": sorted(remapped_files),
        })
        if any(not m["oculusCompatible"] for m in applied_remap):
            result["warnings"].append(
                "Relocated pack SSBO(s) to slot >= 9: compatible with Iris/OpenGL 4.3+, not Oculus (0..8 limit)."
            )

    snippet_path = repo_root / (adapter.properties_snippet if adapter else "shaderpacks/patches/families/softraced-properties.snippet")
    snippet = snippet_path.read_text(encoding="utf-8")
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

        gbuffer_file = (repo_root / adapter.gbuffer_adapter) if (adapter and adapter.gbuffer_adapter) else None
        has_gbuffer_glsl = bool(gbuffer_file and gbuffer_file.is_file())
        targets = _select_hook_targets(rel, adapter) if adapter else []
        hooked = []
        for t in targets:
            key = root.rstrip("/") + "/" + t
            try:
                src = files[key].decode("utf-8")
            except UnicodeDecodeError:
                continue
            new, changed = inject_lighting_hook(src, define_composite=has_gbuffer_glsl)
            if changed:
                files[key] = new.encode("utf-8")
                hooked.append(t)
        hook_key = root.rstrip("/") + "/softraced/sr_compat_hook.glsl"
        if targets:
            if has_gbuffer_glsl:
                files[hook_key] = gbuffer_file.read_bytes()
            elif hook_key not in files:
                files[hook_key] = (
                    "// Softraced Compatibility Engine composite hook.\n"
                    "// Intentionally empty until a family G-buffer adapter maps depth, normals and albedo\n"
                    "// into the Softraced ABI and defines SR_COMPAT_COMPOSITE. The original lighting is untouched.\n"
                ).encode("utf-8")
        result["actions"].append({"lightingHook": hooked, "candidates": targets,
                                  "gbufferAdapter": adapter.gbuffer_adapter if adapter else None})

        if adapter and adapter.composite_call:
            cc_files = adapter.composite_call.get("files", [])
            anchor = adapter.composite_call["anchor"]
            cc_snippet = adapter.composite_call["snippet"]
            cc_patched = []
            for rel_target in cc_files:
                if rel_target not in rel:
                    continue
                key = root.rstrip("/") + "/" + rel_target
                try:
                    src = files[key].decode("utf-8")
                except UnicodeDecodeError:
                    continue
                new_src, changed = inject_composite_call(src, anchor, cc_snippet)
                if changed:
                    files[key] = new_src.encode("utf-8")
                    cc_patched.append(rel_target)
            result["actions"].append({"compositeCall": cc_patched, "candidates": list(cc_files)})

        if adapter and adapter.gbuffer_adapter is None:
            result["warnings"].append("No G-buffer adapter for this family yet: resources are declared, but Softraced lighting is not composited.")
        if report["legacyGlsl120"]:
            result["warnings"].append("Legacy GLSL 120 pipeline: compute stages require Iris/Oculus compute support.")

    prior_remap = []
    if ledger_key in files:
        try:
            prior_remap = json.loads(files[ledger_key].decode("utf-8")).get("ssboRemapping", [])
        except (UnicodeDecodeError, json.JSONDecodeError):
            prior_remap = []
    ledger = {"schemaVersion": 1, "engine": ENGINE_VERSION, "family": result["family"],
              "adapter": result["adapter"], "adapterVersion": adapter.version if adapter else None,
              "gbufferAdapter": adapter.gbuffer_adapter if (adapter and not properties_only) else None,
              "propertiesOnly": properties_only,
              "ssboRemapping": applied_remap or prior_remap}
    if adapter is not None and adapter.profile:
        ledger["profile"] = adapter.profile
    files[ledger_key] = (json.dumps(ledger, indent=2, sort_keys=True) + "\n").encode("utf-8")
    line_profile = rewrite_line_program_core_profile(files, root)
    if line_profile:
        result["actions"].append({"lineProgramCoreProfile": line_profile})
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
            declared[int(m.group(2))].append(int(m.group(4)) if m.group(4) else None)
    missing = [i for i in ABI_BUFFERS if i not in declared]
    checks["sevenSsboSlots"] = not missing
    if missing:
        errors.append("missing bufferObject slots: " + ", ".join(map(str, missing)))
    bad_sizes = {i: [s for s in declared[i] if s not in ABI_BUFFERS[i]] for i in ABI_BUFFERS if i in declared}
    bad_sizes = {i: v for i, v in bad_sizes.items() if v}
    checks["ssboSizesMatchAbi"] = not bad_sizes
    if bad_sizes:
        errors.append("bufferObject sizes outside the Softraced ABI: " + json.dumps({str(k): v for k, v in bad_sizes.items()}))

    # Check that no shaderpack-owned GLSL std430/std140 binding still occupies ABI slots 2..8.
    own_native = "softraced_integration.json" in rel or any("Softraced_" in n for n in rel)
    if not own_native:
        sources = {n: _decode(b) for n, b in rel.items() if PurePosixPath(n).suffix.lower() in tool.SHADERS}
        glsl_b = glsl_buffer_bindings(sources)
        foreign_glsl = {k: v for k, v in glsl_b.items() if k in ABI_BUFFERS}
        checks["noForeignGlslBindingsInAbiSlots"] = not foreign_glsl
        if foreign_glsl:
            errors.append("shaderpack GLSL std430/std140 bindings still occupy Softraced ABI slots: " +
                          json.dumps({str(k): v[:4] for k, v in sorted(foreign_glsl.items())}))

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

    image_defs = collections.defaultdict(set)
    for line in norm.split("\n"):
        m = IMAGE_LINE_RE.match(line)
        if m and not line.strip().startswith("#"):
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
    unbalanced_comp = []
    for name, data in rel.items():
        if PurePosixPath(name).suffix.lower() in tool.SHADERS or name.endswith(".fsh"):
            t = _decode(data)
            if t.count(SOURCE_BEGIN) != t.count(SOURCE_END) or t.count(SOURCE_BEGIN) > 1:
                unbalanced.append(name)
            if t.count(COMPOSITE_BEGIN) != t.count(COMPOSITE_END) or t.count(COMPOSITE_BEGIN) > 1:
                unbalanced_comp.append(name)
    checks["balancedSourceMarkers"] = not unbalanced
    if unbalanced:
        errors.append("unbalanced Softraced source markers: " + ", ".join(unbalanced[:8]))
    checks["balancedCompositeMarkers"] = not unbalanced_comp
    if unbalanced_comp:
        errors.append("unbalanced Softraced composite markers: " + ", ".join(unbalanced_comp[:8]))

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
    p.add_argument("source", type=Path, help="Shaderpack ZIP or folder (EuphoriaPatcher output folders are accepted)")
    p = sub.add_parser("adapt", help="Adapt a shaderpack into a separate output ZIP")
    p.add_argument("source", type=Path)
    p.add_argument("--output", required=True, type=Path)
    p.add_argument("--family", choices=FAMILIES)
    p.add_argument("--properties-only", action="store_true")
    p.add_argument("--remap-ssbo", action="store_true",
                   help="Relocate colliding shaderpack-owned SSBOs off Softraced ABI slots 2..8 to free slots")
    p.add_argument("--prefer-low-slots", action="store_true",
                   help="Prefer free low SSBO slots (0..1, Oculus-compatible) before 9..15 when remapping")
    p.add_argument("--euphoria-safe", action="store_true",
                   help="Refuse to adapt an unpatched base Complementary archive (EuphoriaPatcher verifies it); "
                        "adapt the generated 'Complementary... + EuphoriaPatches_...' pack instead")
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
            result = adapt_pack(args.source, args.output, repo_root, args.family,
                                args.properties_only, remap_ssbo=args.remap_ssbo,
                                prefer_low_slots=args.prefer_low_slots,
                                euphoria_safe=args.euphoria_safe)
            print(json.dumps(result, indent=2))
            return 0 if result["validation"]["ok"] or result["family"] == "derivative_family" else 1
        result = validate_pack(args.source, repo_root)
        if args.idempotency_check:
            import tempfile
            with tempfile.TemporaryDirectory() as tmp:
                again = Path(tmp) / "again.zip"
                try:
                    adapt_pack(args.source, again, repo_root)
                    a, _ = _pack_files(args.source)[:2]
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
