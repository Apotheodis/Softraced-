#!/usr/bin/env python3
"""Inspect and safely patch Iris/Oculus shaderpack ZIPs for Softraced."""
from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
import os
import re
import sys
import tempfile
import zipfile
from collections import OrderedDict
from pathlib import Path, PurePosixPath

SCHEMA = 1
MAX_ARCHIVE = 512 * 1024 * 1024
MAX_ENTRY = 64 * 1024 * 1024
MAX_RATIO = 1000
SHADERS = {".vsh", ".fsh", ".csh", ".vert", ".frag", ".comp", ".glsl", ".inc",
           ".geom", ".tesc", ".tese", ".tcs", ".tes"}


class PatchError(Exception):
    pass


def safe_name(name: str) -> str:
    name = name.replace("\\", "/")
    path = PurePosixPath(name)
    parts = name.rstrip("/").split("/")
    if (not name or name.startswith("/") or path.is_absolute() or not parts
            or any(part in ("", ".", "..") for part in parts) or ":" in parts[0]):
        raise PatchError(f"Unsafe ZIP path: {name!r}")
    return name


def read_zip(path: Path):
    if not path.is_file() or not zipfile.is_zipfile(path):
        raise PatchError(f"Not a readable ZIP archive: {path}")
    files, infos, total = OrderedDict(), {}, 0
    try:
        with zipfile.ZipFile(path) as archive:
            for info in archive.infolist():
                name = safe_name(info.filename)
                if name in infos:
                    raise PatchError(f"Duplicate ZIP entry: {name}")
                mode = (info.external_attr >> 16) & 0xFFFF
                if mode & 0o170000 == 0o120000:
                    raise PatchError(f"Symbolic links are not supported: {name}")
                if info.file_size > MAX_ENTRY:
                    raise PatchError(f"ZIP entry exceeds size limit: {name}")
                if info.file_size and (not info.compress_size or info.file_size / info.compress_size > MAX_RATIO):
                    raise PatchError(f"Suspicious compression ratio: {name}")
                total += info.file_size
                if total > MAX_ARCHIVE:
                    raise PatchError("Archive exceeds expanded-size safety limit")
                infos[name] = info
                if not info.is_dir():
                    files[name] = archive.read(info)
    except (OSError, zipfile.BadZipFile, RuntimeError) as exc:
        raise PatchError(f"Cannot read ZIP archive: {exc}") from exc
    return files, infos


def shader_root(names):
    roots = set()
    for name in names:
        parts = PurePosixPath(name).parts
        for i in range(len(parts) - 1):
            if parts[i:i + 2] == ("shaders", "shaders.properties"):
                roots.add("/".join(parts[:i + 1]))
    if len(roots) != 1:
        raise PatchError("Expected exactly one shaders/shaders.properties root")
    return next(iter(roots))


def relpath(name, root):
    prefix = root.rstrip("/") + "/"
    return name[len(prefix):] if name.startswith(prefix) else None


