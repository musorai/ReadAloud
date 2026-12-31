# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Generate complete offline notices from hash-pinned upstream texts; --check is offline."""

import argparse
import hashlib
from pathlib import Path
import urllib.request


ASSETS = Path("app/src/main/assets/licenses")
NOTICES = ASSETS / "THIRD_PARTY_NOTICES.txt"
REMOTE_URL = {
    "Apache-2.0.txt": "https://www.apache.org/licenses/LICENSE-2.0.txt",
    "PdfiumAndroidKt-LICENSE": "https://raw.githubusercontent.com/johngray1965/PdfiumAndroidKt/92e6e42e2b886eb238a03b3574507b3d926e5cb5/LICENSE",
}
REMOTE_SHA256 = {
    "Apache-2.0.txt": "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30",
    "PdfiumAndroidKt-LICENSE": "13e8fdb36fc223674bd508fa84b19fc1a2a40cccef260c37a17dfed0c8f2aa34",
}


def read(root, relative):
    return (Path(root) / relative).read_text(encoding="utf-8")


def pinned(name, text):
    return "----- BEGIN PINNED {} -----\n{}----- END PINNED {} -----".format(name, text, name)


def extract_pinned(document, name):
    begin = "----- BEGIN PINNED {} -----\n".format(name)
    end = "----- END PINNED {} -----".format(name)
    start = document.index(begin) + len(begin)
    return document[start:document.index(end, start)]


def render(root, remote):
    """Compose labels and unmodified texts deterministically from verified local inputs."""
    sections = [
        "READALOUD THIRD-PARTY NOTICES\n"
        "Bundled components are identified as BUNDLED. Planned dependencies and fonts are\n"
        "explicitly PLANNED / NOT BUNDLED in this APK; their texts are included\n"
        "in advance without claiming that the corresponding code or assets are present.",
        "BUNDLED: foliate-js — MIT; Copyright John Factotum\n" + read(root, "LICENSES/MIT.txt"),
        "BUNDLED: fflate — MIT; Copyright Arjun Barrett\n" +
        read(root, "app/src/main/assets/reader/foliate-js/vendor/LICENSE-fflate"),
        "BUNDLED: zip.js — BSD-3-Clause; Copyright Gildas Lormeau\n"
        "The upstream minified bytes are preserved; this is the complete stripped-banner license.\n" +
        read(root, "LICENSES/BSD-3-Clause.txt"),
        "READALOUD ORIGINAL SOURCE — AGPL-3.0-only\n"
        "The complete unmodified GNU Affero GPL v3 text is in AGPL-3.0.txt beside this file.\n"
        "Source provenance is in VENDORED_SOURCES.md beside this file.",
        "PLANNED / NOT BUNDLED: Lirelle selective ports — GPL-3.0-or-later\n"
        "Upstream per-file copyright notices will be preserved; no blanket holder is asserted.\n"
        "PLANNED / NOT BUNDLED: Absorb selective ports — GPL-3.0-or-later\n"
        "Copyright Nathan Poulson and per-file upstream co-authors.\n"
        "The full GNU GPL v3 below applies to those planned ports, not to foliate-js.\n" +
        read(root, "LICENSES/GPL-3.0-or-later.txt"),
        "PLANNED / NOT BUNDLED: Absorb additional permission under GPL section 7\n" +
        read(root, "LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt"),
        "PLANNED / NOT BUNDLED: io.legere:pdfiumandroid:2.0.3 and PDFium\n"
        "Apache attribution plus the upstream PDFium BSD notice, verbatim from tag 2.0.3:\n" +
        pinned("PdfiumAndroidKt-LICENSE", remote["PdfiumAndroidKt-LICENSE"]),
        "PLANNED / NOT BUNDLED: Apache License 2.0 for PdfiumAndroidKt\n" +
        pinned("Apache-2.0.txt", remote["Apache-2.0.txt"]),
        "PLANNED / NOT BUNDLED: Fonts — SIL Open Font License 1.1\n"
        "No font binaries or per-font Reserved Font Name notices are bundled.\n"
        "Verified per-font copyright and RFN notices must accompany any later font assets.\n" +
        read(root, "LICENSES/OFL-1.1.txt"),
    ]
    return "\n\n" + ("\n\n" + "=" * 78 + "\n\n").join(sections) + "\n"


def check_remote(remote):
    if set(remote) != set(REMOTE_SHA256):
        raise ValueError("Pinned remote text set does not match the manifest")
    for name, expected in REMOTE_SHA256.items():
        actual = hashlib.sha256(remote[name].encode("utf-8")).hexdigest()
        if actual != expected:
            raise ValueError(name + " SHA-256 mismatch")


def write_outputs(root, remote):
    """Validate every input before creating any output, then write deterministic assets."""
    root = Path(root)
    check_remote(remote)
    outputs = {
        NOTICES: render(root, remote).encode("utf-8"),
        ASSETS / "AGPL-3.0.txt": (root / "LICENSES/AGPL-3.0-only.txt").read_bytes(),
        ASSETS / "GPL-3.0.txt": (root / "LICENSES/GPL-3.0-or-later.txt").read_bytes(),
        ASSETS / "VENDORED_SOURCES.md": (root / "VENDORED_SOURCES.md").read_bytes(),
    }
    (root / ASSETS).mkdir(parents=True, exist_ok=True)
    for relative, payload in outputs.items():
        (root / relative).write_bytes(payload)


def verify(root):
    root = Path(root)
    try:
        document = read(root, NOTICES)
        remote = {name: extract_pinned(document, name) for name in REMOTE_SHA256}
        check_remote(remote)
        expected = render(root, remote)
        errors = [] if document == expected else ["THIRD_PARTY_NOTICES.txt differs from verified sources"]
        for relative, source in (("AGPL-3.0.txt", "LICENSES/AGPL-3.0-only.txt"),
                                 ("GPL-3.0.txt", "LICENSES/GPL-3.0-or-later.txt"),
                                 ("VENDORED_SOURCES.md", "VENDORED_SOURCES.md")):
            if (root / ASSETS / relative).read_bytes() != (root / source).read_bytes():
                errors.append(relative + " is not byte-identical to " + source)
        return errors
    except (OSError, UnicodeError, ValueError) as error:
        return [str(error)]


def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="offline; never downloads")
    args = parser.parse_args(argv)
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    if not args.check:
        remote = {}
        for name, url in REMOTE_URL.items():
            with urllib.request.urlopen(url, timeout=60) as response:
                remote[name] = response.read().decode("utf-8")
        write_outputs(root, remote)
    errors = verify(root)
    if errors:
        for error in errors:
            print("ERROR: " + error)
        return 1
    print("Offline notices, AGPL/GPL texts, and copied provenance verified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
