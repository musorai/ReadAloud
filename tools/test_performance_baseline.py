# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from tools import measure_performance_baseline as perf


CERT = perf.RELEASE_CERTIFICATE
GOOD_CERT = f"Signer #1 certificate SHA-256 digest: {CERT}\n"


def result(text=""):
    return SimpleNamespace(returncode=0, stdout=text)


def valid_baseline():
    return {
        "schema_version": 1,
        "recorded_at_utc": "2026-12-31T00:00:00Z",
        "commit": "a" * 40,
        "apk": {"size_bytes": 100, "sha256": "b" * 64, "version_name": "0.11.1",
                "version_code": 41, "certificate_sha256": CERT},
        "native_libraries": {"per_abi": {"arm64-v8a": [
            {"path": "lib/arm64-v8a/a.so", "compress_type": 8, "file_size": 60, "compress_size": 40}]},
            "total": {"count": 1, "file_size": 60, "compress_size": 40}},
        "dex_count": 2,
        "cold_starts_ms": {"samples": list(range(100, 110)), "median_ms": 104.5},
        "memory": {"idle_rss_kib": 1000, "playback_rss_kib": 1200,
                   "measurement": "dumpsys meminfo TOTAL (PSS)"},
        "hardware": {"serial": "emulator-5556", "model": "sdk_gphone64_arm64", "api": 35,
                     "android_release": "15", "abis": ["arm64-v8a"], "avd_name": "RA_Lane4",
                     "host_platform": "test", "build_variant": "release-minified"},
        "run_settings": {"cold_start_count": 10, "playback_fixture": "synthetic fixture",
                         "scope": "AVD baseline; not a phone SLO claim"},
    }


