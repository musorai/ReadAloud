# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only
"""Validate the SPDX tool manifest or verify all original files offline."""
import argparse, fnmatch, json, sys
from pathlib import Path
if __package__: from tools import spdx_headers as spdx
else: import spdx_headers as spdx
EXPECTED_HOLDER = "Yury Yudin"
EXPECTED_YEARS = "2026"
def check_tool(root):
    """Check the committed manifest without requiring the C-final batch to have run."""
    try:
        document = json.loads((root / spdx.MANIFEST).read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        return [str(error)]
    errors = spdx.validate_manifest(document)
    if isinstance(document, dict):
        if document.get("holder") != EXPECTED_HOLDER: errors.append("manifest holder must be " + EXPECTED_HOLDER)
        if document.get("years") != EXPECTED_YEARS: errors.append("manifest years must be " + EXPECTED_YEARS)
    return errors
def verify_repository(root):
    """Verify reviewed non-header hashes and every current original-file grant."""
    errors = check_tool(root)
    if errors: return errors
    document = spdx.load_manifest(root)
    holder, years = document["holder"], document["years"]
    listed = {entry["path"] for entry in document["files"]}
    for entry in document["files"]:
        relative = entry["path"]
        try:
            payload = (root / relative).read_bytes()
            digest = spdx.content_hash(payload, relative, holder, years)
            text = payload.decode("utf-8")
        except (OSError, UnicodeError) as error:
            errors.append("{}: {}".format(relative, error))
            continue
        if digest != entry["after_sha256"]: errors.append("non-header SHA-256 mismatch: " + relative)
        if not spdx.has_grant(text, holder, years): errors.append("missing original SPDX grant: " + relative)
    annotated = spdx.reuse_patterns(root)
    for relative, payload in spdx.source_files(root):
        text = payload.decode("utf-8")
        if spdx.PLACEHOLDER.search(spdx._prologue(text)): errors.append("literal identity placeholder: " + relative)
        if spdx.is_upstream(text) and spdx.has_grant(text, holder, years):
            errors.append("upstream notice contaminated with original grant: " + relative)
        if (relative not in listed and not spdx.is_upstream(text) and
                not spdx.has_grant(text, holder, years) and
                not any(fnmatch.fnmatchcase(relative, p) for p in annotated)):
            errors.append("unreviewed original file lacks SPDX grant: " + relative)
    return errors
def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check-tool", action="store_true")
    mode.add_argument("--verify", action="store_true")
    args = parser.parse_args(argv)
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    errors = check_tool(root) if args.check_tool else verify_repository(root)
    for error in errors:
        print("ERROR: " + error, file=sys.stderr)
    if errors: return 1
    print("SPDX tool manifest verified offline." if args.check_tool else
          "All original SPDX headers and non-header hashes verified offline.")
    return 0
if __name__ == "__main__":
    raise SystemExit(main())
