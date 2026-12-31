# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Offline behavior tests for the Phase 0 license grant and text cache."""

import hashlib
import importlib
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[1]
OLD_GPL_SHA256 = "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986"
EXACT_GRANT = (
    "ReadAloud original source code is licensed under the GNU Affero General "
    "Public License v3.0 only (`AGPL-3.0-only`), unless a file's SPDX header "
    "states otherwise. Bundled third-party components remain under their "
    "respective licenses listed in `VENDORED_SOURCES.md` and "
    "`app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt`."
)


def license_tool():
    return importlib.import_module("tools.license_texts")


class LicenseTextsTest(unittest.TestCase):
    def test_exactGrantAndHolder(self):
        tool = license_tool()

        self.assertEqual([], tool.verify_grant(ROOT))
        self.assertIn(EXACT_GRANT, (ROOT / "README.md").read_text(encoding="utf-8"))
        self.assertIn(
            "Copyright (c) 2026 Yury Yudin",
            (ROOT / "LICENSING_DECISION.md").read_text(encoding="utf-8"),
        )
        self.assertEqual(
            (ROOT / "LICENSES/AGPL-3.0-only.txt").read_bytes(),
            (ROOT / "LICENSE").read_bytes(),
        )

    def test_officialTextHashMismatch(self):
        tool = license_tool()

        with tempfile.TemporaryDirectory() as temporary_directory:
            fixture = Path(temporary_directory)
            shutil.copy2(ROOT / "VENDORED_SOURCES.md", fixture / "VENDORED_SOURCES.md")
            shutil.copytree(ROOT / "LICENSES", fixture / "LICENSES")
            self.assertEqual([], tool.verify_texts(fixture))

            mit_text = fixture / "LICENSES/MIT.txt"
            original = mit_text.read_bytes()
            mit_text.write_bytes(original + b"unofficial change\n")
            errors = tool.verify_texts(fixture)

            self.assertTrue(
                any("LICENSES/MIT.txt" in error and "SHA-256" in error for error in errors),
                errors,
            )
            self.assertEqual(original + b"unofficial change\n", mit_text.read_bytes())

    def test_preserveLegacyGplAndAbsorbPermission(self):
        tool = license_tool()

        for name in ("GPL-3.0-or-later.txt", "GPL-3.0.txt"):
            payload = (ROOT / "LICENSES" / name).read_bytes()
            self.assertEqual(OLD_GPL_SHA256, hashlib.sha256(payload).hexdigest())
            self.assertIn(b"GNU GENERAL PUBLIC LICENSE", payload)
        absorb = (ROOT / "LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt").read_text(
            encoding="utf-8"
        )
        self.assertIn("ADDITIONAL PERMISSION UNDER GNU GPL VERSION 3 SECTION 7", absorb)
        self.assertIn("you must extend this same additional permission", absorb)
        self.assertEqual([], tool.verify_repository(ROOT))

    def test_checkIsOfflineAndLeavesValidFixturesUntouched(self):
        tool = license_tool()
        paths = [ROOT / "LICENSE", *sorted((ROOT / "LICENSES").glob("*.txt"))]
        before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}

        with mock.patch("urllib.request.urlopen", side_effect=AssertionError("network used")):
            self.assertEqual(0, tool.main(["--check"], root=ROOT))

        after = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in paths}
        self.assertEqual(before, after)


if __name__ == "__main__":
    unittest.main()
