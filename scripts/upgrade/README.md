# Signed in-place upgrade driver (D01.4, revision 21)

External driver + host tests for the D01.4 register family: "External runner
installs each distinct pinned signed predecessor, seeds each through UI, then
installs exact candidate in place. Verify matching package, signing lineage,
version, no data reset." (See `DISCOVERY_SINGLE_RELEASE_E2E.md` · D01.4 and
plan §"D01 production test target and devices".)

Files:

- [upgrade_driver.py](upgrade_driver.py) — the driver (Python 3 stdlib only).
- [credential_fixture.py](credential_fixture.py) — the loopback Audiobookshelf
  scope fixture for the D01.1 credentials_scope lane (opt-in). A COMPANION
  HOST MODULE, because the lane needs a real HTTP listener (threads +
  sockets) on the host that must not entangle the driver's stdlib
  install/verify flow; it is lazily imported ONLY when the manifest enables
  `credential_fixture.enabled`, so the ordinary runner never loads it.
  Emulators and physical devices use the identical host-side listener +
  `adb reverse` tuple, so nothing is emulator-specific. Grounded in the
  successful signed API-29 diagnostic (device-diagnostic-phased): ONE
  listener serves BOTH loopback origins with the SAME assigned guest port —
  configured `Host: 127.0.0.1:<guest>`, redirected
  `Host: localhost:<guest>`, POST /login, matched authenticated
  GET /api/libraries (302), the completed anonymous /library-envelope
  (403 on ANY credential there), 404 "unexpected" for everything else.
  Evidence records only the redacted diagnostic shape (plus the
  revision-20 attribution fields): presence/match booleans and opaque
  one-use receiver IDs — never raw sign-in values, headers or the token.
  Sequences are ASSIGNED AT REQUEST INGRESS (an in-flight response
  finishing after the phase cursor keeps its ingress sequence and can
  never become candidate evidence); completion is archived separately on
  the same immutable event (snapshots are deep copies). The 302 Location
  carries a ONE-USE receiver ID issued by the fixture only — the anonymous
  envelope must present that exact unused ID, which is consumed on first
  use; orphan (unknown/missing) and duplicate envelopes are recorded as
  such, serve 404, and can never prove a restore. Any /login path is
  recognized as a login attempt on ANY authority even when rejected, and
  supported/unsupported methods (including HEAD and request-parser
  rejections where feasible) are captured as redacted events.
- [upgrade_driver_test.py](upgrade_driver_test.py) — host tests; run with
  `python3 scripts/upgrade/upgrade_driver_test.py` (no device, no
  Gradle). Fixtures: a stateful fake `adb` simulating multiple serials with
  per-device install/UI state, paginated settings screens (sources on top,
  About at the bottom — the real 0.8.3 layout, plus the measured
  Settings › Home shelves screen), the REAL Library › Saved searches route
  (Library tab, Saved tab, the Saved searches page, the Discover search
  overlay and the "Save this search" dialog — the saved page and the dialog
  are the REAL API-29 capture bytes with one dynamic slot each; the test
  file embeds the byte-exact real row regions of BOTH builds
  (`RAW_SAVED_ROW_PREDECESSOR` / `RAW_SAVED_ROW_CANDIDATE`), the real empty
  page, the real save dialog, and the real typed and blank search
  toolbars), stdin-streamed installs keyed by received-bytes digest (path
  installs refused), and fake `aapt`/`apksigner`. The Home shelves fixture
  page is the frozen stock
  signed 0.8.3 screen; the test file embeds its byte-exact row region
  (`MEASURED_STOCK_SHELF_ROWS`), the splice-verified context template
  (`SHELF_PAGE_XML`), and the BYTE-EXACT signed single-move oracle row
  regions (`SIGNED_SHELF_ROWS_STOCK/SEEDED/VERIFY_CANDIDATE` — actual
  API-29 captures of stock, the instant after the ONE seed move, and the
  candidate verify screen). The fake renders the six FIXED display slots
  (SettingsScreen.kt `SHELF_PREF_TYPES` order — labels never move) from a
  PERSISTED domain shelf order (`Shelf.kt DEFAULT_SHELF_ORDER`, the
  Settings-hidden POPULAR entry included), computes enabled states exactly
  like the real screen ('Move up' enabled iff index > 0, 'Move down'
  enabled iff index < last, index -1 → BOTH disabled), applies
  `SettingsRepositoryImpl.moveShelf` (exactly one neighbor swap), honors a
  disabled control as a no-op, and can lag its render one dump behind a
  move (`shelf_dump_lag`) for the delayed-dump negative control.
