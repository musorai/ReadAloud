# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only
"""Generate a reviewed original-file manifest or apply its SPDX headers."""
import argparse, fnmatch, hashlib, json, os, re, sys
from pathlib import Path, PurePosixPath
LICENSE = "AGPL-3.0-only"
MANIFEST = "tools/spdx-original-files.json"
SUFFIXES = frozenset({".kt", ".kts", ".java", ".py", ".xml"})
SKIP_DIRS = frozenset({".git", ".gradle", ".idea", "build", "bin", "dist", "node_modules", "target"})
UPSTREAM = re.compile(
    r"GNU GENERAL PUBLIC LICENSE|\bGPL-[23](?:\.0)?|MIT License|Permission is hereby granted, free of charge|"
    r"Redistribution and use in source|BSD-[23]-Clause|Apache License|\bLirelle\b|\bAbsorb\b|ported from|derived from",
    re.IGNORECASE)
PLACEHOLDER = re.compile(r"<(?:holder|years)>|YOUR_NAME|COPYRIGHT_HOLDER", re.IGNORECASE)
def copyright_text(holder, years): return "Copyright (c) {} {}".format(years, holder)
def _prologue(text):
    """Return leading comments, not license-like strings later in test code."""
    lines = []
    in_block = False
    for line in text.splitlines():
        stripped = line.strip()
        if in_block:
            lines.append(line)
            if "*/" in stripped or "-->" in stripped:
                in_block = False
            continue
        if not stripped or stripped.startswith(("#", "//", "<?xml")):
            lines.append(line)
        elif stripped.startswith(("/*", "<!--")):
            lines.append(line)
            in_block = not ("*/" in stripped or "-->" in stripped)
        else:
            break
    return "\n".join(lines)
def has_grant(text, holder, years):
    prologue = _prologue(text)
    return LICENSE in prologue and copyright_text(holder, years) in prologue
def is_upstream(text):
    prologue = _prologue(text)
    if UPSTREAM.search(prologue):
        return True
    identifiers = re.findall(r"SPDX-License-Identifier:\s*([^\s*]+)", prologue)
    return any(identifier != LICENSE for identifier in identifiers)
def _header(text, relative, holder, years):
    suffix = PurePosixPath(relative).suffix
    newline = "\r\n" if "\r\n" in text else "\n"
    copyright_line = "SPDX-FileCopyrightText: " + copyright_text(holder, years)
    if suffix == ".xml":
        lines = ["<!-- " + copyright_line + " -->", "<!-- SPDX-License-Identifier: " + LICENSE + " -->"]
    else:
        marker = "#" if suffix == ".py" else "//"
        lines = [marker + " " + copyright_line, marker + " SPDX-License-Identifier: " + LICENSE]
    position = 1 if text.startswith("\ufeff") else 0
    if suffix == ".py" and text.startswith("#!", position):
        end = text.find("\n", position)
        position = len(text) if end < 0 else end + 1
    elif suffix == ".xml" and text.startswith("<?xml", position):
        end = text.find("?>", position)
        if end >= 0:
            position = end + 2
            if text.startswith("\r\n", position):
                position += 2
            elif text.startswith("\n", position):
                position += 1
    return position, newline.join(lines) + newline + newline
def add_header(payload, relative, holder, years):
    """Insert one header, preserving every non-header byte and all upstream notices."""
    text = payload.decode("utf-8")
    if is_upstream(text) or "SPDX-License-Identifier:" in _prologue(text):
        return payload
    position, header = _header(text, relative, holder, years)
    return (text[:position] + header + text[position:]).encode("utf-8")
def content_hash(payload, relative, holder, years):
    """Hash bytes with only this tool's exact inserted header removed."""
    text = payload.decode("utf-8")
    position, header = _header(text, relative, holder, years)
    if text.startswith(header, position):
        text = text[:position] + text[position + len(header):]
    return hashlib.sha256(text.encode("utf-8")).hexdigest()
def source_files(root):
    """Yield supported UTF-8 text files, pruning build and binary outputs."""
    for directory, directories, names in os.walk(str(root)):
        directories[:] = sorted(d for d in directories if d not in SKIP_DIRS)
        for name in sorted(names):
            path = Path(directory) / name
            relative = path.relative_to(root).as_posix()
            if path.is_symlink() or PurePosixPath(relative).suffix not in SUFFIXES:
                continue
            try:
                payload = path.read_bytes()
                payload.decode("utf-8")
            except (OSError, UnicodeError):
                continue
            yield relative, payload
def reuse_patterns(root):
    """Read path arrays from REUSE annotations without a TOML dependency."""
    try:
        document = (root / "REUSE.toml").read_text(encoding="utf-8")
    except OSError:
        return []
    patterns = []
    for block in document.split("[[annotations]]")[1:]:
        match = re.search(r"(?ms)^path\s*=\s*(\[.*?\])", block)
        if (match and re.search(r"(?m)^SPDX-License-Identifier\s*=\s*\"\S+\"", block) and
                re.search(r"(?m)^SPDX-FileCopyrightText\s*=\s*\"\S[^\"]*\"", block)):
            patterns.extend(re.findall(r'"([^"\n]+)"', match.group(1)))
    return patterns
