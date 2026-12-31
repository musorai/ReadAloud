#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Targeted tests for D01 discovery/result reconciliation (v2 run identity).

Every mutation required by the review is exercised as a fixture mutation of
the golden synthetic D01 run: shared run identity (runId/tree/APK digest
binding across the context, the discovery capture and the results
manifest), complete/successful instrumentation listings, D01 activation
requirements, slot retention across result transitions, per-parameter
firstRunnable, per-suite serial binding, duplicate JVM outcomes, unique
digest coverage, and honest open-slot labels.

The recorder tests run a FAKE adb executable; no device is ever touched.
Real archived runner listings (when mounted at
/tmp/readaloud-d01-real-discovery) are parsed through the fake-adb path as
format regressions only — never as same-run evidence.

Run: python3 test_d01_reconcile.py -v
"""

import json
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import d01_reconcile as rec  # noqa: E402

FIXTURES = HERE / "fixtures"
INVENTORY = FIXTURES / "inventory"
RUN = FIXTURES / "run"
CONTEXT = RUN / "run-context.json"
JVM_DIR = RUN / "captures" / "jvm-results"
REAL_DISCOVERY_DIR = Path("/tmp/readaloud-d01-real-discovery")
REAL_R13_XML = Path("/tmp/readaloud-d01-checker-r13-integrated/emulator-5558-results/debug/"
                    "TEST-ReadAloud_D01_API29(AVD) - 10.xml")

DISCOVERY = "run/captures/discovery-emulator-5558.txt"
XML = "run/captures/results/emulator-5558/TEST-ExampleD01(AVD) - 10.xml"
EXIT = "run/captures/results/emulator-5558/test-result-exit-code.txt"
MANIFEST = "run/captures/results/emulator-5558/results-manifest.json"
JVM_XML = "run/captures/jvm-results/TEST-org.example.app.testing.DiscoveryCheckerTest.xml"

MIGRATION_VARIANT = "fromVersion3"
LANE_METHOD = "hideRemovesTheLaneAndRestoreBringsItBack"


def codes(report):
    return [f.code for f in report.errors]


def note_codes(report):
    return [f.code for f in report.findings if f.severity == rec.SEV_NOTE]


class FixtureCase(unittest.TestCase):
    """Base: copy the golden fixture tree into a scratch dir per test."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="d01-recon-test-"))
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        shutil.copytree(INVENTORY, self.tmp / "inventory")
        shutil.copytree(RUN, self.tmp / "run")
        self.inventory = self.tmp / "inventory"
        self.context_path = self.tmp / "run" / "run-context.json"
        self.capture = self.tmp / DISCOVERY
        self.xml = self.tmp / XML
        self.exit_file = self.tmp / EXIT
        self.manifest_path = self.tmp / MANIFEST
        self.jvm_xml = self.tmp / JVM_XML

    # -- file helpers -----------------------------------------------------
    def read(self, rel):
        return (self.tmp / rel).read_text(encoding="utf-8")

    def write(self, rel, text):
        p = self.tmp / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
        return p

    def manifest(self):
        return json.loads(self.manifest_path.read_text(encoding="utf-8"))

    def write_manifest(self, m):
        self.manifest_path.write_text(json.dumps(m, indent=2) + "\n", encoding="utf-8")

    def restamp_manifest(self):
        """Re-freeze the manifest over the CURRENT bytes (coordinator act)."""
        m = self.manifest()
        m["discoveryDigest"] = rec.sha256_file(self.capture)
        m["results"] = {p.name: rec.sha256_file(p)
                        for p in sorted(self.xml.parent.glob("TEST-*.xml"))}
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)

    def edit_capture(self, old, new, count=1, restamp=True):
        text = self.capture.read_text(encoding="utf-8")
        self.assertIn(old, text)
        self.capture.write_text(text.replace(old, new) if count is None
                                else text.replace(old, new, count), encoding="utf-8")
        if restamp:
            self.restamp_manifest()

    def edit_results_xml(self, old, new, count=1, restamp=True):
        text = self.xml.read_text(encoding="utf-8")
        self.assertIn(old, text)
        self.xml.write_text(text.replace(old, new) if count is None
                            else text.replace(old, new, count), encoding="utf-8")
        if restamp:
            self.restamp_manifest()

    def edit_context(self, **changes):
        ctx = json.loads(self.context_path.read_text(encoding="utf-8"))
        ctx.update(changes)
        self.context_path.write_text(json.dumps(ctx, indent=2), encoding="utf-8")

    def remove_variant_result(self, variant=MIGRATION_VARIANT):
        self.remove_testcase("org.example.app.data.local.db.MigrationChainTest", variant)

    def remove_testcase(self, cls, method):
        tc = '    <testcase name="%s" classname="%s" time="0.100" />\n' % (method, cls)
        text = self.xml.read_text(encoding="utf-8")
        self.assertIn(tc, text)
        self.xml.write_text(text.replace(tc, "", 1), encoding="utf-8")
        self.bump_attr('  <testsuite name="%s" ' % cls, "tests", -1)
        self.bump_attr("<testsuites ", "tests", -1)
        self.restamp_manifest()

    def mark_testcase(self, cls, method, child, attr, root_attr=None):
        tc = '    <testcase name="%s" classname="%s" time="0.100" />' % (method, cls)
        opening = tc[:-2]  # drop the self-closing '/>'
        block = '%s>\n      %s\n    </testcase>' % (opening, child)
        text = self.xml.read_text(encoding="utf-8")
        self.assertIn(tc, text)
        self.xml.write_text(text.replace(tc, block, 1), encoding="utf-8")
        self.bump_attr('  <testsuite name="%s" ' % cls, attr, 1)
        if root_attr:
            self.bump_attr("<testsuites ", root_attr, 1)
        self.restamp_manifest()

    def duplicate_testcase(self, cls, method):
        tc = '    <testcase name="%s" classname="%s" time="0.100" />' % (method, cls)
        text = self.xml.read_text(encoding="utf-8")
        self.assertIn(tc, text)
        self.xml.write_text(text.replace(tc, tc + "\n    " + tc, 1), encoding="utf-8")
        self.bump_attr('  <testsuite name="%s" ' % cls, "tests", 1)
        self.bump_attr("<testsuites ", "tests", 1)
        self.restamp_manifest()

    def bump_attr(self, line_prefix, key, delta):
        lines = self.xml.read_text(encoding="utf-8").splitlines(keepends=True)
        for i, line in enumerate(lines):
            if line.startswith(line_prefix):
                new = re.sub(r'\b%s="(\d+)"' % key,
                             lambda m: '%s="%d"' % (key, int(m.group(1)) + delta),
                             line, count=1)
                self.assertNotEqual(new, line, "%s %s" % (line_prefix, key))
                lines[i] = new
                self.xml.write_text("".join(lines), encoding="utf-8")
                return
        raise AssertionError("element not found: %s" % line_prefix)

    def manifest_add_result(self, path_on_disk):
        m = self.manifest()
        m["results"][path_on_disk.name] = rec.sha256_file(path_on_disk)
        self.write_manifest(m)

    def reconcile(self, jvm=True):
        return rec.reconcile(self.inventory, self.context_path,
                             families=["families/d01.json"],
                             jvm_results_dir=(self.tmp / JVM_DIR.name and
                                              self.tmp / "run/captures/jvm-results") if jvm else None)


class TestGoldenRun(FixtureCase):
    def test_golden_clean_run_zero_error_findings(self):
        report = self.reconcile()
        self.assertEqual([], report.errors)
        labels = report.summary["labels"]
        self.assertEqual(9, labels["androidSlots"])       # fromVersion1 double-slotted
        self.assertEqual(8, labels["androidTargets"])
        self.assertEqual(1, labels["jvmSlots"])
        self.assertEqual(1, labels["openSlots"])
        self.assertEqual(1, labels["openSlotsMapped"])
        self.assertEqual(0, labels["openSlotsUnmappableToEntryPoints"])
        self.assertEqual(1, labels["openCases"])
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertTrue(sinfo["discoveryChecked"])
        self.assertEqual(8, sinfo["discovered"])
        self.assertEqual(8, sinfo["reported"])
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])
        self.assertEqual({"numtests": 8, "ok": 8, "code": "-1"},
                         sinfo["discoveryTrailer"])

    def test_open_case_and_open_slot_have_no_expectations(self):
        report = self.reconcile()
        text = report.render()
        self.assertNotIn("D01.4.c2", text)
        self.assertNotIn("fromVersion5", text)

    def test_jvm_baseline_without_results_dir_is_a_note_not_silence(self):
        report = rec.reconcile(self.inventory, self.context_path,
                               families=["families/d01.json"], jvm_results_dir=None)
        self.assertEqual([], report.errors)
        self.assertIn(rec.JVM_BASELINE_NOT_RECONCILED, note_codes(report))

    def test_digest_is_stable_and_input_sensitive(self):
        first = self.reconcile().digest
        self.assertEqual(first, self.reconcile().digest)
        self.exit_file.write_text("1\n")
        self.restamp_manifest()
        self.assertNotEqual(first, self.reconcile().digest)
        self.assertTrue(first.startswith("rsha256:"))


