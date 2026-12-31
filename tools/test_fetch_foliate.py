# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Offline archive, provenance, and size-budget tests for the foliate vendor pin."""

import hashlib
import importlib
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[1]


def tool():
    return importlib.import_module("tools.fetch_foliate")


def archive(entries):
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode="w:gz") as bundle:
        for name, payload in entries.items():
            member = tarfile.TarInfo("foliate-js-pin/" + name)
            member.size = len(payload)
            bundle.addfile(member, io.BytesIO(payload))
    return output.getvalue()


class FetchFoliateTest(unittest.TestCase):
    def test_exactMemberAllowlist(self):
        fetch = tool()
        entries = {name: name.encode() for name in fetch.TARBALL_MEMBERS}
        entries.update({"search.js": b"denied", "reader.html": b"denied"})
        payload = archive(entries)
        hashes = {name: hashlib.sha256(data).hexdigest()
                  for name, data in entries.items() if name in fetch.TARBALL_MEMBERS}
        with mock.patch.object(fetch, "TARBALL_SHA256", hashlib.sha256(payload).hexdigest()), \
                mock.patch.object(fetch, "MEMBER_SHA256", hashes):
            selected = fetch.extract_tar(payload)
        self.assertEqual(set(fetch.TARBALL_MEMBERS), set(selected))
        self.assertNotIn("search.js", selected)
        self.assertNotIn("reader.html", selected)

    def test_hashMismatchRefusesExtraction(self):
        fetch = tool()
        entries = {name: name.encode() for name in fetch.TARBALL_MEMBERS}
        payload = archive(entries)
        hashes = {name: hashlib.sha256(data).hexdigest() for name, data in entries.items()}
        with tempfile.TemporaryDirectory() as temporary_directory:
            destination = Path(temporary_directory) / "reader"
            with mock.patch.object(fetch, "TARBALL_SHA256", hashlib.sha256(payload).hexdigest()), \
                    mock.patch.object(fetch, "MEMBER_SHA256", hashes):
                with self.assertRaisesRegex(ValueError, "tarball SHA-256"):
                    fetch.install(destination, payload + b"tampered", b"fflate")
                self.assertFalse(destination.exists())
                hashes["view.js"] = "0" * 64
                with self.assertRaisesRegex(ValueError, "view.js SHA-256"):
                    fetch.install(destination, payload, b"fflate")
                self.assertFalse(destination.exists())

    def test_pathContainmentAndOfflineVerify(self):
        fetch = tool()
        payload = archive({"../escape": b"denied"})
        with mock.patch.object(fetch, "TARBALL_SHA256", hashlib.sha256(payload).hexdigest()):
            with self.assertRaisesRegex(ValueError, "outside extraction root"):
                fetch.extract_tar(payload)
        with mock.patch("urllib.request.urlopen", side_effect=AssertionError("network used")):
            self.assertEqual([], fetch.verify(ROOT))
        reader = ROOT / "app/src/main/assets/reader/foliate-js"
        actual = {path.relative_to(reader).as_posix() for path in reader.rglob("*") if path.is_file()}
        self.assertEqual(set(fetch.EXPECTED_SHA256), actual)


if __name__ == "__main__":
    unittest.main()