- [run_manifest.example.json](run_manifest.example.json) — manifest template.

The saved-search driver requires a focusable field and observes focus in a fresh dump before typing or replacing text. The query field must still own its Close search control and blank placeholder. The name field must stay in the same position within the Save dialog, whose screen position can shift when the keyboard opens. The Save button's clickable owner must be contained in that validated dialog. It refuses a tap if a competing clickable control has malformed bounds.

## Required predecessor identities

A qualifying manifest must pin BOTH predecessor identities, each bound to the
approved pins baked into the driver (execution record: org.readaloud.app
0.8.3, versionCode 31, SHA-256 `6931e911…`, release cert `20f75ba9…`):

- `published-0.8.3` — the published release bytes;
- `baseline-b0c98da-v0.8.3` — the current baseline build (tag v0.8.3;
  identical approved bytes per the execution record).

A manifest with only one identity, or with an identity pinned to
self-consistent-but-unapproved bytes, is refused: it is not qualifying
upgrade evidence. The candidate (`upgrade-candidate`, versionCode 32) is a
SEPARATE artifact; its label may not collide with any predecessor identity.
Extra non-required predecessor identities (e.g. a D15 final-bytes label) may
be added, each with its own consistent pins. Pin fields are type-validated
(a numeric digest refuses with a durable record) and all device safety flags
(`require_emulator`, `require_english_locale`, `allow_existing_install`)
must be real JSON booleans — the string `"false"` is refused, not silently
truthy.

## Single-user preflight and clean-fixture preconditions (fail-closed)

The driver has no robust multi-user isolation test, so it runs only on
devices whose ONLY user is the target user (`device.user_id`, default 0) AND
whose foreground user is that user: `pm list users` must show exactly one
user and `am get-current-user` must match, checked in preflight (before the
first install) and re-checked immediately before the candidate install.
Every scoped command carries the user explicitly — `pm list packages
--user <uid> -u`, `pm install --user <uid>`, `am start --user <uid>` —
because on API 29 `pm install` without `--user` targets ALL users and an
implicit `am start` opens the foreground user.

Clean-fixture preconditions are verified, not assumed:

- the backup/restore state is probed independently, read-only, and BOTH
  conditions must hold for a case to qualify: `bmgr enabled` must read the
  EXACT full stock disabled status (`Backup Manager currently disabled` —
  any other response, including an enabled variant, is unestablished), and
  the LIVE `dumpsys backup` output must carry `Auto-restore is disabled`
  (the real emulator-5556 reports `Auto-restore is enabled` DESPITE bmgr
  disabled — the live dumpsys line is the authority). Only the parsed line
  is recorded: the dump itself carries other apps' identifiers and is
  never archived. The driver never changes device state; a backup-enabled
  device or an unusable probe classifies the case
  `backup-state-diagnostic` / `existing-install-diagnostic` with
  `qualifying: false` and the NON-QUALIFYING banner;
- the presence probe passes `-u` (real API 29 flag): a package UNINSTALLED
  with data retained is visible and refuses the run — ReadAloud ships Auto
  Backup rules (`full_backup_content.xml`), so a retained/restored fixture
  would silently pre-set settings;
- every seeded setting must show a DELIBERATE pre-to-post state change: a
  control already in the desired state before seeding fails the run
  ("fixture is not clean — possible Auto-Backup restore or prior seeding").
  The initial → seeded transition is recorded per control.

