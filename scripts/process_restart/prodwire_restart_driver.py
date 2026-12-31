#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""D01.2/D01.3 external host driver: process restart evidence for the
production-wired fixture package ``org.readaloud.app.prodwire``.

What this driver is
-------------------

The DISCOVERY_SINGLE_RELEASE_PLAN.md D01 section requires an EXTERNAL driver
for actual process death: "For every kill test the external runner captures
the original PID and a durable in-flight checkpoint before termination,
confirms process exit and verifies a different PID plus the recovered
checkpoint". The committed production-wired foundation (0dab8081ddcf53e42242
6dd06fe4ed06dff03eb0, branch t3/instrumented-test-foundation) explicitly does
NOT close that line - ProdWiredRunner's scope-honesty note names external
process death, PID exit/relaunch recovery and force-stop behaviour as
separate D01.3 slices. This driver is that bounded slice, run from the HOST
against a dedicated emulator, driving the real launcher and the real
uninstrumented app process:

  ordinary-kill case : launch through the exact resolved launcher activity
                       (resolve-activity + am start) -> record initial PID
                       -> capture the durable checkpoint -> HOME (move to
                       background, keep the process cached) -> prove the
                       process identity (exact raw /proc/<pid>/cmdline first
                       field + /proc/<pid>/stat starttime incarnation) ->
                       intentional death of the EXACT verified process by
                       the per-device mechanism (see below; the package is
                       NOT marked stopped, and no unrelated process is ever
                       reachable) -> confirm the old PID is gone -> relaunch
                       through the launcher -> confirm a DIFFERENT PID and
                       the retained checkpoint.

                       Death mechanisms: API 29 uses the named-package
                       deliberate crash (`am crash --user 0
                       org.readaloud.app.prodwire`) after TWO valid EQUAL
                       /proc starttimes (initial + fresh immediately before
                       the crash) — the run-as sigkill is SELinux-denied
                       there with an ambiguous remote stderr, so no signal
                       is attempted. Other APIs (API 35 proven) use the
                       fixture-uid signal (`run-as <fixture> kill -9 <exact
                       PID>`); a signal error of any classification fails
                       the run closed — there is no crash fallback outside
                       the API29 route.
  force-stop case    : launch -> record PID -> checkpoint -> ``am force-stop``
                       (marks the package stopped: no scheduled work may run
                       until an explicit relaunch) -> confirm old PID gone ->
                       record the stopped-state evidence -> EXPLICIT relaunch
                       through the launcher intent -> different PID, stopped
                       state cleared, checkpoint retained.

The durable checkpoint is read OUT of the production fixture's own files via
``run-as`` (the fixture is a debuggable, dedicated, test-only package) into
an EPHEMERAL LOCAL SNAPSHOT and queried with the HOST Python stdlib sqlite3.
This is the consistent, portable path: real devices/emulators differ in
whether /system/bin/sqlite3 exists (present on an API 29 emulator, ABSENT on
API 35 emulator-5554), so no device sqlite3 is ever required. The WorkManager
database + its WAL journal are copied read-only (`adb shell -T run-as ... cat
...`; the device database itself is NEVER written, checkpointed or cleared),
with a COHERENT BOUNDED DOUBLE VERIFICATION: the relevant filenames and
their digests must be identical across two consecutive captures before the
snapshot is used - unstable captures FAIL CLOSED. Only the ephemeral local
copy is opened for the query; it is deleted afterwards; no raw database
contents reach logs or evidence (digests and the parsed checkpoint identity
only). The artifacts mirror the committed foundation exactly:

  - REQUIRED: the WorkManager WorkSpec row for the unique periodic scan,
    read from ``no_backup/androidx.work.workdb`` through the portable
    host-sqlite3 snapshot described above - the row identity (work spec id,
    worker class, interval) is what Application.onCreate durably writes on
    every start (ProductionWorkSchedulingTest proves the file and row
    contract), and KEEP scheduling keeps the SAME id across process death
    and relaunch. A row that lives only in the WAL journal is recovered by
    the snapshot (db + -wal copied together, -shm intentionally not copied:
    the host rebuilds it); a database WITHOUT a WAL (cleanly checkpointed)
    is handled the same way.
  - OPTIONAL-if-present: the DataStore settings file
    (``files/datastore/settings.preferences_pb``), the fixture marker
    (``.prodwired-fixture``) and the Room file (``databases/readaloud.db``,
    presence only). Optional because a plain launcher launch of a fresh
    fixture does not necessarily create them; whatever was captured pre-kill
    must be retained post-relaunch.

What this driver deliberately does NOT claim
--------------------------------------------

Worker resumption, exact-once effects and no-manual-launch scheduling are NOT
claimed: the committed foundation contains no deterministic worker-specific
fixture (the only scheduled worker is the 12-hour periodic
UpdatesScanWorker, whose execution effects are not host-observable on demand).
The persisted-row identity this driver checks proves SCHEDULING persistence,
never worker EXECUTION. Those claims belong to named later cases:
``D01.3-worker-ordinary-recovery-after-kill``,
``D01.3-worker-force-stop-gate-until-explicit-relaunch`` and
``D01.3-worker-exact-once-effects`` - each requiring a deterministic one-shot
worker fixture with a durable observable effect.

Safety
------

  - The package is a module CONSTANT; the guard refuses anything else before
    a single adb byte is sent. There is no CLI override.
  - The serial must be EXPLICITLY selected (``--serial``). ANDROID_SERIAL is
    never read. The device must report ``emulator`` characteristics.
  - Nothing is ever cleared: no ``pm clear``, no ``pm uninstall``, no ``rm``,
    no logcat clearing. A pre-flight cleanup uses ``am force-stop`` on the
    dedicated fixture ONLY if a stale process is already running, so the
    recorded initial PID provably belongs to this run's launcher launch.
  - Every remote command is built with ``shlex.quote`` and sent as ONE adb
    argument, so the remote shell parses exactly the intended words.

Evidence: one machine-readable JSON per run in the evidence directory (all
commands with their exact remote strings, PID transitions, checkpoint
digests, stopped-state records, claims/non-claims, outcome) plus an appended
``digests.jsonl``. Failed runs are preserved, never discarded.

Usage:
    python3 scripts/process_restart/prodwire_restart_driver.py \
        --serial emulator-5554 --case both
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
import uuid
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Sequence, Tuple

# ---------------------------------------------------------------------------
# Identity and fixture contracts (pinned to the committed foundation)
# ---------------------------------------------------------------------------

SCHEMA = "readaloud-prodwire-restart-evidence/1"
DRIVER_ID = "prodwire-restart-driver"
DRIVER_VERSION = 1

# The production-wired foundation commit this driver targets. Visible locally
# on branch t3/instrumented-test-foundation; the driver's host code never
# depends on that tree being checked out - only on the built fixture APK.
FOUNDATION_COMMIT = "0dab8081ddcf53e422426dd06fe4ed06dff03eb0"

# The dedicated, test-only fixture package (ProdWiredRunner.DEDICATED_PACKAGE
# / the -Pprodwired applicationId). CONSTANT, guarded, no override exists.
DEDICATED_PACKAGE = "org.readaloud.app.prodwire"
TEST_PACKAGE = DEDICATED_PACKAGE + ".test"

# Durable checkpoint artifacts, relative to the fixture data dir. These mirror
# the committed foundation exactly: ProdWiredRunner.FIXTURE_MARKER,
# ProductionFilePersistenceTest's DataStore path, ReadAloudDatabase.NAME under
# databases/, and ProductionWorkSchedulingTest's WorkManager workdb.
MARKER_REL = ".prodwired-fixture"
DATASTORE_REL = "files/datastore/settings.preferences_pb"
ROOM_DB_REL = "databases/readaloud.db"
NO_BACKUP_DIR = "no_backup"
WORK_DB_REL = "no_backup/androidx.work.workdb"
WORK_DB_WAL_REL = WORK_DB_REL + "-wal"
WORK_DB_SHM_REL = WORK_DB_REL + "-shm"
# the -shm is deliberately NOT copied into the snapshot (it is a transient
# index the host rebuilds from db+wal); it is only accepted in ls verification
WORK_DB_SNAPSHOT_RELS = (WORK_DB_REL, WORK_DB_WAL_REL)

# The persisted-scan contract (ProductionWorkSchedulingTest): the unique-name
# periodic scan names the real worker class and carries the 12-hour interval.
# Drift fails the checkpoint loudly instead of passing silently. The query is
# executed HOST-SIDE on the ephemeral local snapshot (never on the device).
UNIQUE_SCAN_NAME = "updates-periodic-scan"
UPDATES_SCAN_WORKER_CLASS = "org.readaloud.app.data.updates.UpdatesScanWorker"
SCAN_INTERVAL_MS = 12 * 60 * 60 * 1000

KEYCODE_HOME = "3"  # numeric form: `input keyevent 3` is stable across APIs

# The only transport this driver speaks: the shell protocol via `adb shell -T`
# (binary-safe stdout/stderr separation + true remote exit status; exec-out
# is FORBIDDEN - it merges remote stderr into stdout and drops the status).
TRANSPORT = "shell"

WORK_ROW_SQL = (
    "select ws.id, ws.worker_class_name, ws.interval_duration "
    "from WorkSpec ws join WorkName wn on ws.id = wn.work_spec_id "
    "where wn.name = '" + UNIQUE_SCAN_NAME + "';"
)

CASE_ORDINARY_KILL = "ordinary-kill"
CASE_FORCE_STOP = "force-stop"
CASES = (CASE_ORDINARY_KILL, CASE_FORCE_STOP)

LATER_WORKER_CASES = [
    "D01.3-worker-ordinary-recovery-after-kill",
    "D01.3-worker-force-stop-gate-until-explicit-relaunch",
    "D01.3-worker-exact-once-effects",
]
WORKER_NON_CLAIM_REASON = (
    "No deterministic worker-specific fixture exists in the committed "
    "foundation (" + FOUNDATION_COMMIT + "): the only scheduled worker is the "
    "12-hour periodic UpdatesScanWorker, whose execution effects are not "
    "host-observable on demand. The persisted WorkSpec identity checked here "
    "proves SCHEDULING persistence, never worker EXECUTION. Worker "
    "resumption, exact-once effects and no-manual-launch scheduling belong "
    "to the named later cases and require a deterministic one-shot worker "
    "fixture with a durable observable effect."
)

# shell verbs this driver must NEVER emit (guard tests assert the recorded
# commands and this list stay clean). monkey is banned (SYS_KEYS failure on
# real headless API 29 emulators); am kill is banned (proved ineffective on
# real API 35 even with the app backgrounded) - ordinary death uses the
# fixture-uid run-as kill instead.
FORBIDDEN_REMOTE_PATTERNS = (
    "pm clear",
    "pm uninstall",
    "pm reset-uninstalled",
    "cmd package clear",
    "rm -",
    "logcat -c",
    "logcat -b all -c",
    "monkey",
    "am kill",
)

_RESUMED_RE = re.compile(
    r"(?:topResumedActivity|mResumedActivity)[:=]\s*ActivityRecord\{[^}]*?"
    r"u0\s+(\S+)/(\S+)"
)