def discover_originals(root, holder, years):
    annotated = reuse_patterns(root)
    originals = []
    for relative, payload in source_files(root):
        text = payload.decode("utf-8")
        if is_upstream(text) or any(fnmatch.fnmatchcase(relative, p) for p in annotated):
            continue
        originals.append(relative)
    return sorted(originals)
def build_manifest(root, holder, years):
    files = []
    for relative in discover_originals(root, holder, years):
        original = (root / relative).read_bytes()
        before = content_hash(original, relative, holder, years)
        after = content_hash(add_header(original, relative, holder, years), relative, holder, years)
        files.append({"path": relative, "before_sha256": before, "after_sha256": after})
    return {"version": 1, "holder": holder, "years": years, "license": LICENSE, "files": files}
def validate_manifest(document):
    errors = []
    if not isinstance(document, dict) or document.get("version") != 1:
        return ["manifest version must be 1"]
    if document.get("license") != LICENSE: errors.append("manifest license must be " + LICENSE)
    holder, years = document.get("holder"), document.get("years")
    if not isinstance(holder, str) or not holder.strip() or PLACEHOLDER.search(holder):
        errors.append("manifest holder is empty or a placeholder")
    if not isinstance(years, str) or not re.fullmatch(r"[0-9]{4}", years):
        errors.append("manifest years must be one four-digit year")
    entries = document.get("files")
    if not isinstance(entries, list): return errors + ["manifest files must be a list"]
    paths = []
    for entry in entries:
        if not isinstance(entry, dict): errors.append("manifest entry must be an object"); continue
        relative = entry.get("path", "")
        if not isinstance(relative, str): errors.append("manifest path must be a string"); continue
        path = PurePosixPath(relative)
        if (not relative or relative.startswith("/") or ".." in path.parts or
                path.suffix not in SUFFIXES or re.search(r"[*?\[\]]", relative)):
            errors.append("unsafe or unsupported manifest path: " + str(relative))
        before, after = entry.get("before_sha256"), entry.get("after_sha256")
        if not isinstance(before, str) or not re.fullmatch(r"[0-9a-f]{64}", before):
            errors.append("invalid before SHA-256: " + str(relative))
        if before != after or not isinstance(after, str) or not re.fullmatch(r"[0-9a-f]{64}", after):
            errors.append("non-header before/after SHA-256 mismatch: " + str(relative))
        paths.append(relative)
    if paths != sorted(paths) or len(paths) != len(set(paths)): errors.append("manifest paths must be sorted and unique")
    return errors
def load_manifest(root):
    document = json.loads((root / MANIFEST).read_text(encoding="utf-8"))
    errors = validate_manifest(document)
    if errors: raise ValueError("; ".join(errors))
    return document
def apply_manifest(root, holder, years):
    """Validate every entry before writing any file; return changed relative paths."""
    document = load_manifest(root)
    if (document["holder"], document["years"]) != (holder, years):
        raise ValueError("holder/years do not match the reviewed manifest")
    changes = []
    for entry in document["files"]:
        relative = entry["path"]
        path = root / relative
        if path.is_symlink(): raise ValueError("refusing symbolic link: " + relative)
        original = path.read_bytes()
        if content_hash(original, relative, holder, years) != entry["after_sha256"]:
            raise ValueError("non-header bytes changed since manifest review: " + relative)
        updated = add_header(original, relative, holder, years)
        if not has_grant(updated.decode("utf-8"), holder, years):
            raise ValueError("missing original grant after insertion: " + relative)
        if updated != original: changes.append((path, updated, relative))
    for path, payload, _ in changes:
        path.write_bytes(payload)
    return [relative for _, _, relative in changes]
def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--holder", required=True)
    parser.add_argument("--years", required=True)
    parser.add_argument("--dry-run", action="store_true", help="write only the review manifest")
    args = parser.parse_args(argv)
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    try:
        if (not args.holder.strip() or PLACEHOLDER.search(args.holder) or
                not re.fullmatch(r"[0-9]{4}", args.years)):
            raise ValueError("holder/years must be literal and years must be four digits")
        if args.dry_run:
            document = build_manifest(root, args.holder, args.years)
            destination = root / MANIFEST
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8")
            print("Dry-run manifest records {} original files; no headers applied.".format(len(document["files"])))
        else:
            changed = apply_manifest(root, args.holder, args.years)
            print("Applied or confirmed headers for {} manifest entries; {} files changed.".format(
                len(load_manifest(root)["files"]), len(changed)))
        return 0
    except (OSError, UnicodeError, ValueError, json.JSONDecodeError) as error:
        print("ERROR: " + str(error), file=sys.stderr)
        return 1
if __name__ == "__main__":
    raise SystemExit(main())