## Usage (coordinator, on the device host)

```bash
python3 scripts/upgrade/upgrade_driver.py \
  --manifest scripts/upgrade/run_manifest.example.json \
  --serial emulator-5558            # explicit, isolated test device
```

The D01.1 credential lane is opt-in: add
`"credential_fixture": {"enabled": true}` to the manifest (a JSON object
with a JSON-boolean `enabled`; the string `"true"` is refused). Without the
flag the run is byte-for-byte the revision-18 behavior and the
credentials_scope register row stays open.

Serial resolution (strict): `--serial`, `manifest.device.serial` and
`ANDROID_SERIAL` must all agree — any two explicitly set sources that
disagree REFUSE the run. A per-predecessor `device.serial` may differ on
purpose (that is how distinct predecessors get their own isolated devices),
but must not conflict with `--serial`, and ALL labels of one identical-byte
group must pin consistent device settings (a group runs on one device).
Distinct predecessors sharing a serial are refused up front: a second install
on the same device is not isolated and the driver never clears data — give
each distinct predecessor its own serial or run separate invocations
(`allow_existing_install=true` accepts non-isolated state explicitly and is
recorded as `isolated_install=false`).

Exit codes: `0` green, `1` mid-run check failure (records are written),
`125` refused (the invocation directory and `execution.json` record the
refusal outcome and reason — manifest-load failures write `refusal.json` only
when `--output-dir` is passed explicitly, since no output base is otherwise
known).

## What one invocation does

1. **Plan and validate** — both required identities bound; EVERY predecessor
   entry (each logical label) validated before grouping: exact pinned bytes
   (SHA-256), application ID, versionCode/versionName, release signing
   certificate (`apksigner verify --verbose --print-certs`). The signer count
   and exactly one APK certificate must agree with the pin. The parser
   handles numbered and scheme-labelled APK signer records. Source stamps
   are separate metadata.
   Entries group by digest:
   identical bytes share ONE executed case recording every label; distinct
   bytes become SEPARATE cases with their own isolated installs and per-case
   preflights (case 1's preflight refusal aborts the untouched invocation;
   later-case preflight failures fail exactly that case, with case-local
   device evidence only — no metadata leakage between cases).
2. **Preflight with affirmative absence and derived locale** — attached +
   `device` state, booted, single-user scope (see above), emulator until the
   D15 physical repeat, the package's absence affirmed positively via
   `pm list packages --user <uid> <pkg>` (real API 29 contract: the query
   exits 0 with empty output when absent; `pm path` exits 1 on absent
   packages and can never certify absence), exact package-line parse only —
   the device-side filter is substring-based, so
   `package:org.readaloud.app.debug` can appear and never satisfies the
   probe; malformed output fails closed; `-u` additionally exposes packages
   UNINSTALLED with data retained, which Auto Backup could restore on
    install — and the ACTIVE locale derived from `am get-config` (what the
    app actually runs under), WITHOUT `--user` (real API 29 rejects that
    option; the single-user preflight binds the device to the target user).
    Real config lines are FUSED, hyphen-qualified strings (measured API 35:
    `config: mcc310-mnc260-en-rUS-ldltr-sw411dp-w411dp-h914dp-normal-long-
    notround-nowidecg-lowdr-port-notnight-420dpi-finger-keysexposed-qwerty-
    navhidden-nonav-2400x1080-v35`); a bounded PREFIX parser skips the
    optional mcc/mnc parts and reads the locale at the Android qualifier
    position (`en` + `rUS` in that example). Later qualifiers cannot
    supply the locale. There are NO property
    fallbacks: `persist.sys.locale` is blank on real API 29 devices that
    still run en-US and `ro.product.locale` describes the product DEFAULT —
    an English product default must never mask the active configuration.
    Comma-separated groups are ordered and the FIRST group's locale is
    primary (`mcc310-mnc260-ru,en-rUS` runs ru); a non-locale qualifier at
    the locale position (car, layoutdir, abi, a bare mcc/mnc-only group)
    refuses fail-closed; the derived locale and its source are recorded per
    case. The measured API 29 and API 35 captures are host-test regressions
    and both derive en-US.