class TestRunIdentity(FixtureCase):
    """P1: discovery and results share one coordinator-frozen run identity."""

    def test_context_without_run_id_is_rejected(self):
        self.edit_context(runId="")
        with self.assertRaises(rec.ContextError):
            self.reconcile()

    def test_capture_run_id_mismatch_is_rejected(self):
        self.edit_capture("# run-id=fixture-golden-d01-r2", "# run-id=some-other-run")
        self.assertIn(rec.RUN_ID_MISMATCH, codes(self.reconcile()))

    def test_capture_wrong_runner_is_rejected(self):
        self.edit_capture("# runner=org.example.app.testing.HiltTestRunner",
                          "# runner=androidx.test.runner.AndroidJUnitRunner")
        self.assertIn(rec.RUNNER_MISMATCH, codes(self.reconcile()))

    def test_capture_wrong_package_is_rejected(self):
        self.edit_capture("# test-package=org.example.app.debug.test",
                          "# test-package=org.example.app.test")
        self.assertIn(rec.PACKAGE_MISMATCH, codes(self.reconcile()))

    def test_capture_without_identity_header_is_unbound(self):
        for line in ("# run-id=", "# apk-app=", "# apk-test=", "# test-package=", "# runner="):
            text = self.capture.read_text(encoding="utf-8")
            line_to_drop = [l for l in text.splitlines() if l.startswith(line)][0] + "\n"
            self.capture.write_text(text.replace(line_to_drop, "", 1), encoding="utf-8")
        self.restamp_manifest()
        self.assertIn(rec.CAPTURE_UNBOUND, codes(self.reconcile()))

    def test_capture_apk_digest_mismatch_is_rejected(self):
        self.edit_capture("# apk-test=sha256:fixture-frozen-androidtest-apk-digest",
                          "# apk-test=sha256:different-apk")
        self.assertIn(rec.APK_MISMATCH, codes(self.reconcile()))

    def test_context_without_frozen_apks_fails_closed(self):
        self.edit_context(frozenApkDigests=None)
        self.assertIn(rec.APK_UNFROZEN, codes(self.reconcile()))

    def test_incomplete_listing_without_trailer_is_rejected(self):
        lines = [l for l in self.capture.read_text(encoding="utf-8").splitlines()
                 if not l.startswith("INSTRUMENTATION_RESULT")
                 and not l.startswith("INSTRUMENTATION_CODE")
                 and "OK (8 tests)" not in l and "Time: 0.100" != l]
        self.capture.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.restamp_manifest()
        self.assertIn(rec.INCOMPLETE_DISCOVERY, codes(self.reconcile()))

    def test_listing_with_failed_summary_is_rejected(self):
        self.edit_capture("OK (8 tests)", "FAILURES!!!\nTests run: 8,  Failures: 8")
        self.assertIn(rec.FAILED_DISCOVERY, codes(self.reconcile()))

    def test_listing_count_mismatch_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=9", count=None)
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(self.reconcile()))

    def test_archived_results_without_manifest_are_not_same_run_evidence(self):
        self.manifest_path.unlink()
        report = self.reconcile()
        self.assertIn(rec.UNRECORDED_MANIFEST, codes(report))
        # The XML still on disk binds nothing: no per-target flood, no pass claims.
        self.assertNotIn(rec.MISSING_RESULT, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_manifest_run_id_mismatch_is_rejected(self):
        m = self.manifest()
        m["runId"] = "another-run"
        self.write_manifest(m)
        self.assertIn(rec.RUN_ID_MISMATCH, codes(self.reconcile()))

    def test_manifest_without_launch_digest_is_rejected(self):
        m = self.manifest()
        del m["discoveryDigest"]
        self.write_manifest(m)
        self.assertIn(rec.DISCOVERY_DIGEST_MISMATCH, codes(self.reconcile()))

    def test_manifest_pointing_at_other_capture_is_rejected(self):
        m = self.manifest()
        m["discoveryDigest"] = "sha256:not-this-launch"
        self.write_manifest(m)
        self.assertIn(rec.DISCOVERY_DIGEST_MISMATCH, codes(self.reconcile()))


class TestD01Activation(FixtureCase):
    """P1: the bounded gate cannot silently drop required D01 targets."""

    def test_non_d01_activation_is_rejected(self):
        self.edit_context(activatedPackages=["D02"])
        report = self.reconcile()
        self.assertEqual([rec.D01_ACTIVATION_REQUIRED], codes(report))
        # Capture-level binding is still verified, but no target flood runs.
        self.assertNotIn(rec.NO_ACTIVATED_TARGETS, codes(report))

    def test_zero_effective_d01_targets_fail_the_gate(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["status"] == "grounded":
                    case["status"] = "open"
                    case["result"] = "open"
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        # D01 is declared in the context, but no slot effectively routes there.
        self.assertIn(rec.NO_ACTIVATED_TARGETS, codes(report))

    def test_parameter_result_transition_keeps_the_required_slot(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c3":
                    for param in case["parameters"]:
                        if param["id"] == "fromVersion2":
                            param["result"] = "pass"
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual(8, report.summary["labels"]["androidTargets"])

    def test_case_result_transition_keeps_the_required_slot(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c1":
                    case["result"] = "pass"
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual(8, report.summary["labels"]["androidTargets"])

    def test_per_parameter_first_runnable_is_the_effective_window(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c3":
                    case["parameters"].append({
                        "id": "fromVersion6", "result": "grounded",
                        "grounding": {"source": "androidTest",
                                      "class": "org.example.app.data.local.db.MigrationChainTest",
                                      "method": "fromVersion6"},
                        "firstRunnable": "D02"})
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        # The D02-routed parameter is loaded but NOT activated in the D01 window.
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual(9, report.summary["labels"]["androidSlots"])
        self.assertEqual(8, report.summary["labels"]["androidTargets"])
        self.assertEqual(1, report.summary["labels"]["targetsRoutedOutsideD01Window"])
        # Declaring extra windows in the context does NOT activate it: the
        # effective window is the slot's own firstRunnable, and out-of-scope
        # windows are reported as ignored.
        self.edit_context(activatedPackages=["D01", "D02"])
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertIn(rec.DECLARED_WINDOWS_IGNORED, note_codes(report))
        self.assertEqual(8, report.summary["labels"]["androidTargets"])
        # Routing the parameter INTO the D01 window activates it — and it
        # must then be missing from the run.
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c3":
                    for param in case["parameters"]:
                        if param["id"] == "fromVersion6":
                            param["firstRunnable"] = "D01"
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertIn(rec.MISSING_DISCOVERY, codes(report))
        self.assertIn(rec.MISSING_VARIANT_RESULT, codes(report))
        self.assertIn("D01.1.c3/fromVersion6",
                      [f.location for f in report.findings
                       if f.code == rec.MISSING_VARIANT_RESULT])


class TestSpelling(FixtureCase):
    def test_misspelled_method_in_inventory_grounding_is_missing_from_discovery(self):
        typo = "hideRemovesTheLaneAndRestorBringsItBack"
        self.edit_capture(LANE_METHOD, typo, count=2)
        report = self.reconcile()
        self.assertIn(rec.MISSING_DISCOVERY, codes(report))
        self.assertIn(rec.UNDISCOVERED_RESULT, codes(report))
        hints = [f.message for f in report.findings
                 if f.code == rec.GROUNDING_SPELLING_HINT]
        self.assertTrue(any(typo in h for h in hints))

    def test_misspelled_class_in_inventory_grounding_is_missing(self):
        self.edit_capture("INSTRUMENTATION_STATUS: class=org.example.app.data.repository.FollowRepositoryTest",
                          "INSTRUMENTATION_STATUS: class=org.example.app.data.repository.FollowRepositoryTests",
                          count=2)
        report = self.reconcile()
        self.assertIn(rec.MISSING_DISCOVERY, codes(report))
        self.assertIn(rec.UNDISCOVERED_RESULT, codes(report))

    def test_result_not_in_discovery_is_undiscovered(self):
        self.edit_capture("fromVersion2", "fromVersionRenamed", count=2)
        report = self.reconcile()
        self.assertIn(rec.MISSING_DISCOVERY, codes(report))
        self.assertIn(rec.UNDISCOVERED_RESULT, codes(report))
        self.assertIn(rec.GROUNDING_SPELLING_HINT, note_codes(report))
        undiscovered = [f for f in report.findings if f.code == rec.UNDISCOVERED_RESULT]
        self.assertTrue(any("near match" in f.message for f in undiscovered))


class TestSkipsAndFailures(FixtureCase):
    def test_skipped_result_is_rejected(self):
        self.mark_testcase(
            "org.example.app.ui.LanePrefsE2ETest", "reorderChangesTheLaneSequence",
            "<skipped />", "skipped", root_attr="skipped")
        report = self.reconcile()
        self.assertIn(rec.IGNORED_RESULT, codes(report))
        self.assertNotIn(rec.SKIP_COUNT_MISMATCH, codes(report))
        self.assertNotIn(rec.XML_COUNT_MISMATCH, codes(report))

    def test_unattributable_skip_count_fails_closed(self):
        # Skips declared only at the attribute level: no testcase marker can
        # be attributed to them — the report is tainted, zero records bind.
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ', "skipped", 1)
        self.bump_attr("<testsuites ", "skipped", 1)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.SKIP_COUNT_MISMATCH, codes(report))
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_failed_result_is_recorded_as_fail(self):
        self.mark_testcase(
            "org.example.app.ui.LanePrefsE2ETest", "reorderChangesTheLaneSequence",
            '<failure message="lane order mismatch" type="AssertionError">at line 1</failure>',
            "failures", root_attr="failures")
        report = self.reconcile()
        self.assertIn(rec.FAIL_RESULT, codes(report))
        self.assertNotIn(rec.IGNORED_RESULT, codes(report))
        self.assertNotIn(rec.XML_COUNT_MISMATCH, codes(report))


class TestListOnlyIsNotExecution(FixtureCase):
    def test_case_slot_in_discovery_without_result_is_missing(self):
        self.remove_testcase("org.example.app.data.repository.FollowRepositoryTest",
                             "sameExternalIdDifferentSourceIsADifferentFollow")
        report = self.reconcile()
        self.assertIn(rec.MISSING_RESULT, codes(report))
        self.assertIn("D01.1.c4", [f.location for f in report.findings
                                   if f.code == rec.MISSING_RESULT])
        self.assertNotIn(rec.UNDISCOVERED_RESULT, codes(report))

    def test_parameter_variant_in_discovery_without_result_is_missing_variant(self):
        self.remove_variant_result()
        report = self.reconcile()
        self.assertIn(rec.MISSING_VARIANT_RESULT, codes(report))
        loc = [f.location for f in report.findings if f.code == rec.MISSING_VARIANT_RESULT]
        self.assertIn("D01.1.c3/%s" % MIGRATION_VARIANT, loc)
        self.assertNotIn(rec.MISSING_RESULT, codes(report))

    def test_variant_missing_from_both_sides_also_breaks_discovery(self):
        self.remove_variant_result()  # fromVersion3 result gone
        self.edit_capture(  # fromVersion2 renamed in the listing: its result becomes an orphan
            "INSTRUMENTATION_STATUS: test=fromVersion2",
            "INSTRUMENTATION_STATUS: test=fromVersion2Gone", count=2)
        report = self.reconcile()
        self.assertIn(rec.MISSING_VARIANT_RESULT, codes(report))
        self.assertIn(rec.MISSING_DISCOVERY, codes(report))
        self.assertIn(rec.UNDISCOVERED_RESULT, codes(report))


class TestDuplicateAndStaleReports(FixtureCase):
    def stale_copy(self):
        shutil.copy(self.xml, self.xml.with_name("TEST-ExampleD01(AVD) - 9.xml"))

    def test_second_manifest_bound_report_set_is_a_stale_duplicate(self):
        self.stale_copy()
        self.manifest_add_result(self.xml.with_name("TEST-ExampleD01(AVD) - 9.xml"))
        report = self.reconcile()
        self.assertIn(rec.DUPLICATE_REPORT, codes(report))
        self.assertIn(" - 9.xml", " ".join(f.location for f in report.findings
                                           if f.code == rec.DUPLICATE_REPORT))

    def test_unmanifested_result_file_is_not_same_run_evidence(self):
        self.stale_copy()  # on disk, but the manifest does not bind it
        report = self.reconcile()
        self.assertIn(rec.UNMANIFESTED_RESULT, codes(report))
        self.assertEqual(1, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_result_digest_drift_is_rejected(self):
        self.xml.write_text(self.xml.read_text(encoding="utf-8") + "<!-- drift -->\n",
                            encoding="utf-8")
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_manifest_path_escape_is_rejected(self):
        m = self.manifest()
        m["results"] = {"../../outside.xml": "sha256:x"}
        self.write_manifest(m)
        self.assertIn(rec.MANIFEST_PATH_ESCAPE, codes(self.reconcile()))

    def test_manifested_but_missing_file_is_rejected(self):
        m = self.manifest()
        m["results"]["TEST-Ghost(AVD) - 1.xml"] = "sha256:ghost"
        self.write_manifest(m)
        self.assertIn(rec.MANIFEST_FILE_MISSING, codes(self.reconcile()))

    def test_duplicate_testcase_within_one_report_is_rejected(self):
        self.duplicate_testcase("org.example.app.data.local.db.MigrationChainTest", "fromVersion4")
        self.assertIn(rec.DUPLICATE_RESULT, codes(self.reconcile()))

    def test_capture_tree_digest_mismatch_is_stale(self):
        self.edit_capture("# tree=sha256:fixture-frozen-tree-digest-0001",
                          "# tree=sha256:fixture-frozen-tree-digest-0000", restamp=False)
        report = self.reconcile()
        self.assertIn(rec.STALE_DISCOVERY, codes(report))
        self.assertIn(rec.DISCOVERY_DIGEST_MISMATCH, codes(report))

    def test_missing_frozen_digest_fails_closed(self):
        self.edit_context(frozenTreeDigest=None)
        self.assertIn(rec.STALE_TREE, codes(self.reconcile()))

    def test_capture_header_serial_mismatch(self):
        self.edit_capture("# serial=emulator-5558", "# serial=emulator-9999")
        self.assertIn(rec.SERIAL_MISMATCH, codes(self.reconcile()))

    def test_every_suite_must_declare_the_recorded_serial(self):
        self.edit_results_xml('<property name="device" value="emulator-5558" />',
                              '<property name="device" value="emulator-5554" />', count=None)
        report = self.reconcile()
        self.assertIn(rec.SERIAL_MISMATCH, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_one_unbound_suite_taints_the_whole_report(self):
        # Drop the device property of ONE suite: the file cannot bind.
        first_prop = '    <properties>\n      <property name="device" value="emulator-5558" />\n    </properties>\n'
        text = self.xml.read_text(encoding="utf-8")
        self.assertGreaterEqual(text.count(first_prop), 1)
        self.xml.write_text(text.replace(first_prop, "", 1), encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.SERIAL_UNBOUND, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_mixed_device_report_is_rejected(self):
        self.edit_results_xml('<property name="device" value="emulator-5558" />',
                              '<property name="device" value="emulator-5554" />', count=1)
        report = self.reconcile()
        self.assertIn(rec.MIXED_DEVICE_REPORT, codes(report))

    def test_nonzero_run_exit_code_is_a_finding(self):
        self.exit_file.write_text("1\n")
        m = self.manifest()
        m["exitCode"] = 1
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)
        self.assertIn(rec.RUN_EXIT_NONZERO, codes(self.reconcile()))

    def test_exit_file_drift_from_manifest_is_rejected(self):
        self.exit_file.write_text("1\n")  # manifest still says digest/exit of "0"
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))
        self.assertIn(rec.EXIT_CODE_MISMATCH, codes(report))

    def test_unrecorded_discovery_is_one_capture_level_error_not_a_flood(self):
        self.capture.unlink()
        report = self.reconcile()
        self.assertEqual([rec.UNRECORDED_DISCOVERY], codes(report))
        self.assertFalse(report.summary["serials"]["emulator-5558"]["discoveryChecked"])

    def test_unrecorded_results_is_a_capture_level_error(self):
        for f in self.xml.parent.glob("TEST-*.xml"):
            f.unlink()
        report = self.reconcile()
        self.assertIn(rec.UNRECORDED_RESULTS, codes(report))
        self.assertIn(rec.MANIFEST_FILE_MISSING, codes(report))

    def test_derived_capture_is_rejected_as_not_a_genuine_listing(self):
        self.edit_capture("# derived=false", "# derived=true")
        self.assertIn(rec.DERIVED_DISCOVERY, codes(self.reconcile()))


class TestJvmOutcomes(FixtureCase):
    def test_jvm_baseline_reconciles_against_jvm_xml(self):
        report = self.reconcile(jvm=True)
        self.assertEqual([], report.errors)
        self.assertNotIn(rec.JVM_BASELINE_NOT_RECONCILED, note_codes(report))
        self.assertEqual(1, report.summary["jvm"]["reported"])

    def test_jvm_slot_missing_result_is_reported(self):
        self.jvm_xml.write_text(self.jvm_xml.read_text(encoding="utf-8").replace(
            '<testcase name="mutationSkipsFailTheChecker" '
            'classname="org.example.app.testing.DiscoveryCheckerTest" time="0.400" />', ""))
        report = self.reconcile(jvm=True)
        self.assertIn(rec.MISSING_RESULT, codes(report))
        self.assertIn("D01.4.c3", [f.location for f in report.findings
                                   if f.code == rec.MISSING_RESULT])

    def test_duplicate_skipped_jvm_record_cannot_hide_behind_the_pass(self):
        text = self.jvm_xml.read_text(encoding="utf-8")
        text = text.replace('tests="1" skipped="0"', 'tests="2" skipped="1"')
        text = text.replace("</testsuite>",
                            '    <testcase name="mutationSkipsFailTheChecker" '
                            'classname="org.example.app.testing.DiscoveryCheckerTest" '
                            'time="0.400">\n      <skipped />\n    </testcase>\n</testsuite>')
        self.jvm_xml.write_text(text, encoding="utf-8")
        report = self.reconcile(jvm=True)
        self.assertIn(rec.DUPLICATE_RESULT, codes(report))
        self.assertIn(rec.IGNORED_RESULT, codes(report))

    def test_duplicate_passing_jvm_record_is_still_a_finding(self):
        text = self.jvm_xml.read_text(encoding="utf-8")
        text = text.replace('tests="1" skipped="0"', 'tests="2" skipped="0"')
        text = text.replace("</testsuite>",
                            '    <testcase name="mutationSkipsFailTheChecker" '
                            'classname="org.example.app.testing.DiscoveryCheckerTest" '
                            'time="0.400" />\n</testsuite>')
        self.jvm_xml.write_text(text, encoding="utf-8")
        report = self.reconcile(jvm=True)
        self.assertIn(rec.DUPLICATE_RESULT, codes(report))
        self.assertNotIn(rec.IGNORED_RESULT, codes(report))

    def test_jvm_skipped_slot_is_rejected(self):
        text = self.jvm_xml.read_text(encoding="utf-8")
        self.jvm_xml.write_text(text.replace(
            'time="0.400" />', 'time="0.400">\n      <skipped />\n    </testcase>').replace(
            'skipped="0"', 'skipped="1"'), encoding="utf-8")
        self.assertIn(rec.IGNORED_RESULT, codes(self.reconcile(jvm=True)))


class TestXmlDeclaredCounts(FixtureCase):
    """P1: declared XML counts and unique device properties are validated."""

    def test_suite_declared_total_inflation_taints_the_report(self):
        self.bump_attr('  <testsuite name="org.example.app.data.local.db.MigrationChainTest" ',
                       "tests", 2)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_root_declared_total_mismatch_is_rejected(self):
        self.bump_attr("<testsuites ", "tests", 3)  # declared > actual
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assertTrue(any("testsuites root" in f.message
                            for f in report.findings if f.code == rec.XML_COUNT_MISMATCH))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_declared_failures_mismatch_is_rejected(self):
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ',
                       "failures", 1)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assertTrue(any("declares failures=1" in f.message
                            for f in report.findings if f.code == rec.XML_COUNT_MISMATCH))

    def test_duplicate_device_property_is_ambiguous(self):
        text = self.xml.read_text(encoding="utf-8")
        first_prop = ('    <properties>\n'
                      '      <property name="device" value="emulator-5558" />\n')
        twin = ('      <property name="device" value="emulator-5554" />\n')
        self.assertIn(first_prop, text)
        self.xml.write_text(text.replace(
            first_prop, first_prop + twin, 1), encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.AMBIGUOUS_DEVICE_PROPERTY, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])


class TestCaptureTrailer(FixtureCase):
    """P1: a valid terminal INSTRUMENTATION_CODE and uniform advertised totals."""

    def test_terminal_code_zero_is_a_valid_completion(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: 0")
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual("0", report.summary["serials"]["emulator-5558"]["discoveryTrailer"]["code"])

    def test_unparseable_terminal_code_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: DONE")
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(self.reconcile()))

    def test_signal_terminal_code_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: -15")
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(self.reconcile()))

    def test_nonuniform_advertised_totals_are_rejected(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=9", count=1)
        report = self.reconcile()
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(report))
        self.assertTrue(any("non-uniform" in f.message for f in report.findings
                            if f.code == rec.DISCOVERY_COUNT_MISMATCH))

    def test_uniform_total_still_must_match_parsed_identities(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=9", count=None)
        report = self.reconcile()
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(report))
        self.assertTrue(any("must agree" in f.message for f in report.findings
                            if f.code == rec.DISCOVERY_COUNT_MISMATCH))


class TestExitReceipt(FixtureCase):
    """P1: strict scalar or uniquely-matching serial receipt; int exitCode."""

    def write_receipt(self, text, exit_code=0):
        self.exit_file.write_text(text, encoding="utf-8")
        m = self.manifest()
        m["exitCode"] = exit_code
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)

    def test_strict_scalar_is_the_known_good_control(self):
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["exitCode"])

    def test_uniquely_matching_serial_receipt_is_accepted(self):
        self.write_receipt("emulator-5554 0\nemulator-5558 0\n")
        self.assertEqual([], codes(self.reconcile()))

    def test_duplicate_matching_receipt_lines_are_ambiguous(self):
        self.write_receipt("emulator-5558 0\nemulator-5558 0\n")
        self.assertIn(rec.EXIT_CODE_AMBIGUOUS, codes(self.reconcile()))

    def test_foreign_content_poisons_the_receipt(self):
        self.write_receipt("emulator-5558 0\nINSTRUMENTATION_CODE: whatever\n")
        self.assertIn(rec.EXIT_CODE_UNPARSEABLE, codes(self.reconcile()))

    def test_zero_matching_receipt_lines_are_rejected(self):
        self.write_receipt("emulator-5554 0\nemulator-5556 0\n")
        self.assertIn(rec.EXIT_CODE_NO_RECEIPT, codes(self.reconcile()))

    def test_manifest_exit_code_bool_is_excluded(self):
        self.write_receipt("0\n")
        m = self.manifest()
        m["exitCode"] = True
        self.write_manifest(m)
        self.assertIn(rec.MANIFEST_MALFORMED, codes(self.reconcile()))

    def test_manifest_exit_code_string_is_excluded(self):
        self.write_receipt("0\n")
        m = self.manifest()
        m["exitCode"] = "0"
        self.write_manifest(m)
        self.assertIn(rec.MANIFEST_MALFORMED, codes(self.reconcile()))

    def test_manifest_exit_code_missing_is_excluded(self):
        self.write_receipt("0\n")
        m = self.manifest()
        del m["exitCode"]
        self.write_manifest(m)
        self.assertIn(rec.MANIFEST_MALFORMED, codes(self.reconcile()))

    def test_digest_hashes_the_manifest_selected_receipt(self):
        custom = self.xml.parent / "custom-exit.txt"
        custom.write_text("0\n", encoding="utf-8")
        m = self.manifest()
        m["exitCodeFile"] = "custom-exit.txt"
        m["exitCodeFileDigest"] = rec.sha256_file(custom)
        self.write_manifest(m)
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertIn("exit-code:emulator-5558:custom-exit.txt", report.summary["files"])
        # The DEFAULT-named file is not selected anymore: removing it is inert.
        default = self.exit_file
        stashed = default.read_bytes()
        default.unlink()
        self.assertEqual([], codes(self.reconcile()))
        # Drift in the SELECTED receipt is caught both as binding and digest.
        custom.write_text("0 \n", encoding="utf-8")
        m = self.manifest()
        m["exitCodeFileDigest"] = rec.sha256_file(custom)
        self.write_manifest(m)
        first = self.reconcile().digest
        custom.write_text("0  \n", encoding="utf-8")
        m = self.manifest()
        m["exitCodeFileDigest"] = rec.sha256_file(custom)
        self.write_manifest(m)
        self.assertNotEqual(first, self.reconcile().digest)
        default.write_bytes(stashed)


