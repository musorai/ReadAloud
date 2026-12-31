#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""A fake adb that models the REMOTE SHELL grammar for the process-restart
driver's test suite.

Why a grammar model, not a mock: the driver's correctness depends on adb's
remote-shell contract, so the fake enforces it the way a device would:

  - ``adb -s <serial> shell -T <string>`` receives the remote command as ONE
    string and models the v2 shell protocol: stdout/stderr arrive as
    SEPARATE binary-safe streams (no pty CRLF mangling) and the result
    carries the REMOTE exit status. ``exec-out`` is rejected - it merges the
    remote stderr into stdout and drops the status, the false-PASS semantics
    the driver must never depend on. A call that would exceed its assigned
    timeout returns rc 124 with empty stdout, like the real client.
  - LAUNCH: ``cmd package resolve-activity --brief <pkg>`` prints a header
    plus the resolved component; ``am start --user <n> -n <pkg/class>``
    foregrounds an existing process or creates a new one and un-stops the
    package (monkey is NOT modeled - it is banned after failing with
    SYS_KEYS on real headless emulators).
  - ORDINARY DEATH: ``run-as <pkg> cat /proc/<pid>/cmdline`` is readable
    ONLY for the fixture's own live process (identity proof), and
    ``run-as <pkg> kill -9 <pid>`` only ever signals a process of the SAME
    uid (kernel model) - no unrelated process is reachable. ``am kill`` is
    not modeled (banned: proved ineffective on real API 35); ``am
    force-stop`` always kills AND marks the package stopped.
  - ``run-as`` refuses packages that are not installed or not debuggable -
    the same protection the real device gives non-fixture packages; ``ls``
    lists directory entries or prints a file argument.

The WorkManager database the fake serves is a REAL SQLite fixture built by
[build_workdb_files]: in WAL mode (default) the periodic-scan row lives ONLY
in the ``-wal`` journal bytes (main db lacks it) - exactly the on-device
state the host-sqlite3 snapshot must recover; in no-WAL mode the row is
checkpointed into the main db. The fake never performs writes on request
beyond its own state machine: the device database is only ever ``cat``-ed.