3. **Stage immutable exact bytes** — each validated artifact copied into the
   invocation's `staged/` as a read-only file with a BOUNDED name
   (`{role}-{case-index}-{digest16}.apk`, independent of the source
   basename: a long APK filename cannot overflow the filesystem name limit).
4. **Install bound to verified bytes** — one read of the staged copy, digest
   re-verified, then EXACTLY those bytes streamed as binary stdin to the
   ON-DEVICE package manager: `adb -s <serial> shell -T pm install --user
   <uid> -r -S <size>` (`-T` disables the pty so the bytes reach `pm`
   unmodified; the host `adb install` form requires a PACKAGE path and
   cannot take streamed bytes). There is NO trailing `-`: real API 29
   rejects it with "Unknown option -" despite the help text (the fixture
   models the grammar per API level — dash rejected on 29, tolerated on
   newer). There is no pathname reopen between the final hash and adb and
   no path-based install fallback.
 5. **Seed through the real UI** — the app is launched through its
    RESOLVED launcher component: `cmd package resolve-activity --brief
    --user <uid> -a android.intent.action.MAIN -c
    android.intent.category.LAUNCHER <pkg>` prints
    `org.readaloud.app/.MainActivity` on real API 29; concatenating the
    package and activity name (no slash) fails with "Needs package/class
    form". The resolved component must be `<package>/<class>` with a dot in
    the class, and `am start` must print "Starting" without an "Error" —
    every command that parses real device output is parsed fail-closed.
    Bounded scrolls only: the discovery
   preference "Include external titles in For you" (the real
   `includeExternalInRecommendations`, default off) toggled on with an exact
   read-back; the predecessor's REAL About section (About heading + version
   row in one dump; the row renders the installed versionName); then a bounded
   RETURN TO TOP before touching the source rows (sources sit at the top of
   the real screen): Internet Archive off, Книга в Ухе on. BEFORE the
   settings flow, the D01.1 SAVED SEARCH journey runs from Home on the same
   launch: Library › Saved must read EMPTY (the measured "No saved searches
   yet" state, zero rows — a pre-existing row refuses the run as an unclean
   fixture), Back, then Discover → Search: the search field must read BLANK
   (a leftover query refuses), a NONBLANK synthetic query
   ("CobaltHeronDrift7") is typed and read back EXACTLY, the REAL
   "Save search" icon binds through its measured CLICKABLE ancestry (the
   [838,138][904,204] desc inside the [805,105][937,237] container — the
   desc node itself is not clickable), the "Save this search" dialog must
   open with the TYPED QUERY as its default field text, the name is
   replaced with a distinct synthetic name ("CobaltHeronNote7"; MOVE_END,
   one DEL per default character, type — read back EXACTLY from the dialog
   field), exactly ONE Save is dispatched, and the row must read back on
   the Saved searches page as the UNIQUE structural row whose direct text
   children are exactly (name, query), name above query, with all four
   measured action icons (Run search / Pin to Home / Rename / Delete)
   inside the row — re-observed with a settled second dump after bounded
   READ-ONLY polls (NO repeat tap). Save depends on the typed nonblank
   text, never on provider results: the journey asserts NO result state.
   With the manifest's `credential_fixture.enabled` flag set, the D01.1
   CREDENTIAL SCOPE journey then runs (also from Home, ending at Home):
   Settings › Audiobookshelf must show the measured "Not configured - set
   the server URL below" row and its nested-label sign-in form ("Server
   URL" / "Username" / "Password" as TEXT CHILDREN of their own EditText
   fields, password="true" on the password field only), grounded by the
   Settings title and the section row. Each field is bound by its nested
   label, tapped, and typed ONLY after OBSERVED focus of that exact field
   AND an emptiness check; the typed values reach the device through
   `adb shell -T` with the command PIPED VIA STDIN, so synthetic sign-in
   values never appear in host argv or the audit (the channel returns no
   output and, on ANY failure, reports only the exit code and the
   exception class), and the shown keyboard is dismissed (keyevent 4).
   The "Connect" action binds ONLY from its measured SIBLING RUN inside
   the shared Settings ScrollView (the owner FOLLOWING the Password
   owner, contained label, overlapping column band) — a standalone or
   out-of-run exact-'Connect' control never dispatches — and is tapped at
   most ONCE against the loopback fixture (one exact owned
   `adb reverse --no-rebind tcp:0` tuple under the STRICT canonical
   `reverse --list` grammar read from UNSTRIPPED wire bytes, carrying
   BOTH origins of ONE host listener with the SAME assigned guest port).
   The connected confirmation polls READ-ONLY with the bounded
   viewport-recovery schedule (the measured signed blocker: after the
   connect the scroll stays BELOW the connected card — sections like
   Upload folder render — and bounded swipes reveal the card; never a
   repeat tap) and couples the card with the fixture's correlated
   evidence: exactly ONE accepted POST /login, at least one matched
   authenticated GET /api/libraries on the configured authority, and at
   least one CORRELATED completed anonymous redirect envelope (the
   fixture's one-use receiver ID issued on the 302 and consumed by the
   envelope). The journey then captures the LIVE predecessor PID, returns
   Home, and applies the diagnostic-proven STOP (`am force-stop` with the
   AFFIRMATIVE departure check: pidof rc=1 with EMPTY output only — rc
   127/255, any other code or any output means no proof).
   Then the D01.1 shelf journey runs on the Settings screen: a bounded scroll to the
   fully composed Settings › Home shelves section, the STATIC display
   shape asserted (the six labels in the measured fixed
   `SHELF_PREF_TYPES` order — the labels NEVER move), and the stock
   persisted-order signature asserted (the unique disabled 'Move up'
   container belongs to the 'Continue listening' row with its own 'Move
   down' enabled; 'Recommended for you' can move up), then a DELIBERATE
   persisted-order change — exactly ONE verified enabled 'Move up' on
   'Recommended for you' (one `moveShelf` neighbor swap) — followed by
   bounded READ-ONLY polls (NO repeat tap) until the unique disabled
   'Move up' belongs to 'Recommended for you' while 'Continue listening'
   reads BOTH controls enabled (an interior position), re-observed with a
   settled second dump. Every step archives its dump under the run
   directory (`seed-shelf-order-*-section-*.xml` — polls and the settled
   re-observation included) and the record carries the observed head
   labels, the precise claim scope, the move-tap count, and the capture
   paths.
6. **Exact switch row binding, for taps AND every read** — the switch must
   lie within the label's own row bounds; a missing row/switch fails
   fail-closed; a near-tie neighbor or disagreeing overlapping nodes raise
   `AmbiguousSwitch` without tapping; the binding requires an ACTUAL
   toggle control — either the platform `android.widget.Switch` or the real
   Compose switch signature from the API 35 diagnostic (`android.view.View`
   with checkable=true AND clickable=true, rendered with child
   android.view.View nodes); a CheckBox is a different control and is never
   bound or read. The row span is the
   title text unioned with the description that renders immediately below
   it (the real `SourceToggleRow` layout) with NO pixel tolerance, and the
   description pairing is LOCAL to the row: other rows sharing the same
   description text (four real source rows read "Opt-in source; off by
   default") never affect the binding. Selectors come from the actual 0.8.3
   `SettingsScreen.kt`/`ReadAloudApp.kt` sources and the proven smoke-script
   dump pattern).
7. **Install candidate in place** (staged, streamed) — only after the seed is
   verified. The update kills the app process.
8. **Prove "in place, no reset"** — `dumpsys package`: versionCode equals the
   candidate pin, `firstInstallTime` UNCHANGED, `lastUpdateTime` changed;
   with the credential lane enabled, the AFFIRMATIVE PREDECESSOR EXIT
   BOUNDARY is verified first (the predecessor was already STOPPED and
   affirmatively departed BEFORE the install, and its absence is
   re-verified AFTER the install and BEFORE the launch — pidof rc=1 with
   empty stdout and stderr) and only then is the fixture sequence cursor taken
   (`predecessor_last_sequence`; sequences are assigned at request
   INGRESS), so stale predecessor traffic — including an in-flight
   response that completes after the cursor — can never substitute for
   the restore; UI
   relaunch: the seeded saved search reads back FIRST as the SAME row's
   text siblings (name above the exact query summary, the unique
   structural row) via Library › Saved with NO save or edit tap on the
   candidate (a reset to the empty page fails with its own message; a
   detached summary, a substring name, a substituted name/query and a
   duplicate row each fail precisely), then — with the credential lane —
   the COLD CREDENTIAL READBACK through the REAL Settings card: the SAME
   "Connected to <endpoint>" label with NO editable credential fields
   (the candidate cannot edit what it does not render — no re-login, no
   credential edit), ZERO new sign-ins, at least one matched authenticated
   configured library call and at least one completed anonymous redirect
   envelope AFTER the boundary, and NO Authorization on any other
   authority (any credential there fails as a WIDENED scope — in EITHER
   phase; a lost account fails as a reset; the section scan rejects
   editables of ANY shape — nested-label or content-desc-only — even when
   the expected text is not composed — within the BOUNDED following
   region of the account scroll container, never a flattened root
   traversal past its end). The exchange correlation is finally evaluated
   at VERDICT time over the COMPLETE FROZEN window (the listener is
   sealed after the owned reverse tuple is verified-removed, and the
   verdict and archive derive from the same frozen capture — never from a
   one-time snapshot taken before the return navigation; a credential
   header arriving while teardown runs fails the verdict). A connection
   whose request cannot be classified fails the verdict. Classification
   requires a valid HTTP request line, a complete header block ending in
   a blank line, and an unambiguous, complete body when one is declared.
   The fixture's GET and HEAD routes accept no request body. The sealed
   verdict requires completed framing and handler exit, with confirmed
   socket-only EOF recorded separately. The window must contain exactly
   one login attempt across all phases (the accepted configured matched
   no-auth seed POST — rejected PUT/HEAD/other-authority attempts before
   the seed success or after the install count), no orphan/duplicate
   envelopes, and EACH phase must carry at least one CORRELATED pair — a
   complete matched configured 302 issuer and the complete anonymous
   redirect 200 of the SAME one-use receiver, issuer earlier, exact
   status/authority/method/completion — an independent complete pair in
   the other phase, an earlier receiver, or a cross-phase receiver cannot
   satisfy a phase. Redacted `request-evidence.json` and
   `phase-evidence.json` are archived in the run directory exactly like
   the diagnostic's receipts, on every exit path — including setup and
   cleanup failures (the cleanup verdict is applied BEFORE the evidence
   result, so a failed run can never say "observed", and cleanup problems
   are reported fail-closed WITHOUT masking a primary failure) — and ALL
   synthetic credential values (the returned token AND both sign-in
   values) are stripped from every archived XML (including the
   seed-final/verify-final exports), crash raw text and crash excerpts,
   evidence file, log and failure string. Include-external still on, the REAL
   About section shows the
   candidate version (old version absent), return to top, both source toggles
   read back as seeded, the seeded Home shelves persisted-order head and
   relative pair order read back through
   the same Settings controls (a reset to the stock order fails with its own
   message), bottom tabs render.
9. **Crash buffer, run-scoped and never cleared** — the device time is
   captured once per case before any install (the `date` format and the
   `logcat -T` timestamp are shell-quoted remote arguments); the verdict
   reads `logcat -b crash -d -v raw -T <marker>` and checks its exit code.
   The timestamp scopes the read. The raw format supplies the message
   payload directly, regardless of the platform's default log format.
   The Java `Process: <pkg>,` and native `>>> <pkg> <<<`,
   `Cmdline: <pkg>`, and fatal-signal `(<pkg>)` identities match the exact
   application ID. A lone `Cmdline:` entry can identify a native crash.
   The read is archived in the run directory. The device buffer stays intact.

## D01.1 retention register (explicit, not overstated)

Every record carries all 8 register requirements. One row is LANE-GATED:
`credentials_scope` is asserted only when the manifest enables
`credential_fixture.enabled` (5/8); without the fixture it stays open with
its prerequisite (4/8) — register honesty is never traded for an absent
fixture.

- **asserted (4)**, each with its OWN controls' evidence: `exclusions` (the
  two source toggles), `mixed_setting` (the real "Include external titles
  in For you" preference, seeded and verified independently of the source
  toggles), `saved_searches` — ONE synthetic saved search (distinct name
  and query) saved through the REAL Library › Saved searches route on the
  predecessor from a verified EMPTY page, its row read back after the
  in-place upgrade as the SAME row's text siblings (name above the exact
  query summary, the unique structural row carrying all four measured
  action icons) WITHOUT any save or edit tap on the candidate; a reset to
  the empty page, a detached summary, a substring-only name, a substituted
  name/query and an unintended duplicate row each fail with their own
  message. Only the UI row is claimed: the stored Room row encoding, pin
  state, search filters and other query fields are NOT claimed — and
  `shelf_order` — the OBSERVABLE persisted-order relationship
  seeded through the REAL Settings › Home shelves move controls on the
  predecessor (exactly ONE verified enabled 'Move up' on the "Recommended
  for you" row) and read back after the in-place upgrade WITHOUT tapping
  any shelf control. The shelf journey asserts the persisted order through
  the Settings controls only; populated Home shelf rendering is NOT
  claimed (existing shelf behavior is separately covered by the shelf
  E2E). All shelf selectors are grounded in the frozen stock signed 0.8.3
  UI dumps AND in the signed single-move oracle captures; the precise
  claim is recorded verbatim in every observation: the unique disabled
  'Move up' container identifies the persisted HEAD shelf, its own 'Move
  down' must read enabled (a shelf missing from the persisted order
  renders BOTH controls disabled — the index -1 signature — and is
  refused, never read as a head), and the head-precedes relationship of
  "Continue listening" / "Recommended for you" is what survives the
  upgrade. The WHOLE stored order is NOT claimed, the other shelf's index
  beyond "not first" is NOT observed, the Settings-hidden POPULAR entry is
  not displayed anywhere, the three duplicate 'New releases' rows are
  never used for row identity, and the underlying shelf IDs are not
  claimed to be observed. A move control is the CLICKABLE container
  carrying a 'Move up'/'Move down' child desc; the CONTAINER's enabled
  flag is the only button truth (the faded icon is never an enabled
  button), the container must sit right of its row's label column at the
  dump's own coordinates (an inflated parent such as the measured
  [0,835][893,967] alteration and foreign/neighbor boxes are rejected,
  never tapped), and missing, ambiguous, duplicate, disabled, or
  neighbor-row controls refuse instead of guessing. The seed taps ONCE and
  then polls read-only — a delayed dump can never cause a second tap.