# ---------------------------------------------------------------------------
# Failure taxonomy (machine-readable)
# ---------------------------------------------------------------------------


class FailureKind:
    SERIAL_NOT_SELECTED = "SERIAL_NOT_SELECTED"
    SERIAL_UNREACHABLE = "SERIAL_UNREACHABLE"
    SERIAL_NOT_EMULATOR = "SERIAL_NOT_EMULATOR"
    INVALID_TARGET_PACKAGE = "INVALID_TARGET_PACKAGE"
    FIXTURE_PACKAGE_MISSING = "FIXTURE_PACKAGE_MISSING"
    FIXTURE_NOT_ACCESSIBLE = "FIXTURE_NOT_ACCESSIBLE"
    CHECKPOINT_TOOL_MISSING = "CHECKPOINT_TOOL_MISSING"
    CHECKPOINT_CAPTURE_UNSTABLE = "CHECKPOINT_CAPTURE_UNSTABLE"
    CHECKPOINT_COMPONENT_UNREADABLE = "CHECKPOINT_COMPONENT_UNREADABLE"
    CHECKPOINT_DEADLINE_EXCEEDED = "CHECKPOINT_DEADLINE_EXCEEDED"
    DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED"
    USER_NOT_FOREGROUND_ZERO = "USER_NOT_FOREGROUND_ZERO"
    PREMATURE_EXIT = "PREMATURE_EXIT"
    UNEXPECTED_PID_CHANGE = "UNEXPECTED_PID_CHANGE"
    RESUME_VERIFY_FAILED = "RESUME_VERIFY_FAILED"
    PROCESS_IDENTITY_UNVERIFIED = "PROCESS_IDENTITY_UNVERIFIED"
    LAUNCH_RESOLUTION_FAILED = "LAUNCH_RESOLUTION_FAILED"
    MISSED_CHECKPOINT = "MISSED_CHECKPOINT"
    KILL_INEFFECTIVE = "KILL_INEFFECTIVE"
    SAME_PID_AFTER_RELAUNCH = "SAME_PID_AFTER_RELAUNCH"
    RELAUNCH_FAILED = "RELAUNCH_FAILED"
    STALE_EVIDENCE = "STALE_EVIDENCE"
    STOPPED_STATE_UNEXPECTED = "STOPPED_STATE_UNEXPECTED"
    UNEXPECTED_DEVICE_STATE = "UNEXPECTED_DEVICE_STATE"
    EVIDENCE_COLLISION = "EVIDENCE_COLLISION"
    ADAPTER_ERROR = "ADAPTER_ERROR"
    INTERNAL_ERROR = "INTERNAL_ERROR"


class DriverFailure(Exception):
    def __init__(self, kind: str, detail: str, extras: Optional[dict] = None):
        super().__init__("%s: %s" % (kind, detail))
        self.kind = kind
        self.detail = detail
        self.extras = extras or {}


# ---------------------------------------------------------------------------
# Budgets (every wait is bounded)
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Budgets:
    preflight_s: float = 10.0
    launch_s: float = 30.0
    resume_s: float = 30.0
    # ONE absolute budget for the WHOLE checkpoint capture (row poll, the
    # coherent double capture and the optional-artifact settle - every
    # nested command timeout is folded into this single deadline)
    checkpoint_s: float = 20.0
    settle_interval_s: float = 0.5
    exit_s: float = 15.0
    alive_s: float = 8.0
    relaunch_s: float = 30.0
    poll_interval_s: float = 0.25

    def as_ms(self) -> dict:
        return {k: int(v * 1000) for k, v in vars(self).items()}


# ---------------------------------------------------------------------------
# adb adapter: the driver always speaks the remote-shell grammar over the
# shell protocol - the remote command is ONE string (remote quoting via
# shlex.quote) passed as ONE argv element to `adb -s <serial> shell -T`.
# `-T` (no pty) selects the v2 shell protocol: binary-safe streams, stderr
# separated, real remote exit status (no pty CRLF mangling either).
# ---------------------------------------------------------------------------


@dataclass
class AdbResult:
    exit_code: int
    stdout: bytes
    stderr: bytes


class AdbAdapter:
    def run(
        self, serial: str, remote: str, transport: str, timeout_s: float
    ) -> AdbResult:  # pragma: no cover - interface
        raise NotImplementedError


class SubprocessAdb(AdbAdapter):
    """Real adb over the shell protocol: ``adb -s <serial> shell -T <remote>``.

    ``-T`` (no pty) selects the v2 shell protocol: stdout and stderr arrive as
    SEPARATE binary-safe streams and adb exits with the REMOTE command's exit
    status. This is why ``exec-out`` is never used here: exec-out merges the
    remote stderr into the single stdout stream and drops the remote exit
    code, which would let a failed ``run-as cat`` be hashed as file content
    (a false checkpoint PASS). The remote command is a single argv element,
    so the device shell receives exactly the driver's quoted words."""

    def __init__(self, adb_path: str = "adb"):
        self.adb_path = adb_path

    def run(self, serial, remote, transport, timeout_s):
        if transport != TRANSPORT:
            return AdbResult(
                64,
                b"",
                ("driver bug: unsupported transport %r (only %r - the shell "
                 "-T shell protocol - is allowed)" % (transport, TRANSPORT)).encode(),
            )
        argv = [self.adb_path, "-s", serial, "shell", "-T", remote]
        try:
            proc = subprocess.run(  # noqa: S603 (fixed argv, no user shell)
                argv, capture_output=True, timeout=timeout_s
            )
            return AdbResult(proc.returncode, proc.stdout, proc.stderr)
        except subprocess.TimeoutExpired as exc:
            return AdbResult(
                124, exc.stdout or b"", (exc.stderr or b"") + b"[driver: adb timeout]"
            )
        except OSError as exc:
            return AdbResult(127, b"", str(exc).encode())


# ---------------------------------------------------------------------------
# Remote command builders. Every dynamic word goes through shlex.quote.
# ---------------------------------------------------------------------------


def remote_pidof(pkg: str) -> str:
    return "pidof " + shlex.quote(pkg)


def remote_resolve_activity(pkg: str) -> str:
    """Exact launcher resolution for the dedicated package (monkey is not
    usable on headless emulators - it failed with SYS_KEYS on real API 29)."""
    return "cmd package resolve-activity --brief " + shlex.quote(pkg)


def remote_current_user() -> str:
    return "am get-current-user"


def remote_am_start(user: str, component: str) -> str:
    """Exact launcher start of the RESOLVED component for the foreground
    user - the shape reviewed in the upgrade driver (works on real API 29)."""
    return "am start --user " + shlex.quote(user) + " -n " + shlex.quote(component)


def remote_proc_cmdline(pkg: str, pid_token: str) -> str:
    """Process identity proof: the fixture's own /proc/<pid>/cmdline, read
    under run-as so ONLY the fixture uid's process is ever inspectable."""
    return (
        "run-as " + shlex.quote(pkg) + " cat /proc/" + pid_token + "/cmdline"
    )


def remote_proc_stat(pkg: str, pid_token: str) -> str:
    """Process start identity: /proc/<pid>/stat field 22 (starttime in boot
    clock ticks) distinguishes a live process from a pid-reused NEW
    incarnation of the same numeric pid."""
    return (
        "run-as " + shlex.quote(pkg) + " cat /proc/" + pid_token + "/stat"
    )


def remote_run_as_kill(pkg: str, pid_token: str) -> str:
    """Explicit process death WITHIN the fixture uid: run-as kill -9 of the
    exact PID (the ONLY ordinary-death mechanism outside API 29; proven on
    API 35). On real API 29 SELinux denies runas_app the sigkill permission
    against untrusted_app with an ambiguous remote stderr, so API 29 uses
    the direct named-package deliberate crash instead (no signal attempted
    there)."""
    return "run-as " + shlex.quote(pkg) + " kill -9 " + pid_token


def remote_home() -> str:
    return "input keyevent " + KEYCODE_HOME


def remote_force_stop(user: str, pkg: str) -> str:
    return "am force-stop --user " + shlex.quote(user) + " " + shlex.quote(pkg)


def remote_am_crash(user: str, package: str) -> str:
    """Supervised deliberate-crash mechanism (observed API 29 `am help`:
    crash takes PACKAGE or PID). The Android PACKAGE name scoped to user 0
    is the crash target after the exact sole-PID proofs: a package-scoped
    crash can only ever affect the fixture, so a numeric-PID reuse race can
    never hit a foreign package. Routing happens only AFTER the exact-PID
    witness, the exact raw cmdline first field and the matching
    /proc/<pid>/stat starttime incarnation proofs."""
    return "am crash --user " + shlex.quote(user) + " " + shlex.quote(package)


def remote_pm_list_packages_for_user(user: str, pkg: str) -> str:
    """Fixture presence scoped to the EXPLICIT user: the dedicated fixture
    must be installed for the system user 0 (its sole user)."""
    return "pm list packages --user %s %s" % (shlex.quote(user), shlex.quote(pkg))


def remote_dumpsys_package(pkg: str) -> str:
    return "dumpsys package " + shlex.quote(pkg)


def remote_dumpsys_activities() -> str:
    return "dumpsys activity activities"


def remote_getprop(prop: str) -> str:
    return "getprop " + shlex.quote(prop)




def remote_run_as_id(pkg: str) -> str:
    return "run-as " + shlex.quote(pkg) + " id"


def remote_run_as_cat(pkg: str, rel: str) -> str:
    return "run-as " + shlex.quote(pkg) + " cat " + shlex.quote(rel)


def remote_run_as_ls(pkg: str, rel: str) -> str:
    # file presence check (rc 0) or directory listing (one name per line)
    return "run-as " + shlex.quote(pkg) + " ls " + shlex.quote(rel)


def remote_logcat_tail(limit: int) -> str:
    # non-clearing dump only
    return "logcat -d -t %d" % int(limit)


# ---------------------------------------------------------------------------
# Checkpoint model
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class ProcIdentity:
    """The verified identity of the process behind a numeric PID: the RAW
    first NUL-delimited /proc/<pid>/cmdline field (exact bytes, no
    stripping) plus the optional /proc/<pid>/stat starttime (process
    incarnation)."""
    first_field: bytes
    starttime: Optional[int] = None


@dataclass
class WorkRow:
    work_spec_id: str
    worker_class_name: str
    interval_ms: int

    def as_dict(self) -> dict:
        return {
            "work_spec_id": self.work_spec_id,
            "worker_class_name": self.worker_class_name,
            "interval_ms": self.interval_ms,
        }

    def identity(self) -> Tuple[str, str, int]:
        return (self.work_spec_id, self.worker_class_name, self.interval_ms)


