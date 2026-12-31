# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Behavior tests for deterministic, complete, offline third-party notices."""

import importlib
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[1]


def tool():
    return importlib.import_module("tools.build_notices")


class BuildNoticesTest(unittest.TestCase):
    def test_offlineFullLicenseFamiliesAndAbsorbPermission(self):
        notices = tool()
        with mock.patch("urllib.request.urlopen", side_effect=AssertionError("network used")):
            self.assertEqual([], notices.verify(ROOT))
            self.assertEqual(0, notices.main(["--check"], root=ROOT))
        document = (ROOT / notices.NOTICES).read_text(encoding="utf-8")
        for name in ("MIT.txt", "BSD-3-Clause.txt", "GPL-3.0-or-later.txt",
                     "ABSORB_ADDITIONAL_PERMISSION.txt", "OFL-1.1.txt"):
            self.assertIn((ROOT / "LICENSES" / name).read_text(encoding="utf-8"), document)
        for needle in ("Copyright (c) 2023 Arjun Barrett", "John Factotum",
                       "Gildas Lormeau", "Nathan Poulson", "Original work Copyright 2015 Bekket McClane",
                       "Copyright 2014 PDFium Authors", "Version 2.0, January 2004",
                       "you must extend this same additional permission"):
            self.assertIn(needle, document)
        self.assertIn("PLANNED / NOT BUNDLED", document)
        self.assertEqual((ROOT / "LICENSES/AGPL-3.0-only.txt").read_bytes(),
                         (ROOT / notices.ASSETS / "AGPL-3.0.txt").read_bytes())
        self.assertEqual((ROOT / "LICENSES/GPL-3.0-or-later.txt").read_bytes(),
                         (ROOT / notices.ASSETS / "GPL-3.0.txt").read_bytes())

    def test_generationTamperRefusalAndCleanup(self):
        notices = tool()
        current = (ROOT / notices.NOTICES).read_text(encoding="utf-8")
        remote = {name: notices.extract_pinned(current, name) for name in notices.REMOTE_SHA256}
        with tempfile.TemporaryDirectory() as temporary_directory:
            root = Path(temporary_directory)
            shutil.copytree(ROOT / "LICENSES", root / "LICENSES")
            shutil.copy2(ROOT / "VENDORED_SOURCES.md", root / "VENDORED_SOURCES.md")
            fflate = ROOT / "app/src/main/assets/reader/foliate-js/vendor/LICENSE-fflate"
            destination = root / "app/src/main/assets/reader/foliate-js/vendor"
            destination.mkdir(parents=True)
            shutil.copy2(fflate, destination / "LICENSE-fflate")
            notices.write_outputs(root, remote)
            self.assertEqual([], notices.verify(root))
            self.assertEqual((root / "VENDORED_SOURCES.md").read_bytes(),
                             (root / notices.ASSETS / "VENDORED_SOURCES.md").read_bytes())
            output = root / notices.NOTICES
            output.write_text(output.read_text(encoding="utf-8") + "unverified addition\n", encoding="utf-8")
            self.assertTrue(any("THIRD_PARTY_NOTICES.txt" in error for error in notices.verify(root)))

    def test_remoteHashRefusalLeavesNoPartialOutput(self):
        notices = tool()
        with tempfile.TemporaryDirectory() as temporary_directory:
            root = Path(temporary_directory)
            with self.assertRaisesRegex(ValueError, "Apache-2.0.txt SHA-256"):
                notices.write_outputs(root, {"Apache-2.0.txt": "forged", "PdfiumAndroidKt-LICENSE": "forged"})
            self.assertFalse((root / notices.NOTICES).exists())


if __name__ == "__main__":
    unittest.main()
