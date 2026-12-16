# D01.2/D01.3 process restart evidence — external host driver

Bounded host-side driver for actual process death against the dedicated
production-wired fixture package `org.readaloud.app.prodwire` (the
`-Pprodwired` build of foundation commit
`0dab8081ddcf53e422426dd06fe4ed06dff03eb0`, branch
`t3/instrumented-test-foundation` — see `docs/e2e-testing.md` on that commit
for how the APKs are built and installed).

Files (all new, disjoint from the rest of `scripts/`):

- `prodwire_restart_driver.py` — the driver (stdlib only, Python 3.9+).
- `fake_adb.py` — fake adb modeling adb's remote-shell grammar and a
  deterministic device state machine (test infrastructure).
- `test_prodwire_restart_driver.py` — unittest suite (also runs under
  pytest). No device, no adb binary, no network.

## Run

```bash
# host tests only (no device required)
python3 -m unittest discover -s scripts/process_restart -v

# real run on an explicitly selected dedicated emulator (device required;
# install the -Pprodwired app APK first, docs/e2e-testing.md on the
# foundation commit)
python3 scripts/process_restart/prodwire_restart_driver.py \
    --serial emulator-5554 --case both
```

Per-run machine-readable evidence lands in `evidence/<run_id>.json` (every
command with its exact remote string, PID transitions, checkpoint digests,
stopped-state records, claims/non-claims, outcome; failed runs are
preserved) and a compact summary line is appended to
`evidence/digests.jsonl` and printed as `DIGEST {…}` on stdout.

## What is proven (and what is not)

Proven per run:

- Launch through the EXACT resolved launcher activity:
  `cmd package resolve-activity --brief <pkg>` -> `am start --user
  <foreground> -n <resolved package/class>` (monkey is banned - it failed
  with SYS_KEYS on real headless API 29 emulators). A resolved component
  whose package is not the dedicated fixture package is rejected before
  anything is started.
- Initial PID recorded; ordinary process death is a SUPERVISED MECHANISM
  ROUTE against the EXACT verified process, chosen per device:
  - **API 29** (r5 finding): the run-as sigkill is SELinux-denied and its
    remote stderr is AMBIGUOUS — exactly `kill: unknown pid '<PID>'`, with
    the avc denial only in logcat — so there is NO classifiable first kill.
    The driver routes DIRECTLY to the deliberate crash (`am crash --user 0
    org.readaloud.app.prodwire` — the NAMED PACKAGE command, never a bare
    numeric PID; mechanism `vm-crash-deliberate-api29`) after FRESH
    identity proof: exact PID reconfirmed sole+alive, exact raw cmdline
    first field, and TWO valid EQUAL `/proc/<pid>/stat` starttimes (initial
    + fresh immediately before the crash — each stat line must carry the
    exact pid, a paren-delimited comm, an actual single-char process state,
    numeric fields 4..21, and a positive starttime within 1..2^64-1;
    garbage, wrong pid, missing comm, negative/zero/malformed/overflow
    values refuse the crash). No ambiguous first kill is ever sent.
  - **other APIs (API 35 proven)**: `run-as <fixture> kill -9 <exact PID>`
    ONLY — a signal error of ANY classification fails the run closed
    (`no crash fallback outside the dedicated API29 route`); there is no
    crash fallback outside the API29 route.
  Both mechanisms require, immediately beforehand: the exact numeric PID
  reconfirmed sole+alive, the FIRST NUL-delimited `/proc/<pid>/cmdline`
  field EQUAL to the dedicated package in RAW bytes (NUL delimiter
  REQUIRED — a NUL-less read, trailing space, prefix or `.other` suffix is
  refused; no stripping), and the `/proc/<pid>/stat` starttime incarnation
  compared across the route (a changed starttime means the pid was reused
  by a different process — the crash is refused; BOTH starttimes — initial
  and fresh — must be present, nonempty and MATCHING: a missing or
  timed-out read on either side refuses the crash). The crash target is
  the Android PACKAGE NAME scoped to user 0 (never a bare numeric PID): a
  package-scoped crash can only ever affect the dedicated fixture, so
  numeric-PID reuse cannot hit a foreign package; the evidence records the
  race limitation truthfully (proofs and crash are separate remote calls,
  mitigated by the immediate re-proofs and the package target). The kernel
  only lets a uid signal its own processes and the crash route is gated by
  the same proofs, so no unrelated process is ever reachable; real-device
  `am kill` (ineffective on API 35 despite HOME) is never relied on. The
  old PID must be gone and the package must stay kill-eligible
  (`stopped=false` — parsed from the fixture package's OWN
  `Package [<fixture>]` block only (a wrong-package block's state row is
  never consulted): a `User 0:` line carrying BOTH `installed=` and
  `stopped=` fields with `installed=true` REQUIRED (an uninstalled state
  is refused); the real dump contains several UNRELATED `User 0:` lines
  (runtime permissions, dexopt, ...) which are ignored, other users' rows
  are never consulted, and duplicate CONFLICTING state rows are rejected
  while identical duplicates collapse) — explicitly distinguished from
  force-stop. BOTH force-stop call sites (preflight stale-cleanup and the
  case terminate) carry the explicit `am force-stop --user 0 <pkg>`.
  `am force-stop` (the case command) kills, marks the package
  `stopped=true`, and requires the explicit relaunch. Both cases confirm
  the old PID gone, a DIFFERENT new PID, and the retained checkpoint.
  The crash path is recorded separately (`terminate.mechanism`,
  `terminate.crash_record` with `crash_free_claim: false`) and NEVER
  implies a crash-free run or worker recovery; a system crash dialog on
  real builds is a coordinator device-run concern, noted in the record.