@dataclass
class Checkpoint:
    work_row: WorkRow
    items: Dict[str, dict] = field(default_factory=dict)
    # Evidence-only record of the WorkManager snapshot the row was read from
    # (fingerprints, not contents); excluded from retention comparisons
    # because the -wal legitimately changes when the relaunched process
    # checkpoints the database.
    work_snapshot: Optional[dict] = None

    def as_dict(self) -> dict:
        out = {"work_row": self.work_row.as_dict(), "items": self.items}
        if self.work_snapshot is not None:
            out["work_snapshot"] = self.work_snapshot
        return out

    def retention_diffs(self, fresh: "Checkpoint") -> List[str]:
        diffs: List[str] = []
        if self.work_row.identity() != fresh.work_row.identity():
            diffs.append(
                "work row changed: %s -> %s"
                % (self.work_row.identity(), fresh.work_row.identity())
            )
        for name, old in sorted(self.items.items()):
            new = fresh.items.get(name)
            if new is None:
                diffs.append("checkpoint item %s disappeared" % name)
                continue
            if old.get("present") and not new.get("present"):
                diffs.append("checkpoint item %s was present, now absent" % name)
                continue
            if old.get("sha256") is not None and old.get("sha256") != new.get(
                "sha256"
            ):
                diffs.append(
                    "checkpoint item %s digest changed: %s -> %s"
                    % (name, old.get("sha256"), new.get("sha256"))
                )
        return diffs


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


_PID_RE = re.compile(r"^[1-9][0-9]{0,7}$")


def safe_pid_token(pid: int) -> str:
    """Strict positive numeric PID token for kill/proc commands: only a real
    positive int within 1..99999999 is ever interpolated, so no shell
    metachar, string injection or unrelated-process ambiguity can reach the
    remote side."""
    if not isinstance(pid, int) or isinstance(pid, bool):
        raise DriverFailure(
            FailureKind.UNEXPECTED_DEVICE_STATE,
            "refusing non-integer pid %r" % (pid,),
        )
    token = str(pid)
    if not _PID_RE.match(token):
        raise DriverFailure(
            FailureKind.UNEXPECTED_DEVICE_STATE,
            "refusing non-plain-positive-numeric pid %r" % (pid,),
        )
    return token


def _probe_host_sqlite() -> Optional[str]:
    """The checkpoint query runs on the HOST (portable: devices differ in
    whether /system/bin/sqlite3 exists). Returns None when the stdlib sqlite3
    is usable, else a failure reason. Module-level so tests can simulate an
    sqlite-less host."""
    try:
        import sqlite3

        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("select 1").fetchone()
        finally:
            conn.close()
        return None
    except Exception as exc:  # noqa: BLE001 - any failure fails the probe
        return "%s: %s" % (type(exc).__name__, exc)


# ---------------------------------------------------------------------------
# The driver
# ---------------------------------------------------------------------------