- **open (4)**, never claimed as covered: `follows`,
  `progress`, `credentials_scope` (open whenever the credential fixture
  lane is not enabled),
  `old_book_work_links` —
  each carries its prerequisite (catalogue / playback /
  account fixtures) and lands with its D01.1 family.

The banner and `execution.json.retention` report `4/8` (or `5/8` with the
credential lane) and say so.

## Evidence (per invocation)

`--output-dir` (default `build/upgrade-run-records/`) never accumulates stale
state: each invocation creates `inv-<UTC stamp>-<id>/` (collision refused)
and writes ALL evidence inside: `execution.json` (outcome `completed` OR
`refused` + reason), per-case `run-NN-<labels>/record.json` (per-case device
preflight incl. the absence probe, `predecessor.label_evidence` with
`approved_identity` marks, `staged` paths/digests/sizes actually installed,
`isolated_install`, steps, seed/verify observations, `in_place_evidence`,
crash count, retention register), archived uiautomator dumps (incl. the
bounded scroll sequences), `adb-audit.jsonl` + per-run `adb.log`, and
`staged/`.

## Safety contract (enforced in code, tested)

- Explicit serial required everywhere; any explicit-source serial conflict
  refuses; no adb default target, no multi-device guessing.
- Denylist guard on every adb invocation: `uninstall`, `clear`, `backup`,
  `restore`, `reboot`, `remount`, `wipe`, `su` — a hit refuses the run. The
  driver never uninstalls and never clears data.