class TestSiblingInference(FixtureCase):
    """P2: sibling classes are inferred only after ALL parameters are known."""

    def reorder_open_param_first(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c3":
                    params = case["parameters"]
                    open_idx = next(i for i, p in enumerate(params) if p["id"] == "fromVersion5")
                    case["parameters"] = [params[open_idx]] + params[:open_idx] + params[open_idx + 1:]
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))

    def test_open_parameter_declared_before_its_siblings_is_still_mapped(self):
        self.reorder_open_param_first()
        report = self.reconcile()
        self.assertEqual([], report.errors)
        labels = report.summary["labels"]
        self.assertEqual(1, labels["openSlotsMapped"])
        self.assertEqual(0, labels["openSlotsUnmappableToEntryPoints"])

    def test_sibling_less_open_slot_is_reported_unmappable(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        d14 = [f for f in data["families"] if f["id"] == "D01.4"][0]
        d14["cases"].append({
            "id": "D01.4.c4", "title": "future case with a sibling-less open slot",
            "status": "open", "result": "open", "locales": ["en", "ru"],
            "elementIds": ["D01.4.e1"], "firstRunnable": "D01",
            "parameters": [{"id": "futureThing", "result": "open"}],
            "expected": [], "forbidden": [], "evidence": [], "requiredAssertions": []})
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertEqual([], report.errors)
        labels = report.summary["labels"]
        self.assertEqual(1, labels["openSlotsUnmappableToEntryPoints"])
        self.assertIn("1 unmappable", report.render())
        self.assertNotIn("futureThing", report.render())


class TestOpenSlotsHonesty(FixtureCase):
    """P2: unmappable open slots are reported; no watching is claimed."""

    def test_unmappable_open_slot_is_counted_and_not_claimed(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        d14 = [f for f in data["families"] if f["id"] == "D01.4"][0]
        d14["cases"].append({
            "id": "D01.4.c4", "title": "future case with a sibling-less open slot",
            "status": "open", "result": "open", "locales": ["en", "ru"],
            "elementIds": ["D01.4.e1"], "firstRunnable": "D01",
            "parameters": [{"id": "futureThing", "result": "open"}],
            "expected": [], "forbidden": [], "evidence": [], "requiredAssertions": []})
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertEqual([], report.errors)
        labels = report.summary["labels"]
        self.assertEqual(2, labels["openSlots"])
        self.assertEqual(1, labels["openSlotsMapped"])
        self.assertEqual(1, labels["openSlotsUnmappableToEntryPoints"])
        self.assertIn("1 unmappable", report.render())
        self.assertNotIn("futureThing", report.render())  # not watched, not claimed

    def test_mapped_open_slot_execution_is_still_rejected(self):
        extra_block = ("INSTRUMENTATION_STATUS: id=AndroidJUnitRunner\n"
                       "INSTRUMENTATION_STATUS: current=9\n"
                       "INSTRUMENTATION_STATUS: class=org.example.app.data.local.db.MigrationChainTest\n"
                       "INSTRUMENTATION_STATUS: test=fromVersion5\n"
                       "INSTRUMENTATION_STATUS: numtests=9\n"
                       "INSTRUMENTATION_STATUS_CODE: 1\n")
        self.edit_capture("INSTRUMENTATION_RESULT: stream=",
                          extra_block + "INSTRUMENTATION_RESULT: stream=", restamp=False)
        suite_xml = ('  <testsuite name="org.example.app.data.local.db.MigrationChainTest" tests="1" '
                     'failures="0" errors="0" skipped="0" time="0.100" '
                     'timestamp="2026-12-16T01:34:41" hostname="localhost">\n'
                     '    <properties>\n      <property name="device" value="emulator-5558" />\n'
                     '    </properties>\n'
                     '    <testcase name="fromVersion5" classname="org.example.app.data.local.db.MigrationChainTest" time="0.100" />\n'
                     '  </testsuite>\n')
        self.xml.write_text(self.xml.read_text(encoding="utf-8").replace(
            "</testsuites>", suite_xml + "</testsuites>"), encoding="utf-8")
        # The injected open-slot result must be a COUNT-CONSISTENT, clean
        # report: under the atomic file-integrity gate a root declared
        # total left at 8 against 9 actual testcases would reject the file
        # outright, and the open-slot execution claim could not surface.
        self.bump_attr("<testsuites ", "tests", 1)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.OPEN_TARGET_LISTED, codes(report))
        self.assertIn(rec.OPEN_TARGET_EXECUTED, codes(report))
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(report))  # the listing stopped matching its own totals
        self.assertNotIn(rec.XML_COUNT_MISMATCH, codes(report))

    def test_inventory_label_conflict_is_a_note(self):
        data = json.loads(self.read("inventory/families/d01.json"))
        for fam in data["families"]:
            for case in fam["cases"]:
                if case["id"] == "D01.1.c3":
                    for param in case["parameters"]:
                        if param["id"] == "fromVersion5":
                            param["grounding"] = {"source": "androidTest",
                                                  "class": "org.example.app.data.local.db.MigrationChainTest",
                                                  "method": "fromVersion5"}
        self.write("inventory/families/d01.json", json.dumps(data, indent=2))
        report = self.reconcile()
        self.assertIn(rec.INVENTORY_LABEL_CONFLICT, note_codes(report))
        self.assertEqual([], report.errors)


