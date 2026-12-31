# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Fetch or offline-verify the exact pinned foliate-js reader subset (never npm)."""

import argparse
import gzip
import hashlib
import io
import os
from pathlib import Path, PurePosixPath
import shutil
import tarfile
import tempfile
import urllib.request


COMMIT = "78914aef4466eb960965702401634c2cb348e9b1"
TARBALL_URL = "https://codeload.github.com/johnfactotum/foliate-js/tar.gz/" + COMMIT
TARBALL_SHA256 = "4878cd5f04073af5046ea543da73a963a7f9e1a4b30ddc63ac86cea5adf02f38"
FFLATE_URL = "https://raw.githubusercontent.com/101arrowz/fflate/d3243651cb142e3e04f3e4bc037b9e985878f444/LICENSE"
FFLATE_SHA256 = "805f6cb28bb8b6d3a0badd83c93bccd9671fa01a3b4b92b7042b0743325ac243"
READER = Path("app/src/main/assets/reader/foliate-js")
TARBALL_MEMBERS = (
    "view.js", "epub.js", "epubcfi.js", "paginator.js", "fixed-layout.js",
    "mobi.js", "fb2.js", "comic-book.js", "overlayer.js", "progress.js",
    "text-walker.js", "footnotes.js", "vendor/zip.js", "vendor/fflate.js", "LICENSE",
)
MEMBER_SHA256 = {
    "LICENSE": "b621ffc351fe263bc9b09dd0bc1c9332fda9c462a3904c1e4f0b4d3236b9c28c",
    "comic-book.js": "7f3bf77561ca77300d5244015fcb1f73805787db246928074dc49fb56c88762e",
    "epub.js": "dfe347495039e9b5991478986ec6b7713cf9efbcd8f475a77ef7b967c5176298",
    "epubcfi.js": "e1a688ad5c84bf31f33cef467f92c7a6d060a0f17ec37c1d3c048e9c7b1cf645",
    "fb2.js": "09a7890bf191f1b6c6dd435fae2868b86c75e73e00731b0051c02f2a998a180a",
    "fixed-layout.js": "7aee1d15d8e0479b8a6c59a20304b250dafc4c7dc158147a2b2c6bed9e180b4c",
    "footnotes.js": "d377b45d2ac05290c42873612ec0a92e640938e8be8ed850a467133a883388de",
    "mobi.js": "016526df13a9f11ee6671a8c74346e1cf41fe6bdfe50165fdcbf744f015694f3",
    "overlayer.js": "d3d3396e3083277ccbd4f17c407621159b22a407107e43ce75ca3014578094fb",
    "paginator.js": "51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea",
    "progress.js": "544f5e90babc0cb31c5caf971a5f06dd6249ec06600cb62f672fa7179811fde1",
    "text-walker.js": "4ad740ab6142b5be428700ef4d270253cef6649cf6e047ae7d2698a7aec65e92",
    "vendor/fflate.js": "e63bcc21f83a43e5f71d5cbefd351ff4d4dbd57bef8b29ad65c8bd65752f6e6b",
    "vendor/zip.js": "2a0d43157e4a447c6e43351225758795b75a33e8dfec10c6767248df2182949a",
    "view.js": "e0093af921feb03bb58fb51aeedc321fa108a4158d215f6913ecf7925415c945",
}
EXPECTED_SHA256 = dict(MEMBER_SHA256, **{"vendor/LICENSE-fflate": FFLATE_SHA256})
MAX_UNCOMPRESSED = 550_000
MAX_COMPRESSED = 200_000


def digest(payload):
    return hashlib.sha256(payload).hexdigest()


def extract_tar(payload):
    """Verify the complete archive before returning only safe allowlisted regular files."""
    if digest(payload) != TARBALL_SHA256:
        raise ValueError("foliate-js tarball SHA-256 mismatch")
    selected = {}
    with tarfile.open(fileobj=io.BytesIO(payload), mode="r:gz") as archive:
        for member in archive:
            if member.isdir():
                continue
            parts = member.name.split("/", 1)
            relative = parts[1] if len(parts) == 2 else member.name
            path = PurePosixPath(relative)
            if not relative or path.is_absolute() or ".." in path.parts:
                raise ValueError("Archive member is outside extraction root: " + member.name)
            if relative not in TARBALL_MEMBERS:
                continue
            if not member.isfile() or relative in selected:
                raise ValueError("Unsafe or duplicate allowlisted member: " + relative)
            data = archive.extractfile(member).read()
            if digest(data) != MEMBER_SHA256[relative]:
                raise ValueError(relative + " SHA-256 mismatch")
            selected[relative] = data
    missing = set(TARBALL_MEMBERS) - set(selected)
    if missing:
        raise ValueError("Missing allowlisted members: " + ", ".join(sorted(missing)))
    return selected


def install(destination, tarball, fflate_license):
    """Stage a complete verified tree; refusal leaves an existing installation untouched."""
    members = extract_tar(tarball)
    if digest(fflate_license) != FFLATE_SHA256:
        raise ValueError("vendor/LICENSE-fflate SHA-256 mismatch")
    members["vendor/LICENSE-fflate"] = fflate_license
    destination = Path(destination)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temporary_directory:
        staging = Path(temporary_directory) / "foliate-js"
        for relative, data in members.items():
            output = staging / relative
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_bytes(data)
        if destination.exists():
            shutil.rmtree(destination)
        os.replace(staging, destination)


def verify(root):
    """Offline exact-file, hash, forbidden-member, and reader size-budget verification."""
    reader = Path(root) / READER
    errors = []
    actual = {path.relative_to(reader).as_posix(): path for path in reader.rglob("*") if path.is_file()} \
        if reader.is_dir() else {}
    for relative in sorted(set(EXPECTED_SHA256) - set(actual)):
        errors.append("Missing reader member: " + relative)
    for relative in sorted(set(actual) - set(EXPECTED_SHA256)):
        errors.append("Unlisted reader member: " + relative)
    uncompressed = compressed = 0
    for relative, path in actual.items():
        data = path.read_bytes()
        if relative in EXPECTED_SHA256 and digest(data) != EXPECTED_SHA256[relative]:
            errors.append(relative + " SHA-256 mismatch")
        uncompressed += len(data)
        compressed += len(gzip.compress(data, mtime=0))
    if uncompressed > MAX_UNCOMPRESSED:
        errors.append("Reader uncompressed budget exceeded: {} bytes".format(uncompressed))
    if compressed > MAX_COMPRESSED:
        errors.append("Reader compressed budget exceeded: {} bytes".format(compressed))
    return errors


def download(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return response.read()


def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", action="store_true", help="offline; never downloads")
    args = parser.parse_args(argv)
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    if not args.verify:
        install(root / READER, download(TARBALL_URL), download(FFLATE_URL))
    errors = verify(root)
    if errors:
        for error in errors:
            print("ERROR: " + error)
        return 1
    total = sum(len((root / READER / name).read_bytes()) for name in EXPECTED_SHA256)
    print("Verified 14 JS files and 2 license texts; {} uncompressed bytes (<=550000), per-file gzip <=200000.".format(total))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