def rename_glsl_identifier(source: str, old: str, new: str) -> tuple[str, int]:
    """Rename a GLSL identifier outside comments/strings and preserve layout(packed)."""
    if not all(isinstance(x, str) and re.fullmatch(r"[A-Za-z_]\w*", x) for x in (old, new)) or old == new:
        raise PatchError("rename_glsl_identifier requires distinct GLSL identifiers")
    output, i, count = [], 0, 0
    layout_stack: list[bool] = []
    layout_pending = False
    while i < len(source):
        if source.startswith("//", i):
            end = source.find("\n", i)
            if end < 0:
                output.append(source[i:])
                break
            output.append(source[i:end + 1])
            i = end + 1
            continue
        if source.startswith("/*", i):
            end = source.find("*/", i + 2)
            end = len(source) if end < 0 else end + 2
            output.append(source[i:end])
            i = end
            continue
        ch = source[i]
        if ch.isspace():
            output.append(ch)
            i += 1
            continue
        if ch in ("'", '"'):
            quote = ch
            end = i + 1
            while end < len(source):
                if source[end] == "\\":
                    end += 2
                    continue
                if source[end] == quote:
                    end += 1
                    break
                end += 1
            output.append(source[i:end])
            i = end
            layout_pending = False
            continue
        if ch.isascii() and (ch.isalpha() or ch == "_"):
            end = i + 1
            while end < len(source) and source[end].isascii() and (source[end].isalnum() or source[end] == "_"):
                end += 1
            token = source[i:end]
            if token == "layout":
                layout_pending = True
                output.append(token)
            else:
                if token == old and not any(layout_stack):
                    output.append(new)
                    count += 1
                else:
                    output.append(token)
                if layout_pending:
                    layout_pending = False
            i = end
            continue
        if ch == "(":
            layout_stack.append(layout_pending)
            layout_pending = False
        elif ch == ")":
            if layout_stack:
                layout_stack.pop()
            layout_pending = False
        else:
            layout_pending = False
        output.append(ch)
        i += 1
    return "".join(output), count


def pack_path(root, relative):
    name = safe_name(relative)
    if name.startswith(root + "/"):
        raise PatchError("Patch paths must be relative to shaders/")
    return root.rstrip("/") + "/" + name


def load_patch(path: Path):
    try:
        patch = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise PatchError(f"Cannot read patch manifest {path}: {exc}") from exc
    if not isinstance(patch, dict) or patch.get("schemaVersion") != SCHEMA:
        raise PatchError(f"Unsupported patch schema: {path}")
    if not isinstance(patch.get("id"), str) or not re.fullmatch(r"[A-Za-z0-9._-]{3,160}", patch["id"]):
        raise PatchError(f"Invalid patch id: {path}")
    if not isinstance(patch.get("version"), str) or not isinstance(patch.get("operations"), list) or not patch["operations"]:
        raise PatchError(f"Patch needs version and non-empty operations: {path}")
    return patch