class TestDigestUniqueness(FixtureCase):
    """P2: every capture file is hashed under its own key; nothing overwrites."""

    def test_every_capture_file_has_a_unique_digest_entry(self):
        self.stale_copy_helper()
        report = self.reconcile()
        files = report.summary["files"]
        self.assertEqual(len(files), len(set(files)))  # keys are unique
        self.assertIn("results:emulator-5558:TEST-ExampleD01(AVD) - 10.xml", files)
        self.assertIn("results:emulator-5558:TEST-ExampleD01(AVD) - 9.xml", files)
        self.assertIn("exit-code:emulator-5558:test-result-exit-code.txt", files)
        self.assertIn("manifest:emulator-5558", files)
        self.assertIn("discovery:emulator-5558", files)
        self.assertIn("jvm-results:TEST-org.example.app.testing.DiscoveryCheckerTest.xml", files)

    def stale_copy_helper(self):
        shutil.copy(self.xml, self.xml.with_name("TEST-ExampleD01(AVD) - 9.xml"))
        self.manifest_add_result(self.xml.with_name("TEST-ExampleD01(AVD) - 9.xml"))

    def test_changing_the_first_file_changes_the_digest(self):
        self.stale_copy_helper()
        d_two_files = self.reconcile().digest
        # Mutate the FIRST file (kept stale on purpose: drift is a finding,
        # and the digest must still move with the bytes).
        self.xml.write_text(self.xml.read_text(encoding="utf-8") + "<!-- drift -->\n",
                            encoding="utf-8")
        d_after_first_change = self.reconcile().digest
        self.assertNotEqual(d_two_files, d_after_first_change)
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))

    def test_changing_the_exit_file_changes_the_digest(self):
        d1 = self.reconcile().digest
        self.exit_file.write_text("0 \n")  # same code, different bytes
        m = self.manifest()
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)
        d2 = self.reconcile().digest
        self.assertNotEqual(d1, d2)


class TestRecorderHostSide(FixtureCase):
    """The external runner command: invocation built + parsed host-side, fake adb only."""

    def fake_adb(self, payload, exit_code=0):
        script = self.tmp / ("fake-adb-%d" % (abs(hash(payload)) % 100000))
        script.write_text("#!/bin/sh\n"
                          "cat <<'D01_RECON_PAYLOAD'\n%s\nD01_RECON_PAYLOAD\n"
                          "exit %d\n" % (payload.rstrip("\n"), exit_code))
        script.chmod(script.stat().st_mode | stat.S_IEXEC)
        return script

    def payload_from_golden_capture(self):
        text = (FIXTURES / "run" / "captures" / "discovery-emulator-5558.txt").read_text(encoding="utf-8")
        return text.split("---\n", 1)[1]

    def cli(self, *args):
        return subprocess.run(
            [sys.executable, str(HERE / "d01_reconcile.py")] + list(args),
            capture_output=True, text=True, timeout=120)

    def test_print_command_executes_nothing(self):
        result = self.cli("record-discovery", "--run-context", str(self.context_path),
                          "--serial", "emulator-5558", "--out", str(self.tmp / "cap.txt"),
                          "--print-command")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("am instrument", result.stdout)
        self.assertIn("-e log true", result.stdout)
        self.assertIn("org.example.app.debug.test/org.example.app.testing.HiltTestRunner", result.stdout)
        self.assertFalse((self.tmp / "cap.txt").exists())

    def test_record_with_fake_adb_writes_stamped_parseable_capture(self):
        out = self.tmp / "run" / "recorded" / "discovery-emulator-5558.txt"
        result = self.cli("record-discovery", "--run-context", str(self.context_path),
                          "--serial", "emulator-5558", "--out", str(out),
                          "--adb", str(self.fake_adb(self.payload_from_golden_capture())),
                          "--recorded-at", "2026-12-16T12:00:00Z")
        self.assertEqual(0, result.returncode, result.stderr)
        text = out.read_text(encoding="utf-8")
        self.assertIn("# readaloud-discovery-capture v2", text)
        self.assertIn("# run-id=fixture-golden-d01-r2", text)
        self.assertIn("# serial=emulator-5558", text)
        self.assertIn("# tree=sha256:fixture-frozen-tree-digest-0001", text)
        self.assertIn("# apk-app=sha256:fixture-frozen-app-apk-digest", text)
        self.assertIn("# apk-test=sha256:fixture-frozen-androidtest-apk-digest", text)
        self.assertIn("# derived=false", text)
        # Wire the recorded capture in and re-freeze the manifest over it.
        self.edit_context(serials=[{"serial": "emulator-5558",
                                    "discovery": "recorded/discovery-emulator-5558.txt",
                                    "resultsDir": "captures/results/emulator-5558"}])
        m = self.manifest()
        m["discoveryDigest"] = rec.sha256_file(out)
        self.write_manifest(m)
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertEqual(8, report.summary["serials"]["emulator-5558"]["discovered"])

    def test_recorded_listing_without_completeness_metadata_is_flagged(self):
        payload = self.payload_from_golden_capture().splitlines()
        truncated = "\n".join(l for l in payload
                              if not l.startswith("INSTRUMENTATION_RESULT")
                              and not l.startswith("INSTRUMENTATION_CODE")
                              and "OK (8 tests)" not in l) + "\n"
        out = self.tmp / "run" / "recorded" / "truncated.txt"
        self.cli("record-discovery", "--run-context", str(self.context_path),
                 "--serial", "emulator-5558", "--out", str(out),
                 "--adb", str(self.fake_adb(truncated)), "--recorded-at", "2026-12-16T12:00:00Z")
        self.edit_context(serials=[{"serial": "emulator-5558",
                                    "discovery": "recorded/truncated.txt",
                                    "resultsDir": "captures/results/emulator-5558"}])
        m = self.manifest()
        m["discoveryDigest"] = rec.sha256_file(out)
        self.write_manifest(m)
        self.assertIn(rec.INCOMPLETE_DISCOVERY, codes(self.reconcile()))

    def test_failing_discovery_command_is_reported_and_writes_no_capture(self):
        out = self.tmp / "cap.txt"
        result = self.cli("record-discovery", "--run-context", str(self.context_path),
                          "--serial", "emulator-5558", "--out", str(out),
                          "--adb", str(self.fake_adb("", exit_code=3)))
        self.assertEqual(2, result.returncode)
        self.assertIn("exit code 3", result.stderr)
        self.assertFalse(out.exists())

    def test_record_rejects_serial_outside_context(self):
        result = self.cli("record-discovery", "--run-context", str(self.context_path),
                          "--serial", "emulator-0000", "--out", str(self.tmp / "cap.txt"),
                          "--print-command")
        self.assertEqual(2, result.returncode)

    def test_verify_capture_roundtrip(self):
        result = self.cli("verify-capture",
                          str(FIXTURES / "run" / "captures" / "discovery-emulator-5558.txt"))
        self.assertEqual(0, result.returncode, result.stderr)
        entries = [line for line in result.stdout.splitlines()
                   if line.strip() and not line.startswith("#")]
        self.assertEqual(8, len(entries))
        self.assertTrue(all("#" in line for line in entries))