- Durable checkpoint captured before termination and retained after relaunch:
  the persisted WorkSpec row of the unique periodic scan, read PORTABLY on
  the host: the WorkManager database `no_backup/androidx.work.workdb` and
  its `-wal` journal are copied read-only (`adb shell -T run-as … cat …` —
  the device database is never written, checkpointed or cleared) — with a
  COHERENT DOUBLE VERIFICATION: filenames + digests must match
  across two consecutive captures, every LISTED component must actually
  have been read (a failed or timed-out read of a listed component makes
  the capture incomplete: it RESETS the streak, so the next complete
  DB-only capture cannot match an incomplete previous one - two complete
  matching captures are required - and eventually fails closed with
  `CHECKPOINT_COMPONENT_UNREADABLE` / `CHECKPOINT_CAPTURE_UNSTABLE`, never
  a WAL-less false PASS). ONE ABSOLUTE deadline (the checkpoint budget)
  threads through the entire capture — the row poll, every coherent double
  capture, the row query and the optional-artifact settle; every nested
  command's timeout is the POSITIVE FRACTIONAL time remaining (recomputed
  before the ls and before EACH cat, NO timeout floor — an exhausted
  budget fails the command closed instead of growing past the deadline),
  and a predicate that succeeds only AFTER the deadline is rejected
  (`CHECKPOINT_DEADLINE_EXCEEDED`: a >1s capture against a 100ms budget
  fails, never passes late).
  The query then runs with the host Python stdlib sqlite3 on an EPHEMERAL
  LOCAL SNAPSHOT that is deleted afterwards. This is consistent across
  devices: no `/system/bin/sqlite3` is required (present on API 29
  emulators, absent on API 35 emulator-5554). A row that lives only in the
  WAL is recovered (the `-shm` is deliberately not copied — the host
  rebuilds it), and a cleanly checkpointed no-WAL database is handled the
  same way. The row contract — worker class, 12-hour interval, exactly one
  row — mirrors `ProductionWorkSchedulingTest`; no raw database contents
  reach logs or evidence (digests and the parsed checkpoint identity only,
  and BOTH snapshots — pre-termination and post-relaunch — are recorded
  with their fingerprints).
- The EXACT initial PID is verified alive immediately before every
  termination, and the EXACT new PID is verified alive after the retention
  reads (`initial_pid_alive_immediately_before_terminate`,
  `new_pid_alive_through_retention` claims): a process that died during
  checkpoint or retention capture is a premature exit, never restart
  evidence.
- Digest-stable optional artifacts (`.prodwired-fixture`,
  `files/datastore/settings.preferences_pb`, `databases/readaloud.db`
  presence).
- Force-stop stopped-state (`stopped=true` until the explicit relaunch) as
  package-level evidence.

Explicitly NOT claimed (see `worker_claims` in every evidence file):
worker resumption, exact-once effects, and no-manual-launch scheduling. The
committed foundation has no deterministic worker-specific fixture; the
persisted-row identity checked here proves scheduling persistence, never
worker execution. Later related cases, each requiring a deterministic
one-shot worker fixture with a durable observable effect:

- `D01.3-worker-ordinary-recovery-after-kill`
- `D01.3-worker-force-stop-gate-until-explicit-relaunch`
- `D01.3-worker-exact-once-effects`

## Safety

- Package is a guarded CONSTANT; anything else is refused before one adb
  byte is sent (no CLI override exists).
- `--serial` is mandatory; `ANDROID_SERIAL` is never consulted; the device
  must report `emulator` characteristics; the foreground user must be the
  system user 0 (one strict parse, reused for every verification — `pm
  list packages --user 0`, `am start --user 0`, `am crash --user 0`) as
  the fixture's sole user.
- Nothing is ever cleared: no `pm clear`, no uninstall, no `rm`, no logcat
  clearing (the optional `--logcat-tail N` is a non-clearing `-d` dump whose
  content is never embedded — only its digest). ALL state-changing commands
  are: the launcher resolve+start (`cmd package resolve-activity --brief`,
  `am start --user 0 -n <component>`), HOME (`input keyevent 3`), the
  fixture-uid signal (`run-as <fixture> kill -9 <pid>`, API 35 and other
  non-29 devices only), the API29 deliberate crash (`am crash --user 0
  org.readaloud.app.prodwire`), `am force-stop --user 0 <pkg>` (case
  terminate and the optional pre-flight stale-cleanup of the dedicated
  fixture) — all recorded in evidence.
- Remote commands are single adb arguments built with `shlex.quote`, sent
  over the binary-safe `adb shell -T` shell protocol ONLY (`exec-out` is
  rejected — it merges remote stderr into stdout and drops the remote exit
  status, the false-PASS semantics a failed `run-as cat` must never get
  away with).
- The WorkManager database leaves the device ONLY as read-only `shell -T
  run-as cat` bytes into an ephemeral local snapshot; the snapshot is
  query-deleted after use. Raw output is persisted for NO file read and NO
  logcat dump: those commands are recorded digest-only (`redacted: true`)
  in the evidence.
- Evidence is written atomically (`os.link`, never `os.replace` onto an
  existing path): a colliding run id leaves the prior run's file untouched
  and its own collision report lands in a unique `.collision-*.json`, with
  `digests.jsonl` pointing at it.
- The fake adb models the real remote protocol (separated streams, real
  status, rc-124 client timeouts, exact resolve-activity + `am start`
  launching, uid-scoped `run-as kill -9` with `/proc` identity proof,
  stopped-marking `force-stop`, launcher-intent launches, guarded `run-as`, real SQLite WAL
  fixtures) with deterministic bug switches; the suite carries exact red
  cases for every reviewed failure mode.
