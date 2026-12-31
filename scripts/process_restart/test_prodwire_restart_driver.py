#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Host test suite for the D01.2/D01.3 process-restart driver.

Everything runs against [fake_adb.FakeAdb], which models adb's remote-shell
grammar (remote command as ONE shlex-parsed string, CRLF-mangled `shell`
output, raw `exec-out`, background-only `am kill`, stopped-marking
`am force-stop`, launcher-intent `monkey` launches, guarded `run-as`) and a
deterministic device state machine. No device, no adb binary, no network.

Required failure-mode coverage (one case each): missed checkpoint, same PID
after relaunch, premature exit (before the checkpoint and between checkpoint
and kill), stale evidence (changed checkpoint state and evidence-file
collision), invalid target (package guard, non-emulator, missing fixture,
unreachable serial, no serial). Plus the happy paths for ordinary kill and
force-stop, quoting/grammar audits, the no-log-clearing and no-destructive-
verbs audits, evidence-schema checks and the CLI surface.
"""

from __future__ import annotations

import contextlib
import glob
import io
import json
import os
import shlex
import shutil
import sqlite3
import sys
import tempfile
import unittest
from unittest import mock
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import fake_adb  # noqa: E402
import prodwire_restart_driver as drv  # noqa: E402


WORK_SPEC_ID = "11111111-2222-3333-4444-555555555555"
MUTATED_WORK_ROW = (
    "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
    drv.UPDATES_SCAN_WORKER_CLASS,
    drv.SCAN_INTERVAL_MS,
)


class Harness(unittest.TestCase):
    def make_fake(self, **kwargs) -> fake_adb.FakeAdb:
        return fake_adb.FakeAdb(**kwargs)

    def run_driver(self, fake, case=drv.CASE_ORDINARY_KILL, **kwargs):
        """Run the driver against the fake; return (digest, evidence, outdir)."""
        outdir = kwargs.pop("evidence_dir", None) or tempfile.mkdtemp(
            prefix="prodwire-evidence-"
        )
        driver = drv.RestartDriver(
            adapter=fake,
            serial=kwargs.pop("serial", fake.serial),
            case=case,
            evidence_dir=outdir,
            clock=fake.clock,
            sleep=fake.clock.advance,
            **kwargs,
        )
        digest = driver.run()
        with open(driver.evidence_file, "r", encoding="utf-8") as fh:
            evidence = json.load(fh)
        return digest, evidence, outdir

    def remotes(self, fake):
        return [remote for (_argv, remote) in fake.recorded]

    def assertNoTermination(self, fake):
        for remote in self.remotes(fake):
            self.assertFalse(
                remote.startswith("am kill ") or remote.startswith("am force-stop"),
                "termination command reached the device: %s" % remote,
            )

    def assertCleanCommands(self, fake):
        for remote in self.remotes(fake):
            for pattern in drv.FORBIDDEN_REMOTE_PATTERNS:
                self.assertNotIn(pattern, remote, "forbidden remote: %s" % remote)
        self.assertEqual(fake.destructive_calls, [])
        self.assertFalse(fake.log_cleared)


class GuardTests(Harness):
    def test_missing_serial_is_refused(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, serial="")
        self.assertEqual(evidence["outcome"], "FAIL")
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.SERIAL_NOT_SELECTED
        )

    def test_invalid_package_refused_before_any_adb_call(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, package="org.readaloud.app.debug")
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.INVALID_TARGET_PACKAGE
        )
        self.assertEqual(fake.recorded, [], "a non-dedicated package must never "
                                             "produce a single adb call")

    def test_hostile_package_string_refused(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(
            fake, package="org.readaloud.app.prodwire; rm -rf /data"
        )
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.INVALID_TARGET_PACKAGE
        )
        self.assertEqual(fake.recorded, [])

    def test_non_emulator_refused(self):
        fake = self.make_fake(characteristics="default,handset")
        digest, evidence, _ = self.run_driver(fake)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.SERIAL_NOT_EMULATOR
        )
        self.assertNoTermination(fake)

    def test_fixture_package_missing(self):
        fake = self.make_fake(packages=("org.readaloud.app.debug",))
        digest, evidence, _ = self.run_driver(fake)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.FIXTURE_PACKAGE_MISSING
        )
        self.assertNoTermination(fake)

    def test_unreachable_serial(self):
        fake = self.make_fake(serial="emulator-9999")
        digest, evidence, _ = self.run_driver(fake, serial="emulator-4321")
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.SERIAL_UNREACHABLE
        )

    def test_fixture_not_accessible_without_run_as(self):
        fake = self.make_fake(debuggable=("org.readaloud.app.debug",))
        digest, evidence, _ = self.run_driver(fake)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.FIXTURE_NOT_ACCESSIBLE
        )

    def test_host_sqlite3_missing_fails_closed_before_any_launch_or_kill(self):
        fake = self.make_fake()
        with mock.patch.object(
            drv, "_probe_host_sqlite", return_value="ImportError: no sqlite3"
        ):
            digest, evidence, _ = self.run_driver(fake)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.CHECKPOINT_TOOL_MISSING
        )
        self.assertNotIn(
            True,
            [r.startswith("monkey") for r in self.remotes(fake)],
            "no launch may happen when the host checkpoint tool is missing",
        )
        self.assertNoTermination(fake)

    def test_evidence_collision_never_overwrites_and_writes_its_own_file(self):
        fake = self.make_fake()
        outdir = tempfile.mkdtemp(prefix="prodwire-evidence-")
        prior_path = os.path.join(outdir, "fixed-run-id.json")
        with open(prior_path, "w", encoding="utf-8") as fh:
            json.dump({"sentinel": "prior-run-evidence-must-survive"}, fh)

        driver = drv.RestartDriver(
            adapter=fake,
            serial=fake.serial,
            case=drv.CASE_ORDINARY_KILL,
            evidence_dir=outdir,
            run_id="fixed-run-id",
            clock=fake.clock,
            sleep=fake.clock.advance,
        )
        driver.run()
        with open(prior_path, encoding="utf-8") as fh:
            prior = json.load(fh)
        self.assertEqual(
            prior,
            {"sentinel": "prior-run-evidence-must-survive"},
            "a colliding run must leave the prior evidence byte-identical",
        )
        collisions = [
            name
            for name in os.listdir(outdir)
            if name.startswith("fixed-run-id.collision-")
            and name.endswith(".json")
        ]
        self.assertEqual(len(collisions), 1)
        with open(os.path.join(outdir, collisions[0]), encoding="utf-8") as fh:
            collision_evidence = json.load(fh)
        self.assertEqual(
            collision_evidence["failure"]["kind"], drv.FailureKind.EVIDENCE_COLLISION
        )
        self.assertTrue(collision_evidence["evidence_path_precheck_collision"])
        # the colliding run touched the device only up to the guard
        self.assertNotIn(
            True, [r.startswith("monkey") for r in self.remotes(fake)]
        )
        # digest line points at the collision file, not the prior evidence
        with open(os.path.join(outdir, "digests.jsonl"), encoding="utf-8") as fh:
            lines = [json.loads(line) for line in fh if line.strip()]
        self.assertEqual(len(lines), 1)
        self.assertTrue(lines[0]["evidence_file"].endswith(collisions[0]))
        self.assertEqual(lines[0]["failure_kind"], drv.FailureKind.EVIDENCE_COLLISION)
        # no temp files left behind
        self.assertEqual(
            [n for n in os.listdir(outdir) if ".tmp-" in n], []
        )


class OrdinaryKillTests(Harness):
    def test_ordinary_kill_full_pass(self):
        fake = self.make_fake()
        digest, evidence, outdir = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertEqual(digest["outcome"], "PASS")
        pid = evidence["pid"]
        self.assertTrue(pid["initial"] > 0)
        self.assertTrue(pid["after_relaunch"] > 0)
        self.assertNotEqual(pid["initial"], pid["after_relaunch"])
        self.assertTrue(pid["changed"])
        checkpoint = evidence["checkpoint"]
        self.assertTrue(checkpoint["retained"])
        self.assertEqual(
            checkpoint["captured"]["work_row"]["work_spec_id"], WORK_SPEC_ID
        )
        self.assertEqual(checkpoint["retention_diffs"], [])
        stopped = evidence["stopped_state"]
        self.assertFalse(stopped["after_terminate"], "am kill must NOT stop the "
                                                     "package (kill-eligible)")
        self.assertFalse(stopped["after_relaunch"])
        claims = evidence["claims"]
        self.assertTrue(claims["pid_exit_confirmed"])
        self.assertTrue(claims["pid_changed"])
        self.assertTrue(claims["checkpoint_retained"])
        self.assertTrue(claims["package_remains_kill_eligible"])
        self.assertTrue(claims["no_log_clearing"])
        self.assertTrue(evidence["worker_claims"]["worker_resumption_claimed"]
                        is False)
        self.assertEqual(
            evidence["worker_claims"]["later_related_cases"],
            drv.LATER_WORKER_CASES,
        )
        # machine-readable evidence on disk + digest line in digests.jsonl
        with open(os.path.join(outdir, "digests.jsonl"), encoding="utf-8") as fh:
            lines = [json.loads(line) for line in fh if line.strip()]
        self.assertEqual(len(lines), 1)
        self.assertEqual(lines[0]["run_id"], evidence["run_id"])
        self.assertEqual(lines[0]["pid_changed"], True)
        self.assertEqual(
            lines[0]["checkpoint_work_spec_id"], WORK_SPEC_ID,
            "the machine-readable digest must carry the checkpoint identity",
        )
        self.assertCleanCommands(fake)

    def test_launcher_launch_and_pid_grammar(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        remotes = self.remotes(fake)
        pid = evidence["pid"]["initial"]
        self.assertNotIn(
            True,
            ["monkey" in r for r in remotes],
            "monkey is banned (SYS_KEYS failure on real headless emulators)",
        )
        # exact launcher shapes: resolve the dedicated package, reject
        # anything else, start the resolved component for the foreground user
        self.assertIn(
            "cmd package resolve-activity --brief org.readaloud.app.prodwire",
            remotes,
        )
        self.assertIn("am get-current-user", remotes)
        self.assertIn(
            "am start --user 0 -n "
            "org.readaloud.app.prodwire/org.readaloud.app.ui.MainActivity",
            remotes,
        )
        # exact explicit-death shape inside the fixture uid: identity proof
        # then kill -9 of the EXACT initial pid
        self.assertIn("input keyevent 3", remotes, "backgrounding must use HOME")
        self.assertIn(
            "run-as org.readaloud.app.prodwire cat /proc/%d/cmdline" % pid,
            remotes,
        )
        self.assertIn(
            "run-as org.readaloud.app.prodwire kill -9 %d" % pid,
            remotes,
        )
        self.assertNotIn(
            True,
            [r.startswith("am kill") or r.startswith("am force-stop")
             for r in remotes],
            "the ordinary-kill case must use the fixture-uid kill only",
        )
        for remote in remotes:
            if remote.startswith("pidof"):
                self.assertEqual(
                    shlex.split(remote), ["pidof", "org.readaloud.app.prodwire"]
                )


class ForceStopTests(Harness):
    def test_force_stop_full_pass(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        pid = evidence["pid"]
        self.assertNotEqual(pid["initial"], pid["after_relaunch"])
        stopped = evidence["stopped_state"]
        self.assertTrue(
            stopped["after_terminate"],
            "after am force-stop the package must be marked stopped=true",
        )
        self.assertFalse(stopped["after_relaunch"])
        self.assertTrue(evidence["checkpoint"]["retained"])
        remotes = self.remotes(fake)
        self.assertIn("am force-stop --user 0 org.readaloud.app.prodwire", remotes)
        self.assertNotIn(
            True,
            [r.startswith("input keyevent") for r in remotes],
            "the force-stop case must not go through the backgrounding step",
        )
        # distinguishing the cases: force-stop NEVER uses the fixture-uid kill
        self.assertNotIn(
            True,
            ["kill -9" in r for r in remotes],
            "force-stop must use am force-stop, not run-as kill",
        )
        self.assertCleanCommands(fake)

    def test_force_stop_records_the_worker_non_claim(self):
        fake = self.make_fake()
        _, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        wc = evidence["worker_claims"]
        self.assertFalse(wc["worker_resumption_claimed"])
        self.assertFalse(wc["exact_once_claimed"])
        self.assertFalse(wc["no_manual_launch_scheduling_claimed"])
        self.assertIn("UpdatesScanWorker", wc["reason"])
        self.assertIn("D01.3-worker-force-stop-gate-until-explicit-relaunch",
                      wc["later_related_cases"])
        self.assertIn("needs the later worker-specific fixture",
                      evidence["terminate"]["action"])


class MissedCheckpointTests(Harness):
    def test_missing_work_row_fails_before_any_termination(self):
        fake = self.make_fake(work_row=None)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.MISSED_CHECKPOINT
        )
        self.assertNoTermination(fake)

    def test_duplicate_work_row_fails_before_any_termination(self):
        fake = self.make_fake(duplicate_work_row=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.MISSED_CHECKPOINT
        )
        self.assertIn("duplicate", evidence["failure"]["detail"])
        self.assertNoTermination(fake)

    def test_contract_drift_on_worker_class_fails(self):
        fake = self.make_fake(
            work_row=(WORK_SPEC_ID, "some.other.Worker", drv.SCAN_INTERVAL_MS)
        )
        digest, evidence, _ = self.run_driver(fake)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.MISSED_CHECKPOINT
        )
        self.assertIn("UpdatesScanWorker", evidence["failure"]["detail"])


class SamePidTests(Harness):
    def test_same_pid_after_relaunch_fails(self):
        fake = self.make_fake(relaunch_reuses_pid=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.SAME_PID_AFTER_RELAUNCH
        )
        self.assertIn(
            "SAME pid", evidence["failure"]["detail"], evidence["failure"]
        )

    def test_same_pid_after_force_stop_relaunch_fails(self):
        fake = self.make_fake(relaunch_reuses_pid=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.SAME_PID_AFTER_RELAUNCH
        )


class PrematureExitTests(Harness):
    def test_premature_exit_before_checkpoint_fails_and_never_terminates(self):
        fake = self.make_fake(premature_exit_after_launch=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.PREMATURE_EXIT)
        self.assertIn("before", evidence["failure"]["detail"])
        self.assertNoTermination(fake)

    def test_premature_exit_between_checkpoint_and_kill(self):
        fake = self.make_fake(premature_exit_when_backgrounded=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.PREMATURE_EXIT)
        self.assertNoTermination(fake)


class KillIneffectiveTests(Harness):
    def test_am_kill_that_leaves_the_process_alive_fails(self):
        fake = self.make_fake(kill_ineffective=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        # the ordinary kill WAS attempted (and proved ineffective); the case
        # must never have escalated to a force-stop
        self.assertNotIn(
            True,
            [r.startswith("am force-stop") for r in self.remotes(fake)],
        )


class StaleEvidenceTests(Harness):
    def test_changed_work_row_after_kill_is_stale_evidence(self):
        fake = self.make_fake(mutate_on_kill={"work_row": MUTATED_WORK_ROW})
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.STALE_EVIDENCE)
        self.assertIn("work row changed", evidence["failure"]["detail"])

    def test_mutated_datastore_digest_is_stale_evidence(self):
        fake = self.make_fake(
            mutate_on_kill={"datastore": b"mutated-after-kill-bytes"}
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.STALE_EVIDENCE)
        self.assertIn(
            "datastore_settings digest changed", evidence["failure"]["detail"]
        )


class QuotingAndGrammarTests(Harness):
    def test_no_device_sqlite3_dependency_remains(self):
        # API 35 emulators ship WITHOUT /system/bin/sqlite3; the checkpoint
        # must be read host-side from the copied snapshot, never on device.
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        for remote in self.remotes(fake):
            self.assertNotIn("sqlite3", remote, remote)

    def test_shell_minus_T_protocol_is_the_only_transport(self):
        # Sol P1-1: exec-out merges the remote stderr into stdout and drops
        # the remote exit status (a failed `run-as cat` would be hashed as
        # content). The driver must speak the binary-safe `shell -T` shell
        # protocol exclusively: true remote status, separated stderr.
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        argvs = [argv for (argv, _remote) in fake.recorded]
        self.assertTrue(argvs)
        for argv in argvs:
            self.assertEqual(argv[3], "shell", argv)
            self.assertEqual(argv[4], "-T", argv)
            self.assertNotIn("exec-out", argv, argv)
        # the protocol model itself rejects exec-out loudly
        result = fake.run(fake.serial, "run-as org.readaloud.app.prodwire id",
                          "exec-out", 5.0)
        self.assertNotEqual(result.exit_code, 0)
        self.assertTrue(result.stderr)
        # the workdb leaves the device as binary-safe shell -T cat bytes
        workdb_argv = [
            argv
            for (argv, remote) in fake.recorded
            if remote.startswith("run-as ") and drv.WORK_DB_REL in remote
        ]
        self.assertTrue(workdb_argv)
        for argv in workdb_argv:
            self.assertEqual(argv[3:5], ["shell", "-T"], argv)

    def test_remote_strings_round_trip_through_posix_shlex(self):
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        for remote in self.remotes(fake):
            tokens = shlex.split(remote)
            requoted = " ".join(shlex.quote(t) for t in tokens)
            self.assertEqual(
                shlex.split(requoted),
                tokens,
                "remote string is not a clean, losslessly re-quotable posix "
                "command: %s" % remote,
            )


class SnapshotTests(Harness):
    """The portable host-sqlite3 checkpoint: real SQLite fixtures, WAL-only
    rows, coherent double capture, ephemeral snapshot, fail-closed paths."""

    ROW = (
        WORK_SPEC_ID,
        drv.UPDATES_SCAN_WORKER_CLASS,
        drv.SCAN_INTERVAL_MS,
    )

    def test_wal_only_fixture_really_lacks_the_row_without_the_wal(self):
        files = fake_adb.build_workdb_files([self.ROW], wal_mode=True)
        self.assertIn(drv.WORK_DB_REL, files)
        self.assertIn(drv.WORK_DB_WAL_REL, files)
        tmpdir = tempfile.mkdtemp(prefix="prodwire-walproof-")
        try:
            # case 1: the main db ALONE has neither schema nor row
            db_only = os.path.join(tmpdir, "db-only.workdb")
            with open(db_only, "wb") as fh:
                fh.write(files[drv.WORK_DB_REL])
            conn = sqlite3.connect(db_only)
            try:
                tables = conn.execute(
                    "select count(*) from sqlite_master where type = 'table' "
                    "and name in ('WorkSpec', 'WorkName')"
                ).fetchone()[0]
            finally:
                conn.close()
            self.assertEqual(
                tables, 0, "fixture must be WAL-only: the main db lacks the schema"
            )
            # case 2: db + -wal recovers the periodic-scan row
            with_wal = os.path.join(tmpdir, "with-wal.workdb")
            with open(with_wal, "wb") as fh:
                fh.write(files[drv.WORK_DB_REL])
            with open(with_wal + "-wal", "wb") as fh:
                fh.write(files[drv.WORK_DB_WAL_REL])
            conn = sqlite3.connect(with_wal)
            try:
                rows = conn.execute(drv.WORK_ROW_SQL).fetchall()
            finally:
                conn.close()
            self.assertEqual(len(rows), 1, "db + -wal must recover the row")
            self.assertEqual(rows[0][0], WORK_SPEC_ID)
        finally:
            shutil.rmtree(tmpdir, ignore_errors=True)

    def test_driver_recovers_a_wal_only_row_happy_path(self):
        fake = self.make_fake(wal_mode=True)  # default: row lives in the -wal
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        checkpoint = evidence["checkpoint"]
        self.assertEqual(
            checkpoint["captured"]["work_row"]["work_spec_id"], WORK_SPEC_ID
        )
        snap = checkpoint["captured"]["work_snapshot"]
        self.assertTrue(snap["wal_captured"])
        self.assertTrue(snap["coherent_double_capture"])
        self.assertFalse(snap["raw_contents_embedded"])
        # unknown no_backup entries are ignored, relevant files fingerprinted
        self.assertIn(drv.WORK_DB_REL, snap["files"])
        self.assertNotIn(
            drv.NO_BACKUP_DIR + "/other-lib.bin", snap["files"]
        )

    def test_no_wal_case_is_handled_independently(self):
        fake = self.make_fake(wal_mode=False, workdb_present=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        snap = evidence["checkpoint"]["captured"]["work_snapshot"]
        self.assertFalse(snap["wal_captured"])
        self.assertTrue(evidence["checkpoint"]["retained"])

    def test_query_snapshot_unit_recovers_wal_only_row(self):
        files = fake_adb.build_workdb_files([self.ROW], wal_mode=True)
        snapshot = {rel: (drv.sha256_hex(data), data) for rel, data in files.items()}
        clock = fake_adb.FakeClock()
        driver = drv.RestartDriver(
            adapter=self.make_fake(),
            serial="emulator-9999",
            case=drv.CASE_ORDINARY_KILL,
            evidence_dir=tempfile.mkdtemp(),
            clock=clock,
            sleep=clock.advance,
        )
        rows = driver._query_snapshot(snapshot)
        self.assertEqual(len(rows), 1)
        row = driver._rows_to_work_row(rows)
        self.assertEqual(row.work_spec_id, WORK_SPEC_ID)
        self.assertEqual(row.interval_ms, drv.SCAN_INTERVAL_MS)

    def test_unstable_capture_fails_closed_before_termination(self):
        fake = self.make_fake(workdb_mutates_per_read=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.CHECKPOINT_CAPTURE_UNSTABLE
        )
        self.assertNoTermination(fake)
        phases = {c["phase"] for c in evidence["commands"]}
        self.assertNotIn("05-terminate", phases)
        self.assertNotIn("04-background", phases)

    def test_missing_workdb_file_fails_closed(self):
        fake = self.make_fake(workdb_present=False)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.MISSED_CHECKPOINT
        )
        self.assertNoTermination(fake)

    def test_device_database_is_never_altered_and_contents_never_logged(self):
        fake = self.make_fake()
        _, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        # only cat/ls may touch the WorkManager files, both read-only verbs
        for remote in self.remotes(fake):
            if drv.WORK_DB_REL in remote or drv.WORK_DB_WAL_REL in remote:
                tokens = shlex.split(remote)
                self.assertEqual(tokens[0], "run-as", remote)
                self.assertEqual(tokens[2], "cat", remote)
        self.assertEqual(fake.destructive_calls, [])
        # no raw database bytes in the machine-readable evidence
        evidence_text = json.dumps(evidence)
        self.assertNotIn("SQLite format 3", evidence_text)
        self.assertNotIn(str(WORK_SPEC_ID) + "|", evidence_text)
        snap = evidence["checkpoint"]["captured"]["work_snapshot"]
        for entry in snap["files"].values():
            self.assertEqual(set(entry), {"sha256", "size"})

    def test_stderr_is_separated_and_never_hashed_as_content(self):
        # Sol P1-1 green case: under the shell -T protocol a failed read has
        # its error on STDERR (separated) with a non-zero remote status - the
        # driver records absence, never a digest of the error text.
        fake = self.make_fake(
            files={
                "org.readaloud.app.prodwire": {
                    # NO marker, NO datastore file: both cats fail rc!=0
                    drv.ROOM_DB_REL: b"SQLite format 3\x00",
                    drv.NO_BACKUP_DIR + "/other-lib.bin": b"x",
                }
            }
        )
        # the workdb files must exist for the checkpoint: patch default build
        fake.files["org.readaloud.app.prodwire"].update(
            fake_adb.build_workdb_files(
                [(WORK_SPEC_ID, drv.UPDATES_SCAN_WORKER_CLASS,
                  drv.SCAN_INTERVAL_MS)],
                wal_mode=False,
            )
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        items = evidence["checkpoint"]["captured"]["items"]
        self.assertFalse(items["fixture_marker"]["present"])
        self.assertFalse(items["datastore_settings"]["present"])
        self.assertNotIn("sha256", items["fixture_marker"])
        self.assertNotIn("sha256", items["datastore_settings"])
        # the cat error text never appears as captured content anywhere
        evidence_text = json.dumps(evidence)
        self.assertNotIn("No such file", evidence_text)

    def test_unread_listed_wal_component_fails_closed_not_a_wal_less_pass(self):
        # Sol P1-1 red case: WAL listed by ls but its cat fails (slow device,
        # raced deletion, merged-stream transport in the old code). The run
        # must fail closed - never PASS with wal_captured=false.
        fake = self.make_fake(unreadable_rels=(drv.WORK_DB_WAL_REL,))
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"],
            drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
        )
        self.assertNoTermination(fake)

    def test_unread_listed_workdb_component_fails_closed(self):
        fake = self.make_fake(unreadable_rels=(drv.WORK_DB_REL,))
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"],
            drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
        )
        self.assertNoTermination(fake)

    def test_local_snapshot_dirs_are_ephemeral(self):
        pattern = os.path.join(tempfile.gettempdir(), "prodwire-snapshot-*")
        before = set(glob.glob(pattern))
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        leftovers = set(glob.glob(pattern)) - before
        self.assertEqual(leftovers, set(), "snapshot dirs must be removed")


class NoLogClearingTests(Harness):
    def test_log_buffer_is_never_cleared(self):
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertFalse(fake.log_cleared)
        for remote in self.remotes(fake):
            self.assertNotIn("logcat", remote)

    def test_optional_logcat_tail_is_a_non_clearing_dump_and_digest_only(self):
        fake = self.make_fake()
        _, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP,
                                         logcat_tail=50)
        self.assertFalse(fake.log_cleared)
        self.assertIn("logcat -d -t 50", self.remotes(fake))
        tail = evidence["logcat_tail"]
        self.assertEqual(tail["bytes"] > 0, True)
        self.assertEqual(len(tail["lines_digest"]), 64)
        self.assertNotIn("raw", tail)
        self.assertNotIn("content", tail)


class EvidenceSchemaTests(Harness):
    REQUIRED_TOP = [
        "schema", "run_id", "case", "serial", "package", "device", "time",
        "commands", "pid", "stopped_state", "checkpoint", "claims",
        "worker_claims", "scope", "outcome", "failure", "budgets_ms",
    ]

    def test_passing_evidence_is_complete_and_machine_readable(self):
        fake = self.make_fake()
        _, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        for key in self.REQUIRED_TOP:
            self.assertIn(key, evidence)
        self.assertEqual(evidence["schema"], drv.SCHEMA)
        self.assertEqual(evidence["package"], drv.DEDICATED_PACKAGE)
        self.assertEqual(evidence["driver"]["foundation_commit"],
                         drv.FOUNDATION_COMMIT)
        self.assertFalse(evidence["android_serial_env_used"])
        self.assertTrue(evidence["time"]["started"])
        self.assertTrue(evidence["time"]["finished"])
        self.assertTrue(evidence["time"]["duration_ms"] >= 0)
        self.assertTrue(evidence["commands"])
        for command in evidence["commands"]:
            for field in ("phase", "remote", "transport", "exit", "ms",
                          "stdout_sha256", "stdout_size"):
                self.assertIn(field, command)
        self.assertIsNone(evidence["failure"])
        for key in ("d01_2", "d01_3", "deferred"):
            self.assertTrue(evidence["scope"][key])

    def test_failed_run_preserves_evidence_with_failure_record(self):
        fake = self.make_fake(work_row=None)
        _, evidence, _ = self.run_driver(fake)
        self.assertEqual(evidence["outcome"], "FAIL")
        self.assertEqual(evidence["failure"]["kind"],
                         drv.FailureKind.MISSED_CHECKPOINT)
        self.assertTrue(evidence["commands"], "failed runs keep their commands")

    def test_ordinary_and_force_stop_cases_are_distinguishable(self):
        fake1 = self.make_fake()
        _, evidence1, _ = self.run_driver(fake1, case=drv.CASE_ORDINARY_KILL)
        fake2 = self.make_fake()
        _, evidence2, _ = self.run_driver(fake2, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence1["case"], "ordinary-kill")
        self.assertEqual(evidence2["case"], "force-stop")
        # the cases must stay distinguishable by BOTH the action text and
        # the mechanism field
        self.assertEqual(
            evidence1["terminate"]["mechanism"], "fixture-uid-signal"
        )
        self.assertIsNone(evidence1["terminate"]["route"])
        self.assertNotIn(
            "force-stop",
            evidence1["terminate"]["mechanism"],
        )
        self.assertIn("force-stop", evidence2["terminate"]["action"])
        self.assertNotEqual(evidence1["run_id"], evidence2["run_id"])


class LegacyDeviceTests(Harness):
    def test_api29_style_resumed_key_is_understood(self):
        fake = self.make_fake(legacy_activity_keys=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))


class SolP1PidWitnessTests(Harness):
    """The exact process must be alive immediately before every termination
    and through the post-relaunch retention reads (Sol P1-2)."""

    def test_initial_process_died_before_force_stop_fails(self):
        fake = self.make_fake(die_at="pre_terminate")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.PREMATURE_EXIT)
        self.assertNoTermination(fake)
        claims = evidence["claims"]
        self.assertFalse(
            claims.get("initial_pid_alive_immediately_before_terminate", False)
        )

    def test_initial_process_died_before_am_kill_fails(self):
        fake = self.make_fake(die_at="pre_terminate")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.PREMATURE_EXIT)
        self.assertNoTermination(fake)

    def test_new_process_died_during_retention_fails(self):
        fake = self.make_fake(die_at="retention")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["failure"]["kind"], drv.FailureKind.PREMATURE_EXIT)
        self.assertFalse(
            evidence["claims"].get("new_pid_alive_through_retention", False)
        )
        # the checkpoint itself WAS retained - but the run still fails: the
        # claimed relaunched process did not survive through retention
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_happy_paths_record_both_pid_witnesses(self):
        for case in (drv.CASE_ORDINARY_KILL, drv.CASE_FORCE_STOP):
            fake = self.make_fake()
            digest, evidence, _ = self.run_driver(fake, case=case)
            self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
            self.assertTrue(
                evidence["claims"]["initial_pid_alive_immediately_before_terminate"]
            )
            self.assertTrue(evidence["claims"]["new_pid_alive_through_retention"])


class SolP2EvidenceTests(Harness):
    """True global settle deadlines, both snapshots recorded, digest-only
    raw-output redaction, atomic never-overwrite evidence (Sol P2s)."""

    def test_slow_capture_cannot_match_after_the_checkpoint_deadline(self):
        # red case: each adb call consumes 2s of the fake clock against an
        # absolute 16s checkpoint budget. Once the remaining global budget
        # shrinks below a call's cost, the call TIMES OUT (rc 124, empty
        # stdout - modeled); a capture that cannot complete coherently
        # within the ONE absolute deadline fails closed - never a late PASS.
        fake = self.make_fake(slow_command_advance=2.0)
        digest, evidence, _ = self.run_driver(
            fake,
            case=drv.CASE_ORDINARY_KILL,
            budgets=drv.Budgets(checkpoint_s=16.0),
        )
        self.assertIn(
            evidence["failure"]["kind"],
            (
                drv.FailureKind.CHECKPOINT_CAPTURE_UNSTABLE,
                drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
                drv.FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
            ),
            evidence["failure"],
        )
        self.assertNoTermination(fake)
        capture_time = evidence["checkpoint"].get("captured_ms")
        self.assertIsNone(capture_time, "no checkpoint may be recorded")
        # the timeout folded into the global deadline was actually exercised
        timed_out = [c for c in evidence["commands"] if c["exit"] == 124]
        self.assertTrue(timed_out, "expected at least one rc-124 timeout")

    def test_checkpoint_budget_overrun_is_rejected(self):
        # Sol round 4 red case: a 3s absolute checkpoint budget against a
        # ~2.4s-per-capture device. With the timeout floor removed, the
        # remaining-fractional timeouts fold below the call cost and the
        # overrun is rejected as a closed failure - NEVER a late PASS.
        fake = self.make_fake(slow_command_advance=0.4)
        digest, evidence, _ = self.run_driver(
            fake,
            case=drv.CASE_ORDINARY_KILL,
            budgets=drv.Budgets(checkpoint_s=3.0),
        )
        self.assertIn(
            evidence["failure"]["kind"],
            (
                drv.FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
                drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
                drv.FailureKind.CHECKPOINT_CAPTURE_UNSTABLE,
                drv.FailureKind.DEADLINE_EXCEEDED,
            ),
            evidence["failure"],
        )
        self.assertNoTermination(fake)

    def test_generic_poll_rejects_late_predicate_success(self):
        # "even if commands would each return": pure predicate-time overrun.
        # Each poll attempt would "return" (ok), but the success lands only
        # after the deadline - the generic poll must reject it.
        fake = self.make_fake()
        clock = fake.clock
        driver = drv.RestartDriver(
            adapter=fake,
            serial=fake.serial,
            case=drv.CASE_ORDINARY_KILL,
            evidence_dir=tempfile.mkdtemp(),
            clock=clock,
            sleep=clock.advance,
        )
        calls = {"n": 0}

        def attempt(deadline):
            # each "command" returns fine (ok payload); the predicate time
            # itself burns 0.2 against a 0.1 budget, so the ONE success lands
            # only after the deadline
            driver.sleep(0.2)
            calls["n"] += 1
            return (True, "late-value")

        with self.assertRaises(drv.DriverFailure) as ctx:
            driver._poll(attempt, 0.1, drv.FailureKind.RESUME_VERIFY_FAILED,
                         "budget overrun probe")
        self.assertIn("late success rejected", ctx.exception.detail)
        self.assertEqual(calls["n"], 1, "the single late success must suffice")

    def test_no_timeout_floor_commands_cannot_outlive_the_budget(self):
        # red case: without the 1s floor, a 0.5s absolute budget grants at
        # most 0.5s to a call costing 2s - the fake answers rc 124 (client
        # timeout) instead of letting the command run past the deadline.
        fake = self.make_fake(slow_command_advance=1.0)
        digest, evidence, _ = self.run_driver(
            fake,
            case=drv.CASE_FORCE_STOP,
            budgets=drv.Budgets(checkpoint_s=0.5),
        )
        self.assertIn(
            evidence["failure"]["kind"],
            (
                drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
                drv.FailureKind.CHECKPOINT_CAPTURE_UNSTABLE,
                drv.FailureKind.DEADLINE_EXCEEDED,
            ),
            evidence["failure"],
        )
        timed_out = [c for c in evidence["commands"] if c["exit"] == 124]
        self.assertTrue(
            timed_out, "the no-floor remaining timeout must cut the call off"
        )
        self.assertIsNone(evidence["checkpoint"].get("captured_ms"))
        self.assertNoTermination(fake)

    def test_listed_wal_vanishing_resets_streak_and_requires_two_matches(self):
        # Sol round 3 red case: the WAL is listed by ls but vanishes before
        # its cat (raced deletion); afterwards DB-only captures succeed. The
        # incomplete capture must RESET the streak: the first complete
        # DB-only capture canNOT match it - TWO complete matches are
        # required before the checkpoint is accepted.
        fake = self.make_fake(
            wal_mode=True, wal_disappears_after_first_ls=True
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        db_cats = [
            c
            for c in evidence["commands"]
            if c["remote"].endswith("cat " + drv.WORK_DB_REL)
        ]
        # capture 1 read the db (wal cat failed); TWO further complete
        # captures are required by the streak reset
        self.assertGreaterEqual(
            len(db_cats), 3, "two complete matches required after the reset"
        )
        snap = evidence["checkpoint"]["captured"]["work_snapshot"]
        self.assertNotIn(drv.WORK_DB_WAL_REL, snap["files"])
        self.assertTrue(snap["coherent_double_capture"])

    def test_timeout_inside_the_listed_capture_is_incomplete_not_absent(self):
        # a WAL read that TIMES OUT (budget folds below the call cost) must
        # leave the capture incomplete - never recorded as wal_captured=false
        # with a PASS.
        fake = self.make_fake(
            wal_mode=True,
            slow_command_advance=1.0,
            workdb_mutates_per_read=True,
        )
        digest, evidence, _ = self.run_driver(
            fake,
            case=drv.CASE_FORCE_STOP,
            budgets=drv.Budgets(checkpoint_s=6.0),
        )
        self.assertIn(
            evidence["failure"]["kind"],
            (
                drv.FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
                drv.FailureKind.CHECKPOINT_CAPTURE_UNSTABLE,
                drv.FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
            ),
            evidence["failure"],
        )
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_both_snapshots_are_recorded_and_differ_after_relaunch(self):
        fake = self.make_fake(wal_mode=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        checkpoint = evidence["checkpoint"]
        pre = checkpoint["captured"]["work_snapshot"]
        post = checkpoint["retained_work_snapshot"]
        self.assertTrue(pre and post, "both snapshots must be recorded")
        self.assertTrue(pre["files"] and post["files"])
        # a real relaunch rewrites the journals: the post fingerprints are a
        # genuine SECOND capture, not a copy of the first
        self.assertNotEqual(
            pre["files"][drv.WORK_DB_WAL_REL]["sha256"],
            post["files"][drv.WORK_DB_WAL_REL]["sha256"],
        )
        self.assertEqual(
            checkpoint["retained_work_row"]["work_spec_id"], WORK_SPEC_ID
        )

    def test_logcat_tail_is_digest_only_and_never_persists_raw_lines(self):
        fake = self.make_fake()
        _, evidence, _ = self.run_driver(
            fake, case=drv.CASE_FORCE_STOP, logcat_tail=50
        )
        self.assertFalse(fake.log_cleared)
        tail = evidence["logcat_tail"]
        self.assertEqual(len(tail["lines_digest"]), 64)
        # red case regression: the generic recorder must not have persisted
        # stdout/stderr heads for the digest-only commands
        evidence_text = json.dumps(evidence)
        self.assertNotIn("system: ready", evidence_text)
        for command in evidence["commands"]:
            if command["remote"].startswith("logcat") or " cat " in command["remote"]:
                self.assertNotIn("stdout_head", command, command["remote"])
                self.assertNotIn("stderr_head", command, command["remote"])
                self.assertTrue(command["redacted"], command["remote"])
        # small textual commands keep their heads (auditability)
        pidof_cmds = [c for c in evidence["commands"] if c["remote"].startswith("pidof")]
        self.assertTrue(pidof_cmds)
        self.assertFalse(pidof_cmds[0]["redacted"])


class LauncherAndIdentityTests(Harness):
    """Round-2 real-device findings: exact resolve-activity + am start launch
    (monkey banned - SYS_KEYS on headless emulators), and explicit
    fixture-uid kill -9 with identity proof (am kill unreliable on API 35)."""

    def test_wrong_resolved_package_is_rejected_before_any_start(self):
        fake = self.make_fake(resolve_returns="com.other.app/MainActivity")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.INVALID_TARGET_PACKAGE
        )
        starts = [r for r in self.remotes(fake) if r.startswith("am start")]
        self.assertEqual(
            starts, [], "a resolved component of another package must never "
                        "be started"
        )
        kills = [r for r in self.remotes(fake) if "kill -9" in r]
        self.assertEqual(kills, [])

    def test_unparsable_resolution_fails_closed(self):
        fake = self.make_fake(resolve_returns="not-a-component")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.LAUNCH_RESOLUTION_FAILED
        )
        self.assertNoTermination(fake)

    def test_identity_mismatch_refuses_the_kill(self):
        # the /proc identity does NOT name the dedicated package: refuse to
        # kill ANY process (no unrelated process may ever be affected)
        fake = self.make_fake(cmdline_returns="com.unrelated.app")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        kills = [r for r in self.remotes(fake) if "kill -9" in r]
        self.assertEqual(kills, [], "no kill may be issued without identity proof")
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_run_as_kill_remote_failure_fails_closed_without_crash(self):
        # a remote kill failure on API35 fails the run closed; there is no
        # crash fallback outside the dedicated API29 route
        fake = self.make_fake(run_as_kill_fails=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertIn(
            "no crash fallback outside the dedicated API29 route",
            evidence["failure"]["detail"],
        )
        self.assertEqual(
            [r for r in self.remotes(fake) if r.startswith("am crash")], []
        )

    def test_happy_ordinary_kill_records_identity_and_uid_kill_claims(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        claims = evidence["claims"]
        self.assertTrue(claims["fixture_process_identity_verified"])
        self.assertTrue(claims["ordinary_death_via_fixture_uid_kill"])
        self.assertFalse(claims["package_remains_kill_eligible"] is False)

    def test_safe_pid_token_guard(self):
        self.assertEqual(drv.safe_pid_token(4242), "4242")
        for bad in (0, -1, "4242", " 42", 4242.5, 10**9, "4242; rm -rf /data"):
            with self.assertRaises(drv.DriverFailure):
                drv.safe_pid_token(bad)


class DeathMechanismTests(Harness):
    """Supervised death-mechanism route: fixture-uid signal first (API 35
    proven), explicitly recorded VM-crash fallback (API 29 SELinux denies
    runas sigkill); identity + exact-PID proof immediately before routing."""

    def test_api35_style_signal_path_records_no_crash(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        terminate = evidence["terminate"]
        self.assertEqual(terminate["mechanism"], "fixture-uid-signal")
        self.assertIsNone(terminate.get("crash_record"))
        self.assertNotIn(True, ["am crash" in r for r in self.remotes(fake)])
        claims = evidence["claims"]
        self.assertTrue(claims["ordinary_death_via_fixture_uid_kill"])

    def test_api29_uses_direct_deliberate_crash_no_ambiguous_first_kill(self):
        # Real API29: run-as sigkill is SELinux-denied and the remote stderr
        # is AMBIGUOUS ('kill: unknown pid <PID>'; avc only in logcat), so
        # API29 routes DIRECTLY to the deliberate crash after fresh identity
        # proof - no ambiguous first kill is ever sent.
        fake = self.make_fake(sdk_int="29")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        pid = evidence["pid"]["initial"]
        remotes = self.remotes(fake)
        self.assertEqual(
            [r for r in remotes if r.startswith("run-as") and "kill -9" in r],
            [],
            "api29 must not send the ambiguous first kill",
        )
        # the crash targets the PACKAGE NAME scoped to user 0 (never a
        # bare numeric PID)
        self.assertEqual(
            remotes.count("am crash --user 0 org.readaloud.app.prodwire"), 1
        )
        self.assertEqual(
            [r for r in remotes if r.startswith("am crash") and "org.readaloud.app.prodwire" not in r],
            [],
        )
        terminate = evidence["terminate"]
        self.assertEqual(terminate["mechanism"], "vm-crash-deliberate-api29")
        self.assertTrue(terminate["route"]["direct"])
        self.assertTrue(terminate["route"]["fresh_proofs"]["starttime_verified"])
        crash = terminate["crash_record"]
        self.assertTrue(crash["deliberate"])
        self.assertTrue(crash["separate_call"])
        self.assertIn("package", crash["target"])
        self.assertFalse(crash["crash_free_claim"])
        claims = evidence["claims"]
        self.assertFalse(claims["ordinary_death_via_fixture_uid_kill"])
        self.assertTrue(claims["death_mechanism_vm_crash_used"])
        self.assertTrue(claims["death_mechanism_direct_api29_crash_used"])
        # all PID/retention/stopped proof preserved through the direct route
        self.assertNotEqual(pid, evidence["pid"]["after_relaunch"])
        self.assertTrue(evidence["checkpoint"]["retained"])
        self.assertFalse(evidence["stopped_state"]["after_terminate"])

    def test_api35_signal_refusal_fails_closed_without_crash(self):
        # Sol round 7: the crash fallback outside the dedicated API29 route
        # is REMOVED - an API35 signal refusal (even a definite avc one)
        # fails the run closed with NO crash attempt
        fake = self.make_fake(selinux_blocks_runas_kill=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertIn(
            "no crash fallback outside the dedicated API29 route",
            evidence["failure"]["detail"],
        )
        self.assertEqual(
            evidence["failure"]["extras"].get("classification"),
            "permission-denied",
        )
        self.assertEqual(
            [r for r in self.remotes(fake) if r.startswith("am crash")], []
        )

    def test_no_crash_route_exists_outside_api29(self):
        # even with am crash broken on the device, an API35 run never calls
        # it: the signal failure alone decides the run
        fake = self.make_fake(selinux_blocks_runas_kill=True, am_crash_fails=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertEqual(
            [r for r in self.remotes(fake) if r.startswith("am crash")], []
        )

    def test_force_stop_case_never_uses_kill_or_crash(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        for remote in self.remotes(fake):
            self.assertNotIn("kill -9", remote)
            self.assertNotIn("am crash", remote)


class SolRound4Tests(Harness):
    """Exact first-field cmdline identity, user-0 sole-user preflight."""

    def test_cmdline_suffix_match_is_refused(self):
        # org.readaloud.app.prodwire.<something> is a DIFFERENT process: the
        # first cmdline field must EQUAL the package bytes exactly (no prefix)
        fake = self.make_fake(
            cmdline_returns="org.readaloud.app.prodwire.other\x00"
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("does not EXACTLY equal", evidence["failure"]["detail"])
        self.assertIn("org.readaloud.app.prodwire.other",
                      evidence["failure"]["detail"])
        remotes = self.remotes(fake)
        self.assertEqual([r for r in remotes if "kill -9" in r], [])
        self.assertEqual([r for r in remotes if r.startswith("am crash")], [])

    def test_cmdline_without_nul_delimiter_is_refused(self):
        # a NUL-terminated cmdline is REQUIRED: a read without the delimiter
        # could be a truncated file - the first field is undelimitable
        fake = self.make_fake(cmdline_returns="org.readaloud.app.prodwire")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("no NUL delimiter", evidence["failure"]["detail"])

    def test_cmdline_trailing_space_is_refused(self):
        # RAW bytes, no stripping: 'org.readaloud.app.prodwire ' != the
        # package
        fake = self.make_fake(
            cmdline_returns="org.readaloud.app.prodwire \x00"
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("does not EXACTLY equal", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if "kill -9" in r], [])

    def test_malformed_empty_cmdline_is_refused(self):
        fake = self.make_fake(cmdline_returns="")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("no NUL delimiter", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if "kill -9" in r], [])

    def test_preflight_requires_foreground_user_zero(self):
        fake = self.make_fake(current_user="10")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.USER_NOT_FOREGROUND_ZERO
        )
        self.assertEqual(
            [r for r in self.remotes(fake) if r.startswith("run-as")],
            [],
            "no fixture-uid work before the user guard passes",
        )

    def test_fixture_presence_verified_for_user_zero(self):
        fake = self.make_fake()
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertIn(
            "pm list packages --user 0 org.readaloud.app.prodwire",
            self.remotes(fake),
        )


class SolRound5Tests(Harness):
    """Definite-failure-only crash routing with fresh incarnation proofs,
    User-0-specific stopped parsing, capped poll sleeps."""

    def test_signal_timeout_is_unknown_and_never_routed_to_crash(self):
        # rc 124 / driver-timeout marker: the signal OUTCOME IS UNKNOWN -
        # the crash fallback must be refused (crashing after an unknown
        # signal could hit a recreated process)
        fake = self.make_fake(kill_times_out=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertEqual(
            evidence["failure"]["extras"].get("classification"),
            "unknown-timeout",
        )
        self.assertIn(
            "no crash fallback outside the dedicated API29 route",
            evidence["failure"]["detail"],
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_unrecognized_stderr_is_unknown_and_never_routed_to_crash(self):
        fake = self.make_fake(kill_failure_stderr="kill: some usage error")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertEqual(
            evidence["failure"]["extras"].get("classification"), "unknown"
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_api29_direct_route_reproves_pid_identity_and_incarnation(self):
        # green: the API29 direct crash route runs FRESH proofs immediately
        # before am crash: a second exact-pid check, a second exact cmdline
        # read, and the /proc stat incarnation
        fake = self.make_fake(sdk_int="29")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        pid = evidence["pid"]["initial"]
        remotes = self.remotes(fake)
        first_identity_at = remotes.index(
            "run-as org.readaloud.app.prodwire cat /proc/%d/cmdline" % pid
        )
        crash_at = remotes.index("am crash --user 0 org.readaloud.app.prodwire")
        between = remotes[first_identity_at + 1:crash_at]
        self.assertIn("pidof org.readaloud.app.prodwire", between)
        self.assertIn(
            "run-as org.readaloud.app.prodwire cat /proc/%d/cmdline" % pid,
            between,
            "the exact cmdline identity must be re-proven fresh",
        )
        self.assertIn(
            "run-as org.readaloud.app.prodwire cat /proc/%d/stat" % pid,
            between,
            "the /proc starttime incarnation must be re-proven fresh",
        )
        route = evidence["terminate"]["route"]
        self.assertTrue(route["direct"])
        self.assertTrue(route["fresh_proofs"]["exact_pid_reconfirmed"])
        self.assertTrue(route["fresh_proofs"]["starttime_verified"])

    def test_api29_process_incarnation_change_is_refused_before_crash(self):
        # between the identity proof and the crash route the pid is reused
        # by a NEW incarnation (same numeric pid, new /proc starttime): the
        # crash route must refuse - the verified process no longer exists
        fake = self.make_fake(
            sdk_int="29", incarnation_swap_on_fresh_pidof=True
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("incarnation changed", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_stopped_state_missing_user0_is_rejected(self):
        fake = self.make_fake(dumpsys_user0_missing=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.UNEXPECTED_DEVICE_STATE
        )
        self.assertIn("no installed package-state", evidence["failure"]["detail"])

    def test_stopped_state_identical_duplicate_rows_collapse(self):
        # duplicate CONFLICTING rows fail; identical duplicates collapse to
        # the single real state value
        fake = self.make_fake(dumpsys_user0_identical_dup=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertTrue(evidence["stopped_state"]["after_terminate"])

    def test_real_api29_stderr_shape_is_not_permission(self):
        # the REAL r3 API29 remote stderr is exactly `kill: unknown pid
        # '<PID>'` (the avc denial was separately in logcat): generic
        # unknown-pid must NOT be classified as a permission refusal - the
        # fallback would be refused on a non-29 device
        fake = self.make_fake(kill_failure_stderr="kill: unknown pid '4001'")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.KILL_INEFFECTIVE
        )
        self.assertEqual(
            evidence["failure"]["extras"].get("classification"), "unknown"
        )
        self.assertIn(
            "no crash fallback outside the dedicated API29 route",
            evidence["failure"]["detail"],
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_both_starttimes_required_initial_missing_refuses_crash(self):
        # the INITIAL /proc stat read fails: the crash route must refuse
        # (BOTH nonempty matching starttimes are required)
        fake = self.make_fake(sdk_int="29", stat_failure_mode="first_only")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("INITIAL", evidence["failure"]["detail"])
        self.assertIn("starttime", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_both_starttimes_required_fresh_missing_refuses_crash(self):
        # the FRESH (immediately-before-crash) /proc stat read fails
        fake = self.make_fake(sdk_int="29", stat_failure_mode="after_first")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("FRESH", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_both_starttimes_required_all_missing_refuses_crash(self):
        # every /proc stat read times out: neither side has a valid starttime
        fake = self.make_fake(sdk_int="29", stat_failure_mode="all")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("INITIAL", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_stopped_state_wrong_package_block_is_ignored(self):
        # a state row from a DIFFERENT package block (com.other.app,
        # stopped=true) must never be consulted: the fixture block's own row
        # (stopped=false) is the authority
        fake = self.make_fake(dumpsys_wrong_package_block=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertFalse(evidence["stopped_state"]["before"])
        self.assertFalse(evidence["stopped_state"]["after_terminate"])

    def test_stopped_state_uninstalled_is_refused(self):
        fake = self.make_fake(dumpsys_uninstalled=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.UNEXPECTED_DEVICE_STATE
        )
        self.assertIn("requires installed=true", evidence["failure"]["detail"])
        self.assertNoTermination(fake)

    def test_both_force_stop_commands_carry_explicit_user_zero(self):
        # BOTH force-stop call sites (preflight stale-cleanup + case
        # terminate) must carry the explicit --user 0
        fake = self.make_fake(initial_process=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        stops = [r for r in self.remotes(fake) if r.startswith("am force-stop")]
        self.assertEqual(
            stops,
            ["am force-stop --user 0 org.readaloud.app.prodwire"] * 2,
            "preflight cleanup and terminate both need explicit --user 0",
        )


class SolRound8Tests(Harness):
    """Stat-line validation, indentation-boundary block scoping, named
    package crash command (no shadowed numeric helper)."""

    def test_stat_pid_field_mismatch_refuses_crash(self):
        # the /proc stat line names pid 9999 while the expected pid is 4001:
        # the identity is not the verified process - no crash authorization,
        # even though every other proof would line up
        fake = self.make_fake(sdk_int="29", stat_wrong_pid=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("stat pid field", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])
        self.assertNotEqual(evidence["outcome"], "PASS")

    def test_negative_starttime_refuses_crash(self):
        fake = self.make_fake(sdk_int="29", stat_starttime_override="-5")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("positive decimal", evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_zero_starttime_refuses_crash(self):
        fake = self.make_fake(sdk_int="29", stat_starttime_override="0")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_malformed_starttime_refuses_crash(self):
        fake = self.make_fake(sdk_int="29", stat_starttime_override="abc")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_matching_garbage_starttimes_still_never_authorize(self):
        # BOTH sides matching garbage (same override on both reads) must not
        # authorize the crash: per-read validation rejects before the match
        fake = self.make_fake(
            sdk_int="29",
            stat_starttime_override="-7",
            incarnation_swap_on_fresh_pidof=True,
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_post_block_foreign_user0_row_is_excluded_by_indentation(self):
        # r5 red regression: after the fixture block, a column-0 section
        # header (Dexopt state:) ENDS the block at the indentation boundary;
        # its foreign User 0 row (installed/stopped, conflicting stopped)
        # must be excluded - the fixture row (stopped=false) stays the
        # authority and the run passes
        fake = self.make_fake(dumpsys_post_block_foreign_row=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertFalse(evidence["stopped_state"]["before"])
        self.assertFalse(evidence["stopped_state"]["after_terminate"])

    def test_crash_command_is_the_named_package_helper(self):
        import inspect

        params = list(inspect.signature(drv.remote_am_crash).parameters)
        self.assertEqual(params, ["user", "package"],
                         "no numeric PID helper may exist for am crash")
        self.assertEqual(
            drv.remote_am_crash("0", drv.DEDICATED_PACKAGE),
            "am crash --user 0 org.readaloud.app.prodwire",
        )


class SolRound9Tests(Harness):
    """Indentation-relative fixture block scoping and full /proc stat
    structure validation through field 22."""

    def test_same_indent_sibling_is_not_nested_state(self):
        # a User 0 state-row-shaped line at the SAME indent as the Package
        # header is a sibling, not nested state: the boundary excludes it
        # and the fixture's own nested row stays the authority
        fake = self.make_fake(dumpsys_same_indent_sibling=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertFalse(evidence["stopped_state"]["before"])
        self.assertFalse(evidence["stopped_state"]["after_terminate"])

    def test_missing_own_row_with_sibling_present_is_rejected(self):
        # the fixture's own nested row is missing; the same-indent sibling
        # must NOT substitute for it - the run fails closed
        fake = self.make_fake(
            dumpsys_missing_own_row=True, dumpsys_same_indent_sibling=True
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.UNEXPECTED_DEVICE_STATE
        )
        self.assertIn("NESTED under the fixture package header",
                      evidence["failure"]["detail"])
        self.assertNoTermination(fake)

    def test_whole_line_garbage_stat_is_refused(self):
        fake = self.make_fake(sdk_int="29", stat_garbage=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertIn("does not identify the expected process",
                      evidence["failure"]["detail"])
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_non_state_char_in_stat_field3_is_refused(self):
        # field 3 must be an explicit known Linux process state code: "Q" is
        # not one (and neither is "Ω" or any multi-char)
        fake = self.make_fake(sdk_int="29", stat_state_garbage="Q")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_omega_state_char_in_stat_field3_is_refused(self):
        fake = self.make_fake(sdk_int="29", stat_state_garbage="\u03a9")
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_missing_paren_delimited_comm_is_refused(self):
        fake = self.make_fake(sdk_int="29", stat_missing_comm=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_starttime_overflow_is_refused(self):
        # starttime beyond 2^64-1 is not a valid unsigned kernel value
        fake = self.make_fake(
            sdk_int="29", stat_starttime_override="18446744073709551616"
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.PROCESS_IDENTITY_UNVERIFIED
        )
        self.assertEqual([r for r in self.remotes(fake) if r.startswith("am crash")], [])

    def test_starttime_max_u64_boundary_is_accepted(self):
        # green boundary: exactly 2^64-1 is a valid starttime and the crash
        # route is authorized with matching starttimes on both sides
        fake = self.make_fake(
            sdk_int="29", stat_starttime_override="18446744073709551615"
        )
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        route = evidence["terminate"]["route"]
        self.assertEqual(route["fresh_proofs"]["starttime_initial"],
                         2**64 - 1)
        self.assertEqual(route["fresh_proofs"]["starttime_fresh"], 2**64 - 1)

    def test_stopped_state_conflicting_rows_are_rejected(self):
        fake = self.make_fake(dumpsys_user0_conflict=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.assertEqual(
            evidence["failure"]["kind"], drv.FailureKind.UNEXPECTED_DEVICE_STATE
        )
        self.assertIn("CONFLICTING package-state rows", evidence["failure"]["detail"])

    def test_stopped_state_uses_user0_with_other_users_present(self):
        # a User 10 line must not poison the parse: the User 0 stopped value
        # is the one asserted (force-stop: stopped=true while user10 shows
        # the opposite)
        fake = self.make_fake(dumpsys_extra_user10=True)
        digest, evidence, _ = self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        self.assertEqual(evidence["outcome"], "PASS", evidence.get("failure"))
        self.assertTrue(evidence["stopped_state"]["after_terminate"])
        self.assertFalse(evidence["stopped_state"]["after_relaunch"])

    def test_generic_poll_sleep_never_overshoots_the_deadline(self):
        fake = self.make_fake()
        clock = fake.clock
        sleeps: list = []
        driver = drv.RestartDriver(
            adapter=fake,
            serial=fake.serial,
            case=drv.CASE_ORDINARY_KILL,
            evidence_dir=tempfile.mkdtemp(),
            clock=clock,
            sleep=lambda s: (sleeps.append(s), clock.advance(s)),
        )
        with self.assertRaises(drv.DriverFailure):
            driver._poll(
                lambda deadline: (False, None),
                0.3,
                drv.FailureKind.RESUME_VERIFY_FAILED,
                "sleep-cap probe",
            )
        # last sleep capped to the remaining fraction (~0.05), not the full
        # 0.25 interval, and the clock never passes the deadline
        self.assertLessEqual(clock.t, 0.3 + 1e-9)
        self.assertEqual(len(sleeps), 2)
        self.assertAlmostEqual(sleeps[0], 0.25)
        self.assertAlmostEqual(sleeps[1], 0.05)


class CliTests(Harness):
    def test_cli_runs_both_cases_and_prints_machine_readable_digests(self):
        fake = self.make_fake()
        outdir = tempfile.mkdtemp(prefix="prodwire-evidence-")
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = drv.main(
                [
                    "--serial", fake.serial,
                    "--case", "both",
                    "--evidence-dir", outdir,
                ],
                adapter=fake,
                driver_kwargs={
                    "clock": fake.clock,
                    "sleep": fake.clock.advance,
                },
            )
        self.assertEqual(code, 0)
        digests = []
        for line in stdout.getvalue().splitlines():
            if line.startswith("DIGEST "):
                digests.append(json.loads(line[len("DIGEST "):]))
        self.assertEqual(len(digests), 2)
        self.assertEqual([d["case"] for d in digests],
                         ["ordinary-kill", "force-stop"])
        self.assertTrue(all(d["outcome"] == "PASS" for d in digests))

    def test_cli_fails_nonzero_on_failure(self):
        fake = self.make_fake(work_row=None)
        outdir = tempfile.mkdtemp(prefix="prodwire-evidence-")
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = drv.main(
                ["--serial", fake.serial, "--case", "force-stop",
                 "--evidence-dir", outdir],
                adapter=fake,
                driver_kwargs={"clock": fake.clock, "sleep": fake.clock.advance},
            )
        self.assertEqual(code, 1)
        digest_line = [l for l in stdout.getvalue().splitlines()
                       if l.startswith("DIGEST ")][0]
        digest = json.loads(digest_line[len("DIGEST "):])
        self.assertEqual(digest["outcome"], "FAIL")
        self.assertEqual(digest["failure_kind"],
                         drv.FailureKind.MISSED_CHECKPOINT)

    def test_cli_requires_an_explicit_serial(self):
        fake = self.make_fake()
        with contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit):
                drv.main(["--case", "both"], adapter=fake)


class IsolationTests(Harness):
    def test_other_packages_data_is_never_read_or_written(self):
        fake = self.make_fake()
        self.run_driver(fake, case=drv.CASE_ORDINARY_KILL)
        self.run_driver(fake, case=drv.CASE_FORCE_STOP)
        for remote in self.remotes(fake):
            tokens = set(shlex.split(remote))
            self.assertNotIn("org.readaloud.app.debug", tokens)
            self.assertNotIn("org.readaloud.app", tokens)
            self.assertNotIn("org.readaloud.app.prodwire.test", tokens)
        self.assertEqual(fake.destructive_calls, [])
        # the debug fixture's marker survived untouched
        self.assertEqual(
            fake.files["org.readaloud.app.debug"][fake_adb.MARKER_REL],
            b"debug-never-touch",
        )


if __name__ == "__main__":
    unittest.main()