class TestStrictKeys(FixtureCase):
    """Only the exact INSTRUMENTATION_* keys parse; lookalikes are rejected."""

    def test_lookalike_status_key_is_malformed_never_ignored(self):
        self.edit_capture("INSTRUMENTATION_RESULT: stream=",
                          "INSTRUMENTATION_STATUS_BOGUS: class=org.example.app.ui.LanePrefsE2ETest\n"
                          "INSTRUMENTATION_STATUS: test=sneakyMethod\n"
                          "INSTRUMENTATION_RESULT: stream=")
        report = self.reconcile()
        self.assertIn(rec.MALFORMED_COMPLETION, codes(report))
        self.assertTrue(any("lookalike instrumentation key" in f.message
                            for f in report.findings if f.code == rec.MALFORMED_COMPLETION))
        self.assertEqual("rejected", report.summary["serials"]["emulator-5558"]["discoveryCapture"])

    def test_lookalike_trailer_cannot_satisfy_completeness(self):
        lines = self.capture.read_text(encoding="utf-8").splitlines()
        kept = [l for l in lines if not l.startswith("INSTRUMENTATION_RESULT:")
                and not l.startswith("INSTRUMENTATION_CODE:")
                and "OK (8 tests)" not in l]
        kept.append("INSTRUMENTATION_RESULT_BOGUS: stream=OK (8 tests)")
        kept.append("INSTRUMENTATION_CODE_BOGUS: -1")
        self.capture.write_text("\n".join(kept) + "\n", encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.INCOMPLETE_DISCOVERY, codes(report))
        self.assertNotIn(rec.CAPTURE_MALFORMED, codes(report))  # lookalikes are ignored, not trusted

    def test_lookalike_terminal_after_the_real_one_is_malformed(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1",
                          "INSTRUMENTATION_CODE: -1\nINSTRUMENTATION_CODE_BOGUS: 0")
        self.assertIn(rec.MALFORMED_COMPLETION, codes(self.reconcile()))

    @unittest.skipUnless(Path("/tmp/readaloud-d01-bound.REfgoAfw/emulator-5558/discovery.txt").is_file(),
                         "bound-run capture not mounted")
    def test_real_stamped_capture_is_a_strict_positive_control(self):
        capture = rec.load_capture(
            Path("/tmp/readaloud-d01-bound.REfgoAfw/emulator-5558/discovery.txt"))
        self.assertEqual(467, len(capture.entries))
        self.assertEqual([], capture.completion_problems)
        self.assertEqual([], rec.capture_completeness_findings(capture, "probe"))


class TestTerminalStructure(FixtureCase):
    """Exactly one valid terminal code; duplicates and trailing content rejected."""

    def golden_has_clean_completion(self):
        capture = rec.load_capture(self.capture)
        self.assertEqual([], rec.capture_completeness_findings(capture, "probe"))
        return capture

    def test_positive_control_golden_completion_is_clean(self):
        capture = self.golden_has_clean_completion()
        self.assertEqual("-1", capture.code_value)
        self.assertEqual(8, capture.ok_count)

    def test_duplicate_terminal_kill_then_zero_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1",
                          "INSTRUMENTATION_CODE: 137\nINSTRUMENTATION_CODE: 0")
        report = self.reconcile()
        self.assertIn(rec.MALFORMED_COMPLETION, codes(report))
        self.assertTrue(any("more than one" in f.message or "terminal" in f.message
                            for f in report.findings if f.code == rec.MALFORMED_COMPLETION))
        # The fabricated clean code must not launder the kill code either.
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(report))
        self.assertEqual("rejected",
                         report.summary["serials"]["emulator-5558"]["discoveryCapture"])

    def test_content_after_the_terminal_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1",
                          "INSTRUMENTATION_CODE: -1\nsmuggled tail content 123")
        report = self.reconcile()
        self.assertIn(rec.MALFORMED_COMPLETION, codes(report))
        self.assertTrue(any("follows the terminal" in f.message
                            for f in report.findings if f.code == rec.MALFORMED_COMPLETION))

    def test_trailing_result_trailer_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1",
                          "INSTRUMENTATION_CODE: -1\nINSTRUMENTATION_RESULT: stream=OK (8 tests)")
        self.assertIn(rec.MALFORMED_COMPLETION, codes(self.reconcile()))


class TestXmlCountValidity(FixtureCase):
    """Absent declared counts are legal; provided garbage is a distinct finding."""

    def strip_declared_counts(self):
        import re as _re
        text = self.xml.read_text(encoding="utf-8")
        text = _re.sub(r' (tests|failures|errors|skipped)="[^"]*"', "", text)
        self.xml.write_text(text, encoding="utf-8")
        self.restamp_manifest()

    def test_absent_declared_counts_are_legal(self):
        self.strip_declared_counts()
        report = self.reconcile()
        self.assertEqual([], report.errors)
        self.assertNotIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertEqual(1, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_negative_declared_count_is_invalid(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="-1"')
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_garbage_declared_count_is_invalid(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="eight"')
        self.assertIn(rec.XML_COUNT_INVALID, codes(self.reconcile()))

    def test_fractional_declared_count_is_invalid(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="8.5"')
        self.assertIn(rec.XML_COUNT_INVALID, codes(self.reconcile()))


class TestDeviceClaimsAcrossContainers(FixtureCase):
    def add_second_properties_container(self, serial):
        text = self.xml.read_text(encoding="utf-8")
        suite_open = '  <testsuite name="org.example.app.ui.LanePrefsE2ETest" '
        idx = text.index(suite_open)
        end = text.index(">\n", idx) + 2
        extra = ('    <properties>\n'
                 '      <property name="device" value="%s" />\n'
                 '    </properties>\n' % serial)
        self.xml.write_text(text[:end] + extra + text[end:], encoding="utf-8")
        self.restamp_manifest()

    def test_conflicting_claim_in_a_second_container_is_ambiguous(self):
        self.add_second_properties_container("emulator-5554")
        report = self.reconcile()
        self.assertIn(rec.AMBIGUOUS_DEVICE_PROPERTY, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_duplicated_identical_claim_is_still_ambiguous(self):
        self.add_second_properties_container("emulator-5558")
        report = self.reconcile()
        self.assertIn(rec.AMBIGUOUS_DEVICE_PROPERTY, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])


class TestBindingSummaryHonesty(FixtureCase):
    """`bound` is claimed only when identity AND receipt checks pass."""

    def test_positive_control_golden_marks_both_bound(self):
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["discoveryCapture"])
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])

    def test_wrong_run_stamp_on_capture_marks_it_rejected(self):
        self.edit_capture("# run-id=fixture-golden-d01-r2", "# run-id=some-other-run")
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["discoveryCapture"])
        self.assertIn(rec.RUN_ID_MISMATCH, codes(report))
        # The manifest side is independently clean and its XML still binds.
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])

    def test_wrong_run_stamp_on_manifest_rejects_binding(self):
        m = self.manifest()
        m["runId"] = "some-other-run"
        self.write_manifest(m)
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertIn(rec.RUN_ID_MISMATCH, codes(report))
        self.assertEqual(0, sinfo["bindableFiles"])
        # No MISSING flood: the capture-level rejection carries the meaning.
        self.assertNotIn(rec.MISSING_RESULT, codes(report))
        self.assertNotIn(rec.MISSING_VARIANT_RESULT, codes(report))

    def test_receipt_drift_rejects_the_binding(self):
        self.exit_file.write_text("1\n")
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))

    def test_zero_exit_receipt_is_honest_but_still_binds(self):
        # The 5556-style timeout: nonzero exit is the run's outcome, not a
        # trust break — records bind and the gate goes red on the outcome.
        self.write_receipt_text("1\n", declared=1)
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])
        self.assertIn(rec.RUN_EXIT_NONZERO, codes(report))

    def write_receipt_text(self, text, declared):
        self.exit_file.write_text(text, encoding="utf-8")
        m = self.manifest()
        m["exitCode"] = declared
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)