class RestartDriver:
    """Bounded, machine-readable process restart evidence for the dedicated
    production-wired fixture package. See the module docstring for scope."""

    def __init__(
        self,
        adapter: AdbAdapter,
        serial: str,
        case: str,
        evidence_dir: str,
        budgets: Optional[Budgets] = None,
        run_id: Optional[str] = None,
        package: str = DEDICATED_PACKAGE,
        clock: Callable[[], float] = time.monotonic,
        sleep: Callable[[float], None] = time.sleep,
        wall_now: Callable[[], datetime.datetime] = lambda: datetime.datetime.now()
        .astimezone(),
        logcat_tail: int = 0,
        log: Optional[Callable[[str], None]] = None,
    ):
        self.adapter = adapter
        self.serial = serial
        self.case = case
        self.evidence_dir = evidence_dir
        self.budgets = budgets or Budgets()
        self.package = package
        self.clock = clock
        self.sleep = sleep
        self.wall_now = wall_now
        self.logcat_tail = logcat_tail
        self.log = log or (lambda _msg: None)

        ts = self.wall_now().strftime("%Y%m%dT%H%M%S")
        self.run_id = run_id or ("%s-%s-%s" % (ts, case, uuid.uuid4().hex[:8]))
        self.commands: List[dict] = []
        self.phase = "00-init"
        self.evidence_file = ""
        self._seq = 0
        self._preflight_stopped: Optional[bool] = None
        self._last_launch: dict = {}
        self._last_checkpoint_ms = 0
        self._last_work_snapshot: Optional[Dict[str, Tuple[str, bytes]]] = None
        self._pid_witness: Dict[str, bool] = {}
        self._evidence_precheck_collision = False
        self._last_start_component: Optional[str] = None
        self._last_start_user: Optional[str] = None
        self._foreground_user: Optional[str] = None
        self._sdk_int: int = 0
        self._death_mechanism: Optional[str] = None
        self._route_record: Optional[dict] = None
        self._crash_record: Optional[dict] = None

    def _require_exact_pid(self, expected: int, when: str, claim_key: str) -> None:
        """The exact EXPECTED process must be alive (and nothing else) at the
        moment of the check: immediately before every termination and after
        the retention reads. A process that died during checkpoint/retention
        capture must fail the run - never produce restart evidence."""
        pids = self._pidof()
        if not pids:
            raise DriverFailure(
                FailureKind.PREMATURE_EXIT,
                "the fixture process (pid %d) died before %s" % (expected, when),
                {"expected_pid": expected},
            )
        if pids != [expected]:
            raise DriverFailure(
                FailureKind.UNEXPECTED_PID_CHANGE,
                "expected exactly the fixture pid %d %s, found %s"
                % (expected, when, pids),
                {"expected_pid": expected, "found": pids},
            )
        self._pid_witness[claim_key] = True

    # -- low-level command helpers -------------------------------------

    def _record(
        self,
        remote: str,
        transport: str,
        result: AdbResult,
        started: float,
        persist_stdout: bool = True,
    ) -> dict:
        self._seq += 1
        rec = {
            "n": self._seq,
            "phase": self.phase,
            "remote": remote,
            "transport": transport,
            "argv": ["adb", "-s", self.serial, "shell", "-T", remote],
            "exit": result.exit_code,
            "ms": int((self.clock() - started) * 1000),
            "stdout_size": len(result.stdout),
            "stdout_sha256": sha256_hex(result.stdout),
        }
        # Raw output is persisted ONLY for small textual, non-sensitive
        # commands (pidof, getprop, dumpsys...). Reads of fixture files and
        # logcat are digest-only: their bytes NEVER reach logs or evidence.
        rec["redacted"] = not persist_stdout
        if persist_stdout:
            text = result.stdout.decode("utf-8", "replace").replace("\r\n", "\n")
            if text.strip():
                rec["stdout_head"] = text[:1500]
            if result.stderr.strip():
                rec["stderr_head"] = result.stderr.decode("utf-8", "replace")[:500]
        self.commands.append(rec)
        return rec

    def _run(
        self,
        remote: str,
        transport: str,
        timeout_s: float,
        persist_stdout: bool = True,
    ) -> AdbResult:
        started = self.clock()
        result = self.adapter.run(self.serial, remote, transport, timeout_s)
        self._record(remote, transport, result, started, persist_stdout)
        return result

    def _shell(
        self, remote: str, ok_rc: Sequence[int] = (0,), timeout_s: float = 0.0
    ) -> AdbResult:
        bounded = timeout_s if timeout_s > 0 else max(
            15.0, self.budgets.preflight_s
        )
        result = self._run(remote, TRANSPORT, bounded)
        stderr = result.stderr.decode("utf-8", "replace")
        if "device '" in stderr and "not found" in stderr:
            raise DriverFailure(
                FailureKind.SERIAL_UNREACHABLE,
                "adb cannot reach serial %s: %s" % (self.serial, stderr.strip()),
            )
        if result.exit_code not in ok_rc:
            raise DriverFailure(
                FailureKind.ADAPTER_ERROR,
                "command failed rc=%d: %s (stderr: %s)"
                % (result.exit_code, remote, stderr.strip()[:300]),
            )
        return result

    def _shell_text(
        self, remote: str, ok_rc: Sequence[int] = (0,), timeout_s: float = 0.0
    ) -> str:
        result = self._shell(remote, ok_rc, timeout_s)
        return result.stdout.decode("utf-8", "replace").replace("\r\n", "\n")

    def _poll(self, attempt, budget_s, kind, detail):
        """Poll until attempt(deadline) returns truthy or the bounded budget
        ends. The ABSOLUTE deadline is passed into every attempt so nested
        commands consume the remaining budget (positive fractional time,
        enforced before each command). A predicate satisfied only AFTER the
        deadline is a failure (late success rejected), never a pass."""
        deadline = self.clock() + budget_s
        last = None
        while True:
            if self.clock() >= deadline:
                raise DriverFailure(kind, detail, {"last": last})
            ok, value = attempt(deadline)
            if ok:
                if self.clock() > deadline:
                    raise DriverFailure(
                        kind,
                        detail
                        + " (predicate satisfied only after the %.0f ms "
                        "deadline, command time included; late success "
                        "rejected)" % (budget_s * 1000),
                        {"last": last},
                    )
                return value
            last = value
            # the sleep may NEVER overshoot the remaining deadline
            self.sleep(
                min(self.budgets.poll_interval_s,
                    max(0.0, deadline - self.clock()))
            )

    # -- evidence --------------------------------------------------------

    def _iso(self) -> str:
        return self.wall_now().isoformat(timespec="seconds")

    def run(self) -> dict:
        """Execute the configured case; ALWAYS leave machine-readable evidence
        (failed runs preserved) and return the run digest."""
        started = self.clock()
        started_iso = self._iso()
        evidence: dict = {
            "schema": SCHEMA,
            "driver": {
                "id": DRIVER_ID,
                "version": DRIVER_VERSION,
                "foundation_commit": FOUNDATION_COMMIT,
                "target_package": DEDICATED_PACKAGE,
                "test_package": TEST_PACKAGE,
            },
            "run_id": self.run_id,
            "case": self.case,
            "serial": self.serial,
            "package": self.package,
            "android_serial_env_used": False,
            "android_serial_env_present": bool(os.environ.get("ANDROID_SERIAL")),
            "time": {"started": started_iso},
            "budgets_ms": self.budgets.as_ms(),
            "commands": self.commands,
            "device": {},
            "pid": {},
            "resumed": {},
            "stopped_state": {},
            "checkpoint": {},
            "claims": {},
            "worker_claims": {
                "worker_resumption_claimed": False,
                "exact_once_claimed": False,
                "no_manual_launch_scheduling_claimed": False,
                "reason": WORKER_NON_CLAIM_REASON,
                "later_related_cases": LATER_WORKER_CASES,
            },
            "scope": {
                "d01_2": [
                    "launch through the launcher intent of the isolated "
                    "dedicated package",
                    "cold process recreation: old PID gone, new PID differs",
                    "persisted state retained across process death",
                ],
                "d01_3": [
                    "in-flight durable checkpoint captured before termination",
                    "PID exit confirmed and changed PID verified",
                    "ordinary kill kept separate from force-stop",
                    "force-stop stopped-state recorded; explicit relaunch "
                    "verified",
                ],
                "deferred": LATER_WORKER_CASES,
            },
        }
        outcome = "PASS"
        failure: Optional[dict] = None
        try:
            if not self.serial:
                raise DriverFailure(FailureKind.SERIAL_NOT_SELECTED, "no --serial")
            if self.package != DEDICATED_PACKAGE:
                raise DriverFailure(
                    FailureKind.INVALID_TARGET_PACKAGE,
                    "this driver only drives the dedicated production-wired "
                    "fixture package %r, got %r; refusing before any adb call"
                    % (DEDICATED_PACKAGE, self.package),
                )
            if self.case not in CASES:
                raise DriverFailure(
                    FailureKind.INVALID_TARGET_PACKAGE,
                    "unknown case %r (expected one of %s)" % (self.case, CASES),
                )
            self._guard_evidence_slot()
            details = self._preflight_and_run()
            patch = details.pop("claims_patch", None)
            evidence.update(details)
            if patch:
                evidence["claims"].update(patch)
        except DriverFailure as exc:
            outcome = "FAIL"
            failure = {
                "kind": exc.kind,
                "detail": exc.detail,
                "extras": exc.extras,
            }
            self.log("FAIL %s %s" % (exc.kind, exc.detail))
        except Exception as exc:  # noqa: BLE001 - failed runs are preserved
            outcome = "FAIL"
            failure = {
                "kind": FailureKind.INTERNAL_ERROR,
                "detail": "%s: %s" % (type(exc).__name__, exc),
                "extras": {},
            }
            self.log("FAIL INTERNAL %r" % (exc,))

        duration_ms = int((self.clock() - started) * 1000)
        evidence["commands"] = self.commands
        evidence["time"]["finished"] = self._iso()
        evidence["time"]["duration_ms"] = duration_ms
        evidence["outcome"] = outcome
        evidence["failure"] = failure
        evidence["claims"]["no_log_clearing"] = not self._log_cleared()
        evidence["claims"]["dedicated_package_only"] = (
            evidence.get("package") == DEDICATED_PACKAGE
        )

        os.makedirs(self.evidence_dir, exist_ok=True)
        evidence["evidence_path_precheck_collision"] = (
            self._evidence_precheck_collision
        )
        self._write_evidence(evidence)
        digest_file = os.path.join(self.evidence_dir, "digests.jsonl")
        with open(digest_file, "a", encoding="utf-8") as fh:
            fh.write(
                json.dumps(self._digest_of(evidence), sort_keys=True) + "\n"
            )
        return self._digest_of(evidence)

    def _digest_of(self, evidence: dict) -> dict:
        pid = evidence.get("pid") or {}
        stopped = evidence.get("stopped_state") or {}
        checkpoint = evidence.get("checkpoint") or {}
        failure = evidence.get("failure")
        return {
            "schema": SCHEMA,
            "run_id": evidence.get("run_id"),
            "case": evidence.get("case"),
            "serial": evidence.get("serial"),
            "package": evidence.get("package"),
            "outcome": evidence.get("outcome"),
            "failure_kind": failure and failure.get("kind") or None,
            "pid_initial": pid.get("initial"),
            "pid_after_relaunch": pid.get("after_relaunch"),
            "pid_changed": pid.get("changed"),
            "checkpoint_work_spec_id": ((checkpoint.get("captured") or {}).get(
                "work_row"
            )
            or {}).get("work_spec_id"),
            "checkpoint_retained": checkpoint.get("retained"),
            "stopped_after_terminate": stopped.get("after_terminate"),
            "stopped_after_relaunch": stopped.get("after_relaunch"),
            "duration_ms": (evidence.get("time") or {}).get("duration_ms"),
            "evidence_file": self.evidence_file or None,
        }

    def _log_cleared(self) -> bool:
        for rec in self.commands:
            remote = rec.get("remote", "")
            if re.search(r"\blogcat\b.*\s-c(\s|$)", remote):
                return True
        return False

    def _guard_evidence_slot(self) -> None:
        candidate = os.path.join(self.evidence_dir, self.run_id + ".json")
        if os.path.exists(candidate):
            self._evidence_precheck_collision = True
            raise DriverFailure(
                FailureKind.EVIDENCE_COLLISION,
                "evidence file %s already exists; refusing to overwrite a "
                "previous run's evidence" % candidate,
            )

    def _write_evidence(self, evidence: dict) -> None:
        """Atomic, NEVER-OVERWRITE evidence persistence: os.link fails with
        EEXIST if anything raced ahead, so an existing file (including one
        from a colliding run id) is always preserved untouched and THIS run's
        evidence - even its collision failure report - lands in its own
        uniquely named file."""
        payload = json.dumps(evidence, indent=2, sort_keys=True) + "\n"
        final = os.path.join(self.evidence_dir, self.run_id + ".json")
        for _attempt in range(5):
            tmp = final + ".tmp-" + uuid.uuid4().hex[:8]
            with open(tmp, "w", encoding="utf-8") as fh:
                fh.write(payload)
                fh.flush()
                os.fsync(fh.fileno())
            try:
                os.link(tmp, final)
                os.remove(tmp)
                self.evidence_file = final
                return
            except FileExistsError:
                os.remove(tmp)
                # keep the prior file untouched; give THIS run its own name
                final = os.path.join(
                    self.evidence_dir,
                    "%s.collision-%s.json" % (self.run_id, uuid.uuid4().hex[:8]),
                )
        raise DriverFailure(
            FailureKind.EVIDENCE_COLLISION,
            "could not allocate a free evidence filename after 5 attempts",
        )

    # -- preflight -------------------------------------------------------

    def _preflight_and_run(self) -> Tuple[dict, dict]:
        self.phase = "01-preflight"
        details: dict = {}
        started = self.clock()

        characteristics = self._getprop("ro.build.characteristics")
        if characteristics == "" or "emulator" not in characteristics.split(","):
            raise DriverFailure(
                FailureKind.SERIAL_NOT_EMULATOR,
                "serial %s reports ro.build.characteristics=%r; this driver is "
                "guarded to explicitly selected DEDICATED EMULATORS only"
                % (self.serial, characteristics),
            )
        for prop in (
            "ro.build.version.sdk",
            "ro.build.version.release",
            "ro.product.model",
            "ro.build.fingerprint",
        ):
            details.setdefault("device", {})[prop] = self._getprop(prop)
        details["device"]["ro.build.characteristics"] = characteristics
        self._sdk_int = int(details["device"]["ro.build.version.sdk"] or "0")

        # Sole-user guard: the fixture is verified installed for the SYSTEM
        # USER 0 only, and the foreground user must BE 0 - one strict parse,
        # reused for every later verification (am start --user 0, am crash
        # --user 0); no mismatched user parsing anywhere.
        user = self._current_user()
        if user != "0":
            raise DriverFailure(
                FailureKind.USER_NOT_FOREGROUND_ZERO,
                "the foreground user is %r; this driver is guarded to the "
                "system user 0 as the fixture's sole user" % user,
            )
        self._foreground_user = user
        listing = self._shell_text(
            remote_pm_list_packages_for_user(self._foreground_user, self.package)
        )
        if ("package:" + self.package) not in listing.split():
            raise DriverFailure(
                FailureKind.FIXTURE_PACKAGE_MISSING,
                "the dedicated fixture package %s is not installed for user "
                "%s on %s; install the -Pprodwired app APK first (see "
                "docs/e2e-testing.md on the foundation commit)"
                % (self.package, self._foreground_user, self.serial),
            )

        id_result = self._run(remote_run_as_id(self.package), TRANSPORT, 15.0)
        if id_result.exit_code != 0:
            raise DriverFailure(
                FailureKind.FIXTURE_NOT_ACCESSIBLE,
                "run-as probe failed rc=%d: %s (the fixture must be the "
                "debuggable -Pprodwired install)"
                % (id_result.exit_code, id_result.stderr.decode("utf-8", "replace")),
            )
        # The checkpoint query runs on the host: the portable stdlib sqlite3.
        # No device sqlite3 is required (API 35 emulators ship without one).
        probe_error = _probe_host_sqlite()
        if probe_error is not None:
            raise DriverFailure(
                FailureKind.CHECKPOINT_TOOL_MISSING,
                "host sqlite3 (Python stdlib) is unavailable (%s); the "
                "required WorkSpec checkpoint cannot be read - failing closed"
                % probe_error,
            )

        # stopped state before anything happens (parse must work)
        self._preflight_stopped = self._stopped_state()
        details.setdefault("stopped_state", {})["before"] = self._preflight_stopped

        # preflight cleanup: a stale process would make the recorded initial
        # PID meaningless. Dedicated fixture ONLY, recorded in evidence.
        pids = self._pidof()
        if pids:
            self.log("preflight: stale fixture process %s; force-stopping" % pids)
            self._shell(remote_force_stop(self._foreground_user, self.package))

            def gone_pids(deadline):
                p = self._pidof(self._remaining_timeout(deadline))
                return (not p, p)

            self._poll(
                gone_pids,
                self.budgets.exit_s,
                FailureKind.KILL_INEFFECTIVE,
                "preflight cleanup: stale fixture process did not exit",
            )
            details["preflight_cleanup"] = {
                "stale_pids": pids,
                "action": "am force-stop " + self.package,
            }
        details["preflight_ms"] = int((self.clock() - started) * 1000)

        if self.case == CASE_ORDINARY_KILL:
            details.update(self._run_ordinary_kill())
        else:
            details.update(self._run_force_stop())

        if self.logcat_tail > 0:
            self.phase = "90-logcat"
            # digest-only by construction: raw log lines are never persisted
            tail = self._run(
                remote_logcat_tail(self.logcat_tail), TRANSPORT, 15.0,
                persist_stdout=False,
            )
            # non-clearing dump; content is NOT copied into evidence (redaction)
            details["logcat_tail"] = {
                "command": remote_logcat_tail(self.logcat_tail),
                "lines_digest": sha256_hex(tail.stdout),
                "bytes": len(tail.stdout),
                "note": "digest only; log content intentionally not embedded",
            }
        return details

    def _getprop(self, prop: str) -> str:
        return self._shell_text(remote_getprop(prop)).strip()

    def _pidof(self, timeout_s: float = 0.0) -> List[int]:
        text = self._shell_text(
            remote_pidof(self.package), ok_rc=(0, 1), timeout_s=timeout_s
        )
        tokens = [t for t in text.split() if t]
        out: List[int] = []
        for token in tokens:
            try:
                out.append(int(token))
            except ValueError:
                raise DriverFailure(
                    FailureKind.UNEXPECTED_DEVICE_STATE,
                    "pidof produced a non-numeric token %r" % token,
                )
        return out

    def _resumed_component(self, timeout_s: float = 0.0) -> Optional[str]:
        text = self._shell_text(
            remote_dumpsys_activities(), timeout_s=timeout_s
        )
        match = _RESUMED_RE.search(text)
        if not match:
            return None
        return match.group(1) + "/" + match.group(2)

    def _stopped_state(self, timeout_s: float = 0.0) -> bool:
        """Parse the stopped state from the fixture package's OWN block:
        the dump is scoped to the exact `Package [<fixture>]` block (a
        wrong-package block's state row is never consulted), and the row
        must carry installed= and stopped= fields with installed=TRUE —
        an uninstalled state is refused, not parsed. Unrelated `User 0:`
        lines (runtime permissions, dexopt, ...) are ignored by structure;
        duplicate CONFLICTING rows fail; identical duplicates collapse."""
        text = self._shell_text(
            remote_dumpsys_package(self.package), timeout_s=timeout_s
        )
        lines = text.splitlines()
        header = "Package [" + self.package + "]"
        start = None
        for i, line in enumerate(lines):
            if line.strip().startswith(header):
                start = i
                break
        if start is None:
            raise DriverFailure(
                FailureKind.UNEXPECTED_DEVICE_STATE,
                "dumpsys output has no 'Package [%s]' header - not the "
                "fixture package's dump" % self.package,
            )
        block: List[str] = []
        # The boundary is measured from the ACTUAL MATCHED dumpsys line (its
        # own indentation), not from the constructed header string: the
        # block spans every DEEPER-indented line after the header and ends
        # at the first nonblank equal-or-shallower line - or at ANY sibling
        # `Package [` header (package blocks are never nested, at any indent)
        matched_line = lines[start]
        header_indent = len(matched_line) - len(matched_line.lstrip())
        for line in lines[start + 1:]:
            if line.strip() == "":
                continue  # blank separators do not end the block
            indent = len(line) - len(line.lstrip())
            if indent <= header_indent:
                # first nonblank equal-or-shallower line: outside the block
                break
            if line.strip().startswith("Package ["):
                break  # a sibling package block at any indent
            block.append(line)
        candidates: List[str] = []
        for line in block:
            if not re.match(r"\s*User\s+0\s*:", line):
                continue  # other users are never consulted
            if not re.search(r"\binstalled=(true|false)\b", line):
                continue  # unrelated User 0 header (permissions, dexopt, ...)
            if not re.search(r"\bstopped=(true|false)\b", line):
                continue  # incomplete state row: not a package-state row
            line_indent = len(line) - len(line.lstrip())
            if line_indent <= header_indent:
                continue  # state rows must be NESTED under the header
            candidates.append(line)
        if not candidates:
            raise DriverFailure(
                FailureKind.UNEXPECTED_DEVICE_STATE,
                "dumpsys has no installed package-state 'User 0:' row "
                "(with installed= and stopped= fields) NESTED under the "
                "fixture package header (same-indent siblings and "
                "post-block sections are not the fixture's state row)",
            )
        installed_values = {
            re.search(r"\binstalled=(true|false)\b", line).group(1)
            for line in candidates
        }
        if installed_values != {"true"}:
            raise DriverFailure(
                FailureKind.UNEXPECTED_DEVICE_STATE,
                "the fixture package-state row for user 0 reports "
                "installed=%s; the driver requires installed=true"
                % sorted(installed_values),
            )
        stopped_values = {
            re.search(r"\bstopped=(true|false)\b", line).group(1)
            for line in candidates
        }
        if len(stopped_values) > 1:
            raise DriverFailure(
                FailureKind.UNEXPECTED_DEVICE_STATE,
                "dumpsys has %d CONFLICTING package-state rows for user 0 "
                "(stopped values %s); the state would be ambiguous"
                % (len(candidates), sorted(stopped_values)),
            )
        return stopped_values.pop() == "true"

    def _resolve_launcher_component(self) -> str:
        """Resolve the fixture's launcher activity for the EXACT package and
        reject anything else: only `<dedicated package>/<class>` may ever be
        started."""
        text = self._shell_text(remote_resolve_activity(self.package))
        lines = [line.strip() for line in text.splitlines() if line.strip()]
        if not lines:
            raise DriverFailure(
                FailureKind.LAUNCH_RESOLUTION_FAILED,
                "resolve-activity returned no component for %s" % self.package,
            )
        component = lines[-1]
        if not re.match(r"^[A-Za-z0-9._]+/[A-Za-z0-9.$_]+$", component):
            raise DriverFailure(
                FailureKind.LAUNCH_RESOLUTION_FAILED,
                "resolve-activity output %r is not a package/class component"
                % component,
            )
        resolved_pkg = component.split("/")[0]
        if resolved_pkg != self.package:
            raise DriverFailure(
                FailureKind.INVALID_TARGET_PACKAGE,
                "resolve-activity returned %r, which is NOT the dedicated "
                "fixture package %r - refusing to start it"
                % (component, self.package),
            )
        return component

    def _current_user(self) -> str:
        """The ONE strict user parse (numeric, non-empty); the validated
        value is stored in preflight and reused everywhere."""
        text = self._shell_text(remote_current_user())
        if not re.match(r"^[0-9]+$", text.strip()):
            raise DriverFailure(
                FailureKind.UNEXPECTED_DEVICE_STATE,
                "am get-current-user produced %r (expected a numeric user id)"
                % text.strip(),
            )
        return text.strip()

    def _launcher_start(self) -> Tuple[str, str]:
        """Exact launcher launch: resolve the dedicated package's launcher
        activity, reject anything else, then `am start --user <foreground>
        -n <resolved package/class>` (the shape that works on real API 29
        where monkey fails with SYS_KEYS). The user is the preflight-
        validated foreground user (system user 0)."""
        component = self._resolve_launcher_component()
        user = self._foreground_user
        self._last_start_component = component
        self._last_start_user = user
        self._shell(remote_am_start(user, component))
        return component, user

    def _launch_once(self, phase: str) -> int:
        self.phase = phase
        started = self.clock()
        component, _user = self._launcher_start()

        def pid_ready(deadline):
            pids = self._pidof(self._remaining_timeout(deadline))
            return (len(pids) == 1, pids)

        pids = self._poll(
            pid_ready,
            self.budgets.launch_s,
            FailureKind.RELAUNCH_FAILED,
            "the launcher launch did not produce exactly one fixture process",
        )
        pid = pids[0]

        def resumed(deadline):
            component = self._resumed_component(self._remaining_timeout(deadline))
            if component and component.split("/")[0] == self.package:
                return (True, component)
            if not self._pidof(self._remaining_timeout(deadline)):
                raise DriverFailure(
                    FailureKind.PREMATURE_EXIT,
                    "the fixture process exited right after launch, before "
                    "it reached the resumed state",
                    {"pid": pid},
                )
            return (False, component)

        component = self._poll(
            resumed,
            self.budgets.resume_s,
            FailureKind.RESUME_VERIFY_FAILED,
            "the fixture never reached the resumed state after launch",
        )
        self.log("launched pid=%d resumed=%s" % (pid, component))
        self._last_launch = {
            "pid": pid,
            "resumed": component,
            "ms": int((self.clock() - started) * 1000),
            "launch_via": "cmd package resolve-activity --brief + am start "
            "--user %s -n %s (exact resolved component, foreground user)"
            % (self._last_start_user, self._last_start_component),
        }
        return pid

    # -- checkpoint ------------------------------------------------------

    def _remaining_timeout(self, deadline: float) -> float:
        """POSITIVE FRACTIONAL time remaining before the next command - NO
        timeout floor: a command may never be granted more than the budget
        that is actually left, and if nothing is left the run fails closed
        before the command is issued (a 100ms budget cannot silently grow a
        1s command)."""
        remaining = deadline - self.clock()
        if remaining <= 0:
            raise DriverFailure(
                FailureKind.DEADLINE_EXCEEDED,
                "no positive time remaining before the command (absolute "
                "deadline exhausted, command time included)",
            )
        return min(remaining, max(15.0, self.budgets.preflight_s))

    def _list_work_db_dir(self, timeout_s: float) -> Optional[List[str]]:
        """Directory listing; None = the call timed out (capture incomplete -
        rc 124, empty stdout, marker on stderr under the shell -T model)."""
        result = self._run(
            remote_run_as_ls(self.package, NO_BACKUP_DIR), TRANSPORT, timeout_s
        )
        if result.exit_code == 124:
            return None
        if result.exit_code != 0:
            return []
        text = result.stdout.decode("utf-8", "replace").replace("\r\n", "\n")
        return [line.strip() for line in text.splitlines() if line.strip()]

    def _one_snapshot_capture(
        self, deadline: float
    ) -> Tuple[Dict[str, Tuple[str, bytes]], bool]:
        """Read-only capture of the relevant WorkManager files: a map of
        rel-path -> (sha256, bytes). Only ls/cat reach the device; the device
        database is never written, checkpointed or cleared. The remaining
        absolute-deadline time is recomputed before the ls AND before EACH
        cat. A component the ls LISTED that cannot be read - failed, or the
        listing/copy timed out - makes the capture INCOMPLETE (complete =
        False): it is retried and finally fails closed - never silently
        treated as absent, never hashed from an error message."""
        capture: Dict[str, Tuple[str, bytes]] = {}
        names = self._list_work_db_dir(self._remaining_timeout(deadline))
        if names is None:
            return capture, False  # timed-out listing: unusable capture
        complete = True
        for name in names:
            rel = NO_BACKUP_DIR + "/" + name
            if rel not in WORK_DB_SNAPSHOT_RELS:
                continue
            data = self._read_small_file(rel, self._remaining_timeout(deadline))
            if data is None:
                complete = False
                continue
            capture[rel] = (sha256_hex(data), data)
        return capture, complete

    @staticmethod
    def _fingerprints(capture: Dict[str, Tuple[str, bytes]]) -> List[tuple]:
        return sorted((rel, digest) for rel, (digest, _data) in capture.items())

    # -- process identity (gates BOTH intentional PID-targeted mechanisms) --

    def _read_proc_identity(self, pid_token: str) -> ProcIdentity:
        """Read and VERIFY the process identity behind a numeric PID:
        /proc/<pid>/cmdline must contain a NUL delimiter and its RAW first
        field must EQUAL the dedicated package bytes exactly (no stripping -
        a trailing space, a prefix or an `...other` suffix is a DIFFERENT
        process and is refused). Also reads /proc/<pid>/stat field 22
        (starttime) when available for the process-incarnation check."""
        result = self._run(
            remote_proc_cmdline(self.package, pid_token),
            TRANSPORT,
            max(15.0, self.budgets.preflight_s),
            persist_stdout=False,
        )
        if result.exit_code != 0:
            raise DriverFailure(
                FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                "/proc/%s/cmdline could not be read under the fixture uid "
                "(rc=%d, stderr: %s); refusing to kill or crash any process"
                % (
                    pid_token,
                    result.exit_code,
                    result.stderr.decode("utf-8", "replace").strip()[:200],
                ),
                {"pid_token": pid_token},
            )
        raw = result.stdout
        if b"\x00" not in raw:
            raise DriverFailure(
                FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                "/proc/%s/cmdline has no NUL delimiter (%d raw bytes) - the "
                "first field cannot be delimited; refusing to kill or crash "
                "any process" % (pid_token, len(raw)),
                {"pid_token": pid_token},
            )
        first_field = raw.split(b"\x00", 1)[0]  # RAW bytes, never stripped
        expected = self.package.encode("ascii")
        if first_field != expected:
            raise DriverFailure(
                FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                "/proc/%s/cmdline first field %r does not EXACTLY equal the "
                "dedicated fixture package bytes %r (no stripping, no "
                "prefix/suffix/substring) - refusing to kill or crash any "
                "process" % (pid_token, first_field[:100], expected),
                {"pid_token": pid_token},
            )
        starttime: Optional[int] = None
        stat_result = self._run(
            remote_proc_stat(self.package, pid_token),
            TRANSPORT,
            max(15.0, self.budgets.preflight_s),
            persist_stdout=False,
        )
        if stat_result.exit_code == 0:
            starttime = self._proc_starttime(
                stat_result.stdout.decode("utf-8", "replace"), pid_token
            )
            if starttime is None:
                raise DriverFailure(
                    FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                    "/proc/%s/stat does not identify the expected process "
                    "(the stat pid field must equal the exact pid and field "
                    "22 must be a positive decimal); refusing to authorize "
                    "any PID-targeted mechanism" % pid_token,
                    {"pid_token": pid_token},
                )
        return ProcIdentity(first_field, starttime)

    @staticmethod
    def _proc_starttime(raw: str, pid_token: str) -> Optional[int]:
        """VALIDATE the whole /proc/<pid>/stat structure through field 22:
        field 1 must EQUAL the exact expected pid; the comm must be
        paren-delimited and nonempty; field 3 must be an actual single-char
        process state; fields 4..21 must be numeric; field 22 (starttime,
        after the final paren at index 19) must be an unsigned positive
        decimal within 1..2^64-1. ANY deviation - garbage, wrong pid,
        missing comm, non-state char, non-numeric fields, negative, zero,
        malformed or OVERFLOWING starttime - returns None; the caller
        refuses the intentional crash. Two garbage values that 'match'
        never authorize anything."""
        _MAX_U64 = (1 << 64) - 1
        try:
            open_paren = raw.index("(")
        except ValueError:
            return None  # no paren-delimited comm: garbage
        pid_field = raw[:open_paren].strip()
        if pid_field != pid_token:
            return None  # stat names a different pid
        try:
            close_paren = raw.rindex(")")
        except ValueError:
            return None
        comm = raw[open_paren + 1:close_paren]
        if not comm.strip():
            return None  # empty comm
        tail = raw[close_paren + 1:].split()
        if len(tail) < 20:
            return None  # fields 3..22 must all be present
        state = tail[0]  # field 3: actual process state
        # EXPLICIT known Linux state codes only: R running, S sleeping,
        # D disk sleep, Z zombie, T/t stopped/traced, I idle, W paging,
        # X/x dead, K wakekill, P parked. "Q", "Ω" or anything else is
        # refused.
        if state not in ("R", "S", "D", "Z", "T", "t", "I", "W", "X", "x",
                         "K", "P"):
            return None
        for token in tail[1:19]:  # fields 4..21: ASCII decimal with sign
            # int() alone would accept "1_2" and non-ASCII digits - require
            # the strict ASCII syntax explicitly
            if not re.match(r"^-?[0-9]+$", token):
                return None
        starttime_raw = tail[19]  # field 22: starttime
        if not re.match(r"^[1-9][0-9]*$", starttime_raw):
            return None  # positive unsigned ASCII decimal only
        starttime = int(starttime_raw)
        if starttime > _MAX_U64:
            return None  # overflow beyond 2^64-1
        return starttime

    @staticmethod
    def _classify_remote_kill_failure(result: AdbResult) -> str:
        """Definite remote failure classification for the death mechanism:
        only a CONFIRMED remote permission refusal may route to the crash
        detail. A timeout (rc 124 / driver marker) or any unrecognized
        error leaves the signal outcome UNKNOWN - the run fails closed with
        the classification recorded, because crashing after an
        unknown-outcome signal could hit a recreated process."""
        if result.exit_code == 124:
            return "unknown-timeout"
        blob = (
            result.stderr.decode("utf-8", "replace") + "\n"
            + result.stdout.decode("utf-8", "replace")
        ).lower()
        if "[driver: adb timeout]" in blob:
            return "unknown-timeout"
        for signature in ("operation not permitted", "permission denied",
                          "avc: denied"):
            if signature in blob:
                return "permission-denied"
        return "unknown"

    def _raise_capture_deadline(self, last_complete: bool) -> None:
        if last_complete:
            raise DriverFailure(
                FailureKind.CHECKPOINT_CAPTURE_UNSTABLE,
                "the WorkManager database capture never settled to identical "
                "filenames+digests across two consecutive COMPLETE captures "
                "within the absolute checkpoint deadline (%.0f ms, command "
                "time included); failing closed instead of using a torn "
                "snapshot" % (self.budgets.checkpoint_s * 1000),
            )
        raise DriverFailure(
            FailureKind.CHECKPOINT_COMPONENT_UNREADABLE,
            "a listed WorkManager database component could not be read "
            "(remote status/stderr visible in commands); failing closed "
            "instead of treating it as absent or hashing an error",
        )

    def _query_snapshot(self, snapshot: Dict[str, Tuple[str, bytes]]) -> List[tuple]:
        """Query the EPHEMERAL LOCAL snapshot with the host sqlite3 stdlib.
        Never touches the device database; the snapshot dir is removed in
        finally; no raw database content is logged or stored."""
        import sqlite3  # host stdlib; preflight proved availability

        if WORK_DB_REL not in snapshot:
            return []
        tmpdir = tempfile.mkdtemp(prefix="prodwire-snapshot-")
        try:
            db_base = os.path.basename(WORK_DB_REL)
            db_path = os.path.join(tmpdir, db_base)
            with open(db_path, "wb") as fh:
                fh.write(snapshot[WORK_DB_REL][1])
            if WORK_DB_WAL_REL in snapshot:
                with open(db_path + "-wal", "wb") as fh:
                    fh.write(snapshot[WORK_DB_WAL_REL][1])
            # the -shm is intentionally not copied: sqlite rebuilds it from
            # db+wal on this local writable copy
            conn = sqlite3.connect(db_path)
            try:
                rows = conn.execute(WORK_ROW_SQL).fetchall()
            finally:
                conn.close()
            return rows
        except sqlite3.Error as exc:
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "the local snapshot could not be queried (%s); failing closed"
                % exc,
            )
        finally:
            shutil.rmtree(tmpdir, ignore_errors=True)

    @staticmethod
    def _rows_to_work_row(rows: List[tuple]) -> Optional[WorkRow]:
        if len(rows) == 0:
            return None
        if len(rows) > 1:
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "the unique scan must have exactly ONE persisted WorkSpec row, "
                "found %d (duplicate scheduling?)" % len(rows),
                {"rows": [list(r) for r in rows]},
            )
        row = rows[0]
        if len(row) != 3:
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "persisted WorkSpec row does not match the committed schema "
                "(id, worker_class_name, interval_duration): %r" % (list(row),),
            )
        work_spec_id, worker_class, interval_raw = row
        if worker_class != UPDATES_SCAN_WORKER_CLASS:
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "persisted scan names %r, but the committed fixture contract "
                "is %s" % (worker_class, UPDATES_SCAN_WORKER_CLASS),
            )
        try:
            interval = int(interval_raw)
        except (TypeError, ValueError):
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "non-numeric interval_duration %r" % (interval_raw,),
            )
        if interval != SCAN_INTERVAL_MS:
            raise DriverFailure(
                FailureKind.MISSED_CHECKPOINT,
                "persisted scan interval %d != the committed 12-hour contract "
                "%d" % (interval, SCAN_INTERVAL_MS),
            )
        return WorkRow(str(work_spec_id), str(worker_class), interval)


    def _read_small_file(
        self, rel: str, timeout_s: float = 0.0
    ) -> Optional[bytes]:
        """Digest-only read: rc != 0 means absent (the stderr is never
        hashed); rc == 0 stdout is the raw file bytes (binary-safe under the
        shell -T protocol). The output is NEVER persisted into evidence."""
        result = self._run(
            remote_run_as_cat(self.package, rel),
            TRANSPORT,
            timeout_s if timeout_s > 0 else 15.0,
            persist_stdout=False,
        )
        if result.exit_code != 0:
            return None
        return result.stdout

    def _room_db_present(self, timeout_s: float = 0.0) -> bool:
        result = self._run(
            remote_run_as_ls(self.package, ROOM_DB_REL),
            TRANSPORT,
            timeout_s if timeout_s > 0 else 15.0,
        )
        return result.exit_code == 0

    def _capture_checkpoint(self, phase: str) -> Checkpoint:
        """ONE absolute deadline (budgets.checkpoint_s) threads through the
        ENTIRE capture: the row-ready poll, every coherent double capture,
        the row query and the optional-artifact settle. Every nested adb
        command's timeout is recomputed from the remaining absolute time
        (before the ls and before EACH cat), and a predicate that succeeds
        only AFTER the deadline is rejected (CHECKPOINT_DEADLINE_EXCEEDED) -
        a >1s capture against a 100ms budget fails, never passes late.

        Streak semantics: only COMPLETE captures may form the streak; an
        unread listed component RESETS it, so the next complete DB-only
        capture canNOT match an incomplete previous one - two complete
        matching captures are always required."""
        self.phase = phase
        started = self.clock()
        deadline = self.clock() + self.budgets.checkpoint_s

        # -- phase 1: REQUIRED WorkSpec row from a coherent double capture
        streak: Optional[Dict[str, Tuple[str, bytes]]] = None
        last_complete = True
        matched_pair = False
        snapshot: Dict[str, Tuple[str, bytes]] = {}
        row: Optional[WorkRow] = None
        while True:
            if self.clock() >= deadline:
                # deadline reached without the row: label by the last known
                # capture state
                if not last_complete:
                    self._raise_capture_deadline(False)
                if not matched_pair:
                    self._raise_capture_deadline(True)
                raise DriverFailure(
                    FailureKind.MISSED_CHECKPOINT,
                    "coherent captures were read, but the persisted "
                    "periodic-scan WorkSpec row never appeared in %s within "
                    "the absolute checkpoint deadline (%.0f ms)"
                    % (WORK_DB_REL, self.budgets.checkpoint_s * 1000),
                )
            capture, complete = self._one_snapshot_capture(deadline)
            last_complete = complete
            if not complete:
                # unread listed component: reset the streak entirely
                streak = None
            elif (
                streak is not None
                and self._fingerprints(capture) == self._fingerprints(streak)
            ):
                matched_pair = True
                if self.clock() > deadline:
                    raise DriverFailure(
                        FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
                        "the checkpoint predicate (coherent double capture) "
                        "succeeded only after the absolute deadline (%.0f ms, "
                        "command time included); late success is rejected"
                        % (self.budgets.checkpoint_s * 1000),
                    )
                rows = self._query_snapshot(capture)
                if self.clock() > deadline:
                    raise DriverFailure(
                        FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
                        "the checkpoint predicate (coherent capture + row "
                        "query) succeeded only after the absolute deadline "
                        "(%.0f ms, command time included); late success is "
                        "rejected" % (self.budgets.checkpoint_s * 1000),
                    )
                row = self._rows_to_work_row(rows)  # drift fails closed
                if row is not None:
                    snapshot = capture
                    break
                # coherent but row not committed yet: keep the streak, poll on
            else:
                streak = capture
            self.sleep(
                min(self.budgets.settle_interval_s, max(0.0, deadline - self.clock()))
            )
        checkpoint = Checkpoint(work_row=row)
        self._last_work_snapshot = snapshot

        # -- phase 2: optional items under the SAME absolute deadline
        previous_items: Optional[dict] = None
        while True:
            if self.clock() >= deadline:
                raise DriverFailure(
                    FailureKind.MISSED_CHECKPOINT,
                    "checkpoint artifacts did not settle within the absolute "
                    "checkpoint deadline (command time included); failing "
                    "closed",
                )
            snapshot_items: dict = {}
            for name, rel in (
                ("fixture_marker", MARKER_REL),
                ("datastore_settings", DATASTORE_REL),
            ):
                data = self._read_small_file(
                    rel, self._remaining_timeout(deadline)
                )
                if data is None:
                    snapshot_items[name] = {"rel": rel, "present": False}
                else:
                    snapshot_items[name] = {
                        "rel": rel,
                        "present": True,
                        "size": len(data),
                        "sha256": sha256_hex(data),
                    }
            snapshot_items["room_db"] = {
                "rel": ROOM_DB_REL,
                "present": self._room_db_present(
                    self._remaining_timeout(deadline)
                ),
            }
            if previous_items is not None and snapshot_items == previous_items:
                if self.clock() > deadline:
                    raise DriverFailure(
                        FailureKind.CHECKPOINT_DEADLINE_EXCEEDED,
                        "checkpoint artifacts settled only after the "
                        "absolute deadline; late success is rejected",
                    )
                break
            previous_items = snapshot_items
            self.sleep(
                min(self.budgets.settle_interval_s, max(0.0, deadline - self.clock()))
            )
        checkpoint.items = snapshot_items
        checkpoint.work_snapshot = self._snapshot_evidence()
        self.log(
            "checkpoint captured: work_spec_id=%s items=%s wal=%s"
            % (
                row.work_spec_id,
                sorted(snapshot_items),
                WORK_DB_WAL_REL in (self._last_work_snapshot or {}),
            )
        )
        self._last_checkpoint_ms = int((self.clock() - started) * 1000)
        return checkpoint

    def _snapshot_evidence(self) -> dict:
        """Fingerprints of the WorkManager snapshot (digests only; raw
        database contents are never embedded in evidence or logs)."""
        capture = self._last_work_snapshot or {}
        files = {}
        for rel in sorted(capture):
            digest, data = capture[rel]
            files[rel] = {"sha256": digest, "size": len(data)}
        return {
            "method": "host-sqlite3 stdlib query of an ephemeral local "
            "snapshot copied read-only via run-as cat (portable: no device "
            "sqlite3 required); device database never altered",
            "files": files,
            "wal_captured": WORK_DB_WAL_REL in capture,
            "coherent_double_capture": True,
            "raw_contents_embedded": False,
        }

    # -- case bodies -----------------------------------------------------

    def _run_ordinary_kill(self) -> dict:
        pid = self._launch_once("02-launch")
        checkpoint = self._capture_checkpoint("03-checkpoint")

        # Move to background WITHOUT killing: the process must survive with
        # the SAME pid (cached, not dead). The fixture-uid kill below works
        # regardless of cache state; HOME keeps the flow realistic.
        self.phase = "04-background"
        self._shell(remote_home())

        def still_cached(deadline):
            pids = self._pidof(self._remaining_timeout(deadline))
            if not pids:
                raise DriverFailure(
                    FailureKind.PREMATURE_EXIT,
                    "the fixture process vanished when moved to background, "
                    "before the ordinary kill (pid %d)" % pid,
                    {"pid": pid},
                )
            if pids != [pid]:
                raise DriverFailure(
                    FailureKind.UNEXPECTED_PID_CHANGE,
                    "backgrounding changed the fixture process: %s (was %d)"
                    % (pids, pid),
                )
            return (True, pids)

        self._poll(
            still_cached, self.budgets.alive_s, FailureKind.PREMATURE_EXIT, "unused"
        )

        # Ordinary process death: EXPLICIT death of the EXACT verified
        # process, via a SUPERVISED MECHANISM ROUTE:
        #   1. `run-as <fixture> kill -9 <pid>` - within the fixture uid
        #      (proven on API 35; on real API 29 SELinux denies runas_app
        #      the sigkill against untrusted_app),
        #   2. API 29 ONLY: the DIRECT deliberate `am crash --user 0
        #      org.readaloud.app.prodwire` (named package, user 0) of the
        #      same verified process - no signal is attempted there.
        # Both routes require, IMMEDIATELY BEFORE routing: the exact numeric
        # PID (strict token) plus process identity (/proc/<pid>/cmdline
        # naming the dedicated package). The crash path is recorded
        # separately and NEVER implies a crash-free run or worker recovery;
        # a system crash dialog on real devices is a coordinator-run
        # concern, recorded as a note here.
        self.phase = "05-terminate"
        started = self.clock()
        self._require_exact_pid(
            pid,
            "the immediate pre-kill liveness check",
            "initial_pid_alive_immediately_before_terminate",
        )
        pid_token = safe_pid_token(pid)
        # Identity proof #1 (gates BOTH intentional PID-targeted mechanisms):
        # exact raw first NUL field + process incarnation (starttime when
        # readable)
        identity1 = self._read_proc_identity(pid_token)
        self._pid_witness["fixture_process_identity_verified"] = True
        crash_record: Optional[dict] = None
        if self._sdk_int == 29:
            # API 29: the run-as sigkill is SELinux-denied and the remote
            # stderr is AMBIGUOUS ('kill: unknown pid <PID>' - the avc denial
            # only appears in logcat), so no classifiable first kill exists.
            # Route DIRECTLY to the deliberate crash after FRESH proofs:
            # exact PID reconfirmed sole+alive, exact raw cmdline first
            # field, identical /proc starttime incarnation.
            fresh_pids = self._pidof()
            if fresh_pids != [pid]:
                raise DriverFailure(
                    FailureKind.PREMATURE_EXIT,
                    "the fixture process (pid %d) is not the sole live "
                    "process immediately before the direct crash route: %s"
                    % (pid, fresh_pids),
                    {"expected_pid": pid, "found": fresh_pids},
                )
            identity2 = self._read_proc_identity(pid_token)
            if identity1.starttime is None:
                raise DriverFailure(
                    FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                    "the INITIAL /proc/%s/stat starttime could not be read; "
                    "a deliberate crash requires BOTH nonempty matching "
                    "proc starttimes - refusing the crash" % pid_token,
                    {"pid": pid},
                )
            if identity2.starttime is None:
                raise DriverFailure(
                    FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                    "the FRESH /proc/%s/stat starttime (immediately before "
                    "the crash) could not be read; a deliberate crash "
                    "requires BOTH nonempty matching proc starttimes - "
                    "refusing the crash" % pid_token,
                    {"pid": pid},
                )
            if identity1.starttime != identity2.starttime:
                raise DriverFailure(
                    FailureKind.PROCESS_IDENTITY_UNVERIFIED,
                    "the process incarnation changed between the identity "
                    "proof and the crash route (starttime %s -> %s): pid "
                    "%s was reused by a different process - refusing the "
                    "crash" % (identity1.starttime, identity2.starttime,
                               pid_token),
                    {"pid": pid},
                )
            mechanism = "vm-crash-deliberate-api29"
            route_record: Optional[dict] = {
                "direct": True,
                "reason": "api29 run-as sigkill is SELinux-denied with "
                "ambiguous remote stderr (kill: unknown pid <PID>, avc "
                "denial in logcat only); no ambiguous first kill - the "
                "deliberate crash is the explicit mechanism after fresh "
                "identity proof",
                "fresh_proofs": {
                    "exact_pid_reconfirmed": True,
                    "cmdline_exact_match_reconfirmed": True,
                    "starttime_initial": identity1.starttime,
                    "starttime_fresh": identity2.starttime,
                    "starttime_verified": True,
                },
            }
            self.log(
                "api29: direct deliberate crash route (fresh pid+identity "
                "proven)"
            )
        else:
            # NON-API29: fixture-uid signal ONLY. A signal error (whatever
            # its classification) FAILS the run - there is no crash
            # fallback outside the dedicated API29 route.
            mechanism = "fixture-uid-signal"
            kill = self._run(
                remote_run_as_kill(self.package, pid_token),
                TRANSPORT,
                max(15.0, self.budgets.preflight_s),
            )
            if kill.exit_code != 0:
                classification = self._classify_remote_kill_failure(kill)
                raise DriverFailure(
                    FailureKind.KILL_INEFFECTIVE,
                    "the fixture-uid signal failed (rc=%d, classification="
                    "%s, stderr: %s); there is no crash fallback outside "
                    "the dedicated API29 route"
                    % (
                        kill.exit_code,
                        classification,
                        kill.stderr.decode("utf-8", "replace").strip()[:200],
                    ),
                    {"classification": classification},
                )
            route_record: Optional[dict] = None
        if mechanism != "fixture-uid-signal":
            # DELIBERATE VM crash, targeted at the Android PACKAGE NAME
            # scoped to user 0 (never a bare numeric PID): after the sole-
            # PID proofs above, a package-scoped crash can only ever affect
            # the dedicated fixture, so numeric-PID reuse cannot hit a
            # foreign package. Truthful race note: the proofs and the crash
            # are separate remote calls; the package target keeps the race
            # window fixture-only.
            user = self._foreground_user
            crash = self._run(
                remote_am_crash(user, self.package),
                TRANSPORT,
                max(15.0, self.budgets.preflight_s),
            )
            if route_record is not None:
                route_record["crash_command"] = remote_am_crash(
                    user, self.package
                )
                route_record["crash_rc"] = crash.exit_code
            if crash.exit_code != 0:
                raise DriverFailure(
                    FailureKind.KILL_INEFFECTIVE,
                    "the deliberate crash failed for the fixture package "
                    "(rc=%d: %s)"
                    % (
                        crash.exit_code,
                        crash.stderr.decode("utf-8", "replace").strip()[:200],
                    ),
                    {"route": route_record},
                )
            crash_record = {
                "deliberate": True,
                "command": remote_am_crash(user, self.package),
                "target": "package name scoped to user 0 (never a bare "
                "numeric PID)",
                "separate_call": True,
                "race_limitation": "the identity proofs and the crash are "
                "separate remote calls; a recycle between them is mitigated "
                "by the immediate re-proofs and the package-scoped target "
                "(a package crash can only affect the fixture), but a "
                "simultaneous system restart of the process remains "
                "theoretically possible",
                "note": "DELIBERATE process crash of the dedicated fixture "
                "only, for restart evidence. This is NOT a crash-free run "
                "and says nothing about worker recovery. A system crash "
                "dialog may appear on some real builds - treating it is a "
                "coordinator device-run concern.",
                "crash_free_claim": False,
            }
            if mechanism == "vm-crash-deliberate-api29":
                self._pid_witness["death_mechanism_direct_api29_crash_used"] = True
        self._pid_witness["ordinary_death_mechanism"] = mechanism

        def gone_pids(deadline):
            p = self._pidof(self._remaining_timeout(deadline))
            return (not p, p)

        gone = self._poll(
            gone_pids,
            self.budgets.exit_s,
            FailureKind.KILL_INEFFECTIVE,
            "the old process %d survived the %s death mechanism"
            % (pid, mechanism),
        )
        self._death_mechanism = mechanism
        self._route_record = route_record
        self._crash_record = crash_record

        stopped_after_terminate = self._stopped_state()  # must stay false
        if stopped_after_terminate:
            raise DriverFailure(
                FailureKind.STOPPED_STATE_UNEXPECTED,
                "ordinary fixture-uid death must leave the package "
                "kill-eligible (stopped=false), found stopped=true",
            )

        relaunch = self._relaunch_and_verify(pid, checkpoint)
        return {
            "claims_patch": {
                "pid_exit_confirmed": True,
                "pid_changed": relaunch["pid"] != pid,
                "checkpoint_retained": relaunch["retained"],
                "package_remains_kill_eligible": not stopped_after_terminate,
                "fixture_process_identity_verified": self._pid_witness.get(
                    "fixture_process_identity_verified", False
                ),
                "ordinary_death_via_fixture_uid_kill": self._death_mechanism
                == "fixture-uid-signal",
                "death_mechanism_vm_crash_used": self._death_mechanism
                == "vm-crash-deliberate-api29",
                "death_mechanism_direct_api29_crash_used": self._death_mechanism
                == "vm-crash-deliberate-api29",
                "initial_pid_alive_immediately_before_terminate": self._pid_witness
                .get("initial_pid_alive_immediately_before_terminate", False),
                "new_pid_alive_through_retention": self._pid_witness.get(
                    "new_pid_alive_through_retention", False
                ),
            },
            "pid": {
                "initial": pid,
                "after_terminate": None,
                "after_terminate_raw": gone,
                "after_relaunch": relaunch["pid"],
                "changed": relaunch["pid"] != pid,
            },
            "resumed": {
                "after_launch": self._last_launch.get("resumed"),
                "after_relaunch": relaunch["resumed"],
            },
            "stopped_state": {
                "before": self._preflight_stopped,
                "after_terminate": stopped_after_terminate,
                "after_relaunch": relaunch["stopped"],
            },
            "checkpoint": {
                "captured": checkpoint.as_dict(),
                "retained": relaunch["retained"],
                "retention_diffs": relaunch["retention_diffs"],
                "added_items": relaunch["added_items"],
                "retained_work_snapshot": relaunch["fresh_snapshot"],
                "retained_work_row": relaunch["fresh_work_row"],
                "captured_ms": self._last_checkpoint_ms,
                "read_from": "run-as cat copies (read-only) + host sqlite3 stdlib on the ephemeral local snapshot; device DB never altered (see commands and work_snapshot fingerprints)",
            },
            "launch": self._last_launch,
            "terminate": {
                "mechanism": self._death_mechanism,
                "route": self._route_record,
                "crash_record": self._crash_record,
                "action": "deliberate death of the EXACT verified fixture "
                "process (mechanism above); identity + exact-PID proven "
                "immediately before routing; package stays kill-eligible",
                "ms": int((self.clock() - started) * 1000),
            },
            "relaunch": relaunch["detail"],
        }

    def _run_force_stop(self) -> dict:
        pid = self._launch_once("02-launch")
        checkpoint = self._capture_checkpoint("03-checkpoint")

        self.phase = "05-terminate"
        started = self.clock()
        # The EXACT initial pid must still be alive immediately before the
        # force-stop: a process that died during checkpoint capture is a
        # premature exit, never restart evidence.
        self._require_exact_pid(
            pid,
            "the immediate pre-force-stop liveness check",
            "initial_pid_alive_immediately_before_terminate",
        )
        self._shell(remote_force_stop(self._foreground_user, self.package))

        def gone_pids(deadline):
            p = self._pidof(self._remaining_timeout(deadline))
            return (not p, p)

        gone = self._poll(
            gone_pids,
            self.budgets.exit_s,
            FailureKind.KILL_INEFFECTIVE,
            "the old process %d survived am force-stop" % pid,
        )
        stopped_after_terminate = self._stopped_state()  # must be true
        if not stopped_after_terminate:
            raise DriverFailure(
                FailureKind.STOPPED_STATE_UNEXPECTED,
                "after am force-stop the package must be marked stopped=true "
                "(no scheduled work until an explicit relaunch), found false",
            )

        relaunch = self._relaunch_and_verify(pid, checkpoint)
        return {
            "claims_patch": {
                "pid_exit_confirmed": True,
                "pid_changed": relaunch["pid"] != pid,
                "checkpoint_retained": relaunch["retained"],
                "force_stop_stopped_state_recorded": True,
                "initial_pid_alive_immediately_before_terminate": self._pid_witness
                .get("initial_pid_alive_immediately_before_terminate", False),
                "new_pid_alive_through_retention": self._pid_witness.get(
                    "new_pid_alive_through_retention", False
                ),
            },
            "pid": {
                "initial": pid,
                "after_terminate": None,
                "after_terminate_raw": gone,
                "after_relaunch": relaunch["pid"],
                "changed": relaunch["pid"] != pid,
            },
            "resumed": {
                "after_launch": self._last_launch.get("resumed"),
                "after_relaunch": relaunch["resumed"],
            },
            "stopped_state": {
                "before": self._preflight_stopped,
                "after_terminate": stopped_after_terminate,
                "after_relaunch": relaunch["stopped"],
            },
            "checkpoint": {
                "captured": checkpoint.as_dict(),
                "retained": relaunch["retained"],
                "retention_diffs": relaunch["retention_diffs"],
                "added_items": relaunch["added_items"],
                "retained_work_snapshot": relaunch["fresh_snapshot"],
                "retained_work_row": relaunch["fresh_work_row"],
                "captured_ms": self._last_checkpoint_ms,
                "read_from": "run-as cat copies (read-only) + host sqlite3 stdlib on the ephemeral local snapshot; device DB never altered (see commands and work_snapshot fingerprints)",
            },
            "launch": self._last_launch,
            "terminate": {
                "action": "am force-stop (package marked stopped; NO claim "
                "that zero scheduled work ran during the stopped window - "
                "that needs the later worker-specific fixture)",
                "ms": int((self.clock() - started) * 1000),
            },
            "relaunch": relaunch["detail"],
        }

    # -- relaunch + retention --------------------------------------------

    def _relaunch_and_verify(self, old_pid: int, captured: Checkpoint) -> dict:
        started = self.clock()
        self.phase = "06-relaunch"
        component0, _user = self._launcher_start()

        def pid_ready(deadline):
            pids = self._pidof(self._remaining_timeout(deadline))
            if not pids:
                return (False, pids)
            if old_pid in pids:
                raise DriverFailure(
                    FailureKind.SAME_PID_AFTER_RELAUNCH,
                    "after termination the relaunch exposes the SAME pid %d - "
                    "the process never actually died (launch only foregrounded "
                    "the old process?)" % old_pid,
                    {"pids": pids},
                )
            if len(pids) != 1:
                raise DriverFailure(
                    FailureKind.UNEXPECTED_DEVICE_STATE,
                    "expected exactly one fixture process, found %s" % pids,
                )
            return (True, pids)

        pids = self._poll(
            pid_ready,
            self.budgets.relaunch_s,
            FailureKind.RELAUNCH_FAILED,
            "the explicit relaunch produced no new fixture process",
        )
        new_pid = pids[0]

        def resumed(deadline):
            component = self._resumed_component(self._remaining_timeout(deadline))
            if component and component.split("/")[0] == self.package:
                return (True, component)
            if not self._pidof(self._remaining_timeout(deadline)):
                raise DriverFailure(
                    FailureKind.PREMATURE_EXIT,
                    "the relaunched fixture process %d exited before reaching "
                    "the resumed state" % new_pid,
                    {"pid": new_pid},
                )
            return (False, component)

        component = self._poll(
            resumed,
            self.budgets.resume_s,
            FailureKind.RESUME_VERIFY_FAILED,
            "the relaunched fixture never reached the resumed state",
        )

        stopped = self._stopped_state()
        if stopped:
            raise DriverFailure(
                FailureKind.STOPPED_STATE_UNEXPECTED,
                "after an explicit launcher relaunch the package must not be "
                "stopped anymore",
            )

        self.phase = "07-retention"
        fresh = self._capture_checkpoint("07-retention")
        diffs = captured.retention_diffs(fresh)
        if diffs:
            raise DriverFailure(
                FailureKind.STALE_EVIDENCE,
                "the captured checkpoint did not survive the restart: "
                + "; ".join(diffs),
                {"diffs": diffs},
            )
        # The EXACT new pid must still be alive AFTER the retention reads: a
        # process that died during the retention capture is a premature exit,
        # never restart evidence.
        self._require_exact_pid(
            new_pid,
            "the post-retention liveness check",
            "new_pid_alive_through_retention",
        )
        added = sorted(set(fresh.items) - set(captured.items))
        return {
            "fresh_snapshot": fresh.work_snapshot,
            "fresh_work_row": fresh.work_row.as_dict(),
            "pid": new_pid,
            "resumed": component,
            "stopped": stopped,
            "retained": True,
            "retention_diffs": [],
            "added_items": added,
            "detail": {
                "pid_old": old_pid,
                "pid_new": new_pid,
                "resumed": component,
                "ms": int((self.clock() - started) * 1000),
                "launch_via": "cmd package resolve-activity --brief + am "
                "start --user %s -n %s (exact resolved component, foreground "
                "user)" % (self._last_start_user, self._last_start_component),
            },
        }


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------