Deterministic bug switches model each failure mode the suite must detect:
relaunch_reuses_pid, kill_ineffective, premature_exit_after_launch,
premature_exit_when_backgrounded, row absent / duplicate / contract drift,
mutate_on_kill (stale-evidence), and workdb_mutates_per_read (unstable
capture, fail-closed). JobScheduler does NOT resurrect the process after
am kill here - deterministic on purpose.
"""

from __future__ import annotations

import os
import re
import shlex
import sqlite3
import tempfile
from typing import Dict, List, Optional, Set, Tuple

from prodwire_restart_driver import (
    AdbAdapter,
    AdbResult,
    DATASTORE_REL,
    DEDICATED_PACKAGE,
    KEYCODE_HOME,
    MARKER_REL,
    NO_BACKUP_DIR,
    ROOM_DB_REL,
    SCAN_INTERVAL_MS,
    UNIQUE_SCAN_NAME,
    UPDATES_SCAN_WORKER_CLASS,
    WORK_DB_REL,
    WORK_DB_SNAPSHOT_RELS,
    WORK_DB_WAL_REL,
)

LAUNCHER_CATEGORY = "android.intent.category.LAUNCHER"
LAUNCHER_ACTIVITY = "org.readaloud.app.ui.MainActivity"
HOME_PKG = "com.android.launcher3"
HOME_ACTIVITY = "com.android.launcher3.uioverrides.QuickstepLauncher"

DESTRUCTIVE_RE = re.compile(
    r"^pm (clear|uninstall|reset-uninstalled)|^rm(\s|$)|^logcat(.*\s)?-c(\s|$)"
    r"|^cmd package clear"
)


class FakeClock:
    """Deterministic clock; sleep() advances it so bounded polls are instant."""

    def __init__(self) -> None:
        self.t = 0.0

    def __call__(self) -> float:
        return self.t

    def advance(self, seconds: float) -> None:
        self.t += seconds


def build_workdb_files(
    rows: List[Tuple[str, str, int]], wal_mode: bool = True
) -> Dict[str, bytes]:
    """Build REAL SQLite bytes for the WorkManager database the committed
    fixture documents (WorkSpec(id, worker_class_name, interval_duration)
    joined through WorkName(name, work_spec_id)).

    wal_mode=True  : journal_mode=WAL, rows committed but NEVER checkpointed;
                     the bytes are captured while the connection is open, so
                     the row exists ONLY in the -wal bytes (main db lacks it)
                     - the hard case the snapshot must recover.
    wal_mode=False : default rollback journal; the row is in the main db and
                     there is no -wal (cleanly checkpointed device state).
    """
    tmpdir = tempfile.mkdtemp(prefix="prodwire-fake-workdb-")
    db_name = os.path.basename(WORK_DB_REL)
    db_path = os.path.join(tmpdir, db_name)
    conn = sqlite3.connect(db_path)
    try:
        if wal_mode:
            conn.execute("PRAGMA journal_mode=WAL")
        conn.execute(
            "CREATE TABLE WorkSpec (id TEXT NOT NULL PRIMARY KEY, "
            "worker_class_name TEXT NOT NULL, interval_duration INTEGER NOT NULL)"
        )
        # no PK on WorkName: the duplicate-row failure mode (two joined rows
        # for the unique name) must be constructible for the fail-closed test
        conn.execute(
            "CREATE TABLE WorkName (name TEXT NOT NULL, "
            "work_spec_id TEXT NOT NULL)"
        )
        for work_spec_id, worker_class, interval in rows:
            conn.execute(
                "INSERT INTO WorkSpec (id, worker_class_name, interval_duration) "
                "VALUES (?, ?, ?)",
                (work_spec_id, worker_class, interval),
            )
            conn.execute(
                "INSERT INTO WorkName (name, work_spec_id) VALUES (?, ?)",
                (UNIQUE_SCAN_NAME, work_spec_id),
            )
        conn.commit()
        files: Dict[str, bytes] = {}
        names = [db_name]
        if wal_mode:
            names.append(db_name + "-wal")
        for name in names:
            with open(os.path.join(tmpdir, name), "rb") as fh:
                files[NO_BACKUP_DIR + "/" + name] = fh.read()
        return files
    finally:
        # closing checkpoints/deletes the -wal on DISK, but the captured
        # bytes above are already out - the in-memory fixture stays WAL-only
        conn.close()


class FakeAdb(AdbAdapter):
    """Device state machine + remote-shell grammar model (see module doc)."""

    def __init__(
        self,
        serial: str = "emulator-9999",
        characteristics: str = "emulator",
        sdk_int: str = "35",
        release: str = "16",
        model: str = "sdk_gphone16_x86_64",
        packages: Tuple[str, ...] = (
            DEDICATED_PACKAGE,
            "org.readaloud.app.debug",
            "org.readaloud.app",
        ),
        debuggable: Tuple[str, ...] = (DEDICATED_PACKAGE, "org.readaloud.app.debug"),
        work_row: Optional[Tuple[str, str, int]] = (
            "11111111-2222-3333-4444-555555555555",
            UPDATES_SCAN_WORKER_CLASS,
            SCAN_INTERVAL_MS,
        ),
        duplicate_work_row: bool = False,
        wal_mode: bool = True,
        workdb_present: bool = True,
        files: Optional[Dict[str, Dict[str, bytes]]] = None,
        legacy_activity_keys: bool = False,
        kill_ineffective: bool = False,
        relaunch_reuses_pid: bool = False,
        premature_exit_after_launch: bool = False,
        premature_exit_when_backgrounded: bool = False,
        mutate_on_kill: Optional[dict] = None,
        workdb_mutates_per_read: bool = False,
        unreadable_rels: Tuple[str, ...] = (),
        die_at: Optional[str] = None,
        slow_command_advance: float = 0.012,
        rewrite_journals_on_launch: bool = True,
        cmdline_returns: Optional[str] = None,
        resolve_returns: Optional[str] = None,
        run_as_kill_fails: bool = False,
        wal_disappears_after_first_ls: bool = False,
        current_user: str = "0",
        initial_process: bool = False,
        selinux_blocks_runas_kill: bool = False,
        am_crash_fails: bool = False,
        kill_times_out: bool = False,
        kill_failure_stderr: Optional[str] = None,
        swap_process_after_kill_failure: bool = False,
        dumpsys_user0_missing: bool = False,
        dumpsys_user0_conflict: bool = False,
        dumpsys_user0_identical_dup: bool = False,
        dumpsys_extra_user10: bool = False,
        dumpsys_wrong_package_block: bool = False,
        dumpsys_uninstalled: bool = False,
        dumpsys_post_block_foreign_row: bool = False,
        dumpsys_same_indent_sibling: bool = False,
        dumpsys_missing_own_row: bool = False,
        dumpsys_indented_sibling_after: bool = False,
        dumpsys_indented_sibling_before: bool = False,
        stat_failure_mode: Optional[str] = None,
        stat_wrong_pid: bool = False,
        stat_starttime_override: Optional[str] = None,
        stat_garbage: bool = False,
        stat_state_garbage: Optional[str] = None,
        stat_fields_underscore: bool = False,
        stat_fields_nonascii: bool = False,
        stat_missing_comm: bool = False,
        incarnation_swap_on_fresh_pidof: bool = False,
    ):
        self.serials = {serial}
        self.serial = serial
        self.characteristics = characteristics
        self.sdk_int = sdk_int
        self.release = release
        self.model = model
        self.packages = set(packages)
        self.debuggable = set(debuggable)
        self.work_row = work_row
        self.duplicate_work_row = duplicate_work_row
        self.wal_mode = wal_mode
        self.workdb_present = workdb_present
        self.legacy_activity_keys = legacy_activity_keys
        self.kill_ineffective = kill_ineffective
        self.relaunch_reuses_pid = relaunch_reuses_pid
        self.premature_exit_after_launch = premature_exit_after_launch
        self.premature_exit_when_backgrounded = premature_exit_when_backgrounded
        self.mutate_on_kill = mutate_on_kill or {}
        self.workdb_mutates_per_read = workdb_mutates_per_read
        # Sol's red cases:
        self.unreadable_rels = set(unreadable_rels)  # cat fails, rc!=0
        self.die_at = die_at  # "pre_terminate" | "retention" | None
        self.slow_command_advance = slow_command_advance  # fake clock per call
        self.rewrite_journals_on_launch = rewrite_journals_on_launch
        self.cmdline_returns = cmdline_returns  # identity-mismatch red case
        self.resolve_returns = resolve_returns  # wrong-component red case
        self.run_as_kill_fails = run_as_kill_fails  # remote rc!=0 red case
        self.wal_disappears_after_first_ls = wal_disappears_after_first_ls
        self.current_user = current_user  # user-0 guard red case
        # API29 SELinux red case: runas_app is denied sigkill over
        # untrusted_app even for the verified same PID
        self.selinux_blocks_runas_kill = selinux_blocks_runas_kill
        self.am_crash_fails = am_crash_fails  # both-mechanisms-fail red case
        self.kill_times_out = kill_times_out  # unknown-outcome red case
        self.kill_failure_stderr = kill_failure_stderr  # unrecognized red case
        self.swap_process_after_kill_failure = swap_process_after_kill_failure
        self.dumpsys_user0_missing = dumpsys_user0_missing
        self.dumpsys_user0_conflict = dumpsys_user0_conflict
        self.dumpsys_user0_identical_dup = dumpsys_user0_identical_dup
        self.dumpsys_extra_user10 = dumpsys_extra_user10
        self.dumpsys_wrong_package_block = dumpsys_wrong_package_block
        self.dumpsys_uninstalled = dumpsys_uninstalled
        self.dumpsys_post_block_foreign_row = dumpsys_post_block_foreign_row
        self.dumpsys_same_indent_sibling = dumpsys_same_indent_sibling
        self.dumpsys_missing_own_row = dumpsys_missing_own_row
        self.dumpsys_indented_sibling_after = dumpsys_indented_sibling_after
        self.dumpsys_indented_sibling_before = dumpsys_indented_sibling_before
        self.stat_garbage = stat_garbage  # whole-line garbage red case
        self.stat_state_garbage = stat_state_garbage  # non-Linux state code
        self.stat_fields_underscore = stat_fields_underscore  # "1_2" token
        self.stat_fields_nonascii = stat_fields_nonascii  # non-ASCII digits
        self.stat_missing_comm = stat_missing_comm  # no paren-delimited comm
        self.stat_wrong_pid = stat_wrong_pid  # stat pid-field red case
        self.stat_starttime_override = stat_starttime_override
        # stat identity failure sides: None | 'all' | 'after_first' | 'first_only'
        self.stat_failure_mode = stat_failure_mode
        self._stat_read_count = 0
        # pid-reuse red case on the API29 direct route: same numeric pid,
        # new incarnation, swapped exactly at the fresh-pidof re-proof
        self.incarnation_swap_on_fresh_pidof = incarnation_swap_on_fresh_pidof
        self._incarnation_swap_done = False
        self._incarnation_swap_armed = False
        self._pidof_after_checkpoint = 0
        self._proc_starttimes: Dict[int, int] = {}
        self._proc_starttime_counter = 1000

        self.clock = FakeClock()
        self.processes: Dict[int, str] = {}
        self.foreground: Optional[str] = "home"
        self.stopped: Set[str] = set()
        self._next_pid = 4000
        self._last_pid: Optional[int] = None
        self._pending_death: bool = False
        self._workdb_read_nonce = 0
        self._checkpoint_started = False
        self._relaunch_seen = False
        self._pre_terminate_pidof_fired = False
        self._retention_death_fired = False
        self._wal_vanished = False
        self.log_buffer = ["12-16 08:00:00.000  1000  1000 I system: ready"]
        self.recorded: List[Tuple[List[str], str]] = []
        self.destructive_calls: List[str] = []
        self.log_cleared = False
        self.files: Dict[str, Dict[str, bytes]] = (
            files if files is not None else self._default_files()
        )
        if initial_process:
            # a stale fixture process already running before the driver starts
            self.processes[4001] = DEDICATED_PACKAGE
            self._next_pid = 4001
            self._last_pid = 4001
            self._proc_starttime_counter += 7
            self._proc_starttimes[4001] = self._proc_starttime_counter
            self.foreground = DEDICATED_PACKAGE

    # -- fixture state ----------------------------------------------------

    def _workdb_rows(self) -> List[Tuple[str, str, int]]:
        if self.work_row is None:
            return []
        rows = [tuple(self.work_row)]
        if self.duplicate_work_row:
            rows.append(("dup-" + str(self.work_row[0]), self.work_row[1],
                         self.work_row[2]))
        return rows

    def _workdb_files(self) -> Dict[str, bytes]:
        if not self.workdb_present:
            return {}
        files = build_workdb_files(self._workdb_rows(), wal_mode=self.wal_mode)
        if self.workdb_mutates_per_read:
            # every read returns different bytes: captures can never agree
            for rel in list(files):
                files[rel] = files[rel] + (b"\x00nonce-%d"
                                           % self._workdb_read_nonce)
            self._workdb_read_nonce += 1
        return files

    def _default_files(self) -> Dict[str, Dict[str, bytes]]:
        # A fixture that already survived one instrumented route run (REUSED
        # fixture: marker present, stores populated). no_backup holds the real
        # SQLite workdb (+ decoy entries from other libs the driver must
        # ignore). The debug package holds its own data to prove isolation.
        prodwire: Dict[str, bytes] = {
            MARKER_REL: b"prodwired-d01.3",
            DATASTORE_REL: b"\x0a\x15skip_interval_seconds\x10\x2d",
            ROOM_DB_REL: b"SQLite format 3\x00" + b"x" * 512,
            NO_BACKUP_DIR + "/other-lib.bin": b"unrelated library file",
        }
        prodwire.update(self._workdb_files())
        return {
            DEDICATED_PACKAGE: prodwire,
            "org.readaloud.app.debug": {
                MARKER_REL: b"debug-never-touch",
                DATASTORE_REL: b"debug-bytes",
            },
        }

    # -- adapter interface ------------------------------------------------

    def run(self, serial: str, remote: str, transport: str, timeout_s: float):
        # MODEL: the real remote protocol is `adb -s <serial> shell -T
        # <remote>` (v2 shell protocol): stdout/stderr arrive as SEPARATE
        # binary-safe streams (no pty CRLF mangling) and the client exits
        # with the REMOTE status. exec-out is rejected: it merges the remote
        # stderr into stdout and drops the exit status, which is exactly the
        # false-PASS semantics the driver must never depend on.
        self.clock.advance(self.slow_command_advance)
        argv = ["adb", "-s", serial, "shell", "-T", remote]
        self.recorded.append((argv, remote))
        if serial not in self.serials:
            return AdbResult(1, b"", ("error: device '%s' not found\n" % serial).encode())
        if transport != "shell":
            return AdbResult(
                64,
                b"",
                ("adb: transport %r unsupported by the shell -T protocol "
                 "model (exec-out merges stderr into stdout and omits the "
                 "remote status)\n" % transport).encode(),
            )
        # MODEL: a call whose cost exceeds its assigned timeout fails with
        # the same shape the real client produces (rc 124, marker on stderr,
        # stdout EMPTY - never content, never a 0 status).
        cost = self.slow_command_advance * 2
        if timeout_s and cost > timeout_s:
            self.clock.advance(self.slow_command_advance)
            return AdbResult(124, b"", b"[driver: adb timeout]")
        self.clock.advance(self.slow_command_advance)
        try:
            tokens = shlex.split(remote, posix=True)
        except ValueError as exc:
            return AdbResult(2, b"", ("sh: quoting error: %s\n" % exc).encode())
        if not tokens:
            return AdbResult(0, b"", b"")
        exit_code, out, err = self._dispatch(tokens)
        return AdbResult(exit_code, out, err)

    # -- dispatch ---------------------------------------------------------

    def _dispatch(self, tokens: List[str]) -> Tuple[int, bytes, bytes]:
        verb, rest = tokens[0], tokens[1:]
        if verb == "getprop":
            return self._getprop(rest)
        if verb == "pm":
            return self._pm(rest)
        if verb == "pidof":
            return self._pidof(rest)
        if verb == "monkey":
            return self._monkey(rest)
        if verb == "input":
            return self._input(rest)
        if verb == "am":
            return self._am(rest)
        if verb == "dumpsys":
            return self._dumpsys(rest)
        if verb == "run-as":
            return self._run_as(rest)
        if verb == "logcat":
            return self._logcat(rest)
        if verb == "cmd":
            return self._cmd(rest)
        if verb == "rm":
            self.destructive_calls.append(" ".join(tokens))
            return 1, b"", b"rm: Permission denied\n"
        return 127, b"", ("sh: %s: not found\n" % verb).encode()

    def _getprop(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if len(rest) != 1:
            return 1, b"", b"getprop: usage\n"
        props = {
            "ro.build.characteristics": self.characteristics,
            "ro.build.version.sdk": self.sdk_int,
            "ro.build.version.release": self.release,
            "ro.product.model": self.model,
            "ro.build.fingerprint": "Android/sdk_gphone16_x86_64/emu64xa/16/test:userdebug",
        }
        return 0, (props.get(rest[0], "") + "\n").encode(), b""

    def _pm(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if rest[:2] == ["list", "packages"]:
            args = rest[2:]
            if args[:1] == ["--user"]:
                args = args[2:]  # explicit user scoping; model accepts any n
            flt = args[0] if args else ""
            names = [p for p in sorted(self.packages) if flt in p]
            out = "".join("package:%s\n" % p for p in names)
            return 0, out.encode(), b""
        if rest[:1] == ["clear"] and len(rest) == 2:
            self.destructive_calls.append("pm clear " + rest[1])
            self.files[rest[1]] = {}
            return 0, b"Success\n", b""
        if rest[:1] == ["uninstall"]:
            self.destructive_calls.append("pm uninstall " + " ".join(rest[1:]))
            return 0, b"Done\n", b""
        return 2, b"", b"pm: unknown subcommand\n"

    def _pidof(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if len(rest) != 1:
            return 2, b"", b"pidof: usage\n"
        pkg = rest[0]
        # Red case (Sol P1-2): the fixture process died during checkpoint
        # capture, BEFORE the driver's terminate step - the first pidof after
        # the checkpoint reads started finds it already gone.
        if (
            self.die_at == "pre_terminate"
            and self._checkpoint_started
            and not self._relaunch_seen
            and not self._pre_terminate_pidof_fired
        ):
            self._pre_terminate_pidof_fired = True
            self._kill_all(pkg)
            self.foreground = "home"
        # API29 direct-route red case: the pid is reused by a NEW process
        # incarnation between the two identity proofs (same numeric pid):
        # the FIRST /proc stat read (initial proof) is served with the old
        # incarnation, the SECOND (fresh proof, immediately before the
        # crash) with the new one
        if (
            self.die_at == "pre_terminate"
            and self._checkpoint_started
            and not self._relaunch_seen
            and not self._pre_terminate_pidof_fired
        ):
            self._pre_terminate_pidof_fired = True
            self._kill_all(pkg)
            self.foreground = "home"
        pids = sorted(p for p, owner in self.processes.items() if owner == pkg)
        if not pids:
            return 1, b"", b""
        return 0, (" ".join(str(p) for p in pids) + "\n").encode(), b""

    def _start_process(self, pkg: str, component: str) -> int:
        """Process creation shared by `am start`: relaunch detection, the
        pid-reuse bug switch, premature-death arming and the journal rewrite
        a real start performs on the WorkManager files."""
        if not any(pkg == p for p in self.processes.values()):
            if pkg in self.stopped:
                # a launch of a force-stopped package = the explicit relaunch
                self._relaunch_seen = True
            if self.relaunch_reuses_pid and self._last_pid is not None:
                pid = self._last_pid  # the bug under test: pid reuse, no death
            else:
                self._next_pid += 1
                pid = self._next_pid
            self.processes[pid] = pkg
            self._last_pid = pid
            self._proc_starttime_counter += 13
            self._proc_starttimes[pid] = self._proc_starttime_counter
            if self.premature_exit_after_launch:
                self._pending_death = True  # dies at the next dumpsys look
            if self.rewrite_journals_on_launch:
                # a real start re-opens the WorkManager DB and writes its
                # journals: the post-relaunch snapshot legitimately differs
                prodwire = self.files.setdefault(DEDICATED_PACKAGE, {})
                prodwire.update(self._workdb_files())
        self.stopped.discard(pkg)
        self.foreground = pkg
        return self._last_pid

    def _am(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if rest[:1] == ["start"]:
            # EXACT launcher start shape: am start --user <n> -n <pkg/class>
            if (
                len(rest) != 5
                or rest[1] != "--user"
                or rest[3] != "-n"
                or not rest[2].isdigit()
            ):
                return 2, b"", b"am: usage: start --user <USER> -n <COMPONENT>\n"
            component = rest[4]
            if "/" not in component:
                return 2, b"", ("am: bad component %r\n" % component).encode()
            pkg, cls = component.split("/", 1)
            if pkg not in self.packages or not cls:
                return 1, b"", (
                    "Error: Activity class %s does not exist\n" % component
                ).encode()
            pid = self._start_process(pkg, component)
            return 0, (
                "Starting: Intent { act=android.intent.action.MAIN "
                "cat=[android.intent.category.LAUNCHER] cmp=ComponentInfo{%s} } "
                "(pid %d)\n" % (component, pid)
            ).encode(), b""
        if rest[:1] == ["get-current-user"] and len(rest) == 1:
            return 0, (self.current_user + "\n").encode(), b""
        if rest[:1] == ["crash"]:
            # supervised deliberate-crash shape (observed API 29 `am help`):
            # am crash --user <USER_ID> <PACKAGE-or-PID>; the driver targets
            # the PACKAGE NAME scoped to user 0
            if (
                len(rest) != 4
                or rest[1] != "--user"
                or not rest[2].isdigit()
            ):
                return 2, b"", b"am: usage: crash --user <USER_ID> <PACKAGE>\n"
            target = rest[3]
            if self.am_crash_fails:
                return 1, b"", b"Error: no matching process (bug)\n"
            if target.isdigit():
                pid = int(target)
                owner_pkg = self.processes.get(pid)
                if owner_pkg is None:
                    return 1, b"", b"Error: no matching process\n"
                victims = [pid]
            else:
                owner_pkg = target
                if owner_pkg not in self.packages:
                    return 1, b"", b"Error: no matching package\n"
                victims = [p for p, v in self.processes.items() if v == owner_pkg]
            for pid in victims:
                del self.processes[pid]
            self.mutate_after_kill(owner_pkg)
            if self.foreground == owner_pkg:
                self.foreground = "home"
            return 0, b"", b""
        if rest[:1] == ["force-stop"] and len(rest) == 4:
            # EXPLICIT user scoping on both force-stops: am force-stop
            # --user 0 <pkg>
            if rest[1] != "--user" or not rest[2].isdigit():
                return 2, b"", b"am: usage: force-stop --user <USER_ID> <PACKAGE>\n"
            pkg = rest[3]
            if pkg not in self.packages:
                return 1, b"", b"Error: no such package\n"
            running = any(p == pkg for p in self.processes.values())
            self._kill_all(pkg)
            if running:
                self.mutate_after_kill(pkg)
            self.stopped.add(pkg)
            if self.foreground == pkg:
                self.foreground = "home"
            return 0, b"", b""
        return 2, b"", b"am: usage\n"

    def _input(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if len(rest) != 2 or rest[0] != "keyevent":
            return 2, b"", b"input: usage\n"
        if rest[1] != KEYCODE_HOME:
            return 0, b"", b""  # unrelated keys are ignored
        if self.premature_exit_when_backgrounded:
            for pkg in set(self.processes.values()):
                self._kill_all(pkg)
                self.mutate_after_kill(pkg)
        self.foreground = "home"
        return 0, b"", b""

    def _kill_all(self, pkg: str) -> None:
        for pid in [p for p, v in self.processes.items() if v == pkg]:
            del self.processes[pid]

    def mutate_after_kill(self, pkg: str) -> None:
        """Stale-evidence simulation: an external actor (or a real schedule)
        changes the durable state after death."""
        if pkg != DEDICATED_PACKAGE:
            return
        if "work_row" in self.mutate_on_kill:
            self.work_row = self.mutate_on_kill["work_row"]
            self.duplicate_work_row = False
            prodwire = self.files.setdefault(DEDICATED_PACKAGE, {})
            prodwire.update(self._workdb_files())
        if "datastore" in self.mutate_on_kill and DATASTORE_REL in self.files.get(
            pkg, {}
        ):
            self.files[pkg][DATASTORE_REL] = self.mutate_on_kill["datastore"]

    def _dumpsys(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        # premature-exit-after-launch: the process dies at the driver's next
        # look at the resumed state (the pidof launch poll already saw it).
        if self._pending_death:
            self._pending_death = False
            for pkg in set(self.processes.values()):
                self._kill_all(pkg)
            self.foreground = "home"
        if rest[0] == "package" and len(rest) == 2:
            # REAL dumpsys shape: a huge multi-section dump for the exact
            # package containing SEVERAL unrelated `User 0:` lines (runtime
            # permissions, dexopt, ...) plus THE installed package-state row
            # (User 0 with installed= and stopped= fields).
            pkg = rest[1]
            if pkg not in self.packages:
                return 1, b"", ("Package %s not found\n" % pkg).encode()
            stopped = "true" if pkg in self.stopped else "false"
            opposite = "false" if pkg in self.stopped else "true"
            state_row = (
                "    User 0: ceDataInode=98765 installed=true hidden=false "
                "suspended=false distractionFlags=0 stopped=%s "
                "notLaunched=false enabled=1"
            )
            lines = [
                "Package [%s] (e0f1a2b3):" % pkg,
                "  userId=10123",
                "  pkg=Package{4a5b6c7d %s}" % pkg,
                "  codePath=/data/app/~~xyz/%s-abc/base.apk" % pkg,
                "  Activity Resolver Table:",
                "    Full MIME Types:",
                "      audio/*:",
                "  TimeTracker:",
                "  Dexopt state:",
                "    User 0: [base.apk] compilation_reason=install",  # unrelated
                "  Runtime Permissions:",
                "    User 0:",  # bare unrelated header
                "      android.permission.POST_NOTIFICATIONS: granted=true",
                "  Dump account credentials:",
            ]
            if self.dumpsys_wrong_package_block or self.dumpsys_indented_sibling_before:
                # a sibling package block at TWO-SPACE indent BEFORE the
                # fixture block, with its own deeper state row (stopped=
                # true): it must never be consulted for the fixture's state
                prefix = [
                    "  Package [com.other.app] (deadbeef):",
                    "    User 0: ceDataInode=111 installed=true hidden=false "
                    "suspended=false distractionFlags=0 stopped=true "
                    "notLaunched=false enabled=1",
                    "",
                ]
                lines = prefix + lines
            installed = "false" if self.dumpsys_uninstalled else "true"
            state_row = (
                "    User 0: ceDataInode=98765 installed=%s hidden=false "
                "suspended=false distractionFlags=0 stopped=%s "
                "notLaunched=false enabled=1"
            )
            if not (self.dumpsys_user0_missing or self.dumpsys_missing_own_row):
                lines.append(state_row % (installed, stopped))
            if self.dumpsys_user0_identical_dup:
                lines.append(state_row % (installed, stopped))  # identical: collapse
            if self.dumpsys_user0_conflict:
                lines.append(state_row % (installed, opposite))  # conflicting: fail
            if self.dumpsys_extra_user10:
                lines.append(
                    "    User 10: ceDataInode=98766 installed=true hidden=false "
                    "suspended=false distractionFlags=0 stopped=%s "
                    "notLaunched=false enabled=1" % opposite
                )
            if self.dumpsys_same_indent_sibling:
                # SAME indent as the Package header (column 0): a sibling at
                # equal indent is NOT nested state - the indentation boundary
                # must exclude it
                lines.append(
                    "User 0: ceDataInode=2 installed=true stopped=true "
                    "notLaunched=false enabled=1"
                )
            if self.dumpsys_indented_sibling_after:
                # a sibling package block at TWO-SPACE indent AFTER the
                # fixture block: package blocks are never nested - the block
                # must end at the sibling header
                lines += [
                    "  Package [com.other.app] (deadbeef):",
                    "    User 0: ceDataInode=111 installed=true hidden=false "
                    "suspended=false distractionFlags=0 stopped=true "
                    "notLaunched=false enabled=1",
                ]
            if self.dumpsys_post_block_foreign_row:
                # a post-block top-level section with its own foreign User 0
                # row: the INDENTATION BOUNDARY must end the fixture block
                # before it (red regression for the r5 duplicate halt)
                lines += [
                    "",
                    "Dexopt state:",
                    "    User 0: ceDataInode=2 installed=true stopped=true "
                    "notLaunched=false enabled=1",
                ]
            return 0, ("\n".join(lines) + "\n").encode(), b""
        if rest[:2] == ["activity", "activities"] and len(rest) == 2:
            if self.foreground in (None, "home"):
                comp = "%s/%s" % (HOME_PKG, HOME_ACTIVITY)
            else:
                comp = "%s/%s" % (self.foreground, LAUNCHER_ACTIVITY)
            key = "mResumedActivity" if self.legacy_activity_keys else "topResumedActivity"
            sep = ":" if self.legacy_activity_keys else "="
            lines = [
                "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)",
                "  Display #0 (activities from top to bottom):",
                "    Task{id=42}",
                "  %s%s ActivityRecord{9af1234 u0 %s t42}" % (key, sep, comp),
            ]
            return 0, ("\n".join(lines) + "\n").encode(), b""
        return 2, b"", b"dumpsys: usage\n"

    def _run_as(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if len(rest) < 2:
            return 2, b"", b"run-as: usage\n"
        pkg, cmd = rest[0], rest[1:]
        if pkg not in self.packages:
            return 1, b"", ("run-as: Unknown package: %s\n" % pkg).encode()
        if pkg not in self.debuggable:
            return 1, b"", ("run-as: Package '%s' is not debuggable\n" % pkg).encode()
        files = self.files.setdefault(pkg, {})
        if cmd == ["id"]:
            return 0, ("uid=10123(%s) gid=10123(%s)\n" % (pkg, pkg)).encode(), b""
        if cmd[:2] == ["kill", "-9"] and len(cmd) == 3:
            # EXACT explicit-death shape within the fixture uid: run-as kill
            # -9 <pid>. The kernel model refuses any pid not owned by the
            # fixture package - no unrelated process is ever reachable.
            pid_token = cmd[2]
            if not pid_token.isdigit():
                return 2, b"", b"kill: invalid pid\n"
            pid = int(pid_token)
            owner = self.processes.get(pid)
            if owner is None:
                return 1, b"", b"kill: No such process\n"
            if owner != pkg:
                return 1, b"", b"kill: Operation not permitted\n"
            if self.selinux_blocks_runas_kill:
                # red case: the pid is reused by a NEW process incarnation
                # between the denied signal and the crash route
                if self.swap_process_after_kill_failure:
                    self._proc_starttimes[pid] = (
                        self._proc_starttimes.get(pid, 1000) + 777
                    )
                # real API 29: avc: denied { sigkill } runas_app -> untrusted_app
                return 1, b"", (
                    "kill: unknown pid (avc: denied { sigkill } "
                    "runas_app -> untrusted_app)\n"
                ).encode()
            if self.kill_times_out:
                # client-side timeout: the signal outcome is UNKNOWN
                return 124, b"", b"[driver: adb timeout]\n"
            if self.kill_failure_stderr is not None:
                return 1, b"", (self.kill_failure_stderr + "\n").encode()
            if self.run_as_kill_fails:
                return 1, b"", b"kill: Operation not permitted (bug)\n"
            if self.kill_ineffective:
                return 0, b"", b""  # rc 0 but nothing dies (bug under test)
            del self.processes[pid]
            self.mutate_after_kill(pkg)
            if self.foreground == pkg:
                self.foreground = "home"
            return 0, b"", b""
        if cmd[:1] == ["cat"] and len(cmd) == 2:
            rel = cmd[1]
            if rel.startswith("/proc/") and rel.endswith("/cmdline"):
                # process identity proof: readable ONLY for the fixture's
                # own uid, and only while that exact process is alive
                pid_token = rel[len("/proc/"):-len("/cmdline")]
                if not pid_token.isdigit():
                    return 1, b"", ("cat: %s: No such file\n" % rel).encode()
                owner = self.processes.get(int(pid_token))
                if owner != pkg:
                    return 1, b"", (
                        "cat: %s: Permission denied\n" % rel
                    ).encode()
                if self.cmdline_returns is not None:
                    # served VERBATIM (no auto-NUL): a value without the NUL
                    # delimiter or with trailing bytes is refused by the
                    # driver's exact raw-first-field rule
                    return 0, self.cmdline_returns.encode(), b""
                return 0, pkg.encode() + b"\x00", b""
            if rel.startswith("/proc/") and rel.endswith("/stat"):
                # process incarnation proof: /proc stat field 22 = starttime
                pid_token = rel[len("/proc/"):-len("/stat")]
                if not pid_token.isdigit():
                    return 1, b"", ("cat: %s: No such file\n" % rel).encode()
                owner = self.processes.get(int(pid_token))
                if owner != pkg:
                    return 1, b"", ("cat: %s: Permission denied\n" % rel).encode()
                self._stat_read_count += 1
                if self.stat_failure_mode == "all":
                    return 1, b"", ("cat: %s: I/O error\n" % rel).encode()
                if self.stat_failure_mode == "after_first" and (
                    self._stat_read_count > 1
                ):
                    return 1, b"", ("cat: %s: I/O error\n" % rel).encode()
                if self.stat_failure_mode == "first_only" and (
                    self._stat_read_count == 1
                ):
                    return 124, b"", b"[driver: adb timeout]\n"
                if self.stat_garbage:
                    return 0, b"garbage\n", b""
                starttime = self._proc_starttimes.get(int(pid_token), 0)
                if (
                    self.incarnation_swap_on_fresh_pidof
                    and self._stat_read_count == 2
                    and not self._incarnation_swap_done
                ):
                    # the FRESH proof (immediately before the crash) sees the
                    # new incarnation: same pid, different starttime
                    self._incarnation_swap_done = True
                    starttime += 555
                    self._proc_starttimes[int(pid_token)] = starttime
                tail = ["R"] + ["0"] * 30
                if self.stat_state_garbage:
                    # not a known Linux process state code
                    tail[0] = self.stat_state_garbage
                if self.stat_fields_underscore:
                    tail[3] = "1_2"  # int() would parse this; ASCII rule must not
                if self.stat_fields_nonascii:
                    tail[4] = "\u0661\u0662"  # non-ASCII (Arabic-Indic) digits
                if self.stat_starttime_override is not None:
                    # red case: garbage/negative/zero/overflow starttime raw
                    tail[19] = self.stat_starttime_override
                else:
                    tail[19] = str(starttime)
                pid_field = str(int(pid_token))
                if self.stat_wrong_pid:
                    # red case: the stat line names a DIFFERENT pid
                    pid_field = "9999"
                if self.stat_missing_comm:
                    # no paren-delimited comm at all: structurally garbage
                    content = "%s %s\n" % (pid_field, " ".join(tail))
                else:
                    content = "%s (%s) %s\n" % (
                        pid_field, owner, " ".join(tail)
                    )
                return 0, content.encode(), b""
            if rel in WORK_DB_SNAPSHOT_RELS:
                self._checkpoint_started = True
                # Red case (Sol P1-2): the NEW process dies during the
                # retention capture - the files survive, the process does not.
                if (
                    self.die_at == "retention"
                    and self._relaunch_seen
                    and not self._retention_death_fired
                ):
                    self._retention_death_fired = True
                    self._kill_all(DEDICATED_PACKAGE)
                    self.foreground = "home"
            if rel in (WORK_DB_REL, WORK_DB_WAL_REL) and self.workdb_mutates_per_read:
                # serve freshly-mutated bytes for every read
                files.update(self._workdb_files())
            # Red case (Sol P1-1): a LISTED component that cannot be read -
            # remote status on stderr, stdout empty; the driver must retry or
            # fail closed, never treat the component as absent.
            if rel in self.unreadable_rels:
                return 1, b"", ("cat: %s: I/O error\n" % rel).encode()
            data = files.get(rel)
            if data is None:
                return 1, b"", ("cat: %s: No such file or directory\n" % rel).encode()
            return 0, data, b""
        if cmd[:1] == ["ls"] and len(cmd) == 2:
            target = cmd[1]
            if target in files:
                return 0, (target + "\n").encode(), b""
            prefix = target.rstrip("/") + "/"
            children = sorted(
                {key[len(prefix):].split("/")[0]
                 for key in files if key.startswith(prefix)}
            )
            if children:
                if target.rstrip("/") == NO_BACKUP_DIR and any(
                    NO_BACKUP_DIR + "/" + c in WORK_DB_SNAPSHOT_RELS
                    for c in children
                ):
                    self._checkpoint_started = True
                    # red case (Sol round 3): the WAL is LISTED, then vanishes
                    # before its cat (real raced-deletion semantics). The
                    # system then checkpoints: the row lands in the main db
                    # and only DB-only captures remain.
                    if (
                        self.wal_disappears_after_first_ls
                        and not self._wal_vanished
                        and WORK_DB_WAL_REL in self.files.get(pkg, {})
                    ):
                        self._wal_vanished = True
                        self.wal_mode = False
                        self.files[pkg].pop(WORK_DB_WAL_REL, None)
                        self.files[pkg].update(self._workdb_files())
                return 0, ("".join(c + "\n" for c in children)).encode(), b""
            return 1, b"", ("ls: %s: No such file or directory\n" % target).encode()
        return 8, b"", b"run-as: unknown command\n"

    def _cmd(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        if rest[:2] == ["package", "resolve-activity"] and len(rest) == 4:
            if rest[2] != "--brief":
                return 2, b"", b"cmd: usage\n"
            pkg = rest[3]
            if pkg not in self.packages:
                return 1, b"", ("cmd: no activity found for %s\n" % pkg).encode()
            component = self.resolve_returns or (
                pkg + "/" + LAUNCHER_ACTIVITY
            )
            out = (
                "priority=0 preferredOrder=0 match=0x108000 "
                "specificIndex=-1 isDefault=false\n" + component + "\n"
            )
            return 0, out.encode(), b""
        if rest[:2] == ["package", "clear"]:
            self.destructive_calls.append("cmd package clear " + " ".join(rest[2:]))
            if len(rest) == 3:
                self.files[rest[2]] = {}
            return 0, b"Success\n", b""
        return 2, b"", b"cmd: usage\n"

    def _logcat(self, rest: List[str]) -> Tuple[int, bytes, bytes]:
        remote = "logcat " + " ".join(rest)
        if re.search(r"(^|\s)-c(\s|$)|-b all -c", remote):
            self.destructive_calls.append(remote)
            self.log_cleared = True
            return 0, b"", b""
        if rest[:1] == ["-d"]:
            lines = self.log_buffer[-1:]
            return 0, ("\n".join(lines) + "\n").encode(), b""
        return 2, b"", b"logcat: usage\n"