class TestAsciiNumericStrictness(FixtureCase):
    """Underscore/Unicode operands are rejected before int(); ASCII only."""

    def test_terminal_code_with_sign_and_underscore_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: -0_1")
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(self.reconcile()))

    def test_terminal_code_with_unicode_digits_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: ١")
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(self.reconcile()))

    def test_empty_status_code_value_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_STATUS_CODE: 1\n",
                          "INSTRUMENTATION_STATUS_CODE:\n", count=1)
        self.assertIn(rec.MALFORMED_COMPLETION, codes(self.reconcile()))

    def test_status_code_with_underscore_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_STATUS_CODE: 1\n",
                          "INSTRUMENTATION_STATUS_CODE: 1_0\n", count=1)
        self.assertIn(rec.MALFORMED_COMPLETION, codes(self.reconcile()))

    def test_numtests_underscore_total_is_not_trusted(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=46_7", count=1)
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(self.reconcile()))

    def test_numtests_unicode_total_is_not_trusted(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=٨", count=1)
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(self.reconcile()))

    def test_unicode_ok_summary_is_not_a_valid_trailer(self):
        self.edit_capture("OK (8 tests)", "OK (٨ tests)")
        self.assertIn(rec.INCOMPLETE_DISCOVERY, codes(self.reconcile()))

    def test_declared_count_0_5_is_invalid(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="0_5"')
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertTrue(any('"0_5"' in f.message
                            for f in report.findings if f.code == rec.XML_COUNT_INVALID))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_declared_count_negative_with_underscore_is_invalid(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="-0_1"')
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    @unittest.skipUnless(Path("/tmp/readaloud-d01-bound.REfgoAfw/emulator-5558/discovery.txt").is_file(),
                         "bound-run capture not mounted")
    def test_real_clean_listing_is_preserved(self):
        capture = rec.load_capture(
            Path("/tmp/readaloud-d01-bound.REfgoAfw/emulator-5558/discovery.txt"))
        self.assertEqual(467, capture.numtests)
        self.assertEqual(467, capture.ok_count)
        self.assertEqual([], capture.completion_problems)
        self.assertEqual([], rec.capture_completeness_findings(capture, "probe"))


class TestDeviceClaimValues(FixtureCase):
    """Missing/blank device values: controlled finding, never crash, never bind."""

    def inject_property(self, xml_attr):
        text = self.xml.read_text(encoding="utf-8")
        suite_open = '  <testsuite name="org.example.app.ui.LanePrefsE2ETest" '
        idx = text.index(suite_open)
        end = text.index(">\n", idx) + 2
        extra = '    <properties>\n      <property name="device"%s />\n    </properties>\n' % xml_attr
        self.xml.write_text(text[:end] + extra + text[end:], encoding="utf-8")
        self.restamp_manifest()

    def test_missing_value_property_is_a_controlled_finding(self):
        self.inject_property("")
        report = self.reconcile()
        self.assertIn(rec.DEVICE_CLAIM_VALUE_MISSING, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])
        # the summary must render without crashing despite the missing value
        self.assertIn("serial emulator-5558", report.render())

    def test_blank_value_property_is_a_controlled_finding(self):
        self.inject_property(' value="   "')
        report = self.reconcile()
        self.assertIn(rec.DEVICE_CLAIM_VALUE_MISSING, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_mixed_valid_and_missing_in_two_containers(self):
        # One container keeps the valid claim; a second carries a missing
        # value: both findings fire and nothing binds, without crashing.
        text = self.xml.read_text(encoding="utf-8")
        suite_open = '  <testsuite name="org.example.app.ui.LanePrefsE2ETest" '
        idx = text.index(suite_open)
        end = text.index(">\n", idx) + 2
        extra = ('    <properties>\n'
                 '      <property name="device" value="emulator-5554" />\n'
                 '      <property name="device" />\n'
                 '    </properties>\n')
        self.xml.write_text(text[:end] + extra + text[end:], encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.DEVICE_CLAIM_VALUE_MISSING, codes(report))
        self.assertIn(rec.AMBIGUOUS_DEVICE_PROPERTY, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])


class TestManifestIntegrityRejection(FixtureCase):
    """Any referenced XML missing or fingerprint mismatch -> rejected, zero bound."""

    def add_second_manifested_file(self):
        second = self.xml.with_name("TEST-ExampleD01(AVD) - 11.xml")
        shutil.copy(self.xml, second)
        m = self.manifest()
        m["results"][second.name] = rec.sha256_file(second)
        self.write_manifest(m)
        return second

    def test_wrong_digest_on_one_file_rejects_the_whole_manifest(self):
        self.add_second_manifested_file()
        # fingerprint-break the FIRST file after the manifest froze both
        self.xml.write_text(self.xml.read_text(encoding="utf-8") + "<!-- drift -->\n",
                            encoding="utf-8")
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertNotIn(rec.MISSING_RESULT, codes(report))

    def test_listed_missing_file_with_another_present_rejects_the_whole_manifest(self):
        self.add_second_manifested_file()
        self.xml.unlink()  # the FIRST (still-listed) file vanishes; the copy remains
        report = self.reconcile()
        self.assertIn(rec.MANIFEST_FILE_MISSING, codes(report))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])

    def test_genuine_nonzero_run_still_binds(self):
        # The distinction: a trusted manifest recording a REAL nonzero exit is
        # an honest outcome — it binds and only RUN_EXIT_NONZERO fires.
        self.exit_file.write_text("1\n")
        m = self.manifest()
        m["exitCode"] = 1
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])
        self.assertEqual([rec.RUN_EXIT_NONZERO], codes(report))


class TestRealArtifacts(unittest.TestCase):
    """Real host-side artifacts as format regressions — never same-run evidence."""

    @unittest.skipUnless(REAL_R13_XML.is_file(), "r13 capture not mounted")
    def test_r13_suite_xml_parses_with_device_property(self):
        parsed = rec.parse_junit_xml(REAL_R13_XML)
        records = parsed.records
        self.assertEqual([], parsed.skip_mismatches)
        self.assertEqual(467, len(records))
        self.assertTrue(all(r.device == "emulator-5558" for r in records))
        self.assertTrue(all(r.status == "pass" for r in records))
        keys = {r.key for r in records}
        self.assertIn(("org.readaloud.app.data.local.db.MigrationChainTest", "fromVersion1"), keys)

    @unittest.skipUnless(REAL_DISCOVERY_DIR.is_dir(), "real discovery logs not mounted")
    def test_real_runner_listing_is_complete_and_counts_agree(self):
        raw = (REAL_DISCOVERY_DIR / "emulator-5558-discovery.raw").read_text(encoding="utf-8")
        capture = rec.parse_capture_text(raw)
        self.assertEqual(467, len(capture.entries))
        self.assertTrue(capture.has_result_trailer)
        self.assertTrue(capture.has_code_line)
        self.assertFalse(capture.failed_summary)
        self.assertEqual(467, capture.numtests)
        self.assertEqual(467, capture.ok_count)
        self.assertEqual([], rec.capture_completeness_findings(capture, "probe"))

    @unittest.skipUnless(REAL_DISCOVERY_DIR.is_dir(), "real discovery logs not mounted")
    def test_real_listing_through_the_recorder_parses_back(self):        # Fake adb cats the archived raw log; the recorder stamps it; the
        # parser reads the same 467 identities back. No device, and the
        # stamped capture is a format regression only — it binds no results.
        tmp = Path(tempfile.mkdtemp(prefix="d01-real-raw-"))
        self.addCleanup(shutil.rmtree, tmp, ignore_errors=True)
        script = tmp / "fake-adb"
        script.write_text("#!/bin/sh\ncat '%s'\n" % (REAL_DISCOVERY_DIR / "emulator-5558-discovery.raw"))
        script.chmod(script.stat().st_mode | stat.S_IEXEC)
        out = tmp / "capture.txt"
        argv, written = rec.record_discovery(
            CONTEXT, "emulator-5558", out, adb=str(script),
            recorded_at="2026-12-16T12:00:00Z")
        self.assertIsNotNone(written)
        self.assertIn("-e", argv)
        capture = rec.load_capture(out)
        self.assertEqual(467, len(capture.entries))
        self.assertEqual([], rec.capture_completeness_findings(capture, "probe"))
        keys = set(capture.entries)
        self.assertIn(("org.readaloud.app.ui.ShelfPrefsE2ETest",
                       "hideRemovesTheLaneAndRestoreBringsItBack"), keys)
        if REAL_R13_XML.is_file():
            r13 = {r.key for r in rec.parse_junit_xml(REAL_R13_XML).records}
            self.assertEqual(r13, keys,
                             "the real listing and the r13 results carry the same identities "
                             "(later run, so the manifest gate still refuses to bind them)")

    def test_minimal_junit_xml_without_testsuites_root(self):
        p = Path(tempfile.mkdtemp()) / "TEST-x.xml"
        p.write_text('<?xml version="1.0"?><testsuite name="A" tests="1" skipped="0" failures="0" errors="0">'
                     '<testcase name="m" classname="A" time="0.1"/></testsuite>')
        parsed = rec.parse_junit_xml(p)
        self.assertEqual(1, len(parsed.records))
        self.assertEqual(("A", "m"), parsed.records[0].key)
        self.assertIsNone(parsed.records[0].device)