- No signing, no production code changes; complements (does not depend on)
  the D01 inventory and notification-test patches.
- **Qualification is separate from isolation eligibility**: eligibility
  comes from the clean isolated fixture (`isolated_install`); a case only
  QUALIFIES when it was eligible AND its checks passed
  (`record.qualifying`, `execution.qualifying`). A failed isolated case is
  never qualifying. Existing-install diagnostics (explicit opt-in on a
  pre-existing install) are recorded `case_kind:
  existing-install-diagnostic`, `qualifying: false`, and the banner says
  "NON-QUALIFYING" — they never read as qualifying green evidence.
- **Durable outcomes everywhere**: malformed manifests (wrong types, bare
  JSON `null`) and expected filesystem failures (unreadable artifacts, name
  limits, ENOSPC) produce recorded refusals or case failures with the
  invocation outcome written; run and staged names are bounded by IDs, so
  long labels or APK basenames cannot overflow filesystem limits.
- Expected filesystem failures (name limits, ENOSPC, permissions) are
  recorded as case failures or invocation refusals — never a silent crash,
  and malformed pins write a durable refusal record (`refusal.json` when
  `--output-dir` is explicit for manifest-load refusals).

## Open (actual-device steps and journeys)

1. **Published bytes**: fetch the published v0.8.3 APK and verify
   `6931e911…` before assigning the `published-0.8.3` label; the worktree's
   `build-release-check/app-release.apk` is a stale 0.4.1 debug-lineage
   artifact — do NOT use it.