class PerformanceBaselineTest(unittest.TestCase):
    def test_exactApkSizeAndAbiTotals(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td, "candidate.apk")
            with zipfile.ZipFile(apk, "w") as z:
                z.writestr("classes.dex", b"dex")
                z.writestr("classes2.dex", b"dex2")
                z.writestr("lib/arm64-v8a/a.so", b"a" * 60)
                z.writestr("lib/x86_64/b.so", b"b" * 20, compress_type=zipfile.ZIP_STORED)
            stats = perf.apk_stats(apk)
            self.assertEqual(apk.stat().st_size, stats["apk"]["size_bytes"])
            self.assertEqual(hashlib.sha256(apk.read_bytes()).hexdigest(), stats["apk"]["sha256"])
            self.assertEqual(2, stats["dex_count"])
            self.assertEqual(2, stats["native_libraries"]["total"]["count"])
            self.assertEqual(80, stats["native_libraries"]["total"]["file_size"])
            for entries in stats["native_libraries"]["per_abi"].values():
                self.assertIs(type(entries[0]["compress_type"]), int)
            with zipfile.ZipFile(apk, "a") as z:
                z.writestr("assets/adi-registration.properties", "forbidden")
            with self.assertRaises(perf.BaselineError):
                perf.apk_stats(apk)

    def test_tenColdStartsRequired(self):
        starts = [f"Status: ok\nTotalTime: {100 + i}\nWaitTime: {110 + i}\n" for i in range(10)]
        for outputs, expected in ((starts[:9] + ["Launch aborted"], perf.BaselineError),
                                  (starts, None)):
            calls = iter(outputs)
            def fake(argv, **kwargs):
                if "force-stop" in argv:
                    return result()
                return result(next(calls))
            with self.subTest(expected=expected), patch.object(perf.time, "sleep"):
                if expected:
                    with self.assertRaises(expected):
                        perf.cold_starts("emulator-5556", runner=fake)
                else:
                    samples = perf.cold_starts("emulator-5556", runner=fake)
                    self.assertEqual(10, len(samples))
                    self.assertEqual(104.5, perf.median(samples))

    def test_wrongCertificateRejected(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td, "a.apk")
            apk.write_bytes(b"apk")
            for output in (GOOD_CERT.replace(CERT, "0" * 64),
                           GOOD_CERT.replace(CERT, CERT[:32]), "no certificate"):
                with self.subTest(output=output):
                    with self.assertRaises(perf.BaselineError):
                        perf.verify_certificate(apk, runner=lambda *a, **k: result(output), signer="apksigner")
            self.assertEqual(CERT, perf.verify_certificate(
                apk, runner=lambda *a, **k: result(GOOD_CERT), signer="apksigner"))

    def test_missingHardwareMetadataRejected(self):
        baseline = valid_baseline()
        perf.validate_baseline(baseline)
        for key in ("serial", "model", "api", "android_release", "abis", "avd_name"):
            with self.subTest(missing=key):
                broken = valid_baseline()
                broken["hardware"].pop(key)
                with self.assertRaises(perf.BaselineError):
                    perf.validate_baseline(broken)

    def test_candidateMissingAfterCleanBuildIsRejected(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            for missing in (True, False):
                with self.subTest(missing=missing):
                    apk = root / "app-release.apk"
                    if not missing:
                        apk.write_bytes(b"")
                    with self.assertRaises(perf.BaselineError):
                        perf.verify_candidate(apk, "emulator-5556", root,
                                              runner=lambda *a, **k: self.fail("subprocess called"))

    def test_candidateHashChangeDuringSmokeIsRejected(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            apk = root / "app-release.apk"
            apk.write_bytes(b"before")
            def fake(argv, **kwargs):
                if argv[:2] == ["git", "status"]:
                    return result()
                if argv[:3] == ["git", "rev-parse", "HEAD"]:
                    return result("c" * 40 + "\n")
                if argv[0] == "apksigner":
                    return result(GOOD_CERT)
                evidence = root / "build/release-smoke-evidence/smoke"
                evidence.mkdir(parents=True, exist_ok=True)
                (evidence / "crash.log").write_bytes(b"")
                (evidence / "full.log").write_text("clean")
                apk.write_bytes(b"after")
                return result()
            with self.assertRaises(perf.BaselineError):
                perf.verify_candidate(apk, "emulator-5556", root, runner=fake, signer="apksigner")

    def test_candidateCommitAndCertificateAreBoundToEvidence(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            apk = root / "app-release.apk"
            apk.write_bytes(b"candidate")
            heads = iter(("d" * 40, "d" * 40))
            def fake(argv, **kwargs):
                if argv[:2] == ["git", "status"]:
                    return result()
                if argv[:3] == ["git", "rev-parse", "HEAD"]:
                    return result(next(heads) + "\n")
                if argv[0] == "apksigner":
                    return result(GOOD_CERT)
                self.assertEqual("emulator-5556", kwargs["env"]["ANDROID_SERIAL"])
                evidence = root / "build/release-smoke-evidence/smoke"
                evidence.mkdir(parents=True, exist_ok=True)
                (evidence / "crash.log").write_bytes(b"")
                (evidence / "full.log").write_text("clean")
                return result()
            output = perf.verify_candidate(apk, "emulator-5556", root, runner=fake, signer="apksigner")
            evidence = json.loads(output.read_text())
            self.assertEqual("d" * 40, evidence["commit"])
            self.assertEqual(CERT, evidence["certificate_sha256"])
            self.assertEqual(hashlib.sha256(b"candidate").hexdigest(), evidence["apk_sha256"])
            self.assertEqual("passed", evidence["build_and_smoke_status"])
            heads = iter(("d" * 40, "e" * 40))
            with self.assertRaises(perf.BaselineError):
                perf.verify_candidate(apk, "emulator-5556", root, runner=fake, signer="apksigner")

    def test_verifyRecordedAllowsHistoricalDelta(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            baseline_path = root / "baseline.json"
            baseline_path.write_text(json.dumps(valid_baseline()))
            original = baseline_path.read_bytes()
            candidate = root / "candidate.apk"
            with zipfile.ZipFile(candidate, "w") as z:
                z.writestr("classes.dex", b"different")
                z.writestr("lib/x86_64/new.so", b"new")
            comparison = perf.verify_recorded(baseline_path, candidate)
            self.assertNotEqual(0, comparison["apk_size_delta_bytes"])
            self.assertEqual(original, baseline_path.read_bytes())

    def test_syntheticStartAndMeminfoParsing(self):
        self.assertEqual(321, perf.parse_total_time("Status: ok\nTotalTime: 321\nWaitTime: 400"))
        self.assertEqual(54321, perf.parse_meminfo("TOTAL PSS: 54321\nTOTAL RSS: 99999"))
        with self.assertRaises(perf.BaselineError):
            perf.parse_meminfo("no process")


if __name__ == "__main__":
    unittest.main()