class TestBoundedNumericReceipts(FixtureCase):
    """Oversized (4301-digit) and non-ASCII numeric receipts are controlled
    findings at EVERY untrusted parse site — never int() crashes.

    Python >= 3.11 raises ValueError converting decimal strings longer than
    ~4300 digits; every receipt (XML declared counts, streamed numtests, OK
    summary totals, terminal codes, exit receipts) is bounded BEFORE int().
    """

    HUGE = "1" * 4301  # one digit past CPython's int(str) conversion limit

    def write_receipt(self, text, declared=0):
        self.exit_file.write_text(text, encoding="utf-8")
        m = self.manifest()
        m["exitCode"] = declared
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)

    def test_bounded_ascii_int_unit(self):
        self.assertIsNone(rec._bounded_ascii_int(self.HUGE))
        self.assertIsNone(rec._bounded_ascii_int("-" + self.HUGE))
        self.assertIsNone(rec._bounded_ascii_int("1" * 10))     # just past the bound
        self.assertIsNone(rec._bounded_ascii_int("١٢"))          # Unicode digits
        self.assertIsNone(rec._bounded_ascii_int("0_5"))         # underscore
        self.assertIsNone(rec._bounded_ascii_int(""))
        self.assertIsNone(rec._bounded_ascii_int("8.5"))
        self.assertIsNone(rec._bounded_ascii_int("eight"))
        self.assertIsNone(rec._bounded_ascii_int(None))
        self.assertEqual(0, rec._bounded_ascii_int("0"))
        self.assertEqual(-1, rec._bounded_ascii_int("-1"))
        self.assertEqual(467, rec._bounded_ascii_int("467"))
        self.assertEqual(999999999, rec._bounded_ascii_int("999999999"))

    def test_huge_declared_xml_count_is_invalid_not_a_crash(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="%s"' % self.HUGE)
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertTrue(any(self.HUGE in f.message
                            for f in report.findings if f.code == rec.XML_COUNT_INVALID))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertEqual(0, sinfo["reported"])
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertIn("serial emulator-5558", report.render())  # renders, never crashes

    def test_huge_suite_declared_count_is_invalid_not_a_crash(self):
        text = self.xml.read_text(encoding="utf-8")
        broken = text.replace('tests="2" failures="0" errors="0" skipped="0" time="1.000" '
                              'timestamp="2026-12-16T01:34:41" hostname="localhost">',
                              'tests="%s" failures="0" errors="0" skipped="0" time="1.000" '
                              'timestamp="2026-12-16T01:34:41" hostname="localhost">' % self.HUGE, 1)
        self.assertNotEqual(text, broken)
        self.xml.write_text(broken, encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assertEqual(0, report.summary["serials"]["emulator-5558"]["bindableFiles"])

    def test_huge_numtests_total_is_not_trusted(self):
        self.edit_capture("INSTRUMENTATION_STATUS: numtests=8",
                          "INSTRUMENTATION_STATUS: numtests=%s" % self.HUGE, count=1)
        report = self.reconcile()
        self.assertIn(rec.DISCOVERY_COUNT_MISMATCH, codes(report))
        trailer = report.summary["serials"]["emulator-5558"]["discoveryTrailer"]
        self.assertIsNone(trailer["numtests"])
        self.assertEqual(8, trailer["ok"])

    def test_huge_ok_summary_is_not_a_valid_trailer(self):
        self.edit_capture("OK (8 tests)", "OK (%s tests)" % self.HUGE)
        report = self.reconcile()
        self.assertIn(rec.MALFORMED_COMPLETION, codes(report))
        self.assertTrue(any("bounded ASCII decimal" in f.message
                            for f in report.findings if f.code == rec.MALFORMED_COMPLETION))
        self.assertIn(rec.INCOMPLETE_DISCOVERY, codes(report))
        trailer = report.summary["serials"]["emulator-5558"]["discoveryTrailer"]
        self.assertIsNone(trailer["ok"])

    def test_huge_terminal_code_is_rejected(self):
        self.edit_capture("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: %s" % self.HUGE)
        report = self.reconcile()
        self.assertIn(rec.INVALID_DISCOVERY_CODE, codes(report))
        self.assertTrue(any("accepted numeric bound" in f.message
                            for f in report.findings if f.code == rec.INVALID_DISCOVERY_CODE))

    def test_huge_status_code_value_is_rejected_not_just_syntactic(self):
        # 4301 digits: the bounded parse must reject it, not merely the
        # ASCII syntax check (which any all-digit string passes).
        self.edit_capture("INSTRUMENTATION_STATUS_CODE: 1\n",
                          "INSTRUMENTATION_STATUS_CODE: %s\n" % self.HUGE, count=1)
        report = self.reconcile()
        self.assertIn(rec.MALFORMED_COMPLETION, codes(report))
        self.assertTrue(any("bounded ASCII decimal integer" in f.message
                            for f in report.findings if f.code == rec.MALFORMED_COMPLETION))
        self.assertEqual("rejected",
                         report.summary["serials"]["emulator-5558"]["discoveryCapture"])
        self.assertIn("serial emulator-5558", report.render())

    def test_huge_exit_scalar_is_unparseable_not_a_giant_exit(self):
        self.write_receipt(self.HUGE + "\n")
        report = self.reconcile()
        self.assertIn(rec.EXIT_CODE_UNPARSEABLE, codes(report))
        self.assertNotIn(rec.RUN_EXIT_NONZERO, codes(report))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertIsNone(sinfo.get("exitCode"))
        self.assertEqual("rejected", sinfo["resultsManifest"])

    def test_unicode_digit_exit_scalar_is_unparseable(self):
        # int("١٢") == 12 in Python: the ASCII-only guard must reject it
        # before int() ever sees it.
        self.write_receipt("١٢\n", declared=12)
        report = self.reconcile()
        self.assertIn(rec.EXIT_CODE_UNPARSEABLE, codes(report))
        self.assertNotIn(rec.EXIT_CODE_MISMATCH, codes(report))
        self.assertNotIn(rec.RUN_EXIT_NONZERO, codes(report))

    def test_huge_exit_receipt_line_is_unparseable(self):
        self.write_receipt("emulator-5554 0\nemulator-5558 %s\n" % self.HUGE)
        self.assertIn(rec.EXIT_CODE_UNPARSEABLE, codes(self.reconcile()))

    def test_oversized_digit_receipt_line_is_unparseable_even_padded(self):
        # 10 ASCII digits is past the bound, leading zeros or not: no
        # genuine exit code needs a 10-digit token.
        self.write_receipt("emulator-5558 0000000001\n", declared=1)
        self.assertIn(rec.EXIT_CODE_UNPARSEABLE, codes(self.reconcile()))

    def test_read_exit_code_unit(self):
        p = self.tmp / "receipt.txt"
        p.write_text("7\n", encoding="utf-8")
        self.assertEqual((7, None), rec.read_exit_code(p, "emulator-5558"))
        p.write_text("emulator-5554 0\nemulator-5558 -1\n", encoding="utf-8")
        self.assertEqual((-1, None), rec.read_exit_code(p, "emulator-5558"))
        p.write_text(self.HUGE + "\n", encoding="utf-8")
        self.assertEqual((None, "unparseable"), rec.read_exit_code(p, "emulator-5558"))
        p.write_text("١٢\n", encoding="utf-8")
        self.assertEqual((None, "unparseable"), rec.read_exit_code(p, "emulator-5558"))
        p.write_text("emulator-5558 %s\n" % self.HUGE, encoding="utf-8")
        self.assertEqual((None, "unparseable"), rec.read_exit_code(p, "emulator-5558"))


class TestTaintedXmlRejectsResultSet(FixtureCase):
    """A tainted bound XML rejects the RESULT SET outright.

    "bound" with zero bindable files is a dishonest label: invalid counts,
    inflated/unattributable totals, and ambiguous or missing device claims
    all flip resultsManifest to "rejected" — and no inspected counts leak.
    """

    def inject_property(self, xml_attr):
        text = self.xml.read_text(encoding="utf-8")
        suite_open = '  <testsuite name="org.example.app.ui.LanePrefsE2ETest" '
        idx = text.index(suite_open)
        end = text.index(">\n", idx) + 2
        extra = '    <properties>\n      <property name="device"%s />\n    </properties>\n' % xml_attr
        self.xml.write_text(text[:end] + extra + text[end:], encoding="utf-8")
        self.restamp_manifest()

    def assert_result_set_rejected(self, report):
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertEqual(0, sinfo["reported"])
        self.assertEqual(0, sinfo["unmappedReported"])
        self.assertNotIn(rec.MISSING_RESULT, codes(report))
        self.assertNotIn(rec.MISSING_VARIANT_RESULT, codes(report))
        self.assertNotIn(rec.UNDISCOVERED_RESULT, codes(report))

    def test_missing_device_claim_value_rejects_the_result_set(self):
        self.inject_property("")
        report = self.reconcile()
        self.assertIn(rec.DEVICE_CLAIM_VALUE_MISSING, codes(report))
        self.assert_result_set_rejected(report)
        self.assertIn("serial emulator-5558", report.render())

    def test_blank_device_claim_value_rejects_the_result_set(self):
        self.inject_property(' value="   "')
        report = self.reconcile()
        self.assertIn(rec.DEVICE_CLAIM_VALUE_MISSING, codes(report))
        self.assert_result_set_rejected(report)

    def test_ambiguous_device_claim_rejects_the_result_set(self):
        self.inject_property(' value="emulator-5554"')
        report = self.reconcile()
        self.assertIn(rec.AMBIGUOUS_DEVICE_PROPERTY, codes(report))
        self.assert_result_set_rejected(report)

    def test_invalid_declared_count_rejects_the_result_set(self):
        self.edit_results_xml('<testsuites tests="8"', '<testsuites tests="0_5"')
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_INVALID, codes(report))
        self.assert_result_set_rejected(report)

    def test_unattributable_skip_total_rejects_the_result_set(self):
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ', "skipped", 1)
        self.bump_attr("<testsuites ", "skipped", 1)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.SKIP_COUNT_MISMATCH, codes(report))
        self.assert_result_set_rejected(report)


class TestVerifiedResultSetOnly(FixtureCase):
    """Rejected manifests: records inspected under the rejection NEVER leak
    into bound counts (reported / bindableFiles / unmappedReported) or into
    record-driven findings — while a genuine verified nonzero exit stays
    bound and RED."""

    FOREIGN_TC = ('    <testcase name="staleLeftover" '
                  'classname="org.example.app.stale.FromOldRunTest" time="0.100" />\n')

    def add_foreign_testcase(self):
        """Append a foreign (uninventoried) testcase with consistent counts:
        would be UNDISCOVERED_RESULT + unmapped=1 if the file ever bound."""
        text = self.xml.read_text(encoding="utf-8")
        anchor = "  </testsuite>\n</testsuites>"
        self.assertIn(anchor, text)
        self.xml.write_text(text.replace(
            anchor, self.FOREIGN_TC + anchor, 1), encoding="utf-8")
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ', "tests", 1)
        self.bump_attr("<testsuites ", "tests", 1)
        self.restamp_manifest()

    def add_second_manifested_copy(self):
        second = self.xml.with_name("TEST-ExampleD01(AVD) - 11.xml")
        shutil.copy(self.xml, second)
        m = self.manifest()
        m["results"][second.name] = rec.sha256_file(second)
        self.write_manifest(m)
        return second

    def assert_no_leak(self, report):
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertEqual(0, sinfo["reported"])
        self.assertEqual(0, sinfo["unmappedReported"])
        self.assertNotIn(rec.UNDISCOVERED_RESULT, codes(report))
        self.assertNotIn(rec.OPEN_TARGET_EXECUTED, codes(report))
        self.assertNotIn(rec.DUPLICATE_RESULT, codes(report))
        self.assertNotIn(rec.MISSING_RESULT, codes(report))
        self.assertNotIn(rec.MISSING_VARIANT_RESULT, codes(report))

    def test_identity_rejected_manifest_does_not_leak_inspected_results(self):
        self.add_foreign_testcase()
        m = self.manifest()
        m["runId"] = "some-other-run"
        self.write_manifest(m)
        report = self.reconcile()
        self.assertIn(rec.RUN_ID_MISMATCH, codes(report))
        self.assert_no_leak(report)

    def test_listed_missing_file_does_not_leak_the_inspected_sibling(self):
        self.add_foreign_testcase()
        self.add_second_manifested_copy()
        self.xml.unlink()  # the FIRST (still-listed) file vanishes
        report = self.reconcile()
        self.assertIn(rec.MANIFEST_FILE_MISSING, codes(report))
        self.assertNotIn(rec.UNMANIFESTED_RESULT, codes(report))
        self.assert_no_leak(report)

    def test_bad_digest_does_not_leak_the_inspected_sibling(self):
        self.add_foreign_testcase()
        self.add_second_manifested_copy()
        # fingerprint-break the FIRST file after the manifest froze both
        self.xml.write_text(self.xml.read_text(encoding="utf-8") + "<!-- drift -->\n",
                            encoding="utf-8")
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))
        self.assert_no_leak(report)

    def test_receipt_drift_does_not_leak_inspected_results(self):
        self.add_foreign_testcase()
        self.exit_file.write_text("1\n")  # manifest still declares exit 0 + old digest
        report = self.reconcile()
        self.assertIn(rec.RESULT_DIGEST_MISMATCH, codes(report))
        self.assertIn(rec.EXIT_CODE_MISMATCH, codes(report))
        self.assert_no_leak(report)

    def test_genuine_verified_nonzero_exit_stays_bound_and_red(self):
        # The distinction the other direction: a trusted manifest recording
        # a REAL nonzero exit keeps the verified result set (all counts
        # non-zero) and the gate goes RED on exactly RUN_EXIT_NONZERO.
        self.exit_file.write_text("1\n")
        m = self.manifest()
        m["exitCode"] = 1
        m["exitCodeFileDigest"] = rec.sha256_file(self.exit_file)
        self.write_manifest(m)
        report = self.reconcile()
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])
        self.assertEqual(8, sinfo["reported"])
        self.assertEqual(0, sinfo["unmappedReported"])
        self.assertEqual(1, sinfo["exitCode"])
        self.assertEqual([rec.RUN_EXIT_NONZERO], codes(report))