def _parse_args(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "D01.2/D01.3 process restart evidence for the dedicated "
            "production-wired fixture package %s. Explicit serial required; "
            "ANDROID_SERIAL is never consulted; nothing is ever cleared."
            % DEDICATED_PACKAGE
        )
    )
    parser.add_argument(
        "--serial",
        required=True,
        help="explicitly selected dedicated emulator serial (e.g. "
        "emulator-5554); no default device is ever chosen",
    )
    parser.add_argument(
        "--case",
        choices=list(CASES) + ["both"],
        default="both",
        help="which kill case to run (default: both)",
    )
    parser.add_argument(
        "--evidence-dir",
        default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "evidence"),
        help="directory for per-run JSON evidence and digests.jsonl",
    )
    parser.add_argument(
        "--adb",
        default=os.environ.get("ADB", "adb"),
        help="path to the adb binary (default: adb on PATH / $ADB)",
    )
    parser.add_argument(
        "--logcat-tail",
        type=int,
        default=0,
        metavar="N",
        help="optional NON-clearing `logcat -d -t N` digest at the end of "
        "each run (0 = off; content is never embedded, only its digest)",
    )
    return parser.parse_args(argv)


def main(
    argv: Optional[Sequence[str]] = None,
    adapter: Optional[AdbAdapter] = None,
    driver_kwargs: Optional[dict] = None,
):
    args = _parse_args(argv)
    adapter = adapter or SubprocessAdb(args.adb)
    cases = list(CASES) if args.case == "both" else [args.case]
    digests = []
    for case in cases:
        driver = RestartDriver(
            adapter=adapter,
            serial=args.serial,
            case=case,
            evidence_dir=args.evidence_dir,
            logcat_tail=args.logcat_tail,
            log=lambda msg: print(msg, file=sys.stderr),
            **(driver_kwargs or {}),
        )
        digest = driver.run()
        digests.append(digest)
        print(
            "DIGEST " + json.dumps(digest, sort_keys=True),
        )
    return 0 if all(d["outcome"] == "PASS" for d in digests) else 1


if __name__ == "__main__":
    sys.exit(main())