2. **Signed candidate**: produce the signed incremented current-build
   candidate (versionCode 32) via the release key. Signing is out of scope.
3. **Real execution**: run on the provisioned isolated emulator (execution
   record: `ReadAloud_D01_API29` on `emulator-5558`) with its explicit
   serial; archive the invocation evidence directory.
4. **Four D01.1 journeys are NOT covered and must not be claimed**
   (`follows`, `progress`, credential scope when the fixture lane is
   disabled, and `old_book_work_links`):
   progress, credential scope, and old book/work links each
   need their fixture-dependent seeding journey (prerequisites stated per row
   in every record). `shelf_order` IS asserted — but only the observable
   persisted-order head and the head-precedes relationship of the two
   unique labels through the Settings › Home shelves controls (never the
   whole stored order); populated shelf
   rendering remains with the shelf E2E. `saved_searches` IS asserted —
   but only the seeded row's UI association (name + query summary as one
   row's text siblings); the stored Room row, pin state and query filters
   are NOT claimed. The real-device qualification of BOTH journeys (the
   exact frozen-screen scroll behavior, the real keyboard's keyevent
   sequence on the Save dialog, and the signed in-place run itself) is
   pending the coordinator-owned device run. The credential lane's
   real-device qualification is likewise pending: the exact signed run
   must reproduce the diagnostic's phased shape (one accepted login, the
   authenticated configured call + completed anonymous redirect on both
   sides of the PID exit boundary) with the lane enabled; the unclassified
   configured-origin 404s the diagnostic recorded remain unclassified
   diagnostics and are never counted as device-wide egress.
5. **Physical device**: the D15 repeat with final signed bytes, one isolated
   install per distinct predecessor, `device.require_emulator=false`.