class TestAtomicFileIntegrity(FixtureCase):
    """Manifested file integrity is ATOMIC: ONE explicit validation outcome.

    ANY parse or schema problem in a manifested file — malformed XML, a
    missing entire <properties> block, a wrong or missing serial, an
    invalid or MISMATCHING root/suite count in EITHER direction — rejects
    the whole manifest and zeroes every bound counter. Honest failure/skip
    markers with consistent counts still bind (FAIL_RESULT/IGNORED_RESULT
    surface), and verified nonzero exits stay bound.
    """

    def assert_manifest_rejected_and_zeroed(self, report):
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("rejected", sinfo["resultsManifest"])
        self.assertEqual(0, sinfo["bindableFiles"])
        self.assertEqual(0, sinfo["reported"])
        self.assertEqual(0, sinfo["unmappedReported"])
        self.assertNotIn(rec.MISSING_RESULT, codes(report))
        self.assertNotIn(rec.MISSING_VARIANT_RESULT, codes(report))
        self.assertNotIn(rec.UNDISCOVERED_RESULT, codes(report))
        self.assertNotIn(rec.OPEN_TARGET_EXECUTED, codes(report))
        self.assertIn("serial emulator-5558", report.render())

    def test_missing_entire_properties_block_rejects_the_manifest(self):
        # Drop a suite's WHOLE <properties> container: no device property
        # at all in that suite -> the file cannot prove its serial.
        first_prop = ('    <properties>\n'
                      '      <property name="device" value="emulator-5558" />\n'
                      '    </properties>\n')
        text = self.xml.read_text(encoding="utf-8")
        self.assertGreaterEqual(text.count(first_prop), 1)
        self.xml.write_text(text.replace(first_prop, "", 1), encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.SERIAL_UNBOUND, codes(report))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_malformed_xml_rejects_the_manifest(self):
        # Garbage bytes, then the coordinator re-freezes the manifest over
        # them: the ONLY problem left is the unparseable XML itself.
        self.xml.write_text("this is not xml <<<>>>\n", encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_PARSE_FAILED, codes(report))
        self.assertTrue(any("not parseable XML" in f.message
                            for f in report.findings if f.code == rec.XML_PARSE_FAILED))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_unknown_xml_root_rejects_the_manifest(self):
        self.bump_attr("<testsuites ", "tests", -1)
        self.edit_results_xml("<testsuites ", "<invalidroot ", restamp=False)
        self.edit_results_xml("</testsuites>", "</invalidroot>")
        report = self.reconcile()
        self.assertIn(rec.XML_PARSE_FAILED, codes(report))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_unsupported_xml_encodings_reject_the_manifest_with_a_valid_sibling(self):
        sibling = self.xml.with_name("TEST-unsupported-encoding.xml")
        for encoding in ("no_such_encoding", "Shift_JIS"):
            with self.subTest(encoding=encoding):
                sibling.write_text(
                    f'<?xml version="1.0" encoding="{encoding}"?><testsuite/>',
                    encoding="ascii",
                )
                self.restamp_manifest()
                report = self.reconcile()
                self.assertIn(rec.XML_PARSE_FAILED, codes(report))
                self.assert_manifest_rejected_and_zeroed(report)

    def test_understated_root_declared_total_rejects_the_manifest(self):
        # Root says tests=7 while the file carries 8 testcases: an
        # understated count is as fatal as an inflated one. (Before the
        # atomic gate this file BOUND with all 8 reported.)
        self.bump_attr("<testsuites ", "tests", -1)  # 8 -> 7
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assertTrue(any("declares tests=7, actual 8" in f.message
                            for f in report.findings if f.code == rec.XML_COUNT_MISMATCH))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_understated_suite_declared_total_rejects_the_manifest(self):
        # Suite says tests=1 while carrying 2 testcases (either direction).
        text = self.xml.read_text(encoding="utf-8")
        self.xml.write_text(text.replace(
            'tests="2" failures="0" errors="0" skipped="0" time="1.000" '
            'timestamp="2026-12-16T01:34:41" hostname="localhost">',
            'tests="1" failures="0" errors="0" skipped="0" time="1.000" '
            'timestamp="2026-12-16T01:34:41" hostname="localhost">', 1), encoding="utf-8")
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.XML_COUNT_MISMATCH, codes(report))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_wrong_serial_rejects_the_manifest(self):
        self.edit_results_xml('<property name="device" value="emulator-5558" />',
                              '<property name="device" value="emulator-5554" />', count=None)
        report = self.reconcile()
        self.assertIn(rec.SERIAL_MISMATCH, codes(report))
        self.assert_manifest_rejected_and_zeroed(report)

    def test_failed_and_skipped_markers_with_consistent_counts_still_bind(self):
        # The atomic gate must not confuse honest OUTCOMES with schema
        # problems: a failure and a skip, fully declared, bind and surface.
        self.mark_testcase(
            "org.example.app.ui.LanePrefsE2ETest", "reorderChangesTheLaneSequence",
            '<failure message="lane order mismatch" type="AssertionError">at line 1</failure>',
            "failures", root_attr="failures")
        report = self.reconcile()
        self.assertIn(rec.FAIL_RESULT, codes(report))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(1, sinfo["bindableFiles"])
        self.assertEqual(8, sinfo["reported"])
        # Same testcase becomes a skip, declared consistently: binds too.
        self.edit_results_xml(
            '<failure message="lane order mismatch" type="AssertionError">at line 1</failure>',
            "<skipped />")
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ',
                       "failures", -1)
        self.bump_attr('  <testsuite name="org.example.app.ui.LanePrefsE2ETest" ',
                       "skipped", 1)
        self.bump_attr("<testsuites ", "failures", -1)
        self.bump_attr("<testsuites ", "skipped", 1)
        self.restamp_manifest()
        report = self.reconcile()
        self.assertIn(rec.IGNORED_RESULT, codes(report))
        self.assertNotIn(rec.FAIL_RESULT, codes(report))
        sinfo = report.summary["serials"]["emulator-5558"]
        self.assertEqual("bound", sinfo["resultsManifest"])
        self.assertEqual(8, sinfo["reported"])


class TestRealBoundRunReplay(unittest.TestCase):
    """Replay of the coordinator's REAL bound run.

    /tmp/readaloud-d01-bound.REfgoAfw is the frozen three-serial collection
    (v2-stamped captures, manifests with launch digests and exit receipts).
    Reconciled against the frozen D01 inventory (commit 9272d5f) and the
    same build's JVM XML results, every serial binds end-to-end from its
    VERIFIED result set and the gate is RED on the SOLE honest finding:
    emulator-5556's timeout exit receipt (RUN_EXIT_NONZERO). Purely
    host-side; no device is touched.
    """

    REPLAY = Path("/tmp/readaloud-d01-bound.REfgoAfw")
    INVENTORY = Path("/Users/ggtest/.t3/worktrees/ReadAloud/"
                     "t3-f650c1e1-faf01bfe7bf3a44c/app/src/test/fixtures/discovery-e2e")
    JVM = Path("/Users/ggtest/.t3/worktrees/ReadAloud/"
               "t3-f650c1e1-faf01bfe7bf3a44c/app/build/test-results/testDebugUnitTest")
    RECORDED_DIGEST = "rsha256:49e7f050e770169c4044f68f27359705113c05b1a035877fa539a3c24a4a4585"

    def cli(self, *args):
        return subprocess.run(
            [sys.executable, str(HERE / "d01_reconcile.py")] + list(args),
            capture_output=True, text=True, timeout=120)

    @unittest.skipUnless(
        (REPLAY / "context.json").is_file() and INVENTORY.is_dir() and JVM.is_dir(),
        "bound-run replay artifacts not mounted")
    def test_sole_error_is_run_exit_nonzero_on_emulator_5556(self):
        report = rec.reconcile(self.INVENTORY, self.REPLAY / "context.json",
                               families=["families/d01.json"],
                               jvm_results_dir=self.JVM)
        # Sole valid RUN_EXIT_NONZERO, on 5556, gate RED.
        self.assertEqual([rec.RUN_EXIT_NONZERO], codes(report))
        self.assertEqual("emulator-5556", report.errors[0].location)
        # Every serial binds from its verified result set — nothing rejected.
        serials = report.summary["serials"]
        self.assertEqual(sorted(serials), ["emulator-5554", "emulator-5556", "emulator-5558"])
        for serial, sinfo in sorted(serials.items()):
            self.assertEqual("bound", sinfo["discoveryCapture"], serial)
            self.assertEqual("bound", sinfo["resultsManifest"], serial)
            self.assertEqual(467, sinfo["discovered"], serial)
            self.assertEqual(467, sinfo["reported"], serial)
            self.assertEqual(1, sinfo["bindableFiles"], serial)
            self.assertEqual(407, sinfo["unmappedReported"], serial)
        self.assertEqual(0, serials["emulator-5554"]["exitCode"])
        self.assertEqual(1, serials["emulator-5556"]["exitCode"])
        self.assertEqual(0, serials["emulator-5558"]["exitCode"])
        # Labels match the frozen inventory+build this replay froze.
        labels = report.summary["labels"]
        self.assertEqual(75, labels["androidSlots"])
        self.assertEqual(60, labels["androidTargets"])
        self.assertEqual(70, labels["jvmSlots"])
        self.assertEqual(13, labels["openSlots"])
        # The exact, reproducible digest recorded with the frozen collection.
        self.assertEqual(self.RECORDED_DIGEST, report.digest)

    @unittest.skipUnless(
        (REPLAY / "emulator-5558" / "TEST-ReadAloud_D01_API29(AVD) - 10.xml").is_file(),
        "bound-run capture not mounted")
    def test_real_467_case_capture_validates_clean_through_the_atomic_gate(self):
        # Known-good control: the REAL 467-case capture passes the ONE
        # explicit validation outcome untouched — no findings, all records
        # bound — so atomicity never rejects an honest report.
        f = self.REPLAY / "emulator-5558" / "TEST-ReadAloud_D01_API29(AVD) - 10.xml"
        findings, records = rec._validated_result_file(f, "emulator-5558")
        self.assertEqual([], findings)
        self.assertEqual(467, len(records))
        self.assertTrue(all(r.device == "emulator-5558" for r in records))
        self.assertTrue(all(r.status == "pass" for r in records))
        keys = {r.key for r in records}
        self.assertIn(("org.readaloud.app.data.local.db.MigrationChainTest", "fromVersion1"),
                      keys)

    @unittest.skipUnless(
        (REPLAY / "context.json").is_file() and INVENTORY.is_dir() and JVM.is_dir(),
        "bound-run replay artifacts not mounted")
    def test_cli_replay_exits_red_with_exactly_one_error(self):
        result = self.cli("reconcile",
                          "--inventory", str(self.INVENTORY),
                          "--run-context", str(self.REPLAY / "context.json"),
                          "--jvm-results-dir", str(self.JVM))
        self.assertEqual(1, result.returncode, result.stderr)
        self.assertIn("gate RED: 1 error finding(s)", result.stderr)
        self.assertIn("error:RUN_EXIT_NONZERO at emulator-5556: exit receipt records 1",
                      result.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
