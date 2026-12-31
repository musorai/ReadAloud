# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Verify ReadAloud's license grant and pinned license texts without network I/O."""

import argparse
import hashlib
from pathlib import Path
import re
import sys


EXPECTED_TEXTS = frozenset({
    "LICENSES/AGPL-3.0-only.txt",
    "LICENSES/GPL-3.0-or-later.txt",
    "LICENSES/GPL-3.0.txt",
    "LICENSES/MIT.txt",
    "LICENSES/BSD-3-Clause.txt",
    "LICENSES/OFL-1.1.txt",
    "LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt",
})
EXACT_GRANT = (
    "ReadAloud original source code is licensed under the GNU Affero General "
    "Public License v3.0 only (`AGPL-3.0-only`), unless a file's SPDX header "
    "states otherwise. Bundled third-party components remain under their "
    "respective licenses listed in `VENDORED_SOURCES.md` and "
    "`app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt`."
)
OLD_GPL_SHA256 = "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986"
SHA256_RE = re.compile(r"[0-9a-f]{64}")


def _plain(cell):
    cell = cell.strip()
    return cell[1:-1].strip() if cell.startswith("`") and cell.endswith("`") else cell


def load_manifest(root):
    """Return path -> (URL, digest) from the human-readable official-text table."""
    document = (Path(root) / "VENDORED_SOURCES.md").read_text(encoding="utf-8")
    entries = {}
    in_manifest = False
    for line in document.splitlines():
        if line.startswith("| LICENSES path | URL |"):
            in_manifest = True
            continue
        if not in_manifest:
            continue
        if not line.startswith("|"):
            if entries:
                break
            continue
        cells = [_plain(cell) for cell in line.strip().strip("|").split("|")]
        if len(cells) != 9 or not SHA256_RE.fullmatch(cells[-1]):
            continue
        relative, url, digest = cells[0], cells[1], cells[-1]
        if relative not in EXPECTED_TEXTS:
            raise ValueError("Unexpected official-text manifest path: " + relative)
        if not url.startswith("https://"):
            raise ValueError("Official-text URL is not HTTPS: " + relative)
        if relative in entries:
            raise ValueError("Duplicate official-text manifest path: " + relative)
        entries[relative] = (url, digest)
    missing = sorted(EXPECTED_TEXTS - entries.keys())
    if missing:
        raise ValueError("Missing official-text manifest rows: " + ", ".join(missing))
    return entries


def verify_texts(root):
    """Check the complete cache and refuse modified or unlisted texts."""
    root = Path(root)
    try:
        manifest = load_manifest(root)
    except (OSError, UnicodeError, ValueError) as error:
        return [str(error)]
    errors = []
    actual = {
        path.relative_to(root).as_posix()
        for path in (root / "LICENSES").glob("*.txt")
    } if (root / "LICENSES").is_dir() else set()
    for relative in sorted(EXPECTED_TEXTS - actual):
        errors.append("Missing cached license text: " + relative)
    for relative in sorted(actual - EXPECTED_TEXTS):
        errors.append("Unlisted cached license text: " + relative)
    for relative in sorted(EXPECTED_TEXTS & actual):
        digest = hashlib.sha256((root / relative).read_bytes()).hexdigest()
        if digest != manifest[relative][1]:
            errors.append(
                "{} SHA-256 mismatch: expected {}, got {}".format(
                    relative, manifest[relative][1], digest
                )
            )
    return errors


def verify_grant(root):
    """Check the sole-holder grant, upstream exceptions, and source-offer rule."""
    root = Path(root)
    errors = []
    documents = {}
    for name in ("README.md", "LICENSING_DECISION.md", "AGENTS.md", "REUSE.toml"):
        try:
            documents[name] = (root / name).read_text(encoding="utf-8")
        except (OSError, UnicodeError) as error:
            errors.append("{}: {}".format(name, error))
            documents[name] = ""
    required = {
        "README.md": (
            EXACT_GRANT,
            "project-wide to all recipients",
            "Works with BookOrbit servers — independent open-source client, not affiliated with or endorsed by BookOrbit",
            "Работает с серверами BookOrbit — независимый открытый клиент, не аффилирован с BookOrbit",
            "ReadAloud is an independent app, not affiliated with BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre, or Kobo.",
            "ReadAloud — независимое приложение, не связанное с BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre и Kobo.",
        ),
        "LICENSING_DECISION.md": (
            "2026-12-29", "interview 44", "Copyright (c) 2026 Yury Yudin",
            OLD_GPL_SHA256, "AGPL-3.0-only", "GPL-3.0-or-later",
            "readaloud-<tag>-source.tar.gz",
        ),
        "AGENTS.md": (
            "AGPL-3.0-only", "GPL-3.0-or-later", "ABSORB_ADDITIONAL_PERMISSION.txt",
            "sourceIsExactRelease = false", "readaloud-<tag>-source.tar.gz",
        ),
        "REUSE.toml": tuple(sorted(EXPECTED_TEXTS)) + (
            "app/src/main/assets/reader/foliate-js/vendor/zip.js",
            "app/src/main/assets/reader/foliate-js/vendor/fflate.js",
            "app/src/main/assets/fonts/**/*.ttf",
        ),
    }
    for name, needles in required.items():
        for needle in needles:
            if needle not in documents[name]:
                errors.append("{} is missing required text: {}".format(name, needle))
    try:
        root_license = (root / "LICENSE").read_bytes()
        agpl = (root / "LICENSES/AGPL-3.0-only.txt").read_bytes()
        if root_license != agpl:
            errors.append("LICENSE is not byte-identical to LICENSES/AGPL-3.0-only.txt")
        if not root_license.startswith(b"                    GNU AFFERO GENERAL PUBLIC LICENSE\n"):
            errors.append("LICENSE is not the official GNU AGPL version 3 text")
        for name in ("GPL-3.0-or-later.txt", "GPL-3.0.txt"):
            payload = (root / "LICENSES" / name).read_bytes()
            if hashlib.sha256(payload).hexdigest() != OLD_GPL_SHA256:
                errors.append("Legacy GPL bytes were not preserved in LICENSES/" + name)
        absorb = (root / "LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt").read_text(
            encoding="utf-8"
        )
        for needle in (
            "ADDITIONAL PERMISSION UNDER GNU GPL VERSION 3 SECTION 7",
            "you must extend this same additional permission",
        ):
            if needle not in absorb:
                errors.append("Absorb section 7 permission is incomplete: " + needle)
    except (OSError, UnicodeError) as error:
        errors.append(str(error))
    return errors


def verify_repository(root):
    return verify_texts(root) + verify_grant(root)


def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", required=True)
    args = parser.parse_args(argv)
    assert args.check
    errors = verify_repository(Path(root) if root is not None else Path(__file__).resolve().parents[1])
    if errors:
        for error in errors:
            print("ERROR: " + error, file=sys.stderr)
        return 1
    print("License grant and 7 pinned official texts verified offline.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
