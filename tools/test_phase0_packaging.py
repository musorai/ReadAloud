# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Offline behavior tests for the Phase 0 dependency and APK packaging gate."""

import importlib
from pathlib import Path
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def tool():
    return importlib.import_module("tools.check_phase0_packaging")


def pom(root, name, license_name):
    path = root / (name + ".pom")
    path.write_text(
        '<project xmlns="http://maven.apache.org/POM/4.0.0"><licenses><license>'
        '<name>' + license_name + '</name></license></licenses></project>',
        encoding="utf-8",
    )
    return path


class Phase0PackagingTest(unittest.TestCase):
    def test_deniedCoordinates(self):
        denied = [
            "com.github.junrar:junrar:7.5.5",
            "com.artifex.mupdf:mupdf:1.26.0",
            "com.google.android.gms:play-services-cast-framework:22.0.0",
            "androidx.media3:media3-cast:1.11.1",
        ]
        errors = tool().dependency_errors(denied)
        for coordinate in denied:
            self.assertIn(coordinate.split(":")[1], "\n".join(errors))
        self.assertEqual([], tool().dependency_errors(["androidx.media3:media3-exoplayer:1.11.1"]))

    def test_forbiddenVendorFiles(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            assets = root / "app/src/main/assets/reader/foliate-js"
            assets.mkdir(parents=True)
            (assets / "index.html").write_text("custom reader", encoding="utf-8")
            self.assertEqual([], tool().vendor_errors(root))
            for relative in ("pdf.js", "vendor/pdfjs/core.js", "search.js", "tts.js", "reader.html"):
                target = assets / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text("forbidden", encoding="utf-8")
                self.assertIn(relative, "\n".join(tool().vendor_errors(root)))
                target.unlink()

    def test_unknownPomLicense(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            allowed = ["Apache License, Version 2.0", "BSD-2-Clause", "BSD-3-Clause", "MIT", "OFL-1.1"]
            records = [("example:library%d:1" % index, pom(root, str(index), name))
                       for index, name in enumerate(allowed)]
            self.assertEqual([], tool().pom_errors(records))
            unknown = ("example:unknown:1", pom(root, "unknown", "Proprietary"))
            self.assertIn("example:unknown:1", "\n".join(tool().pom_errors([unknown])))
            missing = ("example:missing:1", pom(root, "missing", ""))
            self.assertIn("example:missing:1", "\n".join(tool().pom_errors([missing])))
            newpipe = ("com.github.teamnewpipe:NewPipeExtractor:v0.27.2",
                       pom(root, "newpipe", "GNU General Public License v3.0 or later"))
            self.assertEqual([], tool().pom_errors([newpipe]))
            forged = (newpipe[0], pom(root, "forged", "Proprietary"))
            self.assertIn("NewPipeExtractor", "\n".join(tool().pom_errors([forged])))
            nanojson = ("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996",
                        pom(root, "nanojson", ""))
            self.assertEqual([], tool().pom_errors([nanojson]))

    def test_noRegistrationAsset(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.assertEqual([], tool().registration_errors(root))
            asset = root / "app/src/main/assets/adi-registration.properties"
            asset.parent.mkdir(parents=True)
            asset.write_text("registration=forbidden", encoding="utf-8")
            self.assertIn("adi-registration.properties", "\n".join(tool().registration_errors(root)))
            apk = root / "app.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("assets/reader/index.html", "custom")
            self.assertEqual([], tool().apk_errors(apk))
            with zipfile.ZipFile(apk, "a") as archive:
                archive.writestr("assets/adi-registration.properties", "forbidden")
            self.assertIn("adi-registration.properties", "\n".join(tool().apk_errors(apk)))

    def test_apkRefusesForbiddenVendorEntries(self):
        with tempfile.TemporaryDirectory() as temporary:
            apk = Path(temporary) / "app.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("assets/reader/foliate-js/index.html", "custom")
                archive.writestr("assets/reader/foliate-js/vendor/pdfjs/pdf.js", "forbidden")
            self.assertIn("vendor/pdfjs/pdf.js", "\n".join(tool().apk_errors(apk)))

    def test_actualSourceAndGradleContract(self):
        checker = tool()
        self.assertEqual([], checker.source_errors(ROOT))
        self.assertEqual(0, checker.main(["--source"], root=ROOT))
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        rules = (ROOT / "app/proguard-rules.pro").read_text(encoding="utf-8")
        self.assertIn("checkPhase0Packaging", gradle)
        self.assertIn('it.name == "lintDebug"', gradle)
        self.assertNotIn("AboutLibraries", gradle)
        self.assertIn("-keep,includedescriptorclasses class org.readaloud.app.data.remote.abs.AbsBookmark { *; }", rules)
        self.assertNotIn("org.readaloud.app.data.remote.bookorbit.dto", rules)


if __name__ == "__main__":
    unittest.main()