def ledger(files, root):
    key = root.rstrip("/") + "/softraced-patches.json"
    if key not in files:
        return key, {"schemaVersion": SCHEMA, "patches": []}
    try:
        value = json.loads(files[key].decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise PatchError("Existing softraced-patches.json is malformed") from exc
    if not isinstance(value, dict) or value.get("schemaVersion") != SCHEMA or not isinstance(value.get("patches"), list):
        raise PatchError("Existing softraced-patches.json has an unsupported schema")
    return key, value


def check_match(patch, files, root):
    rules = patch.get("match", {})
    if not isinstance(rules, dict):
        raise PatchError("match must be an object")
    names = {relpath(name, root): data for name, data in files.items() if relpath(name, root) is not None}
    if any(not any(fnmatch.fnmatchcase(name, pat) for name in names) for pat in rules.get("requiredFiles", [])):
        return False
    results = []
    for rule in rules.get("text", []):
        if not isinstance(rule, dict):
            raise PatchError("match.text entries must be objects")
        matched = False
        for name, raw in names.items():
            if not fnmatch.fnmatchcase(name, rule.get("glob", "**/*")):
                continue
            try:
                text = raw.decode("utf-8")
            except UnicodeDecodeError:
                continue
            if rule.get("regex") is not None and re.search(rule["regex"], text):
                matched = True
            if rule.get("contains") is not None and rule["contains"] in text:
                matched = True
            if rule.get("identifier") is not None:
                _, identifier_count = rename_glsl_identifier(text, rule["identifier"], "__sr_patch_match__")
                matched = matched or identifier_count > 0
            if matched:
                break
        results.append(matched)
    mode = rules.get("textMode", "all")
    if mode not in ("all", "any"):
        raise PatchError("match.textMode must be 'all' or 'any'")
    return (all(results) if mode == "all" else any(results)) if results else True


def selected(files, root, patterns, shader_only):
    out = []
    for name in files:
        rel = relpath(name, root)
        if rel is None or not any(fnmatch.fnmatchcase(rel, p) for p in patterns):
            continue
        if shader_only and PurePosixPath(rel).suffix.lower() not in SHADERS:
            continue
        out.append((name, rel))
    return out


def apply_operation(op, files, root, repo_root):
    kind = op.get("type")
    if kind in ("rename_identifier", "rename_glsl_identifier", "replace_text", "regex_replace", "insert_after", "insert_before"):
        patterns = op.get("globs", ["**/*"])
        targets = selected(files, root, patterns, kind in ("rename_identifier", "rename_glsl_identifier", "regex_replace"))
        total = 0
        for name, rel in targets:
            try:
                text = files[name].decode("utf-8")
            except UnicodeDecodeError:
                continue
            updated, count = text, 0
            if kind in ("rename_identifier", "rename_glsl_identifier"):
                a, b = op.get("from"), op.get("to")
                if kind == "rename_glsl_identifier":
                    updated, count = rename_glsl_identifier(text, a, b)
                else:
                    if not all(isinstance(x, str) and re.fullmatch(r"[A-Za-z_]\w*", x) for x in (a, b)) or a == b:
                        raise PatchError("rename_identifier requires distinct GLSL identifiers")
                    updated, count = re.subn(rf"(?<![A-Za-z0-9_]){re.escape(a)}(?![A-Za-z0-9_])", b, text)
            elif kind == "replace_text":
                old, new = op.get("old"), op.get("new")
                if not isinstance(old, str) or not old or not isinstance(new, str):
                    raise PatchError("replace_text needs non-empty old and string new")
                count, updated = text.count(old), text.replace(old, new)
            elif kind == "regex_replace":
                try:
                    updated, count = re.subn(op["regex"], op.get("replacement", ""), text,
                                             count=int(op.get("maxReplacements", 0)))
                except (KeyError, re.error, TypeError, ValueError) as exc:
                    raise PatchError(f"Invalid regex_replace: {exc}") from exc
            else:
                anchor, block = op.get("anchor"), op.get("text")
                if not isinstance(anchor, str) or not anchor or not isinstance(block, str):
                    raise PatchError(f"{kind} needs anchor and text")
                if block in text:
                    continue
                count = text.count(anchor)
                expected = int(op.get("expectedMatches", 1))
                if count != expected:
                    raise PatchError(f"{rel}: expected {expected} anchor(s), found {count}")
                updated = text.replace(anchor, anchor + block if kind == "insert_after" else block + anchor)
            minimum = int(op.get("minimumMatches", 0 if kind.startswith("insert_") else 1))
            if count < minimum:
                raise PatchError(f"{rel}: {kind} matched {count}; minimum is {minimum}")
            if updated != text:
                files[name] = updated.encode("utf-8")
                total += count
        if kind in ("rename_identifier", "rename_glsl_identifier", "replace_text", "regex_replace") and total < int(op.get("minimumMatches", 1)):
            raise PatchError(f"{kind} matched only {total} token(s)")
        return total

    if kind == "add_file":
        target, content = pack_path(root, op.get("path", "")), op.get("content")
        if not isinstance(content, str):
            raise PatchError("add_file needs string content")
        data = content.encode("utf-8")
        if target in files:
            if files[target] != data:
                raise PatchError(f"Refusing to overwrite existing file: {op['path']}")
            return 0
        files[target] = data
        return 1

    if kind == "replace_file":
        source = (repo_root / op.get("source", "")).resolve()
        try:
            source.relative_to(repo_root.resolve())
        except ValueError as exc:
            raise PatchError("replace_file source escapes repository") from exc
        if not source.is_file() or source.stat().st_size > MAX_ENTRY:
            raise PatchError(f"Invalid replace_file source: {source}")
        expected = op.get("expectedSha256")
        if not isinstance(expected, str) or not re.fullmatch(r"[0-9a-f]{64}", expected):
            raise PatchError("replace_file requires a lowercase expectedSha256")
        target = pack_path(root, op.get("path", ""))
        if target not in files:
            raise PatchError(f"replace_file target does not exist: {op.get('path')}")
        current = hashlib.sha256(files[target]).hexdigest()
        replacement = source.read_bytes()
        replacement_hash = hashlib.sha256(replacement).hexdigest()
        if current == replacement_hash:
            return 0
        if current != expected:
            raise PatchError(f"{op.get('path')}: source signature changed (expected {expected}, found {current}); refusing replacement")
        files[target] = replacement
        return 1

    if kind == "copy_file":
        source = (repo_root / op.get("source", "")).resolve()
        try:
            source.relative_to(repo_root.resolve())
        except ValueError as exc:
            raise PatchError("copy_file source escapes repository") from exc
        if not source.is_file() or source.stat().st_size > MAX_ENTRY:
            raise PatchError(f"Invalid copy_file source: {source}")
        target, data = pack_path(root, op.get("path", "")), source.read_bytes()
        if target in files and files[target] != data:
            raise PatchError(f"Refusing to overwrite existing file: {op['path']}")
        if target in files:
            return 0
        files[target] = data
        return 1

    if kind == "inject_properties":
        target = pack_path(root, op.get("path", "shaders.properties"))
        if target not in files:
            raise PatchError(f"inject_properties target does not exist: {op.get('path', 'shaders.properties')}")
        snippet = op.get("text")
        if snippet is None:
            source = (repo_root / op.get("source", "")).resolve()
            try:
                source.relative_to(repo_root.resolve())
            except ValueError as exc:
                raise PatchError("inject_properties source escapes repository") from exc
            if not source.is_file() or source.stat().st_size > MAX_ENTRY:
                raise PatchError(f"Invalid inject_properties source: {source}")
            snippet = source.read_text(encoding="utf-8")
        if not isinstance(snippet, str):
            raise PatchError("inject_properties needs a string text or a snippet source")
        try:
            text = files[target].decode("utf-8")
        except UnicodeDecodeError as exc:
            raise PatchError("Cannot decode shaders.properties as UTF-8") from exc
        updated, count = inject_softraced_properties(text, snippet)
        if updated != text:
            files[target] = updated.encode("utf-8")
        return count

    if kind == "append_text":
        target, block = pack_path(root, op.get("path", "")), op.get("text")
        if target not in files or not isinstance(block, str):
            raise PatchError("append_text needs an existing path and string text")
        text = files[target].decode("utf-8")
        if block in text:
            return 0
        files[target] = (text + ("" if text.endswith("\n") else "\n") + block).encode("utf-8")
        return 1
    raise PatchError(f"Unsupported operation: {kind!r}")


PROPERTIES_BEGIN = "# BEGIN SOFTRACED PROPERTIES"
PROPERTIES_END = "# END SOFTRACED PROPERTIES"
OPTIONAL_FEATURES_RE = re.compile(r"^([ \t]*iris\.features\.optional[ \t]*=[ \t]*)(.*?)([ \t]*)$")
BUFFER_DECL_RE = re.compile(r"^[ \t]*bufferObject\.(\d+)[ \t]*=")
IMAGE_DECL_RE = re.compile(r"^[ \t]*(image\.[A-Za-z_]\w*)[ \t]*=")
PROGRAM_DECL_RE = re.compile(r"^[ \t]*(program\.(?:(?:world-?\d+)/)?[A-Za-z0-9_]+\.enabled)[ \t]*=")


def detect_newline(text: str) -> str:
    """Return the dominant line ending of a properties file (CRLF, CR or LF)."""
    crlf = text.count("\r\n")
    cr = text.count("\r") - crlf
    lf = text.count("\n") - crlf
    if crlf and crlf >= lf and crlf >= cr:
        return "\r\n"
    if cr and cr > lf:
        return "\r"
    return "\n"


def normalize_newlines(text: str) -> str:
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _properties_key(line: str):
    """Return a stable key for a declaration line, or None for comments/directives/blank lines."""
    stripped = line.strip()
    if not stripped or stripped.startswith("#"):
        return None
    for regex, prefix in ((BUFFER_DECL_RE, "bufferObject."), (IMAGE_DECL_RE, ""), (PROGRAM_DECL_RE, "")):
        m = regex.match(line)
        if m:
            return prefix + m.group(1)
    return None


def inject_softraced_properties(text: str, snippet: str) -> tuple[str, int]:
    """Inject Softraced shaders.properties declarations idempotently.

    The snippet's first declaration line must be ``iris.features.optional = ...``; the
    remaining lines are the Softraced resource/program block appended to the file.
    Existing ``iris.features.optional`` declarations are merged (missing feature tokens
    appended) instead of duplicated. The block is appended between marker comments and
    skipped when the markers, or every declaration it contains, are already present.
    The file's own line ending style is preserved and the result always ends with a
    newline, so CRLF packs and packs without a trailing newline are handled cleanly.
    """
    newline = detect_newline(text)
    body = normalize_newlines(text)
    lines = normalize_newlines(snippet).split("\n")
    feature_index = next((i for i, l in enumerate(lines)
                          if OPTIONAL_FEATURES_RE.match(l) and not l.strip().startswith("#")), None)
    if feature_index is None:
        raise PatchError("Softraced properties snippet must declare iris.features.optional")
    wanted = OPTIONAL_FEATURES_RE.match(lines[feature_index]).group(2).split()
    block = lines[feature_index + 1:]
    while block and not block[0].strip():
        block.pop(0)
    while block and not block[-1].strip():
        block.pop()
    if not block:
        raise PatchError("Softraced properties snippet has no resource declarations")

    changed = 0
    out = body.split("\n")
    if body.endswith("\n"):
        out.pop()

    # 1) iris.features.optional: merge into existing declaration(s) or add one at the top.
    existing = [i for i, l in enumerate(out)
                if not l.strip().startswith("#") and OPTIONAL_FEATURES_RE.match(l)]
    if existing:
        present = set()
        for i in existing:
            present.update(OPTIONAL_FEATURES_RE.match(out[i]).group(2).split())
        missing = [f for f in wanted if f not in present]
        if missing:
            i = existing[0]
            m = OPTIONAL_FEATURES_RE.match(out[i])
            value = m.group(2)
            out[i] = m.group(1) + ((value + " ") if value else "") + " ".join(missing) + m.group(3)
            changed += 1
    else:
        out.insert(0, "iris.features.optional = " + " ".join(wanted))
        changed += 1

    # 2) Resource/program block.
    stripped = [l.strip() for l in out]
    has_markers = PROPERTIES_BEGIN in stripped and PROPERTIES_END in stripped
    declared = {k for k in (_properties_key(l) for l in out) if k}
    block_keys = {k for k in (_properties_key(l) for l in block) if k}
    block_text = "\n".join(l.strip() for l in block)
    already = has_markers or bool(block_keys and block_keys <= declared) or block_text in "\n".join(stripped)
    if not already:
        if out and out[-1].strip():
            out.append("")
        out.extend([PROPERTIES_BEGIN] + block + [PROPERTIES_END])
        changed += 1

    result = "\n".join(out) + "\n"
    if newline != "\n":
        result = result.replace("\n", newline)
    if result == text:
        return text, 0
    return result, changed


def apply_patch(files, root, patch, repo_root):
    key, state = ledger(files, root)
    if any(isinstance(x, dict) and x.get("id") == patch["id"] for x in state["patches"]):
        return 0, True
    if not check_match(patch, files, root):
        raise PatchError(f"Pack does not match patch signature: {patch['id']}")
    total = 0
    for op in patch["operations"]:
        if not isinstance(op, dict):
            raise PatchError("Patch operations must be objects")
        total += apply_operation(op, files, root, repo_root)
    state["patches"].append({"id": patch["id"], "version": patch["version"],
                             "description": str(patch.get("description", ""))})
    files[key] = (json.dumps(state, indent=2, sort_keys=True) + "\n").encode("utf-8")
    return total, False


def sha256(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def inspect_pack(path):
    files, _ = read_zip(path)
    root = shader_root(list(files))
    props = files[root + "/shaders.properties"].decode("utf-8", errors="replace")
    rel = {relpath(n, root): b for n, b in files.items() if relpath(n, root) is not None}
    shader = {n: b.decode("utf-8", errors="replace") for n, b in rel.items()
              if PurePosixPath(n).suffix.lower() in SHADERS}
    signals = {
        "reserved_packed_identifier": sum(rename_glsl_identifier(t, "packed", "__sr_patch_match__")[1] for t in shader.values()),
        "legacy_texture2D": sum(len(re.findall(r"\btexture2D\s*\(", t)) for t in shader.values()),
        "compatibility_profile": sum(len(re.findall(r"(?m)^\s*#version\s+\d+\s+compatibility\b", t)) for t in shader.values()),
        "ftransform": sum(len(re.findall(r"\bftransform\s*\(", t)) for t in shader.values()),
    }
    compute_files = sorted(n for n in shader if PurePosixPath(n).suffix.lower() in (".csh", ".comp"))
    wrapper_files = sorted(n for n in shader if re.fullmatch(r"(?:world-?\d+/)?deferred\d+_[a-z]\.csh", n))
    programs = sorted({PurePosixPath(n).stem for n in wrapper_files})
    integration_terms = ("softraced", "photonics", "voxel", "restir", "svgf")
    integration_files = sorted(n for n in shader if any(term in n.lower() for term in integration_terms))[:160]
    property_features = re.findall(r"(?m)^\s*(?:iris\.features\.(?:required|optional)|program\.[^=]*deferred4_[a-z][^=]*)\s*=.*$", props)
    return {"archive": str(path), "sha256": sha256(path), "shaderRoot": root,
            "shaderFileCount": len(shader),
            "computeShaderCount": len(compute_files),
            "computeShaderFiles": compute_files[:160],
            "deferredComputeWrappers": programs,
            "deferredComputeWrapperFiles": wrapper_files,
            "integrationRelatedFiles": integration_files,
            "bufferObjectDeclarations": re.findall(r"(?m)^\s*bufferObject\.\d+\s*=.*$", props),
            "shaderPropertyFeatureLines": property_features[:120],
            "compatibilitySignals": signals, "hasSoftracedManifest": "softraced_integration.json" in rel,
            "warning": "Structural inspection only; this does not prove shader compilation, activation, visual correctness, or stability."}


def write_zip(output, files, infos, comment=b""):
    output.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=output.name + ".", suffix=".tmp", dir=output.parent)
    os.close(fd)
    try:
        with zipfile.ZipFile(tmp, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
            archive.comment = comment
            for name, data in files.items():
                old = infos.get(name)
                info = zipfile.ZipInfo(name, old.date_time if old else (1980, 1, 1, 0, 0, 0))
                if old:
                    info.comment, info.extra = old.comment, old.extra
                    info.external_attr, info.internal_attr = old.external_attr, old.internal_attr
                    info.create_system = old.create_system
                else:
                    info.external_attr = 0o100644 << 16
                archive.writestr(info, data)
            for name, old in infos.items():
                if old.is_dir() and name not in files:
                    archive.writestr(old, b"")
        os.replace(tmp, output)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def patch_archive(source, output, patch_paths, repo_root, automatic=False):
    if source.resolve() == output.resolve():
        raise PatchError("Input and output must differ; the original shaderpack is never overwritten")
    files, infos = read_zip(source)
    root = shader_root(list(files))
    applied, skipped, unmatched = [], [], []
    for path in patch_paths:
        patch = load_patch(path)
        _, state = ledger(files, root)
        if any(isinstance(x, dict) and x.get("id") == patch["id"] for x in state["patches"]):
            skipped.append({"id": patch["id"], "changedItems": 0})
            continue
        if not check_match(patch, files, root):
            if automatic:
                unmatched.append(patch["id"])
                continue
            raise PatchError(f"Pack does not match patch signature: {patch['id']}")
        count, _ = apply_patch(files, root, patch, repo_root)
        applied.append({"id": patch["id"], "changedItems": count})
    if automatic and not applied and not skipped:
        raise PatchError("No built-in automatic repair matched this shaderpack")
    write_zip(output, files, infos, zipfile.ZipFile(source).comment if False else b"")
    read_zip(output)
    return {"source": str(source), "output": str(output), "sourceSha256": sha256(source),
            "outputSha256": sha256(output), "applied": applied, "alreadyApplied": skipped, "notMatched": unmatched}


def builtins(repo_root):
    folder = repo_root / "shaderpacks" / "patches"
    if not folder.is_dir():
        return []
    found = []
    for p in sorted(folder.rglob("*.json")):
        try:
            raw = json.loads(p.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            raw = None
        if isinstance(raw, dict) and raw.get("kind") == "pipeline-adapter":
            continue  # compatibility-engine adapter manifests are not patch manifests
        if load_patch(p).get("automatic") is True:
            found.append(p)
    return found


def main(argv=None):
    parser = argparse.ArgumentParser(description="Inspect and safely patch Iris/Oculus shaderpacks for Softraced.")
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("inspect", help="Inspect shaderpack ZIP structure and common GLSL issues")
    p.add_argument("source", type=Path)
    p = sub.add_parser("apply", help="Apply one or more JSON patch manifests to a separate output ZIP")
    p.add_argument("source", type=Path); p.add_argument("--patch", action="append", required=True, type=Path)
    p.add_argument("--output", required=True, type=Path)
    p = sub.add_parser("auto", help="Apply matching built-in automatic repair patches")
    p.add_argument("source", type=Path); p.add_argument("--output", required=True, type=Path)
    p = sub.add_parser("template", help="Create a starter JSON patch manifest")
    p.add_argument("output", type=Path)
    args = parser.parse_args(argv)
    root = Path(__file__).resolve().parents[1]
    try:
        if args.command == "inspect":
            print(json.dumps(inspect_pack(args.source), indent=2)); return 0
        if args.command == "template":
            if args.output.exists():
                raise PatchError(f"Refusing to overwrite template: {args.output}")
            args.output.parent.mkdir(parents=True, exist_ok=True)
            value = {"schemaVersion": 1, "id": "org.example.shaderpack-fix", "version": "1.0.0",
                     "description": "Describe the exact source signature and adaptation.",
                     "automatic": False, "match": {"requiredFiles": ["shaders.properties"], "textMode": "all", "text": []},
                     "operations": [{"type": "replace_text", "globs": ["**/*.csh"], "old": "exact old source",
                                     "new": "replacement source", "minimumMatches": 1}]}
            args.output.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")
            print(f"Created patch template: {args.output}"); return 0
        patches = args.patch if args.command == "apply" else builtins(root)
        if not patches:
            raise PatchError("No automatic patches are available; use apply --patch with a pack-specific manifest")
        result = patch_archive(args.source, args.output, patches, root, automatic=args.command == "auto")
        print(json.dumps(result, indent=2)); return 0
    except (PatchError, OSError) as exc:
        print(f"Softraced shaderpack tool: {exc}", file=sys.stderr); return 2


if __name__ == "__main__":
    raise SystemExit(main())
