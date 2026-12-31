#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""External driver for the D01.4 signed in-place upgrade family (revision 23).

Register (DISCOVERY_SINGLE_RELEASE_E2E.md, D01.4): an external runner installs
each distinct pinned signed predecessor, seeds state through the UI, then
installs the exact candidate in place, and verifies package, signing lineage,
version, no data reset and the active D01.1 outcomes. Plan §"D01 production
test target and devices": pin SHA-256, version code, application ID and
signing certificate of both predecessor labels; identical bytes record both
labels on one executed case; never clear storage; update in place.

Revision 19 makes the D01.1 credentials_scope row executable through a
NARROWLY SCOPED loopback Audiobookshelf lane (opt-in via the manifest's
`credential_fixture` flag — without it the register row stays open with its
prerequisite and the run behaves exactly like revision 18). Grounded in the
successful signed API-29 diagnostic (device-diagnostic-phased): ONE exact
owned `adb reverse` tuple (`--no-rebind tcp:0` → read back via
`reverse --list`, removed only when the tuple still matches) carries BOTH
origins of ONE loopback listener — configured `Host: 127.0.0.1:<guest>` and
redirected `Host: localhost:<guest>`, the same assigned guest port. The
journey seeds the account through the REAL Settings UI: the three
nested-label editable fields ("Server URL" / "Username" / "Password" as
children of their own EditText, password attr on the password field only)
are asserted — including OBSERVED FOCUS and emptiness — before anything is
typed; typing reaches the device through `adb shell -T` with the command
PIPED VIA STDIN so synthetic sign-in values never appear in host argv or
the audit (rejected paths included); the "Connect" action binds inside that
form. The connected confirmation couples the REAL "Connected to <endpoint>"
label with the fixture's phase-bound evidence: exactly one accepted
POST /login, matched authenticated GET /api/libraries on the configured
authority, and the completed anonymous redirect envelope on the other
authority (ANY Authorization there is a scope widening and fails). The
before/after attribution uses the diagnostic's affirmative PID exit
boundary: the predecessor's PID is captured after the connect, and after
the in-place install the driver verifies that exact PID is GONE before
taking the fixture sequence cursor (predecessor_last_sequence) — stale
predecessor traffic can never substitute for the restore. The cold
candidate readback opens the same Settings card, asserts the SAME
"Connected to <endpoint>" label with NO editable credential fields
(nothing to re-login or edit), and requires zero logins, at least one
matched authenticated configured library call and at least one completed
anonymous redirect envelope after the boundary. Redacted request evidence
and the phase evidence are archived in the run directory exactly like the
diagnostic's receipts. The listener is the companion host module
`credential_fixture.py` (lazily imported only when the lane is enabled);
other provider accounts and device-wide transport are NOT claimed.

Revision 14 makes the D01.1 saved_searches row executable (it was open with a
catalogue-fixture prerequisite): one controlled signed journey seeds a search
through the REAL Library › Saved searches route on the predecessor — from a
VERIFIED EMPTY Saved searches page, a nonblank synthetic query typed into the
Discover search field, the REAL "Save search" action, the "Save this search"
dialog (whose measured default IS the typed query), the name replaced with a
distinct synthetic name, exactly ONE Save — and reads the row back as the
SAME row's text siblings (name above query summary) before the candidate is
installed. After the in-place upgrade the SAME row is read via
Library › Saved WITHOUT saving or editing anything on the candidate. Every
selector is bound dynamically from the REAL signed API-29 captures of BOTH
builds (stock 0.8.3 versionCode 31 and the 0.8.4-d01 candidate versionCode
32): route controls bind through CLICKABLE XML ancestry with containment
(the R13 lesson — 'Save search', 'Close search', 'Back', 'Search' and the
bottom tabs all render their text/desc on non-clickable nodes), the row is
the unique structural row whose DIRECT text children are exactly the seeded
pair, and a query rendered outside the name's row (detached summary), a
substring-only name, a wrong summary, duplicate rows, an empty page after
the upgrade, or a nonempty page before the seed all fail with their own
precise messages. The claim is the UI row only: the Room row encoding, pin
state, filters and other query fields are NOT claimed to be observed. Save
depends on the typed nonblank text, never on provider results — the journey
asserts no result state (the synthetic query legitimately returns none).

Revision 13 binds move controls through clickable XML ancestry, requires
explicit container enabled state, and validates the tap geometry only for
move controls. This admits clipped unrelated views captured on API 29.

Revision 12 (independent Sol replay of R11 failed; D01.1 shelf journey
reworked against the REAL enabled semantics):

- BLOCKER fixed: the published b0c98da Settings screen AND the candidate
  `SettingsScreen.kt` (lines 637-684) iterate `SHELF_PREF_TYPES` in a FIXED
  display order (Continue listening, Continue your series, New releases,
  Recommended for you, New releases, New releases). Slot indices in the
  PERSISTED order only drive the move controls' ENABLED states — the
  displayed labels never swap. R11 asserted a swapping displayed pair, so
  its landing check could never read true on the real screen and it
  blindly tapped the same row three times; the independent Sol replay
  (real persisted stock + the fixed UI) failed exactly there.
- The journey now binds the OBSERVABLE persisted relationship of
  "Continue listening" and "Recommended for you" through the move
  controls' container enabled flags: the row whose 'Move up' container is
  the UNIQUE disabled one is the FIRST shelf of the persisted order
  (`enabled = index > 0`), and its own 'Move down' must read ENABLED — a
  row missing from the persisted order renders index -1 and BOTH controls
  disabled (`SettingsRepositoryImpl.moveShelf`/`SettingsScreen`), which is
  refused, never read as a head. On stock the unique disabled 'Move up'
  belongs to "Continue listening" (`Shelf.kt DEFAULT_SHELF_ORDER` starts
  CONTINUE_LISTENING, RECOMMENDED, POPULAR, ... — POPULAR is persisted but
  NOT listed in Settings) and "Recommended for you" can move up. The seed
  dispatches exactly ONE verified enabled 'Move up' on "Recommended for
  you" (one `moveShelf` neighbor swap), then bounded READ-ONLY polls with
  NO repeat tap until the unique disabled 'Move up' belongs to
  "Recommended for you" while "Continue listening" reads BOTH controls
  enabled (an interior position), re-observed with a settled second dump.
  The candidate proves the same persisted head and relative pair order
  WITHOUT tapping any shelf control.
- Claim scope is precise: only the persisted head and that the named other
  shelf precedes-under-it relationship survives are asserted. The whole
  stored order is NOT claimed, and the other shelf's index beyond
  "not first" is NOT observed (the Settings-hidden POPULAR entry and the
  three duplicate 'New releases' rows are never distinguished).
- Binding hardening (signed-replay driven): bounds must fullmatch with
  positive width/height; a move control must sit RIGHT of its row's label
  column and overlap exactly that row via the dump's own coordinates (no
  hard-coded pixel shifts); descendant containment is kept and an INFLATED
  clickable parent (the stock Move down parent altered from
  [761,835][893,967] to [0,835][893,967] is the measured failure shape)
  and foreign/neighbor boxes are rejected, never tapped or read.
- Both section anchors ("Home shelves" header and "Restore defaults") are
  captured with their bounds as part of every proof.

Revision 8 (measured API 29 and 35 formats):
- Read the active locale from the first comma-separated group of the
  hyphenated Android config, after optional MCC and MNC fields.
- Request raw logcat messages so a retained native Cmdline line identifies
  the exact package regardless of the platform's default log format.

Revision 7 (Sol round 4):
- `bmgr enabled` must read the EXACT full stock disabled status ("Backup
  Manager currently disabled"); any other response leaves the case
  diagnostic-only.
- Auto-restore is verified from the LIVE `dumpsys backup` output
  (`Auto-restore is disabled`): the real emulator-5556 reports
  "Auto-restore is enabled" despite bmgr disabled, so the live dumpsys
  line is the authority. Only the parsed line is recorded — never the
  whole dump, which carries other apps' identifiers. Unknown or enabled
  auto-restore classifies the case diagnostic-only.
- Native crash identity also parses a retained `Cmdline: <pkg>` line with
  an exact prefix match (longer package names never match).
- The locale is parsed ONLY from the `config:` line, at the Android
  qualifier position AFTER the leading optional mcc/mnc tokens; a config
  line with no locale at that position (car, layoutdir, abi-only, ...)
  refuses fail-closed.

Revision 6 (real r6 diagnostic: launch form):

- The app is launched through the launcher activity RESOLVED by the package
  manager — `cmd package resolve-activity --brief --user <uid> -a
  android.intent.action.MAIN -c android.intent.category.LAUNCHER <pkg>`
  prints `org.readaloud.app/.MainActivity` on real API 29 — never by string
  concatenation: `org.readaloud.app.MainActivity` (no slash) fails with
  "Needs package/class form". The resolved component must be
  `<package>/<class>` with a dot in the class, and `am start` must print
  "Starting" (and no "Error") or the run fails.
- Every command that parses real device output is audited and parsed
  fail-closed (see the parsing helpers and their unit tests).

Revision 5 (real API 29 diagnostic, round 2):

- The effective device locale is DERIVED from the active configuration
  (`am get-config`, the config the app actually runs under) with fallback to
  verified props (`persist.sys.locale` — blank on real API 29 despite the
  device running en-US — then `ro.product.locale`). The derived locale and
  its source are recorded per case; an underivable locale refuses
  fail-closed (locale-asserted UI checks cannot run on an unknown locale).
- Installs stream the verified bytes to `pm install` WITHOUT the trailing
  `-`: on real API 29 `pm install -r -S <size> -` throws "Unknown option -"
  despite the help text; the measured working form is
  `adb -s <serial> shell -T pm install -r -S <size>` with binary stdin.
  The fixture models the grammar per API level (dash rejected on API 29,
  tolerated on newer) so cross-API compatibility is exercised.

Revision 4 (real platform contracts, verified read-only on API 29 by the
coordinator):

- App absence is affirmed with `pm list packages --user <uid> <pkg>` (exit 0,
  empty output when absent), parsed as EXACT package lines
  (`package:<package>` only; the device-side filter is substring-based, so
  `package:org.readaloud.app.debug` can appear and never satisfies the probe;
  malformed output fails closed; the query is scoped to the same Android user
  as installation via device.user_id, default 0). `pm path` is NOT used: on
  real API 29 an absent package exits 1, which can never certify absence.
- Installs stream the verified bytes to the ON-DEVICE package manager:
  `adb -s <serial> shell -T pm install -r -S <size> -` with binary subprocess
  stdin (`-T` disables the pty so bytes reach pm unmodified; the host
  `adb install` form requires a PACKAGE path and cannot take streamed bytes).
  A non-default device.user_id adds `--user <uid>` to both the probe and the
  install, keeping them scoped to the same user.

Revision 3 (review fixes on top of revision 2):

- REQUIRED predecessor identities: a qualifying manifest must pin BOTH
  `published-0.8.3` and `baseline-b0c98da-v0.8.3`, each bound to the approved
  pins (execution record bytes/version/cert), and the candidate is a separate
  artifact whose label may not collide with a predecessor identity.
- Settings navigation returns from About to the source rows with a bounded
  scroll-to-top before touching source switches (sources sit at the top of
  the real screen, About at the bottom).
- Exact switch row binding for taps AND every state read: the switch must lie
  inside the label's own row bounds; overlapping duplicate nodes must agree;
  a checked neighbor can never satisfy a row's readback.
- Affirmative app absence: preflight refuses unless `pm path` succeeds with
  empty output; the probe is recorded per case. Entries of one identical-byte
  group must pin consistent device settings; per-case device evidence is
  local to its case.
- Unique staged files (role + case index + digest + basename) and byte-bound
  installs: the driver re-verifies the staged bytes in one read and streams
  exactly those bytes to `adb install -r -S <size>`; there is no pathname
  reopen between the final hash and adb.
- Durable outcomes: the invocation directory is created before any check and
  `execution.json` records completed AND refused outcomes with reasons.
- The D01.1 retention register seeds and verifies the real mixed
  recommendation preference `includeExternalInRecommendations` ("Include
  external titles in For you", default off) independently of the source
  toggles; the fixture-dependent journeys stay open with prerequisites
  and are never claimed as covered.

Revision 11 (D01.1 shelf_order through Settings › Home shelves):

- The shelf ORDER becomes executable WITHOUT any catalogue fixture: the
  order is controlled and read back through the REAL Settings › Home
  shelves UI (move controls), which needs no catalogue entity. The driver
  seeds a DELIBERATE nondefault reorder of the first unique adjacent pair
  ("Continue listening" / "Continue your series") on the predecessor and
  reads the order back after the in-place upgrade. The duplicate-labeled
  rows (three "New releases") are never used for row identity, and no
  resource-id is claimed (the real dump has none).
- All shelf selectors are grounded in the frozen stock signed 0.8.3 UI
  dumps; bounds are read dynamically from every dump. A move control is
  the CLICKABLE container carrying a 'Move up'/'Move down' content-desc
  descendant; the container carries the enabled flag (the faded icon
  alone is never an enabled button). Bindings refuse missing, ambiguous,
  disabled, or neighbor-row controls instead of guessing.
- Scope is honest: this asserts the PERSISTED ORDER through the Settings
  controls only. Populated Home shelf rendering is NOT claimed (D01 keeps
  existing shelf behavior; separately covered by the shelf E2E).

Exit codes mirror scripts/smoke-test-release.sh: 0 green, 1 one or more
checks failed mid-run (records are written), 125 refused before touching the
device (or before any install). Standard library only; host-side.
"""

import argparse
import hashlib
import json
import os
import re
import secrets
import shlex
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

DRIVER_VERSION = "d01.4-driver-27"

REFUSAL_EXIT = 125
FAILURE_EXIT = 1

MAIN_ACTIVITY_NOTE = ("launch component comes from `cmd package "
                      "resolve-activity`, never from string concatenation")
DEVICE_DUMP = "/sdcard/readaloud_upgrade_dump.xml"

# Approved identity pins (DISCOVERY_SINGLE_RELEASE_EXECUTION.md, D01 baseline):
# the published 0.8.3 release and the b0c98da/v0.8.3 baseline resolve to the
# same approved bytes signed with the pinned release lineage. A qualifying
# manifest must pin BOTH identities to THESE pins. Host tests override this
# registry to fixture digests; production values below are authoritative.
APPROVED_RELEASE_CERT_SHA256 = "20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a"
APPROVED_PUBLISHED_083_SHA256 = "6931e911a547a5433a33f0f737f833a34b3b3396b25cb8f763d8cf6d137e1dfb"
REQUIRED_PREDECESSOR_IDENTITIES = {
    "published-0.8.3": {
        "sha256": APPROVED_PUBLISHED_083_SHA256,
        "version_name": "0.8.3",
        "version_code": 31,
    },
    "baseline-b0c98da-v0.8.3": {
        "sha256": APPROVED_PUBLISHED_083_SHA256,
        "version_name": "0.8.3",
        "version_code": 31,
    },
}
DEFAULT_CANDIDATE_LABEL = "upgrade-candidate"

# adb commands the driver must never issue. Client verbs are checked by
# FIRST TOKEN (adb parses them client-side); the remote-shell denylist scans
# the joined argv of every call — `dumpsys backup` is a read-only service
# dump the driver REQUIRES, so the backup prohibition targets the `adb
# backup`/`adb restore` client verbs, not the word inside dumpsys output
# commands. A hit refuses the run.
FORBIDDEN_CLIENT_VERBS = ("backup", "restore", "uninstall", "clear", "wipe")
FORBIDDEN_ADB_PATTERNS = (
    r"\buninstall\b",
    r"\bclear\b",
    r"\bcleardata\b",
    r"\breboot\b",
    r"\bremount\b",
    r"\bwipe\b",
    r"\bsu\b",
    r"\bbmgr\s+backup\b",
    r"\bbmgr\s+restore\b",
)

BOOLEAN_DEVICE_KEYS = ("require_emulator", "require_english_locale",
                       "allow_existing_install")
ENTRY_DEVICE_KEYS = ("serial", "require_emulator", "require_english_locale",
                     "allow_existing_install", "user_id")

# Timing (seconds). Module-level so host tests can fast-forward.
SETTLE_AFTER_LAUNCH_S = 8
SETTLE_AFTER_TAP_S = 2
SETTLE_AFTER_INSTALL_S = 5
POLL_INTERVAL_S = 1
HOME_TIMEOUT_S = 45
SCREEN_TIMEOUT_S = 20
TOGGLE_ATTEMPTS = 3
DUMP_ATTEMPTS = 3

SWITCH_MIN_CENTER_X = 900      # switches sit on the row's right edge (1080-wide refs)
SWITCH_COINCIDE_PX = 8         # overlapping duplicate nodes must agree
SWITCH_AMBIGUITY_MARGIN_PX = 20  # runner-up must lose by at least this much
DESCRIPTION_JOIN_GAP_PX = 12   # a description renders immediately below its title

MAX_SETTINGS_SCROLL_SWIPES = 8   # bound for reaching About / discovery rows
ROW_SCROLL_SWIPES = 6            # bound for bringing one settings row on screen

# The real mixed recommendation preference (SettingsScreen.kt:494-511,
# settings.includeExternalInRecommendations, default false).
INCLUDE_EXTERNAL_LABEL = "Include external titles in For you"

# Settings › Home shelves (D01.1 shelf_order). Every selector below is
# grounded in the frozen stock signed 0.8.3 UI dumps
# (inv-20261216T082855-fe40 run-01-baseline, seed-return-to-top-01.xml and
# verify-return-to-top-01.xml) and in the signed single-move oracle
# (inv-20261216T170642-6607 run-01-baseline: diagnostic-shelf-stock-section-
# 03.xml / diagnostic-shelf-after-move-0-section-00.xml / diagnostic-shelf-
# seed-readback-section-00.xml / diagnostic-shelf-verify-section-03.xml):
# the 'Home shelves' section header and the 'Restore defaults' control
# bracket the rows; each row carries right-hand CLICKABLE containers whose
# subtree holds a child content-desc 'Move up'/'Move down'. Bounds are read
# dynamically from every dump (the frozen seed/verify dumps differ by 11px
# of scroll and the oracle seed/candidate captures by another 7px, so no
# coordinate is hard-coded). No resource-id exists in the real dump and
# none is claimed.
#
# REAL enabled semantics (SettingsScreen.kt:637-684, SettingsRepositoryImpl.
# moveShelf, Shelf.kt DEFAULT_SHELF_ORDER): the screen iterates
# SHELF_PREF_TYPES in a FIXED display order and renders the six rows in
# exactly that order; the shelf's index in the PERSISTED order only drives
# the move containers' enabled flags ('Move up' enabled iff index > 0,
# 'Move down' enabled iff index < last; a shelf MISSING from the persisted
# order renders index -1 and BOTH controls disabled). moveShelf swaps
# exactly one persisted neighbor. The persisted order holds seven shelves —
# POPULAR is real but Settings never displays it.
SHELF_SECTION_HEADER = "Home shelves"
SHELF_RESTORE_MARKER = "Restore defaults"
SHELF_MOVE_UP_DESC = "Move up"
SHELF_MOVE_DOWN_DESC = "Move down"
SHELF_MOVE_DESCS = (SHELF_MOVE_UP_DESC, SHELF_MOVE_DOWN_DESC)
# The FIXED display order, measured on the frozen stock signed 0.8.3 dump
# and unchanged in every oracle capture (stock, after one move, seed
# readback, candidate verify). Three DIFFERENT rows display 'New releases'
# (positions 3, 5, 6); a duplicate label never identifies a row and the
# rows behind duplicate labels are not claimed to be distinguished.
SHELF_LABELS_DISPLAY = (
    "Continue listening",      # CONTINUE_LISTENING (SettingsScreen.kt:637)
    "Continue your series",    # CONTINUE_SERIES
    "New releases",            # RECENTLY_AVAILABLE
    "Recommended for you",     # RECOMMENDED
    "New releases",            # SAVED_SEARCH
    "New releases",            # EXPLORE_GENRES
)
# The two UNIQUE labels carrying every assertion. On stock the unique
# disabled 'Move up' belongs to the persisted head shelf, rendered at the
# "Continue listening" row (DEFAULT_SHELF_ORDER starts CONTINUE_LISTENING);
# after the seed move it belongs to the "Recommended for you" row.
SHELF_HEAD_LABEL_STOCK = "Continue listening"
SHELF_MOVER_LABEL = "Recommended for you"
SHELF_HEAD_LABEL_SEEDED = "Recommended for you"
SHELF_SCROLL_SWIPES = 4          # bound for bringing the whole section on screen
SHELF_SEED_POLLS = 4             # bounded READ-ONLY polls after the ONE tap

# The precise claim this journey makes (recorded verbatim in every shelf
# observation, so the evidence can never be over-read).
SHELF_CLAIM_SCOPE = (
    "Observed: the row whose 'Move up' container is the UNIQUE disabled one "
    "is the FIRST shelf of the persisted order (the screen enables 'Move up' "
    "only for persisted index > 0), and that row's own 'Move down' reads "
    "enabled (a shelf missing from the persisted order renders BOTH controls "
    "disabled and is refused, never read as a head). Asserted retention: the "
    "persisted head label and that the named other shelf reads enabled to "
    "move up — hence the head shelf precedes it. NOT observed and NOT "
    "claimed: the rest of the stored order, the other shelf's index beyond "
    "'not first', the Settings-hidden POPULAR entry, and which shelves sit "
    "behind the three duplicate 'New releases' rows."
)

# ---------------------------------------------------------------------------
# Library › Saved searches (D01.1 saved_searches; grounded in the REAL signed
# API-29 captures of BOTH builds — stock 0.8.3 / versionCode 31 and the
# 0.8.4-d01 candidate / versionCode 32 — which show the identical route:
# Discover → Search → nonblank query → "Save search" → "Save this search"
# dialog (default = the typed query) → name replaced → Save → Library →
# Saved → the named row with its query summary as the SAME row's text
# siblings plus the Run search icon).
# ---------------------------------------------------------------------------

SAVED_SEARCH_SCREEN_TITLE = "Saved searches"
SAVED_SEARCH_EMPTY_MARKER = "No saved searches yet"
SAVED_SEARCH_DIALOG_TITLE = "Save this search"
SAVED_SEARCH_FIELD_PLACEHOLDER = "Search audiobooks"
# The measured saved-row action set (every real row carries all four; their
# presence is part of the structural row truth — an unrelated container that
# happens to hold two texts is never read as a saved row).
SAVED_ROW_ACTION_DESCS = ("Run search", "Pin to Home", "Rename", "Delete")
# Synthetic, independent seed data: name and query are DISTINCT tokens,
# alphanumeric only (safe for `input text`), and deliberately unrelated to
# any real title, the probe captures' tokens, and the dialog default.
SAVED_SEARCH_SEED_QUERY = "CobaltHeronDrift7"
SAVED_SEARCH_SEED_NAME = "CobaltHeronNote7"
SAVED_SEARCH_POLLS = 4           # bounded READ-ONLY polls after the ONE Save
# Real keyevent codes used by the proven name replacement (move cursor to
# end, delete the default text character by character, type the new name).
KEYEVENT_MOVE_END = "123"
KEYEVENT_DEL = "67"

# The precise claim this journey makes (recorded verbatim in every saved
# search observation, so the evidence can never be over-read).
SAVED_SEARCH_CLAIM_SCOPE = (
    "Observed: from a verified EMPTY Saved searches page, exactly one search "
    "was saved through the REAL route (Discover search field, 'Save search', "
    "the 'Save this search' dialog with the typed query as its measured "
    "default, the name replaced with a distinct synthetic name, ONE Save), "
    "and the row read back as the SAME row's text siblings — the synthetic "
    "name above the exact query summary — before the upgrade, with no "
    "provider results required or asserted (Save depends on the typed "
    "nonblank text). Asserted retention: after the in-place upgrade and a "
    "new launch the SAME named row with the SAME query summary reads back "
    "via Library › Saved as the unique structural row, with NO save or edit "
    "action performed on the candidate. NOT observed and NOT claimed: the "
    "stored Room row encoding, pin state, search filters or any other query "
    "fields, the Run search / Pin to Home / Rename / Delete actions, and any "
    "other saved item the candidate might carry."
)

# ---------------------------------------------------------------------------
# Audiobookshelf credential scope (D01.1 credentials_scope; grounded in the
# successful signed API-29 diagnostic device-diagnostic-phased — receipts
# 002/003/009/010 (the nested-label sign-in form), 013/015 (the connected
# card), phase-evidence.json and request-evidence.json). The lane runs ONLY
# when the manifest enables `credential_fixture`; the loopback listener is
# the companion module credential_fixture.py.
# ---------------------------------------------------------------------------

CREDENTIAL_FIXTURE_LANE = "credential_fixture"
# The measured nested labels of the connected-account form: each label is a
# TEXT CHILD of its own EditText, and only the password field carries
# password="true".
ABS_CREDENTIAL_FORM_LABELS = ("Server URL", "Username", "Password")
ABS_CREDENTIAL_CONNECT_LABEL = "Connect"
ABS_CREDENTIAL_CONNECTED_PREFIX = "Connected to "
# Fixed synthetic fixture account name from the route-authority diagnostic;
# the password and token are generated per run and NEVER recorded anywhere.
ABS_CREDENTIAL_FIXTURE_USERNAME = "D01ScopeFixture"
ABS_CREDENTIAL_NOT_CONFIGURED_ROW = "Not configured - set the server URL below"
# The measured section anchors: the Audiobookshelf row grounds the account
# section (the fields and the connected card FOLLOW it inside the shared
# ScrollView), and the connected status row identifies the connected card.
ABS_CREDENTIAL_SECTION_ROW = "Audiobookshelf"
ABS_CREDENTIAL_CONNECTED_STATUS_ROW = "My library · Connected"
CREDENTIAL_FOCUS_POLLS = 3       # bounded polls for OBSERVED field focus
CREDENTIAL_CONNECTED_POLLS = 10  # bounded polls for the connected card + exchanges
CREDENTIAL_CONNECT_WINDOW_POLLS = 10
# Viewport recovery schedules after failed READS (never a repeat tap —
# read-only polling), DIRECTION BY PHASE per the measured live evidence:
# the mixed UP/DOWN walk FAILED post-Connect on the signed fixture (the
# DOWN swipes walked away to Home shelves/Discovery), while the proven
# phased diagnostic recovered with bounded UP swipes only (finger DOWN the
# screen: content scrolls UP, 011/012 -> 013).
# - post-Connect SEED: the LIVE-PROVEN form — an UP swipe after EVERY
#   failed poll except the last (the viewport sits below the card);
# - CANDIDATE: relaunch lands at the Settings top, so bounded DOWN first
#   (reach the section), then UP (reveal the card above the section view);
# - CONNECT (a separately navigated step after the field edits): bounded
#   DOWN only (the action sits below the edited fields).
CREDENTIAL_CANDIDATE_CONNECTED_RECOVERY = ((0, "down"), (1, "down"),
                                           (2, "down"), (4, "up"),
                                           (5, "up"))
CREDENTIAL_CONNECT_RECOVERY = ((0, "down"), (1, "down"), (2, "down"))

# The precise claim this journey makes (recorded verbatim in every
# credential observation, so the evidence can never be over-read).
ABS_CREDENTIAL_CLAIM_SCOPE = (
    "Observed: with the loopback credential fixture enabled, ONE synthetic "
    "Audiobookshelf account was connected through the REAL Settings form "
    "(nested-label fields asserted with observed focus and emptiness before "
    "typing; typing piped via `adb shell -T` stdin so no sign-in value "
    "reaches argv/audit; ONE Connect tap), with exactly one accepted "
    "POST /login and the matched authenticated GET /api/libraries on the "
    "configured 127.0.0.1 authority followed by the completed anonymous "
    "redirect envelope on the OTHER loopback authority (localhost, the same "
    "assigned guest port via ONE owned `adb reverse` tuple). Asserted "
    "retention: after the in-place upgrade the SAME 'Connected to' endpoint "
    "reads back through the REAL Settings card with NO editable credential "
    "fields, ZERO new sign-ins, at least one matched authenticated "
    "configured library call and at least one completed anonymous redirect "
    "envelope AFTER the verified predecessor PID exit boundary. NOT "
    "observed and NOT claimed: the credential storage format, other "
    "provider accounts, device-wide transport or egress, and the app's "
    "unclassified configured-origin requests (recorded as 'unexpected', "
    "never counted)."
)

# D01.1 register row, kept explicit: every requirement is either asserted by
# this driver with its OWN evidence, or open with its stated prerequisite.
# Open rows are never claimed as covered. A STRING `executable` value names
# a gated lane: the row is asserted only when that lane is enabled for the
# run (retention_requirements receives the enabled lanes), and otherwise
# stays open with its prerequisite — register honesty is never traded for
# an absent fixture.
D01_1_RETENTION_REQUIREMENTS = (
    {
        "id": "shelf_order",
        "surface": "Settings › Home shelves",
        "requirement": "Persisted shelf order preserved across the in-place "
                       "upgrade: the observable persisted HEAD (the unique "
                       "disabled 'Move up' container) and the head-precedes "
                       "relationship of 'Continue listening' / 'Recommended "
                       "for you' is seeded with ONE verified move on the "
                       "predecessor and read back unchanged after the "
                       "upgrade, through the REAL Settings › Home shelves "
                       "move controls only (the displayed labels never "
                       "move). The whole stored order is NOT claimed; "
                       "populated Home shelf rendering is NOT claimed "
                       "(existing shelf behavior is separately covered by "
                       "the shelf E2E).",
        "executable": True,
        "evidence_controls": ("home_shelf_order",),
    },
    {
        "id": "follows",
        "surface": "Series follows",
        "requirement": "Follow state preserved across the in-place upgrade",
        "executable": False,
        "prerequisite": "needs following a series through the UI on the "
                        "predecessor (catalogue fixture); lands with its "
                        "D01.1 family",
    },
    {
        "id": "progress",
        "surface": "Playback progress",
        "requirement": "Playback position preserved across the in-place upgrade",
        "executable": False,
        "prerequisite": "needs a started playback with a real recording "
                        "(network + audio fixture); lands with its D01.1 family",
    },
    {
        "id": "saved_searches",
        "surface": "Library › Saved searches",
        "requirement": "Saved searches preserved across the in-place upgrade: "
                       "ONE synthetic saved search (distinct name and query) "
                       "is saved through the REAL route on the predecessor "
                       "from a verified EMPTY Saved searches page (typed "
                       "nonblank query, 'Save search', the dialog's default "
                       "name replaced, ONE Save) and its row — the name and "
                       "query summary as the SAME row's text siblings — is "
                       "read back unchanged after the upgrade via "
                       "Library › Saved WITHOUT saving or editing on the "
                       "candidate. A reset (empty page), a detached summary, "
                       "a substring-only name, a changed name/query or a "
                       "duplicate row fails. The stored Room row encoding, "
                       "pin state and query filters are NOT claimed.",
        "executable": True,
        "evidence_controls": ("saved_search",),
    },
    {
        "id": "credentials_scope",
        "surface": "Settings › Audiobookshelf account",
        "requirement": "Credential scope preserved and not widened by the "
                       "upgrade: ONE synthetic Audiobookshelf account is "
                       "connected through the REAL Settings form against "
                       "the loopback credential fixture (nested-label "
                       "fields asserted with observed focus and emptiness "
                       "before typing; ONE Connect tap), and after the "
                       "in-place upgrade the SAME 'Connected to' endpoint "
                       "reads back with NO editable credential fields, "
                       "ZERO new sign-ins, and both controlled exchanges "
                       "(matched authenticated GET /api/libraries on the "
                       "configured authority and the completed anonymous "
                       "redirect envelope on the other loopback authority) "
                       "observed AFTER the verified predecessor PID exit "
                       "boundary. Any Authorization on the other authority "
                       "fails as a widened scope. The credential storage "
                       "format, other provider accounts and device-wide "
                       "transport are NOT claimed.",
        "executable": CREDENTIAL_FIXTURE_LANE,
        "evidence_controls": ("credentials_scope",),
        "prerequisite": "needs the loopback credential fixture lane enabled "
                        "(manifest credential_fixture.enabled) so the "
                        "Audiobookshelf account can be seeded against the "
                        "host-side loopback listener; without the fixture "
                        "the row stays open and is never claimed",
    },
    {
        "id": "exclusions",
        "surface": "Settings source toggles",
        "requirement": "Seeded source exclusions persist: Internet Archive off, "
                       "Книга в Ухе on, read back through the UI after upgrade",
        "executable": True,
        "evidence_controls": ("source:internet_archive", "source:knigavuhe"),
    },
    {
        "id": "mixed_setting",
        "surface": "Settings discovery preference",
        "requirement": "The real mixed recommendation preference persists: "
                       "includeExternalInRecommendations ('Include external "
                       "titles in For you', default off) seeded on and read "
                       "back after upgrade, independently of the source toggles",
        "executable": True,
        "evidence_controls": ("setting:include_external_in_recs",),
    },
    {
        "id": "old_book_work_links",
        "surface": "Imported library links",
        "requirement": "Old book/work links preserved across the in-place upgrade",
        "executable": False,
        "prerequisite": "needs an imported library fixture (D05/D06 journeys) "
                        "seeded on the predecessor; lands with its D01.1 family",
    },
)


class Refused(Exception):
    """The run cannot start; nothing has been touched."""


class CheckFailed(Exception):
    """A mid-run check failed; the run stops and records the failure."""


class AmbiguousSwitch(CheckFailed):
    """A row's switch could not be bound exactly (neighbor tie or disagreeing
    overlapping nodes)."""


def _sleep(seconds):
    time.sleep(seconds)


def _now_utc():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_tool(argv, timeout=120):
    """Run a host tool (aapt/apksigner), returning (returncode, combined output)."""
    try:
        proc = subprocess.run(
            argv, capture_output=True, text=True, timeout=timeout, check=False
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        return 127, f"{exc.__class__.__name__}: {exc}"
    return proc.returncode, (proc.stdout or "") + (proc.stderr or "")


def parse_badging(text):
    """Parse `aapt dump badging` output into a small dict (or raise)."""
    match = re.search(
        r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", text
    )
    if not match:
        raise CheckFailed(f"could not parse aapt badging output: {text[:200]!r}")
    return {
        "package": match.group(1),
        "version_code": int(match.group(2)),
        "version_name": match.group(3),
    }


def parse_cert_digests(text):
    """Extract APK signer certificates from numbered and scheme-labelled output."""
    signer_digest = re.compile(
        r"(?:Signer #[1-9][0-9]*|V(?:1|2|3\.0) Signer(?: #[1-9][0-9]*)?:)"
        r" certificate SHA-256 digest: ([0-9a-fA-F]{64})"
    )
    digests = []
    for line in text.splitlines():
        if "certificate SHA-256 digest:" not in line:
            continue
        if re.fullmatch(r"Source Stamp Signer:? certificate SHA-256 digest: [0-9a-fA-F]{64}", line):
            continue
        match = signer_digest.fullmatch(line)
        if not match:
            return []
        digests.append(match.group(1).lower())
    return digests


def parse_dumpsys_package(text):
    """Pull install/update times and version from `dumpsys package <pkg>`."""
    def grab(pattern):
        match = re.search(pattern, text)
        return match.group(1) if match else None

    return {
        "firstInstallTime": grab(r"firstInstallTime=([0-9: -]+)"),
        "lastUpdateTime": grab(r"lastUpdateTime=([0-9: -]+)"),
        "versionCode": grab(r"versionCode=(\d+)"),
        "versionName": grab(r"versionName=([^\\\n]+)"),
    }


def parse_devices(text):
    """Parse `adb devices -l` into [(serial, state)]."""
    entries = []
    for line in text.splitlines():
        line = line.strip()
        if not line or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) >= 2 and not line.startswith("*"):
            entries.append((parts[0], parts[1]))
    return entries


PACKAGE_LINE_RE = re.compile(r"^package:([A-Za-z0-9_][A-Za-z0-9._]*)$")
# Android qualifier strings arrive FUSED with hyphens in the measured
# `am get-config` output: `mcc310-mnc260-en-rUS-ldltr-sw411dp-...-v35`.
# The locale part is the language (2-3 lowercase letters) optionally
# followed by `-r<REGION>`; mcc/mnc are digits-suffixed parts.
LANGUAGE_PART_RE = re.compile(r"[a-z]{2,3}")
MCC_PART_RE = re.compile(r"^mcc(\d+)$")
MNC_PART_RE = re.compile(r"^mnc(\d+)$")
# Android configuration qualifier words that are NOT languages; a token at
# the locale position carrying one of these refuses the derivation.
NON_LOCALE_QUALIFIER_WORDS = frozenset({
    "abi", "car", "desk", "television", "watch", "appliance", "vrheadset",
    "night", "notnight", "day", "round", "notround", "long", "notlong",
    "small", "normal", "large", "xlarge", "keyshidden", "keyssoft",
    "navhidden", "navexposed", "nonav", "dpad", "trackball", "wheel",
})


def parse_package_list(text, package):
    """Exact package-line parse of `pm list packages` output: a line counts
    ONLY when it is exactly `package:<package>` (the device-side filter is
    substring-based, so `package:org.readaloud.app.debug` can appear and must
    never satisfy our probe). Returns the matched lines. Raises CheckFailed
    on malformed output; presence is never inferred from malformed text."""
    matched = []
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        match = PACKAGE_LINE_RE.match(line)
        if match is None:
            raise CheckFailed(
                f"malformed `pm list packages` output line {raw_line!r}; "
                f"presence is never inferred from malformed text"
            )
        if match.group(1) == package:
            matched.append(line)
    if len(matched) > 1:
        raise CheckFailed(
            f"package {package!r} listed {len(matched)} times in `pm list packages` "
            f"output {matched}; refusing ambiguous presence"
        )
    return matched


class Adb:
    """adb wrapper: always targets the explicitly selected serial and refuses
    destructive commands before they reach adb. Every argv is appended to the
    invocation's adb-audit.jsonl for audit."""

    def __init__(self, adb_bin, serial, audit_path):
        if not serial:
            raise Refused("internal: Adb constructed without a serial")
        self.adb_bin = adb_bin
        self.serial = serial
        self.audit_path = audit_path
        self.issued = []

    def _guard(self, argv):
        joined = " ".join(argv)
        for pattern in FORBIDDEN_ADB_PATTERNS:
            if re.search(pattern, joined):
                raise Refused(
                    f"driver attempted a forbidden adb command ({pattern}): {joined!r}"
                )
        # client verbs parse on the host, before any -s flag: adb backup /
        # adb restore would read device data, adb uninstall/clear/wipe would
        # destroy it — the first verb token decides.
        body = argv[3:] if len(argv) > 3 and argv[1] == "-s" else argv[1:]
        if body and body[0] in FORBIDDEN_CLIENT_VERBS:
            raise Refused(
                f"driver attempted a forbidden adb client verb ({body[0]!r})"
            )

    def _audit(self, argv):
        self.issued.append(argv)
        with open(self.audit_path, "a", encoding="utf-8") as handle:
            handle.write(json.dumps(argv) + "\n")

    def list_devices(self):
        """Host-side inventory (`adb devices -l`); never targets a device, so
        it is the one adb call allowed without -s. Still audited and guarded."""
        argv = [self.adb_bin, "devices", "-l"]
        self._guard(argv)
        self._audit(argv)
        try:
            proc = subprocess.run(
                argv, capture_output=True, text=True, timeout=60, check=False
            )
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise CheckFailed(f"adb devices -l failed: {exc}") from exc
        return proc.returncode, (proc.stdout or "").strip()

    def raw(self, *args, timeout=120, stdin_bytes=None, strip_output=True):
        """Low-level adb invocation of NON-shell verbs; the argv is sent
        verbatim (adb parses client-side options itself). `strip_output=False`
        preserves the WIRE bytes of stdout (leading/trailing newlines) for
        callers that must parse the measured wire grammar — e.g.
        `reverse --list`, where an EMPTY table is empty output and a
        populated table is newline-terminated rows."""
        argv = [self.adb_bin, "-s", self.serial] + list(args)
        self._guard(argv)
        self._audit(argv)
        try:
            if stdin_bytes is None:
                proc = subprocess.run(
                    argv, capture_output=True, text=True, timeout=timeout, check=False
                )
                stdout, stderr = proc.stdout or "", proc.stderr or ""
            else:
                # Byte-bound invocation: the exact bytes handed to adb are the
                # bytes this caller hashed; adb never reopens a pathname.
                proc = subprocess.run(
                    argv, capture_output=True, timeout=timeout, check=False,
                    input=stdin_bytes,
                )
                stdout = (proc.stdout or b"").decode("utf-8", "replace")
                stderr = (proc.stderr or b"").decode("utf-8", "replace")
        except UnicodeDecodeError:
            raise CheckFailed(f"adb {args[0]} returned undecodable output") from None
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise CheckFailed(f"adb invocation failed: {argv[2:]}: {exc}") from exc
        if strip_output:
            stdout, stderr = stdout.strip(), stderr.strip()
        return proc.returncode, stdout, stderr

    def shell_command(self, args, timeout=120, stdin_bytes=None, disable_pty=False):
        """Run a REMOTE shell command with arguments QUOTED for the device
        shell: adb concatenates its remote-shell argv with spaces and the
        device shell re-splits them, so an argument like a `date` format or a
        `logcat -T` timestamp containing spaces MUST arrive quoted —
        `shlex.join` produces that quoting and the fixture models adb's
        join-and-reparse on the other side. Binary stdin (`pm install`) is
        unaffected by quoting and requires `-T` (no pty) so the bytes reach
        the device unmodified."""
        command = shlex.join([str(a) for a in args])
        argv = [self.adb_bin, "-s", self.serial, "shell"]
        if disable_pty:
            argv.append("-T")
        argv.append(command)
        rc, out, err = self.raw(*argv[3:], timeout=timeout, stdin_bytes=stdin_bytes)
        # raw() already built argv WITHOUT "shell"; rebuild for clarity in
        # errors — rc/out/err already captured above.
        if stdin_bytes is None and rc != 0:
            raise CheckFailed(
                f"adb shell {command} failed rc={rc}: {err or out}"
            )
        return rc, out, err

    def shell(self, *args, timeout=120):
        rc, out, _err = self.shell_command(list(args), timeout=timeout)
        return out

    def shell_secret(self, command, timeout=120):
        """Run a remote shell command whose TEXT arrives via STDIN
        (`adb shell -T` with the command piped, exactly like the proven
        diagnostic). Secret-bearing values — the synthetic credential-field
        input — therefore NEVER appear in host argv or in the audit log,
        including on failure paths: the audit records a redacted marker
        only, and on ANY failure the raised message carries ONLY the exit
        code and the exception class — the ENTIRE command output is
        redacted (a remote echo of the typed value can never leak). The
        secret channel returns NO output at all. The command is still
        GUARDED on its true text before any adb contact."""
        argv = [self.adb_bin, "-s", self.serial, "shell", "-T"]
        self._guard(argv + [command])
        self._audit(argv + ["<redacted: command piped via stdin>"])
        try:
            proc = subprocess.run(
                argv, input=(command + "\n").encode("utf-8"),
                capture_output=True, timeout=timeout, check=False,
            )
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise CheckFailed(
                f"adb shell (stdin, redacted) failed rc=none "
                f"({type(exc).__name__}); output redacted"
            ) from exc
        if proc.returncode != 0:
            raise CheckFailed(
                f"adb shell (stdin, redacted) failed "
                f"rc={proc.returncode}; output redacted"
            )
        return None

    def shell_status(self, command, timeout=120):
        """A remote shell command whose NON-ZERO exit is meaningful (e.g.
        `pidof` exits non-zero when the process is gone): returns
        (rc, stdout) WITHOUT raising. Guarded and audited like every call —
        the command carries no secrets."""
        rc, out, _err = self.shell_status_full(command, timeout=timeout)
        return rc, out.strip()

    def shell_status_full(self, command, timeout=120):
        """`shell_status` INCLUDING stderr: an affirmative PID proof needs
        rc AND stdout AND stderr (nonempty stderr on rc=1 with empty stdout
        still means NO proof)."""
        argv = [self.adb_bin, "-s", self.serial, "shell", "-T", command]
        self._guard(argv)
        self._audit(argv)
        try:
            proc = subprocess.run(
                argv, capture_output=True, text=True, timeout=timeout,
                check=False,
            )
        except UnicodeDecodeError:
            raise CheckFailed("adb shell status returned undecodable output") from None
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise CheckFailed(f"adb shell {command} failed: {exc}") from exc
        return proc.returncode, proc.stdout or "", proc.stderr or ""

    def getprop(self, name):
        return self.shell("getprop", name)


# ---------------------------------------------------------------------------
# uiautomator dump parsing (same approach as scripts/smoke-test-release.sh)
# ---------------------------------------------------------------------------

def _attr_regex(label):
    return r'text="' + re.escape(label) + r'"'


def find_label_bounds(xml, label):
    """The label node's (y1, y2), or None when the row is not composed."""
    match = re.search(
        _attr_regex(label) + r'[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml
    )
    return None if not match else (int(match.group(2)), int(match.group(4)))


def find_label_center(xml, label):
    bounds = find_label_bounds(xml, label)
    return None if bounds is None else (bounds[0] + bounds[1]) // 2


def find_desc_center(xml, desc):
    match = re.search(
        r'content-desc="' + re.escape(desc) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',
        xml,
    )
    if not match:
        return None
    return (int(match.group(1)) + int(match.group(3))) // 2, \
           (int(match.group(2)) + int(match.group(4))) // 2


def find_text_center(xml, text):
    """Vertical center of a text node (used for bottom-tab presence checks)."""
    bounds = find_label_bounds(xml, text)
    return None if bounds is None else (bounds[0] + bounds[1]) // 2


def _right_edge_switches(xml):
    """Right-edge toggle controls, as (cx, cy, checked). TWO accepted
    signatures, both from real devices: the platform Switch
    (`android.widget.Switch`) and the actual Compose switch seen on API 35
    (`android.view.View` with checkable=true AND clickable=true, rendered
    with child android.view.View nodes). A CheckBox is a DIFFERENT control
    and is never bound or read; a View that is checkable but not clickable
    is likewise not a toggle."""
    found = []
    for node in re.findall(r"<node[^>]*>", xml):
        if 'checkable="true"' not in node:
            continue
        cls_match = re.search(r'class="([^"]*)"', node)
        cls = cls_match.group(1) if cls_match else ""
        if cls.endswith(".Switch"):
            pass  # platform switch
        elif cls == "android.view.View" and 'clickable="true"' in node:
            pass  # Compose switch signature (real API 35 dump)
        else:
            continue  # CheckBox and every other class: never a row toggle
        bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if not bounds:
            continue
        cx, cy = (int(bounds.group(1)) + int(bounds.group(3))) // 2, \
                 (int(bounds.group(2)) + int(bounds.group(4))) // 2
        if cx < SWITCH_MIN_CENTER_X:
            continue
        found.append((cx, cy, 'checked="true"' in node))
    return found


SEED_CONTROL_DESCRIPTIONS = {
    # Exact 0.8.3 strings.xml values (row identity: SourceToggleRow renders
    # Column(title[, description]) with the switch centered on that block).
    "Книга в Ухе": "Opt-in source; off by default",
    INCLUDE_EXTERNAL_LABEL: "For you may also show titles that need another "
                            "service to play. Off by default.",
}


def row_bounds(xml, label, description=None):
    """ACTUAL SourceToggleRow semantics: the vertical span of the row's own
    content — the exact title text bounds, unioned with the EXACT known
    description when the row declares one (real rows render
    Column(title[, description]) with the switch centered on that block).
    Generic adjacent text never extends the row: only a node whose text is
    EXACTLY the known description, immediately below the title, does. A
    checkable control whose center lies outside the row's span is in a
    different row and is never bound or read. Ambiguity declines instead of
    guessing (multiple description matches, or a known description that is
    not adjacent to its title)."""
    bounds = find_label_bounds(xml, label)
    if bounds is None:
        return None
    y1, y2 = bounds
    if not description:
        return y1, y2
    # The description is paired LOCAL to this row: only a node with the
    # EXACT description text immediately below THIS title extends the row.
    # Other rows sharing the same description text (four real source rows
    # read "Opt-in source; off by default") are local to THEIR titles and
    # never affect this binding.
    adjacent = []
    for match in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        if match.group(1) != description:
            continue
        ny1, ny2 = int(match.group(3)), int(match.group(5))
        if y2 - 2 <= ny1 <= y2 + DESCRIPTION_JOIN_GAP_PX and ny2 > y2:
            adjacent.append((ny1, ny2))
    if len(adjacent) != 1:
        raise AmbiguousSwitch(
            f"row identity for {label!r} is ambiguous: the known description "
            f"{description!r} must appear exactly once IMMEDIATELY below this "
            f"title (found {len(adjacent)} adjacent); duplicate descriptions "
            f"in other rows are irrelevant, and a missing or doubled local "
            f"description refuses the binding"
        )
    return y1, max(y2, adjacent[0][1])


def switch_candidates(xml, label, description=None):
    """The label row's own switches: right-edge checkable nodes whose CENTER
    sits within the row's own span. A neighbor row's switch — or an unrelated
    checkbox just outside the row — can never be picked or read."""
    bounds = row_bounds(xml, label, description)
    if bounds is None:
        return []
    lo, hi = bounds
    cands = [c for c in _right_edge_switches(xml) if lo <= c[1] <= hi]
    center = (lo + hi) // 2
    cands.sort(key=lambda c: abs(c[1] - center))
    return cands


def _resolve_switch_winner(xml, label, purpose, description=None):
    """Bind THE row's switch exactly: nearest candidate to the row center;
    a near-tie with a runner-up is ambiguous; overlapping duplicates must
    agree about their checked state. Returns (cx, cy, checked) or None."""
    cands = switch_candidates(xml, label, description)
    if not cands:
        return None
    winner = cands[0]
    # Exact-node agreement first: overlapping duplicate nodes are the same
    # physical switch and must agree about their checked state.
    agreeing = [c[2] for c in cands
                if abs(c[0] - winner[0]) <= SWITCH_COINCIDE_PX
                and abs(c[1] - winner[1]) <= SWITCH_COINCIDE_PX]
    if len(set(agreeing)) > 1:
        raise AmbiguousSwitch(
            f"switch for {label!r} ({purpose}): overlapping nodes disagree about "
            f"their checked state {agreeing}; refusing to tap or read a guess"
        )
    if len(cands) > 1:
        bounds = row_bounds(xml, label, description)
        center = (bounds[0] + bounds[1]) // 2
        best_distance = abs(winner[1] - center)
        runner_up = abs(cands[1][1] - center)
        if runner_up - best_distance < SWITCH_AMBIGUITY_MARGIN_PX:
            raise AmbiguousSwitch(
                f"switch for {label!r} ({purpose}) is neighbor-ambiguous: candidates "
                f"at dy={best_distance} and dy={runner_up} differ by less than "
                f"{SWITCH_AMBIGUITY_MARGIN_PX}px; refusing to tap or read a guess"
            )
    return winner


def switch_for_label(xml, label, description=None):
    """Exact tap binding: the row's own switch, or None when absent.
    Raises AmbiguousSwitch instead of guessing."""
    winner = _resolve_switch_winner(xml, label, "tap", description)
    return None if winner is None else (winner[0], winner[1])


def read_switch_exact(xml, label, description=None):
    """Exact read binding: the checked state of THE row's own switch only.
    Returns 'true'/'false', or None when the row or its switch is absent.
    A checked neighbor row — or an unrelated checkbox outside the row — can
    never satisfy this read. Raises AmbiguousSwitch instead of guessing."""
    winner = _resolve_switch_winner(xml, label, "read", description)
    if winner is None:
        return None
    return "true" if winner[2] else "false"


# ---------------------------------------------------------------------------
# Settings › Home shelves parsing (D01.1 shelf_order; grounded in the frozen
# stock signed 0.8.3 dump). The flat regex helpers above cannot express the
# move-button structure: the CLICKABLE container carries the enabled flag
# while the 'Move up'/'Move down' content-desc lives on a NON-clickable child
# (the child reads enabled="true" even when the whole button is disabled —
# a faded icon alone is never an enabled button). The dump is therefore
# parsed as real XML with geometric containment.
# ---------------------------------------------------------------------------

def _parse_ui_xml(xml):
    try:
        return ET.fromstring(xml)
    except ET.ParseError as exc:
        raise CheckFailed(f"uiautomator dump is not parseable XML: {exc}") from exc


def _bounds_of(node):
    """FULLMATCHED positive bounds only: `re.match` accepted prefixes and a
    zero/negative extent would silently distort every geometric rule below
    (containment, same-row, right-of-label-column), so a malformed bounds
    attribute returns None and every caller refuses fail-closed."""
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
                         node.get("bounds", ""))
    if not match:
        return None
    x1, y1, x2, y2 = (int(match.group(i)) for i in (1, 2, 3, 4))
    if x2 <= x1 or y2 <= y1:
        return None
    return x1, y1, x2, y2


def shelf_move_controls(xml):
    """Bind each move icon to its nearest clickable XML ancestor.

    The container supplies enabled state and tap bounds. Unrelated views,
    including clipped views with zero-area bounds, cannot own a move. XML
    siblings remain distinct candidates even when their bounds overlap.
    """
    root = _parse_ui_xml(xml)
    parents = {child: node for node in root.iter() for child in node}
    controls = {}
    for icon in root.iter("node"):
        desc = icon.get("content-desc")
        if desc not in SHELF_MOVE_DESCS:
            continue
        node = parents.get(icon)
        while node is not None and node.get("clickable") != "true":
            node = parents.get(node)
        if node is None:
            raise CheckFailed(f"{desc!r} has no clickable XML ancestor")
        if node in controls:
            raise AmbiguousSwitch("a clickable container owns multiple move descriptions")
        bounds = _bounds_of(node)
        inner = _bounds_of(icon)
        if bounds is None or inner is None:
            raise CheckFailed(
                f"{desc!r} has malformed or non-positive move control or icon bounds: "
                f"{node.get('bounds')!r}, {icon.get('bounds')!r}"
            )
        x1, y1, x2, y2 = bounds
        if not (x1 <= inner[0] and inner[2] <= x2
                and y1 <= inner[1] and inner[3] <= y2):
            raise CheckFailed(f"{desc!r} icon bounds fall outside its clickable XML ancestor")
        enabled = node.get("enabled")
        if enabled not in ("true", "false"):
            raise CheckFailed(f"{desc!r} container has invalid enabled state {enabled!r}")
        controls[node] = {
            "desc": desc,
            "enabled": enabled == "true",
            "x1": x1, "y1": y1, "x2": x2, "y2": y2,
            "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2,
            "desc_bounds": inner,
        }
    return list(controls.values())


def shelf_rows(xml):
    """The visible Home shelves rows from ONE complete dump, in on-screen
    order. The section must be bracketed by the 'Home shelves' header and
    the 'Restore defaults' control, each present EXACTLY once. A row is a
    label strictly between them; its move controls are the qualifying
    clickable containers whose vertical span OVERLAPS the label's own span
    AND whose left edge sits at or RIGHT of the label column's right edge —
    the dump's own coordinates, never hard-coded pixels. A container whose
    left edge reaches INTO the label column is an inflated parent or a
    foreign box (the measured altered shape [0,835][893,967] starts at x=0,
    far left of the label column's right edge 629) and is rejected, never
    bound, tapped or read. A control is bound only to a row it
    geometrically overlaps — never to a neighboring row. Refuses — instead
    of guessing — when the section is absent or not fully composed, when a
    rejected container overlaps a row with no accepted control behind it,
    when a control overlaps two rows or two controls of one direction
    overlap one row, when a row misses either direction (no fallback to the
    neighbor's control), or when a move control binds no row at all. Row
    dicts carry {label, x1, y1, x2, y2, up, down} with up/down =
    {enabled, cx, cy}."""
    root = _parse_ui_xml(xml)

    def unique_text_node(label):
        matches = [e for e in root.iter("node") if e.get("text") == label]
        if len(matches) != 1:
            return None
        return _bounds_of(matches[0])

    header = unique_text_node(SHELF_SECTION_HEADER)
    restore = unique_text_node(SHELF_RESTORE_MARKER)
    if not header or not restore or not (header[3] <= restore[1]):
        raise CheckFailed(
            "the Home shelves section is not fully composed in one dump "
            f"({SHELF_SECTION_HEADER!r} header and {SHELF_RESTORE_MARKER!r} "
            f"control must both be present exactly once, header above "
            f"restore; got header={header}, restore={restore})"
        )
    controls = shelf_move_controls(xml)
    labels = []
    for node in root.iter("node"):
        text = node.get("text")
        if not text or text in (SHELF_SECTION_HEADER, SHELF_RESTORE_MARKER):
            continue
        bounds = _bounds_of(node)
        if bounds and header[3] <= bounds[1] and bounds[3] <= restore[1]:
            labels.append((text, bounds))
    rows = []
    for label, (lx1, ly1, lx2, ly2) in labels:
        row = {"label": label, "x1": lx1, "y1": ly1, "x2": lx2, "y2": ly2,
               "up": None, "down": None}
        rejected = []
        for control in controls:
            if not (ly1 < control["y2"] and control["y1"] < ly2):
                continue  # different row: a neighbor control is never bound
            if control["x1"] < lx2:
                # Reaches INTO the label column: an inflated parent or a
                # foreign box. The real move containers sit at or right of
                # the label column in every measured capture.
                rejected.append(control)
                continue
            key = "up" if control["desc"] == SHELF_MOVE_UP_DESC else "down"
            if row[key] is not None:
                raise AmbiguousSwitch(
                    f"shelf row {label!r} binds two {control['desc']!r} "
                    f"controls (bounds y {control['y1']}..{control['y2']}); "
                    f"refusing to tap or read a guess"
                )
            row[key] = control
            control["bound_rows"] = control.get("bound_rows", 0) + 1
        for direction in SHELF_MOVE_DESCS:
            key = "up" if direction == SHELF_MOVE_UP_DESC else "down"
            if row[key] is not None:
                continue
            detail = ""
            bad = [c for c in rejected if c["desc"] == direction]
            if bad:
                shown = ", ".join(
                    f"[{c['x1']},{c['y1']}][{c['x2']},{c['y2']}]"
                    for c in bad)
                detail = (
                    f"; rejecting the inflated parent / foreign box at "
                    f"{shown} whose left edge reaches into the label column "
                    f"(right edge {lx2})"
                )
            raise CheckFailed(
                f"shelf row {label!r} has no bound {direction!r} control of "
                f"its own{detail}; refusing to fall back to a neighboring "
                f"row's control or to tap a rejected box"
            )
        up, down = row["up"], row["down"]
        if up["x2"] > down["x1"]:
            raise AmbiguousSwitch(
                f"shelf row {label!r} has overlapping or reversed move controls"
            )
        if not all(ly1 <= control["cy"] < ly2 for control in (up, down)):
            raise AmbiguousSwitch(
                f"shelf row {label!r} has a move tap outside its own label's vertical band"
            )
        rows.append(row)
    for control in controls:
        if control.get("bound_rows", 0) != 1:
            raise AmbiguousSwitch(
                f"{control['desc']!r} control at bounds "
                f"[{control['x1']},{control['y1']}][{control['x2']},{control['y2']}] "
                f"binds {control.get('bound_rows', 0)} label rows (exactly one "
                f"required); refusing to tap or read a guess"
            )
    rows.sort(key=lambda r: r["y1"])
    return rows


def shelf_display_shape(rows):
    """The STATIC display shape: the six on-screen labels in the measured
    FIXED order (SettingsScreen.kt iterates SHELF_PREF_TYPES in that order;
    the displayed labels never move, only the enabled flags change). The
    sequence must equal SHELF_LABELS_DISPLAY exactly — a reordered static
    list, a different label, a missing row, or a duplicate label anywhere
    other than the three measured 'New releases' positions refuses."""
    labels = tuple(row["label"] for row in rows)
    if labels != SHELF_LABELS_DISPLAY:
        raise CheckFailed(
            "the Home shelves static display order does not match the "
            f"measured fixed screen order {list(SHELF_LABELS_DISPLAY)!r}: "
            f"got {list(labels)!r}. The screen renders SHELF_PREF_TYPES in "
            "a fixed display order and only the move controls' enabled "
            "states move — a reordered, missing, extra, or differently "
            "labeled row is never asserted from"
        )
    return list(labels)


def shelf_unique_row(rows, label):
    """The ONE row carrying a stock-unique label. The duplicate
    'New releases' rows are never addressable by label; a label that is
    not unique (or absent) refuses."""
    mine = [row for row in rows if row["label"] == label]
    if len(mine) != 1:
        raise CheckFailed(
            f"shelf row {label!r} appears {len(mine)} times in the Home "
            f"shelves section (expected exactly once); a duplicate label "
            f"never identifies a row (visible order: "
            f"{[row['label'] for row in rows]!r})"
        )
    return mine[0]


def shelf_head_observation(rows):
    """The OBSERVABLE persisted-order head from the move controls' container
    enabled flags. Exactly ONE row must read a disabled 'Move up' container
    (the screen enables 'Move up' only for persisted index > 0, so the
    disabled one is the FIRST shelf of the persisted order); zero or two+
    disabled rows refuse — a conflicting/ambiguous enabled signature is
    never read as an order. The head's own 'Move down' must read ENABLED:
    a shelf MISSING from the persisted order renders index -1 and BOTH
    controls disabled (SettingsScreen.kt: `index > 0` and
    `index in 0 until lastIndex`), which is refused, never read as a head.
    Returns {head_label, labels, head, rows} with rows carrying the
    positional enabled truth."""
    disabled = [row for row in rows if not row["up"]["enabled"]]
    if len(disabled) != 1:
        states = [f"{row['label']!r}:up={'on' if row['up']['enabled'] else 'OFF'}"
                  for row in rows]
        raise CheckFailed(
            f"expected exactly ONE Home shelves row whose 'Move up' "
            f"container reads disabled (the persisted-order head), got "
            f"{len(disabled)}: {states}. A missing or ambiguous disabled "
            f"state is never resolved into an order"
        )
    head = disabled[0]
    if not head["down"]["enabled"]:
        raise CheckFailed(
            f"the unique disabled 'Move up' row {head['label']!r} ALSO "
            f"reads a disabled 'Move down' container: that is the "
            f"index -1 signature of a shelf MISSING from the persisted "
            f"order (both controls disabled), not a head — refusing to "
            f"read it as the persisted first shelf"
        )
    return {
        "head_label": head["label"],
        "labels": [row["label"] for row in rows],
        "head": {"up_enabled": head["up"]["enabled"],
                 "down_enabled": head["down"]["enabled"],
                 "bounds": [head["up"]["x1"], head["up"]["y1"],
                            head["up"]["x2"], head["up"]["y2"]]},
        "rows": [
            {"label": row["label"],
             "up_enabled": row["up"]["enabled"],
             "down_enabled": row["down"]["enabled"]}
            for row in rows
        ],
    }


def shelf_move_binding(xml, label, direction):
    """The tap binding for ONE row's own move control: the row's bound
    control for `direction` ('up'/'down'), which must be an ENABLED,
    CLICKABLE container — a disabled (faded) control is refused even when
    its icon child reads enabled. Returns (cx, cy); raises when the row or
    control is absent, ambiguous, or disabled."""
    if direction not in ("up", "down"):
        raise CheckFailed(f"unknown move direction {direction!r}")
    rows = shelf_rows(xml)
    mine = [row for row in rows if row["label"] == label]
    if len(mine) != 1:
        raise CheckFailed(
            f"shelf row {label!r} appears {len(mine)} times; a duplicate "
            f"label never identifies a row"
        )
    control = mine[0][direction]
    if control is None:
        raise CheckFailed(
            f"shelf row {label!r} has no bound {direction} control"
        )
    if not control["enabled"]:
        raise CheckFailed(
            f"the {control['desc']!r} control of shelf row {label!r} is "
            f"DISABLED (clickable container enabled=false); a faded icon is "
            f"not an enabled button and is never tapped"
        )
    return control["cx"], control["cy"]


# ---------------------------------------------------------------------------
# Library › Saved searches parsing (D01.1 saved_searches; grounded in the
# REAL signed API-29 captures of BOTH builds). Like the shelf move controls,
# the route controls cannot be bound by the flat regex helpers: the REAL
# Compose screens render their text/content-desc on NON-clickable nodes
# inside an enabled CLICKABLE container ("Save search" desc [838,138][904,204]
# inside [805,105][937,237], "Close search" inside [662,105][794,237], the
# toolbar "Back" inside [11,105][143,237], the "Saved" tab text inside
# [538,391][709,523], the bottom-tab texts inside the measured tab bar
# containers), while an EditText is itself the clickable, editable target.
# The dump is therefore parsed as real XML with ancestry binding and
# geometric containment, exactly like shelf_move_controls.
# ---------------------------------------------------------------------------

def _saved_bounds(node, role, allow_clipped=False):
    """Bounds of `node` with fail-closed validation: must fullmatch with
    positive extent on both axes. Only fully parsed zero-area competitors
    can be skipped because they cannot intersect a tap point."""
    raw = node.get("bounds")
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", raw or "")
    if not match:
        raise CheckFailed(
            f"a {role} has malformed bounds={raw!r}; refusing to reason "
            "geometrically about a partially parsed node"
        )
    x1, y1, x2, y2 = (int(part) for part in match.groups())
    if allow_clipped and x1 <= x2 and y1 <= y2:
        return x1, y1, x2, y2
    if not (x1 < x2 and y1 < y2):
        raise CheckFailed(
            f"a {role} has non-positive bounds={raw!r}; refusing to bind "
            "from a clipped or empty node"
        )
    return x1, y1, x2, y2


def _inside(outer, inner):
    """Strict geometric containment (inner within outer, edges allowed)."""
    return (outer[0] <= inner[0] and inner[2] <= outer[2]
            and outer[1] <= inner[1] and inner[3] <= outer[3])


def tappable_center(xml, text=None, desc=None, editable=False, dialog=False):
    """Bind an exact label to its nearest clickable XML owner.

    A clickable node can own its own label. For editable bindings, only
    the enabled, clickable EditText can own the label. The tap must lie outside
    other clickable views that are not ancestors of that owner. Dialog
    bindings are restricted to owners contained by the validated panel.
    """
    if (text is None) == (desc is None):
        raise CheckFailed("bind by exactly one of text= / desc=")
    key, wanted = ("text", text) if text is not None else ("content-desc", desc)
    root = _parse_ui_xml(xml)
    parents = {child: node for node in root.iter() for child in node}
    if dialog:
        form = _saved_dialog_form(root, parents)
        if form is None:
            return None
        _, _, scope, scope_bounds = form
    else:
        scope = root
    scoped_nodes = set(scope.iter("node"))
    owners = {}
    for label in scope.iter("node"):
        if label.get(key) != wanted:
            continue
        is_edit = (label.get("class") == "android.widget.EditText")
        if editable and not is_edit:
            continue
        owner = label
        if not editable:
            while owner is not None and owner.tag == "node":
                clickable = owner.get("clickable")
                if clickable not in ("true", "false"):
                    raise CheckFailed(f"the owner of {wanted!r} has invalid clickable state {clickable!r}")
                if clickable == "true":
                    break
                owner = parents.get(owner)
        if owner is None or owner.tag != "node":
            continue
        if editable:
            _saved_editable_bounds(owner, "editable field")
        bounds = _saved_bounds(owner, f"{wanted!r} control container")
        if dialog and (owner is scope or owner not in scoped_nodes or not _inside(scope_bounds, bounds)):
            raise CheckFailed(f"the {wanted!r} clickable owner falls outside the validated save dialog panel")
        inner = _saved_bounds(label, f"{wanted!r} node")
        if not _inside(bounds, inner):
            raise CheckFailed(f"the {wanted!r} label falls outside its nearest clickable owner")
        enabled = owner.get("enabled")
        if enabled not in ("true", "false"):
            raise CheckFailed(f"the {wanted!r} control has invalid enabled state {enabled!r}")
        if enabled == "false":
            raise CheckFailed(f"the {wanted!r} control at bounds {bounds} is DISABLED")
        owners[owner] = bounds
    if not owners:
        return None
    if len(owners) > 1:
        raise AmbiguousSwitch(f"{wanted!r} binds to {len(owners)} distinct clickable containers")
    owner, (x1, y1, x2, y2) = next(iter(owners.items()))
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    enclosing = {owner}
    parent = parents.get(owner)
    while parent is not None:
        enclosing.add(parent)
        parent = parents.get(parent)
    for node in root.iter("node"):
        if node in enclosing or node.get("clickable") != "true":
            continue
        other = _saved_bounds(node, "competing clickable control", allow_clipped=True)
        if other[0] <= x < other[2] and other[1] <= y < other[3]:
            raise AmbiguousSwitch(
                f"the {wanted!r} tap point overlaps another clickable container at {other}"
            )
    return x, y


def saved_screen_title(xml):
    """The screen title 'Saved searches' as the EXACT text of exactly one
    node; returns its validated bounds, None when absent, and refuses when
    the title text appears more than once."""
    root = _parse_ui_xml(xml)
    nodes = [node for node in root.iter("node")
             if node.get("text") == SAVED_SEARCH_SCREEN_TITLE]
    if not nodes:
        return None
    if len(nodes) > 1:
        raise AmbiguousSwitch(
            f"the screen title {SAVED_SEARCH_SCREEN_TITLE!r} appears "
            f"{len(nodes)} times; refusing to identify the screen from a "
            f"duplicated title"
        )
    return _saved_bounds(nodes[0], "Saved searches title")


def saved_screen_empty_marker(xml):
    """True when the measured empty-state text is the EXACT text of some
    node on the screen (its absence together with zero rows fails the
    journey's structural expectations elsewhere)."""
    root = _parse_ui_xml(xml)
    markers = [node for node in root.iter("node")
               if node.get("text") == SAVED_SEARCH_EMPTY_MARKER]
    if not markers:
        return False
    if len(markers) != 1:
        raise AmbiguousSwitch("the Saved searches page has duplicate empty markers")
    _saved_bounds(markers[0], "saved searches empty marker")
    return True


def require_empty_saved_screen(xml):
    rows = saved_screen_rows(xml)
    if rows or not saved_screen_empty_marker(xml):
        raise CheckFailed(
            f"the Saved searches page is not clean: {len(rows)} saved row(s) "
            f"{[row['texts'] for row in rows]}; the journey requires a verified EMPTY page"
        )


def saved_screen_rows(xml):
    """The structural saved rows, each a node whose DIRECT text children are
    EXACTLY two nonempty text nodes (the measured row renders the name
    above the query summary as siblings) and whose subtree carries ALL four
    measured action descriptions. Returns
    [{node, bounds, texts, name_bounds, query_bounds, actions}] top-first.
    Malformed geometry on any qualifying row refuses fail-closed; a
    two-text node WITHOUT the action set is not a saved row and is never
    counted (and is reported by the diagnosis helpers)."""
    root = _parse_ui_xml(xml)
    rows = []
    for node in root.iter("node"):
        text_nodes = [child for child in node if (child.get("text") or "")]
        if len(text_nodes) != 2:
            continue
        texts = [child.get("text") for child in text_nodes]
        descs = {child.get("content-desc") for child in node.iter("node")}
        expected_descs = set(SAVED_ROW_ACTION_DESCS) - {"Pin to Home"}
        pin_descs = {"Pin to Home", "Unpin from Home"} & descs
        if not expected_descs <= descs or not pin_descs:
            continue
        if len(pin_descs) != 1:
            raise AmbiguousSwitch("a saved row has conflicting pin controls")
        bounds = _saved_bounds(node, "saved row")
        name_b = _saved_bounds(text_nodes[0], "saved row name")
        query_b = _saved_bounds(text_nodes[1], "saved row summary")
        if not _inside(bounds, name_b) or not _inside(bounds, query_b):
            raise CheckFailed("a saved search name or summary falls outside its row bounds")
        if name_b[3] > query_b[1]:
            raise CheckFailed(
                f"a saved row renders its summary {texts[1]!r} ABOVE its "
                f"name {texts[0]!r}; the measured row renders the name "
                f"above the query summary and this shape is never read"
            )
        actions = {}
        for desc in sorted(expected_descs | pin_descs):
            action_nodes = [child for child in node.iter("node")
                            if child.get("content-desc") == desc]
            if len(action_nodes) != 1:
                raise AmbiguousSwitch(
                    f"a saved row carries the action {desc!r} "
                    f"{len(action_nodes)} times; refusing to read a row "
                    f"with duplicated or missing actions"
                )
            action_bounds = _saved_bounds(action_nodes[0], f"{desc!r} icon")
            if not _inside(bounds, action_bounds):
                raise CheckFailed(f"saved search action {desc!r} falls outside its row bounds")
            actions[desc] = action_bounds
        rows.append({"node": node, "bounds": bounds, "texts": tuple(texts),
                     "name_bounds": name_b, "query_bounds": query_b,
                     "actions": actions})
    return rows


def saved_search_row(xml, name, query):
    """THE unique seeded saved row: exactly one structural row whose text
    pair is exactly (name, query), name first. Everything else fails with
    its own precise diagnosis:

    - an empty page (the measured empty marker, zero rows) is reported as
      the seeded row being ABSENT/RESET;
    - a row named `name` carrying a DIFFERENT summary is a summary
      substitution and reports both texts;
    - the query rendered outside the named row is a DETACHED summary and
      never counts (same-row association is required);
    - `name` present only as a SUBSTRING of another text never counts;
    - two or more rows are an unintended duplicate and refuse.
    """
    rows = saved_screen_rows(xml)
    if not rows:
        if saved_screen_empty_marker(xml):
            raise CheckFailed(
                f"the Saved searches page reads EMPTY again "
                f"({SAVED_SEARCH_EMPTY_MARKER!r}): no saved row is present "
                f"at all"
            )
        root = _parse_ui_xml(xml)
        name_nodes = [node for node in root.iter("node")
                      if node.get("text") == name]
        query_nodes = [node for node in root.iter("node")
                       if node.get("text") == query]
        if name_nodes and query_nodes:
            raise CheckFailed(
                f"the name {name!r} and the summary {query!r} both render "
                f"on the page but share NO row: the summary is DETACHED "
                f"from the name and the same-row association never holds "
                f"by proximity"
            )
        if name_nodes or query_nodes:
            missing = name if not name_nodes else query
            raise CheckFailed(
                f"only the {'summary' if not name_nodes else 'name'} "
                f"renders on the page; the {'name' if not name_nodes else 'summary'} "
                f"({missing!r}) is absent and no structural saved row exists"
            )
        substring = [node.get("text") for node in root.iter("node")
                     if node.get("text")
                     and (name in node.get("text") or query in node.get("text"))]
        if substring:
            raise CheckFailed(
                f"the seeded texts appear only as SUBSTRINGS of other texts "
                f"{substring!r}; an exact same-row pair is required and a "
                f"substring anywhere never counts"
            )
        raise CheckFailed(
            "the Saved searches page carries no structural saved row and "
            f"not even the measured empty marker "
            f"{SAVED_SEARCH_EMPTY_MARKER!r}"
        )
    if saved_screen_empty_marker(xml):
        raise AmbiguousSwitch("the Saved searches page has both rows and an empty marker")
    if len(rows) > 1:
        raise AmbiguousSwitch(
            f"{len(rows)} saved rows are present where the journey seeded "
            f"exactly one (rows: {[row['texts'] for row in rows]}); an "
            f"unintended duplicate never satisfies the journey"
        )
    row = rows[0]
    if row["texts"] == (name, query):
        return row
    if row["texts"][0] == name:
        raise CheckFailed(
            f"the saved row named {name!r} now carries the summary "
            f"{row['texts'][1]!r}, seeded {query!r}: the query summary was "
            f"substituted"
        )
    if row["texts"][1] == query:
        raise CheckFailed(
            f"a saved row carries the seeded summary {query!r} under the "
            f"name {row['texts'][0]!r}, seeded {name!r}: the row name was "
            f"substituted"
        )
    # Same-row association failed: is the query rendered somewhere else?
    root = _parse_ui_xml(xml)
    detached = [node for node in root.iter("node") if node.get("text") == query]
    substring = [node.get("text") for node in root.iter("node")
                 if node.get("text") not in (None, name, query)
                 and (name in node.get("text") or query in node.get("text"))]
    if detached:
        raise CheckFailed(
            f"the summary {query!r} renders on the page but NOT as the same "
            f"row's text sibling of {name!r} (found on "
            f"{len(detached)} detached node(s) outside the seeded row's "
            f"text pair {row['texts']}); a detached summary never counts"
        )
    if substring:
        raise CheckFailed(
            f"the seeded texts appear only as SUBSTRINGS of other texts "
            f"{substring!r}; an exact same-row pair is required and a "
            f"substring anywhere never counts"
        )
    raise CheckFailed(
        f"the seeded saved row ({name!r}, {query!r}) is absent; the page's "
        f"only row reads {row['texts']}"
    )


def _saved_editable_bounds(field, role):
    if field.get("enabled") != "true" or field.get("clickable") != "true":
        raise CheckFailed(
            f"the {role} must be enabled and clickable: "
            f"enabled={field.get('enabled')!r}, clickable={field.get('clickable')!r}"
        )
    if field.get("focusable") != "true":
        raise CheckFailed(f"the {role} must be focusable: focusable={field.get('focusable')!r}")
    return _saved_bounds(field, role)


def _saved_field_focused(field):
    focused = field.get("focused")
    if focused not in ("true", "false"):
        raise CheckFailed(f"the editable field has invalid focused state {focused!r}")
    return focused == "true"


def search_screen_field(xml, require_focus=False):
    """The Discover search overlay's field, as (text, validated_bounds) —
    EXACTLY one EditText (the measured screen carries exactly one on both
    builds). None when no search screen is composed (no EditText, or the
    'Save this search' dialog is up instead — the dialog's field must
    never satisfy a search-screen read). More than one EditText refuses:
    a second field would make any binding a guess."""
    root = _parse_ui_xml(xml)
    if any(node.get("text") == SAVED_SEARCH_DIALOG_TITLE
           for node in root.iter("node")):
        return None
    fields = [node for node in root.iter("node")
              if node.get("class") == "android.widget.EditText"]
    if not fields:
        return None
    if len(fields) > 1:
        raise AmbiguousSwitch(
            f"the search screen renders {len(fields)} EditText nodes; "
            f"refusing to type into a guess"
        )
    field = fields[0]
    bounds = _saved_editable_bounds(field, "search field")
    close = [node for node in root.iter("node") if node.get("content-desc") == "Close search"]
    if not close:
        return None
    if (len(close) != 1 or close[0] not in set(field.iter("node"))
            or not _inside(bounds, _saved_bounds(close[0], "Close search anchor"))):
        raise CheckFailed("the EditText does not own the unique Close search control")
    field_text = field.get("text") or ""
    if field_text == "":
        placeholders = [node for node in field.iter("node")
                        if node.get("text") == SAVED_SEARCH_FIELD_PLACEHOLDER]
        if (len(placeholders) != 1
                or not _inside(bounds, _saved_bounds(placeholders[0], "search placeholder"))):
            raise CheckFailed("the blank search field does not own its placeholder")
    if require_focus and not _saved_field_focused(field):
        return None
    return field_text, bounds


def _saved_dialog_form(root, parents):
    """Locate the sole name field inside the titled Save/Cancel panel."""
    titles = [node for node in root.iter("node")
              if node.get("text") == SAVED_SEARCH_DIALOG_TITLE]
    if not titles:
        return None
    fields = [node for node in root.iter("node")
              if node.get("class") == "android.widget.EditText"]
    if not fields:
        raise CheckFailed(
            f"the {SAVED_SEARCH_DIALOG_TITLE!r} dialog is up but renders no "
            f"EditText name field; refusing to continue"
        )
    if len(fields) > 1:
        raise AmbiguousSwitch(
            f"the {SAVED_SEARCH_DIALOG_TITLE!r} dialog renders "
            f"{len(fields)} EditText nodes; refusing to bind a guess"
        )
    field = fields[0]
    bounds = _saved_editable_bounds(field, "dialog name field")
    panel = parents[field]
    if len(titles) != 1 or parents[titles[0]] is not panel:
        raise CheckFailed("the name field and the unique Save this search title must share the dialog panel")
    panel_bounds = _saved_bounds(panel, "save dialog panel")
    title_bounds = _saved_bounds(titles[0], "save dialog title")
    if (not _inside(panel_bounds, bounds) or not _inside(panel_bounds, title_bounds)
            or title_bounds[3] > bounds[1]):
        raise CheckFailed("the name field must sit below the title inside the save dialog panel")
    for label in ("Save", "Cancel"):
        buttons = [node for node in panel.iter("node") if node.get("text") == label]
        if len(buttons) != 1:
            raise CheckFailed(f"the save dialog panel must contain one {label} control")
        button = _saved_bounds(buttons[0], f"dialog {label} control")
        if not _inside(panel_bounds, button) or button[1] < bounds[3]:
            raise CheckFailed(f"the {label} control must sit below the name field inside the dialog panel")
    return field, bounds, panel, panel_bounds


def _saved_dialog_name(xml, require_focus=False):
    """Read the dialog's field text, bounds and bounds relative to its panel."""
    root = _parse_ui_xml(xml)
    parents = {child: parent for parent in root.iter() for child in parent}
    form = _saved_dialog_form(root, parents)
    if form is None:
        return None
    field, bounds, _, panel_bounds = form
    if require_focus and not _saved_field_focused(field):
        return None
    left, top = panel_bounds[:2]
    x1, y1, x2, y2 = bounds
    return field.get("text") or "", bounds, (x1 - left, y1 - top, x2 - left, y2 - top)


def save_dialog_text(xml, require_focus=False):
    observed = _saved_dialog_name(xml, require_focus)
    return observed[0] if observed is not None else None


def save_dialog_field(xml, expected_text):
    observed = _saved_dialog_name(xml)
    if observed is None or observed[0] != expected_text:
        return None
    return observed[1]


# ---------------------------------------------------------------------------
# Settings › Audiobookshelf credential form (D01.1 credentials_scope;
# grounded in the signed API-29 diagnostic captures: each field's label is a
# TEXT CHILD of its own EditText and only the password field carries
# password="true").
# ---------------------------------------------------------------------------

def credential_form_fields(xml):
    """Bind the three credential fields to the visible account form."""
    container, root = credential_scroll_container(xml)
    if container is None or find_label_bounds(xml, "Settings") is None:
        return {}
    children = list(container)
    rows = [node for node in root.iter("node")
            if node.get("text") == ABS_CREDENTIAL_SECTION_ROW]
    if len(rows) != 1 or rows[0] not in children:
        return {}
    index = children.index(rows[0])
    section = children[index:index + 3]
    if (len(section) != 3 or section[1].get("text") != ABS_CREDENTIAL_NOT_CONFIGURED_ROW
            or section[2].get("checkable") != "true"):
        return {}
    viewport = _saved_bounds(container, "account scroll container")
    if not all(_inside(viewport, _saved_bounds(node, "account form anchor"))
               for node in section):
        return {}
    fields = {}
    for label, element in zip(ABS_CREDENTIAL_FORM_LABELS, children[index + 3:]):
        if element.get("class") != "android.widget.EditText":
            break
        matches = [child for child in element
                   if child.get("text") in ABS_CREDENTIAL_FORM_LABELS]
        if [child.get("text") for child in matches] != [label]:
            break
        expected_password = "true" if label == "Password" else "false"
        if element.get("password") != expected_password:
            raise CheckFailed(f"unexpected password attribute on {label!r}")
        bounds = _saved_editable_bounds(element, f"{label} field")
        label_box = _bounds_of(matches[0])
        if label_box is not None and _inside(bounds, label_box) and _inside(viewport, bounds):
            fields[label] = (element, bounds)
    return fields


def credential_context_ok(xml):
    return set(credential_form_fields(xml)) == set(ABS_CREDENTIAL_FORM_LABELS)


def credential_scroll_container(xml):
    """The Settings screen's shared ScrollView (there is exactly ONE on the
    measured screen); None when the screen is not composed."""
    root = _parse_ui_xml(xml)
    containers = [node for node in root.iter("node")
                  if (node.get("class") or "").endswith("ScrollView")]
    if not containers:
        return None, root
    if len(containers) > 1:
        raise AmbiguousSwitch(
            f"the Settings screen renders {len(containers)} scroll "
            f"containers; the measured screen has exactly ONE shared "
            f"ScrollView"
        )
    return containers[0], root


def credential_connect_center(xml):
    """The measured Connect binding: the Connect label's owner is the DIRECT
    NEXT SIBLING of the Password EditText inside the SAME shared ScrollView
    (the real Compose run), with explicit enabled="true" AND
    clickable="true", the label rectangle contained in the owner, the owner
    rectangle contained in the scroll container, and the owner's column
    inside the field column. A disabled Connect, a standalone elsewhere,
    a non-adjacent later control, or a duplicative/overlapping competing
    owner NEVER dispatches: zero qualifying owners returns None; more than
    one refuses."""
    container, root = credential_scroll_container(xml)
    if container is None or find_label_bounds(xml, "Settings") is None:
        return None
    children = list(container)
    nodes = list(root.iter("node"))
    passwords = [(i, child, node) for i, child in enumerate(children)
                 if child.get("class") == "android.widget.EditText"
                 for node in child if node.get("text") == "Password"]
    if len(passwords) > 1:
        raise AmbiguousSwitch("multiple Password fields in the account scroll container")
    if not passwords:
        return None
    password_index, password, password_label = passwords[0]
    if password.get("password") != "true":
        return None
    password_bounds = _saved_editable_bounds(password, "Password field")
    viewport = _saved_bounds(container, "account scroll container")
    if (not _inside(viewport, password_bounds)
            or not _inside(password_bounds, _saved_bounds(password_label, "Password label"))):
        return None
    if password_index + 1 >= len(children):
        return None   # no sibling follows the password field: no dispatch
    owner = children[password_index + 1]
    enabled = owner.get("enabled")
    clickable = owner.get("clickable")
    if enabled not in ("true", "false") or clickable not in ("true", "false"):
        raise CheckFailed(
            "the Connect owner next to the Password field has implicit "
            f"state (enabled={enabled!r}, clickable={clickable!r}); "
            "refusing an unmeasured control"
        )
    if enabled != "true" or clickable != "true":
        return None   # a disabled or non-clickable adjacent owner: no dispatch
    owner_bounds = _saved_bounds(owner, "Connect owner")
    if not _inside(viewport, owner_bounds):
        return None   # the owner must live INSIDE the scroll container
    labels = [node for node in nodes
              if node.get("text") == ABS_CREDENTIAL_CONNECT_LABEL]
    if len(labels) > 1:
        raise AmbiguousSwitch(f"'Connect' binds to {len(labels)} matching controls")
    if len(labels) != 1 or labels[0] not in owner.iter("node"):
        return None
    if not _inside(owner_bounds, _saved_bounds(labels[0], "Connect label")):
        return None   # the label must be contained in its owner
    if (owner_bounds[1] < password_bounds[3]
            or owner_bounds[0] < password_bounds[0]
            or owner_bounds[2] > password_bounds[2]):
        return None   # the owner's column must stay in the field column
    center = ((owner_bounds[0] + owner_bounds[2]) // 2,
              (owner_bounds[1] + owner_bounds[3]) // 2)
    # no duplicative or overlapping competing owner may shadow the tap
    for node in nodes:
        if node is owner or node is container:
            continue
        if node.get("clickable") != "true":
            continue
        other = _saved_bounds(node, "competing clickable control",
                              allow_clipped=True)
        if other[0] <= center[0] < other[2] \
                and other[1] <= center[1] < other[3]:
            raise AmbiguousSwitch(
                f"the Connect tap point overlaps another clickable owner "
                f"at {other}; refusing to dispatch a guess"
            )
    return center


def credential_connected_card(xml, endpoint):
    """The measured connected status card, from the REAL signed captures
    (013-predecessor-connected.xml / 015-candidate-connected.xml): inside
    the SAME shared ScrollView, the DIRECT child run orders the
    'Audiobookshelf' row, the 'My library · Connected' status row, the
    section toggle, and the EXACT 'Connected to <endpoint>' label — the
    label is a DIRECT child of that ScrollView (never a root/outside
    node). Returns the label bounds when the full card composes; None when
    the section is not on screen; refuses a wrong-order or outside card."""
    container, root = credential_scroll_container(xml)
    if container is None:
        return None
    children = list(container)
    label_text = ABS_CREDENTIAL_CONNECTED_PREFIX + endpoint
    row_nodes = [node for node in root.iter("node")
                 if node.get("text") == ABS_CREDENTIAL_SECTION_ROW]
    labels = [node for node in root.iter("node") if node.get("text") == label_text]
    if len(row_nodes) != 1 or len(labels) != 1 or row_nodes[0] not in children:
        return None
    index = children.index(row_nodes[0])
    card = children[index:index + 4]
    if (len(card) != 4 or card[1].get("text") != ABS_CREDENTIAL_CONNECTED_STATUS_ROW
            or card[2].get("class") != "android.view.View"
            or card[2].get("clickable") != "true" or card[3] is not labels[0]):
        return None
    viewport = _saved_bounds(container, "account scroll container")
    boxes = [_saved_bounds(node, "connected account card control")
             for node in card]
    if (not all(_inside(viewport, box) for box in boxes)
            or boxes[0][3] > boxes[1][1] or boxes[1][3] > boxes[3][1]):
        return None
    return boxes[3]


def credential_section_editables(xml):
    """Editable controls (EditText of ANY shape — nested-label or
    content-desc-only) in the BOUNDED FOLLOWING REGION of the account
    section: the direct children of the SAME shared ScrollView after the
    'Audiobookshelf' row, including their subtrees, up to the END of that
    container's child list. The scan never flattens the root past the
    container's end. Empty when the section is composed without editables
    or the row is not on screen; the card being scrolled out does not mute
    the scan."""
    container, root = credential_scroll_container(xml)
    if container is None:
        return []
    children = list(container)
    row_children = [child for child in children
                    if child.get("text") == ABS_CREDENTIAL_SECTION_ROW]
    if not row_children:
        return []
    if len(row_children) > 1:
        raise AmbiguousSwitch(
            f"the {ABS_CREDENTIAL_SECTION_ROW!r} section row appears "
            f"multiple times inside the account scroll container"
        )
    row_index = children.index(row_children[0])
    editables = []
    for child in children[row_index:]:
        for node in child.iter("node"):
            if node.get("class") == "android.widget.EditText":
                editables.append(_saved_bounds(node, "section editable"))
    return editables


def parse_reverse_list(output):
    """Parse the adb reverse listing captured on the API 29 and 35 fixtures."""
    if output == "\n":
        return {}
    if not output.endswith("\n\n"):
        raise CheckFailed("reverse listing lacks the final blank line")
    rows = {}
    for line in output[:-2].split("\n"):
        match = re.fullmatch(
            r"host-[0-9]+ tcp:([1-9][0-9]{0,4}) tcp:([1-9][0-9]{0,4})",
            line,
        )
        if match is None:
            raise CheckFailed("unexpected or malformed reverse listing row")
        guest, host = map(int, match.groups())
        if guest > 65535 or host > 65535:
            raise CheckFailed("reverse listing contains a port outside 1–65535")
        if guest in rows:
            raise CheckFailed(f"ambiguous reverse mappings: guest {guest} listed multiple times")
        rows[guest] = host
    return rows


def _require(condition, message):
    if not condition:
        raise Refused(message)


def _validate_pin_shape(pin, role):
    """Type-validate every pin field BEFORE touching files: a numeric digest
    or non-string path must refuse, never crash the invocation without a
    record. JSON booleans must be actual booleans — the string "false" is
    truthy in Python and has already bypassed a safety refusal once."""
    _require(isinstance(pin, dict), f"manifest {role} must be an object")
    for field in ("path", "sha256", "version_name"):
        _require(field in pin, f"manifest {role} is missing {field!r}")
        _require(isinstance(pin[field], str), f"manifest {role}.{field} must be a string")
    _require("version_code" in pin, f"manifest {role} is missing 'version_code'")
    _require(isinstance(pin["version_code"], int)
             and not isinstance(pin["version_code"], bool),
             f"manifest {role}.version_code must be an integer")
    _require(re.fullmatch(r"[0-9a-f]{64}", pin["sha256"]),
             f"manifest {role} sha256 must be a lowercase 64-hex digest")
    _require(os.path.isfile(pin["path"]), f"manifest {role} artifact not found: {pin['path']}")


def _validate_device(device, role):
    _require(isinstance(device, dict), f"{role} must be an object")
    unknown = set(device) - set(ENTRY_DEVICE_KEYS)
    _require(not unknown,
             f"{role} has unknown keys {sorted(unknown)}; allowed: {list(ENTRY_DEVICE_KEYS)}")
    for key in BOOLEAN_DEVICE_KEYS:
        if key in device:
            _require(isinstance(device[key], bool),
                     f"{role}.{key} must be a JSON boolean (got {device[key]!r}); "
                     f"a string \"false\" is truthy and has already bypassed a "
                     f"safety refusal")
    if "serial" in device:
        _require(isinstance(device["serial"], str) and device["serial"].strip(),
                 f"{role}.serial must be a non-empty string")
    if "user_id" in device:
        _require(isinstance(device["user_id"], int)
                 and not isinstance(device["user_id"], bool)
                 and device["user_id"] >= 0,
                 f"{role}.user_id must be a non-negative integer")


def load_manifest(path):
    try:
        with open(path, encoding="utf-8") as handle:
            manifest = json.load(handle)
    except (OSError, ValueError) as exc:
        raise Refused(f"manifest {path} unreadable: {exc}") from exc
    _require(isinstance(manifest, dict),
             f"manifest {path} must be a JSON object (got "
             f"{type(manifest).__name__}); a bare JSON null refuses with a "
             f"durable record, never an unhandled crash")
    for key in ("package", "release_cert_sha256", "candidate", "predecessors"):
        _require(key in manifest, f"manifest {path} is missing required key {key!r}")
    _require(isinstance(manifest["predecessors"], list) and manifest["predecessors"],
             "manifest predecessors must be a non-empty list")
    _require(manifest["release_cert_sha256"] == APPROVED_RELEASE_CERT_SHA256,
             "release_cert_sha256 must be the approved release lineage "
             f"{APPROVED_RELEASE_CERT_SHA256}; refusing any other certificate")
    _validate_pin_shape(manifest["candidate"], "candidate")
    device = manifest.get("device")
    if device is not None:
        _validate_device(device, "manifest device")
    else:
        _require("device" not in manifest,
                 'manifest "device": null is malformed; omit the key or '
                 "provide a JSON object")
    fixture_flag = manifest.get("credential_fixture")
    if "credential_fixture" in manifest:
        _require(fixture_flag is not None,
                 'manifest "credential_fixture": null is malformed; omit '
                 "the key or provide a JSON object")
        _require(isinstance(fixture_flag, dict),
                 'manifest "credential_fixture" must be a JSON object '
                 f'(got {type(fixture_flag).__name__})')
        _require(isinstance(fixture_flag.get("enabled"), bool),
                 'manifest "credential_fixture"."enabled" must be a JSON '
                 "boolean — the string \"true\" is refused, not silently "
                 "truthy")

    labels = []
    for index, pred in enumerate(manifest["predecessors"]):
        role = f"predecessors[{index}]"
        _validate_pin_shape(pred, role)
        _require(isinstance(pred.get("labels"), list) and pred["labels"],
                 f"{role} must carry at least one label")
        for label in pred["labels"]:
            _require(isinstance(label, str) and label.strip(),
                     f"{role} labels must be non-empty strings")
        labels.extend(pred["labels"])
        if pred.get("device") is not None:
            _validate_device(pred["device"], f"{role}.device")
    _require(len(labels) == len(set(labels)),
             "every predecessor needs a non-empty, unique label")

    candidate_label = manifest["candidate"].get("label", DEFAULT_CANDIDATE_LABEL)
    _require(isinstance(candidate_label, str) and candidate_label.strip(),
             "manifest candidate label must be a non-empty string")
    _require(candidate_label not in REQUIRED_PREDECESSOR_IDENTITIES,
             f"candidate label {candidate_label!r} collides with a required "
             f"predecessor identity; the candidate is a separate artifact")
    _require(candidate_label not in labels,
             f"candidate label {candidate_label!r} duplicates a predecessor label")
    max_pred_code = max(pred["version_code"] for pred in manifest["predecessors"])
    _require(manifest["candidate"]["version_code"] > max_pred_code,
             f"candidate versionCode {manifest['candidate']['version_code']} must be greater "
             f"than the highest predecessor versionCode {max_pred_code} (in-place upgrade)")
    return manifest


def group_validated_predecessors(manifest):
    """Group predecessor ENTRIES by pinned bytes so identical digests share
    one executed case that records every label; distinct bytes become
    separate cases."""
    groups = {}
    for pred in manifest["predecessors"]:
        groups.setdefault(pred["sha256"], {"labels": [], "entries": []})
        groups[pred["sha256"]]["labels"].extend(pred["labels"])
        groups[pred["sha256"]]["entries"].append(pred)
    return [
        {
            "labels": group["labels"],
            "entries": group["entries"],
            "pin": group["entries"][0],
            "labels_share_identical_bytes": len(group["labels"]) > 1,
        }
        for group in groups.values()
    ]


# ---------------------------------------------------------------------------
# Driver
# ---------------------------------------------------------------------------

class UpgradeDriver:
    def __init__(self, manifest, adb_bin, aapt_bin, apksigner_bin, output_dir,
                 serial_override=None):
        self.manifest = manifest
        self.tools = {"adb": adb_bin, "aapt": aapt_bin, "apksigner": apksigner_bin}
        self.output_dir = output_dir
        self.serial_override = serial_override
        self.invocation_dir = None
        self.invocation_id = None
        self.runs = []
        # The D01.1 credentials_scope lane handle (listener + owned reverse
        # tuple), active only for the window seed → verify of one case and
        # only when the manifest enabled the fixture. None otherwise.
        self._credential = None
        # Known raw sign-in values of the active lane (password/username);
        # stripped from archived XML and evidence on every write. Empty when
        # the lane is disabled — regular workflow semantics unchanged.
        self._credential_redactor = None

    # -- serial selection ----------------------------------------------------

    def resolve_serial_context(self):
        """Resolve the global serial from CLI / manifest / env. Any two
        explicitly set sources that disagree refuse the run — no silent
        override of an explicit selection."""
        cli = self.serial_override
        env = os.environ.get("ANDROID_SERIAL", "").strip() or None
        manifest_serial = self.manifest.get("device", {}).get("serial")
        sources = {"--serial": cli, "manifest.device.serial": manifest_serial,
                   "ANDROID_SERIAL": env}
        set_sources = {name: value for name, value in sources.items() if value}
        if not set_sources:
            raise Refused(
                "no device serial selected: pass --serial, set manifest.device.serial, "
                "or set ANDROID_SERIAL. The driver refuses an adb default target."
            )
        if len(set(set_sources.values())) > 1:
            raise Refused(
                f"serial conflict between explicitly set sources "
                f"{set_sources}; refusing the ambiguous target"
            )
        return next(iter(set_sources.values())), set_sources

    # -- per-case planning ---------------------------------------------------

    def plan_cases(self, groups, global_serial, cli_serial):
        """One case per distinct predecessor artifact. Cases run separately,
        each with its own isolated install; a case's device settings must be
        consistent across ALL of its labels; cases that would share one device
        serial are refused up front unless the later case explicitly accepts
        non-isolated state."""
        cases = []
        for group in groups:
            entry_devices = [(entry.get("device") or {}) for entry in group["entries"]]
            first = entry_devices[0]
            for entry, device in zip(group["entries"], entry_devices):
                _require(device == first,
                         f"labels {group['labels']} resolve to identical bytes but pin "
                         f"different device settings {entry_devices}; one executed case "
                         f"runs on one device — make predecessors[].device consistent "
                         f"across the group's labels")
            entry_device = first
            serial = entry_device.get("serial") or global_serial
            if cli_serial and entry_device.get("serial") and \
                    entry_device["serial"] != cli_serial:
                raise Refused(
                    f"--serial {cli_serial!r} conflicts with the per-entry serial "
                    f"{entry_device['serial']!r} of {group['labels']}; the CLI "
                    f"explicitly named one device for this invocation"
                )
            flags = dict(self.manifest.get("device", {}))
            flags.update({k: v for k, v in entry_device.items() if v is not None})
            cases.append({
                "labels": group["labels"],
                "entries": group["entries"],
                "pin": group["pin"],
                "labels_share_identical_bytes": group["labels_share_identical_bytes"],
                "serial": serial,
                "flags": flags,
            })
        by_serial = {}
        for case in cases:
            by_serial.setdefault(case["serial"], []).append(case)
        for serial, same_serial_cases in by_serial.items():
            for later in same_serial_cases[1:]:
                if not later["flags"].get("allow_existing_install", False):
                    raise Refused(
                        f"distinct predecessors {later['labels']} would share serial "
                        f"{serial!r} with an earlier case: a second install on the "
                        f"same device is NOT isolated (the earlier case leaves the "
                        f"app installed) and the driver never uninstalls or clears "
                        f"data. Give each distinct predecessor its own device "
                        f"(predecessors[].device.serial) or run separate driver "
                        f"invocations; device.allow_existing_install=true accepts "
                        f"non-isolated state explicitly (recorded as "
                        f"isolated_install=false)."
                    )
        return cases

    # -- required identities --------------------------------------------------

    def _validate_identity_bindings(self):
        """Both required predecessor identities must be pinned, each bound to
        its approved pins (execution-record bytes/version). A manifest with
        only one identity — or with self-consistent-but-unapproved pins — is
        not qualifying upgrade evidence."""
        labels = []
        for pred in self.manifest["predecessors"]:
            labels.extend(pred["labels"])
        missing = [label for label in REQUIRED_PREDECESSOR_IDENTITIES
                   if label not in labels]
        _require(not missing,
                 f"qualifying upgrade evidence requires BOTH predecessor identities "
                 f"{sorted(REQUIRED_PREDECESSOR_IDENTITIES)}; missing: {missing}")
        for pred in self.manifest["predecessors"]:
            for label in pred["labels"]:
                approved = REQUIRED_PREDECESSOR_IDENTITIES.get(label)
                if approved is None:
                    continue
                for field in ("sha256", "version_name", "version_code"):
                    _require(pred[field] == approved[field],
                             f"identity {label!r} must bind to its approved pins: "
                             f"{field} {pred[field]!r} != approved {approved[field]!r}")

    # -- preflight -----------------------------------------------------------

    def _effective_locale(self, adb):
        """Derive the ACTIVE device locale from `am get-config` — WITHOUT
        --user, which real API 29 does not support for this command (the
        single-user preflight already binds the device to the target user).
        Verified props (persist.sys.locale / ro.product.locale) are NOT
        fallbacks: they can describe stale or product-default locales that
        differ from the active configuration, and an English product default
        would otherwise let a non-English device reach installation. Returns
        (locale, source); refuses when the active locale cannot be derived
        (fail-closed)."""
        rc, out, err = adb.shell_command(["am", "get-config"])
        if rc != 0:
            raise Refused(
                f"`am get-config` failed on {adb.serial} (rc={rc}, "
                f"err={err[:120]!r}): the active locale cannot be derived"
            )
        # Parse ONLY the `config:` line(s). Real lines are fused,
        # hyphen-qualified strings; comma-separated groups are ordered and
        # the FIRST group's locale is the primary. A bounded PREFIX parse:
        # optional mcc/mnc parts, then the locale part — the qualifier tail
        # (ldltr, sw411dp, qwerty, v35, ...) is never scanned for
        # locale-looking tokens, so car/layoutdir/abi-like parts at the
        # locale position refuse fail-closed.
        for line in (out or "").splitlines():
            line = line.strip()
            if not line.startswith("config:"):
                continue
            primary = line[len("config:"):].partition(",")[0].strip()
            if not primary:
                break
            locale = self._locale_from_qualifier_group(primary, adb.serial, line)
            return locale, "am get-config"  # PRIMARY: first group in the list
        raise Refused(
            f"no locale found in the `config:` line of the active "
            f"configuration on {adb.serial} (`am get-config` output "
            f"{out[:200]!r}); abi tokens and other lines are not locales and "
            f"locale-asserted UI checks refuse to run on an unknown active locale"
        )

    @staticmethod
    def _locale_from_qualifier_group(group, serial, line):
        """Read the language and optional region after MCC and MNC.

        The measured `mcc310-mnc260-en-rUS-ldltr-...` form splits into
        language `en` and region `rUS`. The remaining qualifiers cannot
        supply a locale.
        """
        parts = group.split("-")
        i = 0
        if i < len(parts) and MCC_PART_RE.match(parts[i]):
            i += 1
        if i < len(parts) and MNC_PART_RE.match(parts[i]):
            i += 1
        if i >= len(parts):
            raise Refused(
                f"qualifier group {group!r} on {serial} carries no locale "
                f"after the leading mcc/mnc (`am get-config` line {line!r}); "
                f"refusing a configuration without an Android-position locale"
            )
        candidate = parts[i]
        if candidate in NON_LOCALE_QUALIFIER_WORDS:
            raise Refused(
                f"the qualifier at the locale position on {serial} is "
                f"{candidate!r}, a configuration qualifier that is not a "
                f"locale (`am get-config` line {line!r}); refusing a "
                f"configuration without an Android-position locale"
            )
        if LANGUAGE_PART_RE.fullmatch(candidate):
            if i + 1 < len(parts) and re.fullmatch(r"r[A-Z]{2}", parts[i + 1]):
                return f"{candidate}-{parts[i + 1][1:]}"
            return candidate
        raise Refused(
            f"the qualifier at the locale position on {serial} is "
            f"{candidate!r}, not a locale (`am get-config` line "
            f"{line!r}); refusing a configuration without an "
            f"Android-position locale"
        )

    def preflight(self, adb, flags):
        """Full device-safety preflight; returns the case-local device
        evidence dict. Raises Refused when the target is unsafe. Device
        read failures (a probe command failing) are ALSO refusals: a
        preflight that cannot complete must never become a mid-run case
        failure for the first case, because nothing has been installed yet.
        App absence is affirmed positively via `pm list packages -u`."""
        try:
            return self._preflight(adb, flags)
        except CheckFailed as exc:
            raise Refused(
                f"preflight could not complete on {adb.serial}: {exc}"
            ) from exc

    def _preflight(self, adb, flags):
        rc, out = adb.list_devices()
        if rc != 0:
            raise Refused(f"adb devices -l failed (rc={rc}): {out[:200]}")
        entries = parse_devices(out)
        attached = dict(entries)
        if adb.serial not in attached:
            raise Refused(
                f"serial {adb.serial!r} is not attached (devices: "
                f"{', '.join(sorted(attached)) or 'none'}); refusing to pick a target"
            )
        state = attached[adb.serial]
        if state != "device":
            raise Refused(
                f"serial {adb.serial!r} state is {state!r}, not 'device' (unauthorized/"
                f"offline/recovery targets are refused)"
            )
        if adb.getprop("sys.boot_completed") != "1":
            raise Refused(f"serial {adb.serial!r} has not finished booting")
        locale, locale_source = self._effective_locale(adb)
        if flags.get("require_english_locale", True) and locale.partition("-")[0] != "en":
            raise Refused(
                f"effective device locale is {locale!r} (derived from {locale_source}); "
                f"UI selectors are asserted in English. Set device locale to en-US "
                f"or opt out via require_english_locale=false."
            )
        qemu = adb.getprop("ro.kernel.qemu")
        if flags.get("require_emulator", True) and qemu != "1":
            raise Refused(
                f"ro.kernel.qemu={qemu!r}: the selected device is not an emulator. Signed "
                f"upgrade runs are isolated to emulators until the D15 physical repeat "
                f"(opt out via device.require_emulator=false)."
            )
        # -u: also list packages uninstalled with data retained (real API 29
        # flag); without it, a fixture that was uninstalled-with-data would
        # look clean and Auto Backup could restore prior settings on install.
        try:
            rc, pm_out, err = adb.shell_command(
                ["pm", "list", "packages", "-u", "--user",
                 str(flags.get("user_id", 0)), self.manifest["package"]])
        except CheckFailed as exc:
            raise Refused(
                f"package list query failed on {adb.serial}: {exc}; "
                f"presence cannot be affirmed"
            ) from exc
        probe = {"probe": "pm list packages -u", "user": flags.get("user_id", 0), "rc": rc}
        if rc != 0:
            # Real platform contract: a failed query exits non-zero. It can
            # never certify a clean install.
            raise Refused(
                f"package list query failed on {adb.serial} (rc={rc}, "
                f"err={err[:120]!r}): presence cannot be affirmed"
            )
        try:
            matched = parse_package_list(pm_out, self.manifest["package"])
        except CheckFailed as exc:
            raise Refused(f"unusable package list on {adb.serial}: {exc}") from exc
        isolated = True
        if matched:
            if not flags.get("allow_existing_install", False):
                raise Refused(
                    f"package {self.manifest['package']} is already installed — or "
                    f"uninstalled with data retained — on {adb.serial} "
                    f"({matched[0]}). The driver never uninstalls or clears data, "
                    f"and Auto Backup could restore prior settings; move to a clean "
                    f"isolated device or opt in via device.allow_existing_install=true."
                )
            isolated = False
            probe["matched_lines"] = matched
        else:
            probe["stdout_empty"] = pm_out == ""
            probe["affirmed_absence"] = True
        device = {
            "serial": adb.serial,
            "state": state,
            "model": adb.getprop("ro.product.model"),
            "android_release": adb.getprop("ro.build.version.release"),
            "sdk": adb.getprop("ro.build.version.sdk"),
            "qemu": qemu,
            "locale": locale,
            "locale_source": locale_source,
            "isolated_install": isolated,
            "package_presence_probe": probe,
        }
        device["user_isolation"] = self._verify_single_user(adb, flags.get("user_id", 0))
        device["backup_state"] = self._backup_state(adb)
        device["backup_verified_disabled"] = bool(
            device["backup_state"].get("verified")
            and device["backup_state"].get("backup_disabled")
        )
        device["auto_restore_state"] = self._auto_restore_state(adb)
        device["auto_restore_verified_off"] = bool(
            device["auto_restore_state"].get("verified")
            and device["auto_restore_state"].get("auto_restore_off")
        )
        return device

    AUTORESTORE_LINE_RE = re.compile(r"^\s*Auto-restore is (enabled|disabled)\s*$",
                                     re.IGNORECASE)

    def _auto_restore_state(self, adb):
        """Auto-restore must be independently established OFF for qualifying
        evidence, from the LIVE package manager state: `dumpsys backup`
        carries an `Auto-restore is enabled|disabled` line. The real
        emulator-5556 reports "Auto-restore is enabled" DESPITE bmgr
        disabled — the live dumpsys line is the authority. Only the parsed
        line is recorded (the dump carries other apps' identifiers and is
        never archived); unknown or enabled auto-restore classifies the
        case diagnostic-only. The driver never changes device state."""
        try:
            rc, out, err = adb.shell_command(["dumpsys", "backup"])
        except CheckFailed as exc:
            return {"probe": "dumpsys backup", "rc": None, "line": None,
                    "verified": False, "auto_restore_off": False,
                    "reason": str(exc)[:160]}
        if rc != 0:
            return {"probe": "dumpsys backup", "rc": rc, "line": None,
                    "verified": False, "auto_restore_off": False,
                    "reason": f"dumpsys backup failed rc={rc}: {err[:120]}"}
        line = None
        state_word = None
        for raw in (out or "").splitlines():
            match = self.AUTORESTORE_LINE_RE.match(raw)
            if match is not None:
                line = raw.strip()
                state_word = match.group(1).lower()
                break
        if line is None:
            return {"probe": "dumpsys backup", "rc": rc, "line": None,
                    "verified": False, "auto_restore_off": False,
                    "reason": "no `Auto-restore is enabled|disabled` line in "
                              "dumpsys backup output"}
        state = {"probe": "dumpsys backup", "rc": rc, "line": line}
        if state_word == "disabled":
            state.update({"verified": True, "auto_restore_off": True})
        else:
            state.update({"verified": True, "auto_restore_off": False,
                          "reason": "Auto-restore is enabled on the device; "
                                    "qualifying clean-fixture evidence "
                                    "requires it disabled"})
        return state

    STOCK_BMGR_DISABLED_OUTPUT = "Backup Manager currently disabled"

    def _backup_state(self, adb):
        """Independently establish the backup precondition WITHOUT changing
        device state: the driver only PROBES (`bmgr enabled`) and requires
        the EXACT full stock disabled status; any other response (enabled,
        unknown tooling text) leaves the clean-fixture claim unestablished
        and classifies the case diagnostic-only."""
        try:
            rc, out, err = adb.shell_command(["bmgr", "enabled"])
        except CheckFailed as exc:
            return {"probe": "bmgr enabled", "rc": None, "output": None,
                    "verified": False, "backup_disabled": None,
                    "reason": str(exc)[:160]}
        output = (out or "").strip()
        state = {"probe": "bmgr enabled", "rc": rc, "output": output[:120]}
        if rc == 0 and output == self.STOCK_BMGR_DISABLED_OUTPUT:
            state.update({"verified": True, "backup_disabled": True})
        else:
            state.update({"verified": False, "backup_disabled": None,
                          "reason": ("bmgr enabled did not read the exact stock "
                                     f"disabled status {self.STOCK_BMGR_DISABLED_OUTPUT!r}"
                                     if rc == 0 else f"bmgr query failed rc={rc}")})
        return state

    def _verify_single_user(self, adb, user_id):
        """Fail-closed single-user preflight: the driver has no robust
        multi-user isolation test, so it only runs on devices whose ONLY user
        is the target user AND whose foreground user is that user. Checked in
        preflight (before the first install) and re-checked immediately
        before the candidate install."""
        rc, out, err = adb.shell_command(["pm", "list", "users"])
        if rc != 0:
            raise Refused(
                f"user list query failed on {adb.serial} (rc={rc}, err={err[:120]!r}); "
                f"user-scoped isolation cannot be affirmed"
            )
        ids = sorted({int(m) for m in re.findall(r"UserInfo\{(\d+)", out)})
        if not ids:
            raise Refused(
                f"could not parse any user from `pm list users` output "
                f"{out[:200]!r}; refusing an unverifiable user scope"
            )
        if ids != [user_id]:
            raise Refused(
                f"device {adb.serial} has users {ids}; fail-closed single-user "
                f"preflight requires exactly user {user_id} (no robust multi-user "
                f"isolation test exists, and pm install without --user targets "
                f"all users)"
            )
        rc, current, err = adb.shell_command(["am", "get-current-user"])
        current = current.strip()
        if rc != 0 or not current.isdigit():
            raise Refused(
                f"could not read the foreground user on {adb.serial} "
                f"(rc={rc}, output {current!r}, err={err[:120]!r})"
            )
        if int(current) != user_id:
            raise Refused(
                f"foreground user is {current}, not the target user "
                f"{user_id}; refusing to run against a background user"
            )
        return {"users": ids, "foreground_user": int(current)}

    # -- artifact validation and staging --------------------------------------

    def validate_artifact(self, pin, role):
        """Full validation of ONE pinned artifact: exact bytes, application ID,
        version, release signing certificate."""
        actual_digest = sha256_file(pin["path"])
        if actual_digest != pin["sha256"]:
            raise Refused(
                f"{role} {pin['path']} digests to {actual_digest} but the pin is "
                f"{pin['sha256']}; refusing to install unverified bytes"
            )
        rc, badging = run_tool([self.tools["aapt"], "dump", "badging", pin["path"]])
        if rc != 0:
            raise Refused(f"aapt failed on {role} {pin['path']}: {badging[:300]}")
        info = parse_badging(badging)
        if info["package"] != self.manifest["package"]:
            raise Refused(
                f"{role} applicationId {info['package']!r} != pinned "
                f"{self.manifest['package']!r}; in-place upgrade requires the same package"
            )
        if info["version_code"] != pin["version_code"] or info["version_name"] != pin["version_name"]:
            raise Refused(
                f"{role} version {info['version_name']}/{info['version_code']} does not "
                f"match the pin {pin['version_name']}/{pin['version_code']}"
            )
        rc, certs_out = run_tool(
            [self.tools["apksigner"], "verify", "--verbose", "--print-certs", pin["path"]]
        )
        if rc != 0:
            raise Refused(f"apksigner failed on {role} {pin['path']}: {certs_out[:300]}")
        digests = parse_cert_digests(certs_out)
        signer_counts = re.findall(r"^Number of signers: ([0-9]+)$", certs_out, re.MULTILINE)
        if signer_counts != ["1"] or digests != [self.manifest["release_cert_sha256"]]:
            raise Refused(
                f"{role} APK signer counts {signer_counts} and certificates {digests} must "
                f"identify one signer with the pinned release certificate; refusing to "
                f"break the signing lineage"
            )
        return {
            "path": pin["path"],
            "sha256": actual_digest,
            "package": info["package"],
            "version_code": info["version_code"],
            "version_name": info["version_name"],
            "cert_sha256": self.manifest["release_cert_sha256"],
        }

    def stage_artifact(self, info, role, index):
        """Copy the validated exact bytes into the invocation's staged/ dir as
        a read-only, uniquely named file (role + case index + digest + base
        name: same-basename artifacts can never collide); the staged copy is
        re-verified in one read at install time and streamed to adb."""
        staged_dir = os.path.join(self.invocation_dir, "staged")
        os.makedirs(staged_dir, exist_ok=True)
        # Bounded name, independent of the source basename: a valid-but-long
        # APK filename must never overflow the filesystem's name limit after
        # the staging prefix is added (role + case index + digest is bounded).
        staged_path = os.path.join(
            staged_dir, f"{role}-{index:02d}-{info['sha256'][:16]}.apk")
        shutil.copyfile(info["path"], staged_path)
        os.chmod(staged_path, 0o444)
        staged_digest = sha256_file(staged_path)
        if staged_digest != info["sha256"]:
            raise Refused(
                f"staged {role} bytes changed during staging ({staged_digest} != "
                f"{info['sha256']}); refusing to continue"
            )
        return {"path": staged_path, "sha256": staged_digest, "bytes": os.path.getsize(staged_path)}

    # -- UI helpers ----------------------------------------------------------

    def _dump(self, adb, run_dir, name):
        """One uiautomator dump, archived (with known raw sign-in values
        stripped); returns XML text or None."""
        for attempt in range(DUMP_ATTEMPTS):
            rc, out, err = adb.shell_command(
                ["uiautomator", "dump", DEVICE_DUMP])
            if rc == 0 and "dumped" in (out + err).lower():
                rc2, xml, _ = adb.shell_command(["cat", DEVICE_DUMP], timeout=30)
                if rc2 == 0 and "<hierarchy" in xml:
                    adb.shell_command(["rm", "-f", DEVICE_DUMP])
                    with open(os.path.join(run_dir, f"{name}.xml"), "w", encoding="utf-8") as h:
                        h.write(self._credential_redact(xml))
                    return xml
            _sleep(POLL_INTERVAL_S)
        return None

    def _credential_redact(self, text):
        """Strip ALL synthetic credential values — the returned token AND
        both sign-in values — from ANY archived artifact: XML (including
        the seed-final/verify-final exports), crash raw text and crash
        excerpts, evidence JSON, helper output and failure strings. No-op
        when the lane is disabled."""
        redact = getattr(self, "_credential_redactor", None)
        return redact(text) if redact is not None else text

    def _wait_for(self, adb, run_dir, name, predicate, timeout):
        attempts = max(1, int(timeout / POLL_INTERVAL_S))
        last_dump = None
        for attempt in range(attempts):
            xml = self._dump(adb, run_dir, f"{name}-{attempt:02d}")
            if xml is not None and predicate(xml):
                return xml
            last_dump = os.path.join(run_dir, f"{name}-{attempt:02d}.xml")
            _sleep(POLL_INTERVAL_S)
        raise CheckFailed(
            f"UI condition {name!r} not met within {timeout}s (last dump: {last_dump})"
        )

    def _scroll_until(self, adb, run_dir, name, predicate, max_swipes):
        """Bounded downward scroll: dump, check, swipe down — never more than
        max_swipes. Fails when the target is not reached within the bound."""
        for attempt in range(max_swipes + 1):
            xml = self._dump(adb, run_dir, f"{name}-{attempt:02d}")
            if xml is not None and predicate(xml):
                return xml
            if attempt == max_swipes:
                break
            adb.shell("input", "swipe", "540", "1700", "540", "800", "300")
            _sleep(1)
        raise CheckFailed(
            f"UI target {name!r} not reached within {max_swipes} swipes "
            f"(bounded scroll; dumps archived under {run_dir})"
        )

    def _scroll_to_top(self, adb, run_dir, name, marker_predicate):
        """Bounded upward scroll (finger moves down the screen) until the
        marker row is composed again — how the driver returns from the bottom
        (About) to the top (source rows)."""
        for attempt in range(MAX_SETTINGS_SCROLL_SWIPES + 1):
            xml = self._dump(adb, run_dir, f"{name}-{attempt:02d}")
            if xml is not None and marker_predicate(xml):
                return xml
            if attempt == MAX_SETTINGS_SCROLL_SWIPES:
                break
            adb.shell("input", "swipe", "540", "800", "540", "1700", "250")
            _sleep(1)
        raise CheckFailed(
            f"UI target {name!r} not reached within {MAX_SETTINGS_SCROLL_SWIPES} "
            f"upward swipes (bounded return to top)"
        )

    def _tap(self, adb, coords):
        adb.shell("input", "tap", str(coords[0]), str(coords[1]))
        _sleep(SETTLE_AFTER_TAP_S)

    def _resolve_launcher(self, adb, user_id):
        """Resolve the launcher activity the way Android does, via the
        package manager. Real API 29: `cmd package resolve-activity --brief
        --user <uid> -a android.intent.action.MAIN -c
        android.intent.category.LAUNCHER <pkg>` prints
        `org.readaloud.app/.MainActivity`. String concatenation (no slash)
        fails on the device with "Needs package/class form". Fail-closed
        parse: the output must contain `<package>/<class>` with a dot in the
        class part."""
        rc, out, err = adb.shell_command(
            ["cmd", "package", "resolve-activity",
             "--brief", "--user", str(user_id),
             "-a", "android.intent.action.MAIN",
             "-c", "android.intent.category.LAUNCHER",
             self.manifest["package"]],
        )
        if rc != 0:
            raise CheckFailed(
                f"launcher resolution failed on {adb.serial} (rc={rc}, "
                f"err={err[:120]!r})"
            )
        prefix = self.manifest["package"] + "/"
        for line in out.splitlines():
            line = line.strip()
            if not line.startswith(prefix):
                continue
            class_name = line[len(prefix):]
            if class_name and ("." in class_name):
                return line
        raise CheckFailed(
            f"no launcher activity for {self.manifest['package']!r} in "
            f"`cmd package resolve-activity` output {out[:200]!r}; refusing to "
            f"launch (the component must be <package>/<class> with a dot in "
            f"the class)"
        )

    def _launch_main(self, adb, user_id):
        """Launch the app under the preflight user via its RESOLVED launcher
        component; `am start` must report Starting without an Error."""
        component = self._resolve_launcher(adb, user_id)
        out = adb.shell("am", "start", "--user", str(user_id), "-n", component)
        if "Error" in out or "Starting" not in out:
            raise CheckFailed(
                f"am start did not launch {component!r} (output {out[:200]!r})"
            )

    def _wait_home(self, adb, run_dir, prefix):
        return self._wait_for(
            adb, run_dir, f"{prefix}-home",
            lambda xml: find_text_center(xml, "Home") is not None
            and find_text_center(xml, "Library") is not None,
            HOME_TIMEOUT_S,
        )

    def _open_settings(self, adb, run_dir, prefix):
        xml = self._wait_home(adb, run_dir, prefix)
        gear = find_desc_center(xml, "Settings")
        if gear is None:
            raise CheckFailed(f"Settings control not found on Home ({prefix})")
        self._tap(adb, gear)
        return self._scroll_until(
            adb, run_dir, f"{prefix}-settings",
            self._source_navigation_visible,
            MAX_SETTINGS_SCROLL_SWIPES,
        )

    @staticmethod
    def _source_navigation_visible(xml):
        return (find_label_center(xml, "LibriVox") is not None
                or find_label_center(xml, "Discovery sources") is not None)

    def _enter_discovery_sources(self, adb, run_dir, prefix, settings_xml):
        # Signed 0.8.x builds have inline controls. Later candidates expose
        # the same controls through a dedicated push/pop destination.
        if find_label_center(settings_xml, "Discovery sources") is None:
            return False
        self._saved_tap(adb, run_dir, f"{prefix}-open-discovery-sources",
                        settings_xml, text="Discovery sources")
        self._saved_wait(
            adb, run_dir, f"{prefix}-discovery-sources",
            lambda x: (find_label_center(x, "Discovery sources") is not None
                       and find_label_center(x, "LibriVox") is not None),
        )
        return True

    def _leave_discovery_sources(self, adb, run_dir, prefix):
        xml = self._saved_wait(
            adb, run_dir, f"{prefix}-sources-back-ready",
            lambda x: find_label_center(x, "Discovery sources") is not None
            and tappable_center(x, desc="Back") is not None,
        )
        self._saved_tap(adb, run_dir, f"{prefix}-sources-back", xml, desc="Back")
        self._saved_wait(
            adb, run_dir, f"{prefix}-sources-parent",
            lambda x: find_label_center(x, "Settings") is not None
            and self._source_navigation_visible(x),
        )

    def _toggle_switch(self, adb, run_dir, name, label, want, description=None,
                       require_change=False):
        """Bring the EXACT row on screen with a bounded scroll, bind its own
        switch (fail-closed on missing/ambiguous), tap, and read THE SAME
        bound switch back. A checked neighbor — or any control outside the
        row — can never satisfy the read. With require_change the control
        must NOT already read `want` before the tap: seeding accepts only a
        deliberate pre-to-post state change (a fixture that already carries
        the desired state is not clean — Auto-Backup restore or prior
        seeding — and is refused)."""
        for attempt in range(TOGGLE_ATTEMPTS):
            try:
                xml = self._scroll_until(
                    adb, run_dir, f"{name}-row-{attempt:02d}",
                    lambda x: find_label_center(x, label) is not None,
                    ROW_SCROLL_SWIPES,
                )
            except CheckFailed as exc:
                raise CheckFailed(f"row {label!r} not reachable: {exc}") from exc
            coords = switch_for_label(xml, label, description)  # raises AmbiguousSwitch
            if coords is None:
                raise CheckFailed(
                    f"row {label!r} is on screen but carries no bound switch within "
                    f"its own row bounds"
                )
            state = read_switch_exact(xml, label, description)
            if require_change and state == want:
                raise CheckFailed(
                    f"{label!r} already reads {want!r} before seeding: the fixture "
                    f"is not clean (possible Auto-Backup restore or prior seeding); "
                    f"only a deliberate state change seeds qualifying evidence"
                )
            if state == want:
                return state, xml
            self._tap(adb, coords)
            xml = self._dump(adb, run_dir, f"{name}-after-{attempt:02d}") or ""
            if read_switch_exact(xml, label, description) == want:
                return state, xml
        raise CheckFailed(
            f"switch {label!r} did not read back {want!r} after {TOGGLE_ATTEMPTS} attempts"
        )

    def _read_control(self, adb, run_dir, name, label, expected, description=None):
        """Bounded scroll to the row, then an EXACT read of its own switch."""
        xml = self._scroll_until(
            adb, run_dir, f"{name}-row",
            lambda x: find_label_center(x, label) is not None,
            ROW_SCROLL_SWIPES,
        )
        observed = read_switch_exact(xml, label, description)
        if observed != expected:
            raise CheckFailed(
                f"state lost in upgrade: {label!r} reads {observed!r}, "
                f"expected {expected!r}"
            )
        return xml, observed

    def _assert_about_version(self, adb, run_dir, prefix, expected, forbid=()):
        """Bounded scroll to the REAL About section and assert the version row
        there (About heading and version row in the same dump)."""
        def about_with_version(xml):
            return (find_label_center(xml, "About") is not None
                    and f'text="ReadAloud {expected}"' in xml)

        xml = self._scroll_until(
            adb, run_dir, f"{prefix}-about",
            about_with_version, MAX_SETTINGS_SCROLL_SWIPES,
        )
        for old in forbid:
            if f'text="ReadAloud {old}"' in xml:
                raise CheckFailed(
                    f"stale version row 'ReadAloud {old}' still present after upgrade"
                )
        return xml

    # -- Settings › Home shelves (D01.1 shelf_order) --------------------------

    def _shelf_section_visible(self, xml):
        """Cheap scroll predicate: the bracketing header and restore control
        AND the two unique assertion-bearing labels are composed, with the
        restore control BELOW them (the measured dump carries the whole
        section in one screen). Exact binding is done later by shelf_rows()."""
        header = find_label_bounds(xml, SHELF_SECTION_HEADER)
        restore = find_label_bounds(xml, SHELF_RESTORE_MARKER)
        pair_a = find_label_bounds(xml, SHELF_HEAD_LABEL_STOCK)
        pair_b = find_label_bounds(xml, SHELF_MOVER_LABEL)
        return bool(header and restore and pair_a and pair_b
                    and restore[0] >= pair_b[1])

    def _read_shelf_order(self, adb, run_dir, name):
        """Bounded scroll to the fully composed section, then an exact parse:
        the STATIC display shape (fixed label order), the OBSERVABLE
        persisted-order head (unique disabled 'Move up' container), and both
        section anchors with their bounds. Mirrors _scroll_until (dump,
        check, bounded swipe) but returns the ACTUAL archived section dump
        path with the result; every dump stays in run_dir as evidence."""
        section_name = f"{name}-section"
        xml = None
        dump_name = None
        for attempt in range(SHELF_SCROLL_SWIPES + 1):
            dump_name = f"{section_name}-{attempt:02d}"
            xml = self._dump(adb, run_dir, dump_name)
            if xml is not None and self._shelf_section_visible(xml):
                break
            header = xml and find_label_bounds(xml, SHELF_SECTION_HEADER)
            restore = xml and find_label_bounds(xml, SHELF_RESTORE_MARKER)
            xml, dump_name = None, None
            if attempt == SHELF_SCROLL_SWIPES:
                break
            # A full swipe can skip over a viewport that contains both anchors.
            if header and not restore:
                adb.shell("input", "swipe", "540", "1700", "540", "1100", "600")
            elif restore and not header:
                adb.shell("input", "swipe", "540", "1100", "540", "1500", "600")
            else:
                adb.shell("input", "swipe", "540", "1700", "540", "800", "300")
            _sleep(1)
        if xml is None:
            raise CheckFailed(
                f"the Home shelves section was not fully composed within "
                f"{SHELF_SCROLL_SWIPES} swipes (bounded scroll; dumps archived "
                f"under {run_dir} as {section_name}-*.xml)"
            )
        rows = shelf_rows(xml)          # precise refusals, raises on any doubt
        labels = shelf_display_shape(rows)
        head = shelf_head_observation(rows)
        root = _parse_ui_xml(xml)
        anchors = {}
        for node in root.iter("node"):
            text = node.get("text")
            if text in (SHELF_SECTION_HEADER, SHELF_RESTORE_MARKER) \
                    and text not in anchors:
                anchors[text] = list(_bounds_of(node))
        return {"labels": labels,
                "head_label": head["head_label"],
                "head": head["head"],
                "rows": head["rows"],
                "anchors": anchors,
                "capture": os.path.join(run_dir, f"{dump_name}.xml")}, xml

    def seed_home_shelf_order(self, adb, run_dir):
        """Seed a DELIBERATE nondefault persisted-order change through the
        REAL Settings › Home shelves controls on the predecessor: assert the
        stock signature (the unique disabled 'Move up' belongs to the
        'Continue listening' row and 'Recommended for you' can move up),
        dispatch exactly ONE verified enabled 'Move up' on 'Recommended for
        you' (one moveShelf neighbor swap), then bounded READ-ONLY polls —
        NO repeat tap — until the unique disabled 'Move up' belongs to
        'Recommended for you' while 'Continue listening' reads BOTH controls
        enabled (an interior position), re-observed with a settled second
        dump. The displayed labels must stay fixed throughout. This asserts
        the persisted ORDER through the Settings controls only — populated
        Home shelf rendering is NOT claimed."""
        observed, xml = self._read_shelf_order(adb, run_dir, "seed-shelf-order")
        if observed["head_label"] != SHELF_HEAD_LABEL_STOCK:
            raise CheckFailed(
                f"clean-fixture guard: the stock shelf-order signature is "
                f"absent or already reordered (the unique disabled 'Move up' "
                f"container belongs to {observed['head_label']!r}, stock is "
                f"{SHELF_HEAD_LABEL_STOCK!r}); only the stock persisted "
                f"order qualifies for a deliberate reorder seed"
            )
        captures = [observed["capture"]]
        # The seed move binding comes from the SAME composed dump the stock
        # signature was read from: one verified enabled 'Move up' on the
        # mover row, then never another shelf tap in this journey.
        coords = shelf_move_binding(xml, SHELF_MOVER_LABEL, "up")
        self._tap(adb, coords)
        move_taps = 1
        matched = None
        poll_reads = 0
        after = None
        for poll in range(SHELF_SEED_POLLS):
            after, _xml = self._read_shelf_order(
                adb, run_dir, f"seed-shelf-order-poll-{poll:02d}")
            captures.append(after["capture"])
            poll_reads += 1
            if self._seeded_signature_matches(after):
                matched = after
                break
            _sleep(POLL_INTERVAL_S)   # a delayed dump: read again, NEVER tap
        if matched is None:
            raise CheckFailed(
                f"the single 'Move up' tap on {SHELF_MOVER_LABEL!r} did not "
                f"land within {SHELF_SEED_POLLS} READ-ONLY polls (no repeat "
                f"tap was made): the unique disabled 'Move up' still reads "
                f"{after['head_label']!r}, expected "
                f"{SHELF_HEAD_LABEL_SEEDED!r}"
            )
        # Settled second dump: a fresh observation that must agree with the
        # matched poll — a flip-flopping or late-rendering screen refuses.
        settled, _xml = self._read_shelf_order(
            adb, run_dir, "seed-shelf-order-settled")
        captures.append(settled["capture"])
        if not self._seeded_signature_matches(settled):
            raise CheckFailed(
                f"the seeded shelf-order signature did not hold on the "
                f"settled re-observation: head reads "
                f"{settled['head_label']!r}, expected "
                f"{SHELF_HEAD_LABEL_SEEDED!r}"
            )
        return {
            "control": "home_shelf_order",
            "label": "Settings › Home shelves persisted order",
            "initial_state": {"head_label": SHELF_HEAD_LABEL_STOCK,
                              "labels": observed["labels"],
                              "anchors": observed["anchors"]},
            "state_before_upgrade": {
                "head_label": SHELF_HEAD_LABEL_SEEDED,
                "head_precedes_label": SHELF_HEAD_LABEL_STOCK,
                "labels": settled["labels"],
                "anchors": settled["anchors"],
            },
            "move_taps": move_taps,
            "poll_reads": poll_reads,
            "captures": captures,
            "scope": SHELF_CLAIM_SCOPE,
        }

    def _seeded_signature_matches(self, observed):
        """The seeded persisted-order signature: the unique disabled 'Move
        up' belongs to the mover row (with its own 'Move down' enabled —
        the real-head shape, never the index -1 both-disabled shape), the
        former head row reads BOTH controls enabled (an interior position
        after the one-neighbor swap), and the static display labels did not
        move. Display shape and head validity are already enforced by the
        parsers; the remaining named-row states are checked here."""
        if observed["head_label"] != SHELF_HEAD_LABEL_SEEDED:
            return False
        rows = observed["rows"]
        former = shelf_unique_row(rows, SHELF_HEAD_LABEL_STOCK)
        if not (former["up_enabled"] and former["down_enabled"]):
            return False
        mover = shelf_unique_row(rows, SHELF_HEAD_LABEL_SEEDED)
        return bool(mover["down_enabled"])

    def verify_home_shelf_order(self, adb, run_dir, seeded_state):
        """After the in-place upgrade and a new launch: read the persisted
        order back through the same REAL Settings controls WITHOUT tapping
        any shelf control, and assert the seeded relationship: the unique
        disabled 'Move up' still belongs to the same head row, the other
        named shelf still reads enabled to move up (the head therefore
        still precedes it), and the static display labels are unchanged. A
        reset to the stock order is reported as exactly that; any other
        divergence is reported as not retained."""
        observed, xml = self._read_shelf_order(
            adb, run_dir, "verify-shelf-order")
        expected_head = seeded_state["head_label"]
        if observed["head_label"] != expected_head:
            if observed["head_label"] == SHELF_HEAD_LABEL_STOCK:
                raise CheckFailed(
                    f"shelf order RESET to the stock default (the unique "
                    f"disabled 'Move up' belongs to "
                    f"{SHELF_HEAD_LABEL_STOCK!r} again): the seeded head "
                    f"{expected_head!r} did not survive the in-place upgrade"
                )
            raise CheckFailed(
                f"shelf order not retained: the unique disabled 'Move up' "
                f"belongs to {observed['head_label']!r}, seeded "
                f"{expected_head!r}"
            )
        rows = observed["rows"]
        other = shelf_unique_row(rows, seeded_state["head_precedes_label"])
        if not other["up_enabled"]:
            raise CheckFailed(
                f"the seeded relationship is broken: "
                f"{seeded_state['head_precedes_label']!r} no longer reads "
                f"an ENABLED 'Move up' container, so the persisted head "
                f"{expected_head!r} preceding it is not observable"
            )
        if not other["down_enabled"]:
            raise CheckFailed(
                f"{seeded_state['head_precedes_label']!r} reads a disabled "
                f"'Move down' container: an ambiguous interior position "
                f"instead of the seeded both-enabled state"
            )
        return {
            "control": "home_shelf_order",
            "state_after_upgrade": {
                "head_label": observed["head_label"],
                "head_precedes_label": seeded_state["head_precedes_label"],
                "labels": observed["labels"],
                "anchors": observed["anchors"],
            },
            "labels_after_upgrade": observed["labels"],
            "shelf_control_taps": 0,
            "captures": [observed["capture"]],
            "scope": SHELF_CLAIM_SCOPE,
        }

    # -- Library › Saved searches (D01.1 saved_searches) ----------------------

    def _saved_wait(self, adb, run_dir, name, predicate,
                    timeout=SCREEN_TIMEOUT_S):
        """Bounded dump-wait on the saved-search route (dumps archived as
        `<name>-NN.xml`); the accepted dump is returned so the binding and
        the assertion always read the SAME archived bytes."""
        return self._wait_for(adb, run_dir, name, predicate, timeout)

    def _saved_tap(self, adb, run_dir, name, xml, **binding):
        """Bind and tap ONCE from an already-archived dump: the binding is
        the exact ancestry rule (tappable_center) and raises precisely on
        absent/ambiguous/disabled/malformed controls. There is no re-bind
        and no second tap anywhere in the saved-search journeys."""
        center = tappable_center(xml, **binding)
        if center is None:
            wanted = next(v for v in binding.values() if v is not None)
            raise CheckFailed(
                f"the {wanted!r} control is on the archived dump but binds "
                f"to no enabled clickable container; refusing to tap a guess"
            )
        self._tap(adb, center)
        return center

    def _saved_open_library(self, adb, run_dir, prefix):
        """Home → Library through the REAL bottom tab (exact text, bound
        through its measured clickable tab container)."""
        xml = self._wait_home(adb, run_dir, f"{prefix}-saved-start-home")
        self._saved_tap(adb, run_dir, f"{prefix}-saved-open-library-tab", xml,
                        text="Library")
        return self._saved_wait(
            adb, run_dir, f"{prefix}-saved-library",
            lambda x: tappable_center(x, text="Saved") is not None
            and saved_screen_title(x) is None,
            HOME_TIMEOUT_S,
        )

    def _saved_return_home(self, adb, run_dir, prefix):
        """Saved searches → Library (the REAL toolbar Back) → Home (the REAL
        bottom tab), so the surrounding journeys always resume from Home."""
        xml = self._saved_wait(
            adb, run_dir, f"{prefix}-saved-back-ready",
            lambda x: tappable_center(x, desc="Back") is not None,
        )
        self._saved_tap(adb, run_dir, f"{prefix}-saved-back", xml, desc="Back")
        xml = self._saved_wait(
            adb, run_dir, f"{prefix}-saved-return-library",
            lambda x: tappable_center(x, text="Home") is not None
            and saved_screen_title(x) is None,
            HOME_TIMEOUT_S,
        )
        self._saved_tap(adb, run_dir, f"{prefix}-saved-home-tab", xml,
                        text="Home")
        return self._wait_home(adb, run_dir, f"{prefix}-saved-back-home")

    def _saved_read_row(self, adb, run_dir, prefix, name, query):
        """Bounded READ-ONLY dump-polls on the Saved searches page until the
        unique seeded row reads back; a delayed render polls again and NEVER
        taps. Returns (row, accepted_xml, poll_reads)."""
        last_failure = None
        for poll in range(SAVED_SEARCH_POLLS):
            xml = self._dump(adb, run_dir, f"{prefix}-saved-row-poll-{poll:02d}")
            poll_reads = poll + 1
            if xml is not None and saved_screen_title(xml) is not None:
                try:
                    return saved_search_row(xml, name, query), xml, poll_reads
                except AmbiguousSwitch:
                    raise
                except CheckFailed as exc:
                    last_failure = exc   # a delayed render: poll, never tap
            _sleep(POLL_INTERVAL_S)
        raise CheckFailed(
            f"the seeded saved search ({name!r}, {query!r}) did not read "
            f"back via Library › Saved within {SAVED_SEARCH_POLLS} "
            f"READ-ONLY polls ({last_failure})"
        )

    def _saved_archive(self, run_dir, name, xml):
        """Archive the accepted dump under its step name as journey evidence
        (known raw sign-in values stripped) and return the archived path."""
        path = os.path.join(run_dir, f"{name}.xml")
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(self._credential_redact(xml))
        return path

    def seed_saved_search(self, adb, run_dir):
        """Seed ONE synthetic saved search through the REAL Library › Saved
        searches route on the predecessor, with the clean-fixture guards
        fail-closed at every stage:

        1. the Saved searches page must read EMPTY (the measured marker,
           zero structural rows) — a pre-existing item is not a clean
           fixture and refuses (no qualifying evidence over prior state);
        2. the Discover search field must be EMPTY before typing (a
           leftover query is prior state and refuses);
        3. a NONBLANK synthetic query is typed and read back EXACTLY from
           the field; the 'Save search' control appears and binds through
           its measured clickable container (Save depends on the typed
           text, never on provider results — no result state is asserted);
        4. the 'Save this search' dialog must carry the typed query as its
           DEFAULT field text (the measured behavior; a different default
           is an unexpected dialog state and refuses);
        5. the name is replaced with a distinct synthetic name (MOVE_END,
           one DEL per default character, type the name) and read back
           EXACTLY from the dialog field;
        6. exactly ONE Save is dispatched, then bounded READ-ONLY polls —
           NO repeat tap — until the row reads back on the Saved searches
           page as the unique structural row whose direct text children are
           exactly (name, query), name above query, re-observed with a
           settled second dump.
        """
        captures = []
        xml = self._saved_open_library(adb, run_dir, "seed")
        self._saved_tap(adb, run_dir, "seed-saved-open-saved-tab", xml,
                        text="Saved")
        empty = self._saved_wait(
            adb, run_dir, "seed-saved-empty",
            lambda x: saved_screen_title(x) is not None,
            HOME_TIMEOUT_S,
        )
        require_empty_saved_screen(empty)
        captures.append(self._saved_archive(run_dir, "seed-saved-empty-initial", empty))
        _sleep(POLL_INTERVAL_S)
        empty = self._saved_wait(
            adb, run_dir, "seed-saved-emptiness-recheck",
            lambda x: saved_screen_title(x) is not None,
        )
        require_empty_saved_screen(empty)
        captures.append(self._saved_archive(run_dir, "seed-saved-empty-final",
                                            empty))
        xml = self._saved_return_home(adb, run_dir, "seed")
        self._saved_tap(adb, run_dir, "seed-saved-open-discover-tab", xml,
                        text="Discover")
        xml = self._saved_wait(
            adb, run_dir, "seed-saved-discover",
            lambda x: find_desc_center(x, "Search") is not None,
        )
        self._saved_tap(adb, run_dir, "seed-saved-open-search", xml,
                        desc="Search")
        blank = self._saved_wait(
            adb, run_dir, "seed-saved-search-open",
            lambda x: search_screen_field(x) is not None,
        )
        captures.append(self._saved_archive(run_dir,
                                            "seed-saved-search-open-final",
                                            blank))
        field_text, field_bounds = search_screen_field(blank)
        if field_text != "":
            raise CheckFailed(
                f"the Discover search field reads {field_text!r} before "
                f"seeding: the fixture is not clean (a leftover query is "
                f"prior state — possible prior seeding); only a BLANK "
                f"field seeds qualifying evidence"
            )
        # The EditText IS the measured tappable target (it is the enabled,
        # clickable field on both builds); tap its validated center once.
        self._saved_tap(adb, run_dir, "seed-saved-focus-query", blank,
                        text="", editable=True)
        focused_query = self._saved_wait(
            adb, run_dir, "seed-saved-query-focused",
            lambda x: search_screen_field(x, require_focus=True) is not None,
        )
        if search_screen_field(focused_query, require_focus=True) != ("", field_bounds):
            raise CheckFailed("the focused query field differs from the tapped blank search field")
        captures.append(self._saved_archive(run_dir, "seed-saved-query-focused-final",
                                            focused_query))
        adb.shell("input", "text", SAVED_SEARCH_SEED_QUERY)
        typed = self._saved_wait(
            adb, run_dir, "seed-saved-query-entry",
            lambda x: search_screen_field(x) is not None
            and tappable_center(x, desc="Save search") is not None,
        )
        captures.append(self._saved_archive(run_dir,
                                            "seed-saved-query-entry-final",
                                            typed))
        typed_text, _typed_bounds = search_screen_field(typed)
        if typed_text != SAVED_SEARCH_SEED_QUERY:
            raise CheckFailed(
                f"the search field reads {typed_text!r}, expected the "
                f"typed query {SAVED_SEARCH_SEED_QUERY!r}; refusing to "
                f"save from an unverified field"
            )
        self._saved_tap(adb, run_dir, "seed-saved-save-search", typed,
                        desc="Save search")
        dialog = self._saved_wait(
            adb, run_dir, "seed-saved-dialog",
            lambda x: save_dialog_text(x) is not None,
        )
        captures.append(self._saved_archive(run_dir, "seed-saved-dialog-final",
                                            dialog))
        default_text, _, default_location = _saved_dialog_name(dialog)
        if default_text != SAVED_SEARCH_SEED_QUERY:
            raise CheckFailed(
                f"the {SAVED_SEARCH_DIALOG_TITLE!r} dialog opened with the "
                f"name field reading {default_text!r}, expected the typed "
                f"query {SAVED_SEARCH_SEED_QUERY!r} as the measured "
                f"default; refusing to seed over an unexpected dialog state"
            )
        self._saved_tap(adb, run_dir, "seed-saved-focus-name", dialog,
                        text=SAVED_SEARCH_SEED_QUERY, editable=True, dialog=True)
        focused_name = self._saved_wait(
            adb, run_dir, "seed-saved-name-focused",
            lambda x: save_dialog_text(x, require_focus=True) is not None,
        )
        focused_text, _, focused_location = _saved_dialog_name(focused_name, require_focus=True)
        if (focused_text, focused_location) != (default_text, default_location):
            raise CheckFailed("the focused name field differs from the tapped field within the save dialog")
        captures.append(self._saved_archive(run_dir, "seed-saved-name-focused-final",
                                            focused_name))
        # Replace the default with the synthetic name, exactly like the
        # proven route: cursor to end, one DEL per default character, type.
        adb.shell("input", "keyevent", KEYEVENT_MOVE_END)
        for _ in SAVED_SEARCH_SEED_QUERY:
            adb.shell("input", "keyevent", KEYEVENT_DEL)
        adb.shell("input", "text", SAVED_SEARCH_SEED_NAME)
        named = None
        named_text = None
        for poll in range(SAVED_SEARCH_POLLS):
            dump = self._dump(adb, run_dir, f"seed-saved-name-entry-{poll:02d}")
            named_text = save_dialog_text(dump) if dump is not None else None
            if named_text == SAVED_SEARCH_SEED_NAME:
                named = dump
                break
            _sleep(POLL_INTERVAL_S)
        if named is None:
            raise CheckFailed(
                f"the dialog name field reads {named_text!r}, expected the "
                f"replaced synthetic name {SAVED_SEARCH_SEED_NAME!r} after "
                f"the replacement sequence (a default reset or a partial "
                f"replacement never qualifies)"
            )
        captures.append(self._saved_archive(run_dir, "seed-saved-name-entry-final",
                                            named))
        self._saved_tap(adb, run_dir, "seed-saved-confirm", named, text="Save", dialog=True)
        # Bounded READ-ONLY polls: navigate ONCE back to the Saved searches
        # page (no second Save, no edit), then dump-poll until the row
        # reads. A delayed render never causes another tap.
        xml = self._saved_wait(
            adb, run_dir, "seed-saved-close-search-ready",
            lambda x: tappable_center(x, desc="Close search") is not None,
        )
        self._saved_tap(adb, run_dir, "seed-saved-close-search", xml,
                        desc="Close search")
        xml = self._saved_wait(
            adb, run_dir, "seed-saved-return-discover",
            lambda x: tappable_center(x, text="Library") is not None,
        )
        self._saved_tap(adb, run_dir, "seed-saved-return-library-tab", xml,
                        text="Library")
        xml = self._saved_wait(
            adb, run_dir, "seed-saved-return-saved-ready",
            lambda x: tappable_center(x, text="Saved") is not None
            and saved_screen_title(x) is None,
        )
        self._saved_tap(adb, run_dir, "seed-saved-return-saved-tab", xml,
                        text="Saved")
        row, matched, poll_reads = self._saved_read_row(
            adb, run_dir, "seed", SAVED_SEARCH_SEED_NAME,
            SAVED_SEARCH_SEED_QUERY)
        captures.append(self._saved_archive(run_dir, "seed-saved-row-poll-final",
                                            matched))
        settled = self._saved_wait(
            adb, run_dir, "seed-saved-settled",
            lambda x: saved_screen_title(x) is not None,
        )
        row_settled = saved_search_row(settled, SAVED_SEARCH_SEED_NAME,
                                       SAVED_SEARCH_SEED_QUERY)
        captures.append(self._saved_archive(run_dir, "seed-saved-settled-final",
                                            settled))
        self._saved_return_home(adb, run_dir, "seed")
        return {
            "control": "saved_search",
            "label": "Library › Saved searches",
            "initial_state": {"rows": 0,
                              "empty_marker": SAVED_SEARCH_EMPTY_MARKER},
            "state_before_upgrade": {
                "name": SAVED_SEARCH_SEED_NAME,
                "query": SAVED_SEARCH_SEED_QUERY,
                "row_bounds": list(row["bounds"]),
                "name_bounds": list(row["name_bounds"]),
                "query_bounds": list(row["query_bounds"]),
                "screen_rows": 1,
            },
            "settled_row_bounds": list(row_settled["bounds"]),
            "save_taps": 1,
            "poll_reads": poll_reads,
            "captures": captures,
            "scope": SAVED_SEARCH_CLAIM_SCOPE,
        }

    def verify_saved_search(self, adb, run_dir, seeded_state):
        """After the in-place upgrade and a new launch: read the seeded row
        back via Library › Saved WITHOUT saving or editing anything on the
        candidate — the only taps are REAL navigation (Library tab, Saved
        tab, Back, Home tab), never Save search / Rename / Run search /
        Delete, and no dialog is ever opened. The row must be the unique
        structural row with the SAME name and query as same-row text
        siblings; a reset (empty page), a detached summary, a substring
        name, a substituted name/query or a duplicate row fails with its
        own message, re-observed with a settled second dump."""
        name = seeded_state["name"]
        query = seeded_state["query"]
        captures = []
        xml = self._saved_open_library(adb, run_dir, "verify")
        self._saved_tap(adb, run_dir, "verify-saved-open-saved-tab", xml,
                        text="Saved")
        try:
            row, matched, poll_reads = self._saved_read_row(
                adb, run_dir, "verify", name, query)
        except CheckFailed as exc:
            # The verify-side verdict names the loss for what it is; the
            # seeded diagnosis (empty page / substitution / detached
            # summary / duplicate) rides along verbatim.
            raise CheckFailed(f"state lost in upgrade: {exc}") from exc
        captures.append(self._saved_archive(run_dir,
                                            "verify-saved-row-poll-final",
                                            matched))
        settled = self._saved_wait(
            adb, run_dir, "verify-saved-settled",
            lambda x: saved_screen_title(x) is not None,
        )
        saved_search_row(settled, name, query)   # the settled read must agree
        captures.append(self._saved_archive(run_dir, "verify-saved-settled-final",
                                            settled))
        self._saved_return_home(adb, run_dir, "verify")
        return {
            "control": "saved_search",
            "state_after_upgrade": {
                "name": name,
                "query": query,
                "row_bounds": list(row["bounds"]),
                "name_bounds": list(row["name_bounds"]),
                "query_bounds": list(row["query_bounds"]),
                "screen_rows": 1,
            },
            "screen_rows_after_upgrade": 1,
            "saved_row_action_taps": 0,
            "save_or_edit_taps": 0,
            "poll_reads": poll_reads,
            "captures": captures,
            "scope": SAVED_SEARCH_CLAIM_SCOPE,
        }

    # -- Audiobookshelf credential scope (D01.1 credentials_scope) -----------

    def credential_lane_enabled(self):
        flag = self.manifest.get("credential_fixture")
        return bool(flag and flag.get("enabled") is True)

    def _credential_fixture_open(self, adb, run_dir):
        """Start the loopback listener and create the ONE exact owned
        reverse tuple, exactly like the proven diagnostic: `reverse
        --no-rebind tcp:0 tcp:<host>` — the ASSIGNED guest port is parsed
        fail-closed, read back via the STRICT canonical `reverse --list`
        grammar (unstripped wire bytes; empty table = one newline), and
        recorded as the tuple (guest, host) this driver owns. The handle is
        registered BEFORE the reverse steps, so even a SETUP failure leaves
        an archivable, closable lane (the listener is still stopped and the
        evidence archived by the case's finally)."""
        if not self.credential_lane_enabled():
            return None
        here = os.path.dirname(os.path.abspath(__file__))
        if here not in sys.path:
            sys.path.insert(0, here)
        try:
            import credential_fixture  # companion host module (same dir)
        except ImportError as exc:  # pragma: no cover - packaging error
            raise Refused(
                "the credential fixture lane is enabled but the companion "
                f"host module credential_fixture.py is unavailable: {exc}"
            ) from exc
        fixture = credential_fixture.CredentialScopeFixture()
        fixture.__enter__()
        handle = {"fixture": fixture, "guest": None,
                  "host_port": fixture.host_port, "run_dir": run_dir,
                  "boundary": None}
        self._credential = handle
        # known raw sign-in values are stripped from every archived artifact
        self._credential_redactor = fixture.redact
        primary = None
        try:
            rc, out, err = adb.raw("reverse", "--no-rebind", "tcp:0",
                                   f"tcp:{fixture.host_port}")
            if rc != 0:
                primary = (
                    f"`adb reverse --no-rebind tcp:0` failed (rc={rc}, "
                    f"err={err[:120]!r}); the loopback fixture cannot be "
                    f"reached without its reverse tuple"
                )
            elif not re.fullmatch(r"[1-9][0-9]{0,4}\n?", out) \
                    or int(out.strip()) > 65535:
                primary = (
                    f"adb did not provide a valid assigned guest port "
                    f"(got {out[:40]!r})"
                )
            if primary is not None:
                # allocation failed BEFORE a guest was received: if the
                # canonical list now shows a mapping TO OUR fixture host,
                # report it visibly as UNRESOLVED — no cleanup without a
                # proven exact assigned tuple
                try:
                    rows = self._credential_reverse_rows(adb)
                    unresolved = [g for g, h in rows.items()
                                  if h == fixture.host_port]
                except CheckFailed:
                    unresolved = []
                if unresolved:
                    primary += (
                        f"; the canonical list carries mapping(s) to THIS "
                        f"fixture host port (guest(s) {sorted(unresolved)}) "
                        f"that cannot be proven ours — reported UNRESOLVED "
                        f"and left untouched"
                    )
                raise CheckFailed(primary)
            guest = int(out.strip())
            handle["guest"] = guest
            fixture.set_device_port(guest)
            self._credential_reverse_readback(adb, handle,
                                              "the assigned reverse pair "
                                              "did not match readback")
            return handle
        except CheckFailed:
            # conservative recovery: re-list ONCE with the strict grammar;
            # the exact unambiguous tuple is cleaned, ambiguity is left
            # untouched and reported
            try:
                self._credential_reverse_recover(adb, handle)
            except CheckFailed as recovery_exc:
                handle["setup_recovery_failure"] = str(recovery_exc)
            raise

    def _credential_reverse_rows(self, adb):
        """The canonical strict read of `adb reverse --list` over UNSTRIPPED
        wire bytes (empty table = one newline)."""
        rc, out, err = adb.raw("reverse", "--list", strip_output=False)
        if rc != 0:
            raise CheckFailed(
                f"`adb reverse --list` failed (rc={rc}, err={err[:120]!r})"
            )
        return parse_reverse_list(out.replace("\r\n", "\n"))

    def _credential_reverse_readback(self, adb, handle, message):
        rows = self._credential_reverse_rows(adb)
        if rows.get(handle["guest"]) != handle["host_port"]:
            raise CheckFailed(
                f"{message} (guest {handle['guest']} -> "
                f"{rows.get(handle['guest'])!r}, expected "
                f"{handle['host_port']})"
            )

    def _credential_reverse_recover(self, adb, handle):
        """One conservative recovery after a failed readback: re-read the
        canonical list; clean ONLY the exact unambiguous tuple (guest -> our
        host port, verified by a fresh strict list); anything ambiguous or
        mismatched is left untouched and reported."""
        rows = self._credential_reverse_rows(adb)
        guest = handle["guest"]
        if guest is None and handle["host_port"] in rows.values():
            raise CheckFailed("reverse allocation ownership remained unresolved")
        if guest not in rows:
            return   # already gone: nothing to clean
        if rows[guest] != handle["host_port"]:
            raise CheckFailed(
                "refusing to clean a reverse tuple that changed owner "
                f"(guest {guest} -> {rows[guest]!r})"
            )
        adb.raw("reverse", "--remove", f"tcp:{guest}")
        rows = self._credential_reverse_rows(adb)
        if guest in rows:
            raise CheckFailed("reverse removal could not be verified")

    def _credential_fixture_close(self, adb, handle):
        """Conservative cleanup, exactly like the proven diagnostic's
        ownership rule: the exact tuple is verified by the STRICT canonical
        list before removal, and absence is verified by a SUCCESSFUL fresh
        canonical list (never by a missing substring). Raises fail-closed
        cleanup problems; the caller reports them without masking a primary
        failure."""
        if handle is None:
            return
        try:
            guest = handle.get("guest")
            if guest is not None:
                rows = self._credential_reverse_rows(adb)
                if guest in rows:
                    if rows[guest] != handle["host_port"]:
                        raise CheckFailed(
                            "refusing to remove a changed reverse mapping "
                            f"(guest {guest} now maps to {rows[guest]!r})"
                        )
                    rc, _out, err = adb.raw("reverse", "--remove",
                                            f"tcp:{guest}")
                    if rc != 0:
                        raise CheckFailed(
                            f"`adb reverse --remove` failed (rc={rc}, "
                            f"err={err[:120]!r})"
                        )
                    rows = self._credential_reverse_rows(adb)
                    if guest in rows:
                        raise CheckFailed(
                            "reverse removal could not be verified"
                        )
        finally:
            handle["events"] = handle["fixture"].seal()
            if self._credential is handle:
                self._credential = None

    def _credential_evidence(self, handle, record, run_dir):
        """Archive the redacted request evidence and the phase evidence in
        the run directory, exactly like the diagnostic's receipts (known
        raw sign-in values stripped). Runs on every exit path of a
        lane-enabled case (also on setup, teardown and cleanup failures)."""
        events = handle["events"]
        with open(os.path.join(run_dir, "request-evidence.json"), "w",
                  encoding="utf-8") as handle_out:
            handle_out.write(self._credential_redact(
                json.dumps(events, indent=2) + "\n"))
        seeded = None
        for obs in (record.get("seed") or {}).get("observations", []):
            if obs.get("control") == "credentials_scope":
                seeded = obs
                break
        measured = {
            "package": self.manifest["package"],
            "serial": record.get("serial"),
            "predecessor_last_sequence": handle.get("boundary"),
            "version_code_before": (record.get("predecessor") or {}).get(
                "version_code"),
            "version_code_after": (record.get("candidate") or {}).get(
                "version_code"),
            "result": ("observed" if record.get("result") == "pass"
                       else "failed"),
            "setup_recovery_failure": record.get("credential_setup_recovery_failure"),
            "cleanup_failure": record.get("cleanup_failure"),
        }
        in_place = ((record.get("in_place_evidence") or {}).get("before")
                    or {}).get("firstInstallTime")
        if in_place is not None:
            measured["first_install_time"] = in_place
        if seeded is not None:
            measured["predecessor_pid"] = seeded["state_before_upgrade"].get(
                "predecessor_pid")
        with open(os.path.join(run_dir, "phase-evidence.json"), "w",
                  encoding="utf-8") as handle_out:
            handle_out.write(self._credential_redact(
                json.dumps(measured, indent=2) + "\n"))

    def _credential_stop_predecessor(self, adb, seed, user_id):
        """Stop the verified seed process after all predecessor UI work."""
        state = next(o["state_before_upgrade"] for o in seed["observations"]
                     if o["control"] == "credentials_scope")
        package = self.manifest["package"]
        rc, out, err = adb.shell_status_full(f"pidof {package}")
        if err != "":
            raise CheckFailed(
                f"the pre-stop liveness probe wrote to stderr "
                f"({err[:80]!r}); the PID outcome is not affirmative"
            )
        if rc != 0 or not re.fullmatch(r"[1-9][0-9]*\n?", out) \
                or out.rstrip("\n") != state["predecessor_pid"]:
            raise CheckFailed("the credential seed process did not remain running until the upgrade")
        adb.shell("am", "force-stop", "--user", str(user_id), package)
        rc, out, err = adb.shell_status_full(f"pidof {package}")
        if rc != 1 or out != "" or err != "":
            raise CheckFailed(
                f"the predecessor departure after the stop is not affirmative "
                f"(pidof rc={rc}, stdout={out[:40]!r}, "
                f"stderr={err[:40]!r}); only rc=1 with empty stdout AND "
                f"empty stderr proves the stop"
            )
        state["predecessor_stopped"] = True

    def _credential_close_settings(self, adb, run_dir, prefix):
        """Close the credential Settings route the way the REAL screen
        allows: the Settings toolbar Back is bound ONCE (grounded by the
        Settings title in the same toolbar run — the exact text plus the
        existing ancestry binding) and the return is verified with the
        existing `_wait_home` PLUS the toolbar gear. The bottom tabs are
        never touched: on the real Home screen the 'Home' label is the
        SELECTED tab and carries NO clickable owner (the measured
        `_saved_return_home` hang on real API 29)."""
        xml = self._saved_wait(
            adb, run_dir, f"{prefix}-close-settings-ready",
            lambda x: tappable_center(x, desc="Back") is not None
            and find_label_bounds(x, "Settings") is not None,
        )
        self._saved_tap(adb, run_dir, f"{prefix}-close-settings-back", xml,
                        desc="Back")
        home = self._wait_home(adb, run_dir, f"{prefix}-close-home")
        if find_desc_center(home, "Settings") is None:
            raise CheckFailed(
                "the Home screen after the credential Settings close does "
                "not render the toolbar gear; refusing an unexpected "
                "destination"
            )
        return home

    def _credential_boundary(self, adb, record):
        """The diagnostic-proven attribution: the predecessor process is
        STOPPED and affirmatively ABSENT (pidof rc=1 with EMPTY output only
        — rc 127/255, any other code, or any output means NO proof) BEFORE
        the candidate install, the absence is re-verified AFTER the
        install and BEFORE the candidate launch, and the fixture sequence
        cursor is taken at that second absence witness. Sequences are assigned by the fixture
        at REQUEST INGRESS, so an in-flight predecessor response completing
        after the cursor keeps its ingress sequence and can never become
        candidate evidence."""
        handle = self._credential
        seeded = None
        for obs in (record.get("seed") or {}).get("observations", []):
            if obs.get("control") == "credentials_scope":
                seeded = obs
                break
        if seeded is None:
            raise CheckFailed(
                "the credential boundary cannot be taken: the seed record "
                "carries no credentials_scope observation"
            )
        state = seeded["state_before_upgrade"]
        pid = state.get("predecessor_pid")
        if not pid or not state.get("predecessor_stopped"):
            raise CheckFailed(
                "the seed record carries no verified predecessor stop "
                "(PID captured and affirmatively departed before the "
                "install); the exit boundary cannot be taken"
            )
        _rc, out, _err = adb.shell_status_full(
            f"pidof {self.manifest['package']}")
        if _rc != 1 or out != "" or _err != "":
            raise CheckFailed(
                f"the predecessor absence re-verification after the "
                f"in-place install is not affirmative (pidof rc={_rc}, "
                f"output={out[:40]!r}, stderr={_err[:40]!r}); only rc=1 "
                f"with empty stdout AND empty stderr proves the departure"
            )
        handle["boundary"] = handle["fixture"].snapshot_count()
        return {"predecessor_pid": pid,
                "predecessor_last_sequence": handle["boundary"]}

    def _credential_final_window(self, handle):
        """The FINAL captured event window, evaluated at verdict time from
        the fixture's sealed frozen snapshot (never from a one-time
        snapshot taken before the return navigation):

        - exactly ONE login attempt across ALL phases: the completed,
          accepted, configured, matched, no-auth seed POST — any other
          login-route event (any method, any authority, any status,
          including rejected PUT/HEAD/other-authority attempts before the
          seed success and after the install) is a red;
        - NO Authorization on ANY non-configured authority in EITHER phase;
        - no orphan or duplicate envelope anywhere;
        - EACH phase (pre- and post-boundary) carries at least one
          CORRELATED pair: a complete matched configured 302 (GET, auth
          matched, response completed) whose one-use receiver ID was issued
          at an EARLIER sequence, plus the complete anonymous redirect 200
          (GET, redirect authority, no auth, completed) of the SAME
          receiver — an independent complete pair in the OTHER phase, or a
          complete issuer with an incomplete partner, cannot satisfy it.
        """
        if handle.get("boundary") is None:
            raise CheckFailed(
                "the credential phase boundary is missing at verdict "
                "time; the before/after attribution cannot be proven"
            )
        events = handle["events"]
        boundary = handle["boundary"]
        unclassified = [e for e in events
                        if not e["handler_finished"] or e["unparsed_request"]
                        or not (e["connection_eof"] or e["request_framing_complete"])]
        if unclassified:
            raise CheckFailed(
                f"{len(unclassified)} accepted connection(s) could not be classified; "
                "the authorization scope cannot be verified"
            )
        logins = [e for e in events if e["route"] == "login"]
        accepted = [e for e in logins
                    if e["method"] == "POST"
                    and e["authority"] == "configured"
                    and e["status"] == 200
                    and e["login_matched_fixture"]
                    and not e["authorization_present"]
                    and e["response_completed"]]
        if (len(accepted) != 1 or len(logins) != 1
                or accepted[0]["sequence"] > boundary):
            methods = sorted({e.get("method") or "?" for e in logins})
            authorities = sorted({e["authority"] for e in logins})
            statuses = sorted({str(e["status"]) for e in logins})
            raise CheckFailed(
                "exactly ONE login attempt is permitted across all phases "
                f"— the completed accepted configured matched no-auth seed "
                f"POST; observed login-route events={len(logins)} "
                f"(accepted configured matched POST={len(accepted)}, "
                f"methods={methods}, authorities={authorities}, "
                f"statuses={statuses}); a rejected attempt before the "
                f"seed success or after the install still invalidates the "
                f"phase"
            )
        leaked = [e for e in events
                  if e["authority"] != "configured"
                  and e["authorization_present"]]
        if leaked:
            raise CheckFailed(
                f"{len(leaked)} request(s) on a NON-configured authority "
                f"carried an Authorization header (in "
                f"{sorted({e['authority'] for e in leaked})}); the "
                f"credential scope was widened"
            )
        orphans = [e for e in events if e.get("orphan_envelope")]
        if orphans:
            raise CheckFailed(
                f"{len(orphans)} orphan/duplicate envelope request(s) were "
                f"observed; a restore proven by an orphan or duplicate "
                f"envelope is not a restore"
            )

        def correlated_pair(window, phase):
            issued = {e["redirect_issued"]: e["sequence"] for e in window
                      if e.get("redirect_issued")
                      and e["status"] == 302
                      and e["method"] == "GET"
                      and e["authority"] == "configured"
                      and e["authorization_matched_fixture"]
                      and e["response_completed"]}
            consumed = {}
            for e in window:
                if ("redirect_consumed" in e
                        and e["status"] == 200
                        and e["method"] == "GET"
                        and e["authority"] == "redirect"
                        and not e["authorization_present"]
                        and e["response_completed"]):
                    consumed.setdefault(e["redirect_consumed"], []).append(
                        e["sequence"])
            pairs = [rid for rid, seqs in consumed.items()
                     if rid in issued and len(seqs) == 1
                     and seqs[0] > issued[rid]]
            if not pairs:
                raise CheckFailed(
                    f"state lost in upgrade: the {phase} phase carries no "
                    f"correlated complete pair (matched configured 302 "
                    f"issuer + anonymous redirect 200 of the SAME one-use "
                    f"receiver, issuer earlier, exact status/authority/"
                    f"method/completion); issued={len(issued)}, "
                    f"consumed={len(consumed)} — an independent complete "
                    f"pair in the other phase, an earlier receiver, or a "
                    f"cross-phase receiver cannot satisfy this phase"
                )
            return sorted(pairs)

        seed_window = [e for e in events if e["sequence"] <= boundary]
        candidate_window = [e for e in events if e["sequence"] > boundary]
        seed_pairs = correlated_pair(seed_window, "seed")
        candidate_pairs = correlated_pair(candidate_window, "candidate")
        return {"boundary": boundary,
                "seed_correlated_receivers": seed_pairs,
                "candidate_correlated_receivers": candidate_pairs,
                "candidate_matched_libraries": sum(
                    1 for e in candidate_window if e["route"] == "libraries"
                    and e["authority"] == "configured"
                    and e["authorization_matched_fixture"]
                    and e["response_completed"]),
                "candidate_completed_envelopes": sum(
                    1 for e in candidate_window
                    if e["route"] == "library-envelope"
                    and e["status"] == 200 and e["response_completed"]),
                "login_attempts_after_seed_login": max(
                    0, len(logins) - 1),
                "cross_authority_authorization": len(leaked),
                "orphan_envelopes": len(orphans),
                "final_sequence": events[-1]["sequence"] if events else 0}

    def _credential_recovery_swipe(self, adb, attempt, schedule):
        """The measured READ-ONLY viewport recovery after a failed poll:
        bounded swipes whose DIRECTION IS PER PHASE (the live measured
        evidence: the mixed UP/DOWN walk failed post-Connect — DOWN walked
        the viewport AWAY to Home shelves/Discovery — while the proven
        phased diagnostic recovered with bounded UP swipes only). NEVER a
        tap: the Connect action is dispatched at most once per run."""
        direction = dict(schedule).get(attempt)
        if direction == "up":
            # finger moves DOWN the screen: the content scrolls UP
            adb.shell("input", "swipe", "540", "730", "540", "1460", "300")
        elif direction == "down":
            adb.shell("input", "swipe", "540", "1710", "540", "735", "300")
        _sleep(1)

    def _credential_fill_field(self, adb, run_dir, label, value):
        """Fill ONE nested-label credential field exactly like the proven
        route: bounded scroll to the composed field, assert the field's own
        binding agrees with its label's clickable owner (measured identity),
        tap, and proceed only on OBSERVED focus of that exact field and only
        when it reads EMPTY (a pre-filled field is prior state and refuses).
        The value is typed through the stdin-piped secret channel (never in
        argv/audit, no secret-channel output); the measured IME dismiss
        (keyevent 4) follows when the keyboard is shown."""
        for attempt in range(CREDENTIAL_FOCUS_POLLS):
            xml = self._scroll_until(
                adb, run_dir, f"seed-credential-field-{label}-{attempt:02d}",
                lambda x: label in credential_form_fields(x),
                ROW_SCROLL_SWIPES,
            )
            field, bounds = credential_form_fields(xml)[label]
            center = ((bounds[0] + bounds[2]) // 2,
                      (bounds[1] + bounds[3]) // 2)
            # the label's nearest clickable owner must be the field itself
            # (the measured identity binding of the proven diagnostic)
            if tappable_center(xml, text=label) != center:
                raise CheckFailed(
                    f"{label!r} did not bind to its own editable control"
                )
            self._tap(adb, center)
            for poll in range(CREDENTIAL_FOCUS_POLLS):
                dump = self._dump(
                    adb, run_dir, f"seed-credential-focus-{label}-{poll:02d}")
                fields = credential_form_fields(dump) if dump else {}
                if label in fields:
                    field, _bounds = fields[label]
                    if _saved_field_focused(field):
                        if field.get("text"):
                            raise CheckFailed(
                                f"the focused {label!r} credential field was "
                                f"not empty: the fixture is not clean "
                                f"(possible prior seeding)"
                            )
                        adb.shell_secret(f"input text {value}")
                        _rc, ime, _err = adb.shell_command(
                            ["dumpsys", "input_method"])
                        if "mInputShown=true" in ime:
                            adb.shell("input", "keyevent", "4")
                        return
                _sleep(POLL_INTERVAL_S)
        raise CheckFailed(
            f"the {label!r} credential field never acquired OBSERVED focus; "
            f"the journey refuses to type into an unfocused control"
        )

    def seed_credential_scope(self, adb, run_dir):
        """Seed ONE synthetic Audiobookshelf account through the REAL
        Settings form against the loopback fixture (no-op when the lane is
        disabled). The INITIAL composition is grounded by the Settings
        title and the Audiobookshelf section row (the fields follow the row
        inside the shared scroll container). The three nested-label fields
        are filled with observed focus and emptiness; the Connect action is
        dispatched AT MOST ONCE and only from its MEASURED sibling run
        (the owner following the Password owner inside the same scroll
        container, contained label, overlapping column band). The connected
        confirmation polls READ-ONLY with the bounded viewport-recovery
        schedule (the real blocker: the card renders below the connected
        label after the keyboard) and couples the card with the fixture's
        correlated phase evidence: exactly one accepted login, at least one
        matched authenticated configured /api/libraries and at least one
        correlated completed anonymous redirect envelope. Finally the
        predecessor process is STOPPED and affirmatively departed (pidof
        rc=1, empty output) — the diagnostic-proven stop boundary."""
        handle = self._credential
        if handle is None:
            return None
        fixture = handle["fixture"]
        endpoint = f"http://127.0.0.1:{handle['guest']}/"
        captures = []
        self._open_settings(adb, run_dir, "seed-credential")
        xml = self._scroll_until(
            adb, run_dir, "seed-credential-form",
            credential_context_ok, MAX_SETTINGS_SCROLL_SWIPES,
        )
        if find_label_bounds(xml, ABS_CREDENTIAL_NOT_CONFIGURED_ROW) is None:
            raise CheckFailed(
                "the credential form is composed but the measured "
                "'not configured' account row is absent; refusing an "
                "unexpected Settings shape"
            )
        captures.append(self._saved_archive(
            run_dir, "seed-credential-form-final", xml))
        for label, value in zip(
                ABS_CREDENTIAL_FORM_LABELS,
                (endpoint, fixture.username, fixture.password)):
            self._credential_fill_field(adb, run_dir, label, value)
        # the Connect dispatch: AT MOST ONCE, bound from the measured
        # sibling run (Password owner -> Connect owner inside the same
        # scroll container). A standalone exact-'Connect' control never
        # dispatches; the bounded wait recovers the viewport read-only.
        connect_center = None
        for poll in range(CREDENTIAL_CONNECT_WINDOW_POLLS):
            xml = self._dump(adb, run_dir, f"seed-credential-connect-{poll:02d}")
            if xml is not None:
                connect_center = credential_connect_center(xml)
                if connect_center is not None:
                    captures.append(self._saved_archive(
                        run_dir, "seed-credential-connect-final", xml))
                    break
            self._credential_recovery_swipe(
                adb, poll, CREDENTIAL_CONNECT_RECOVERY)
        if connect_center is None:
            raise CheckFailed(
                "the Connect action was never bound from its measured "
                "sibling run (the DIRECT next sibling after the Password "
                "EditText inside the same ScrollView, explicitly enabled "
                "and clickable) within "
                f"{CREDENTIAL_CONNECT_WINDOW_POLLS} read-only polls with "
                f"bounded DOWN recovery; an out-of-run, standalone, "
                f"disabled or non-adjacent exact-'Connect' control never "
                f"dispatches"
            )
        window_start = fixture.snapshot_count()
        self._tap(adb, connect_center)
        events = []
        connected = False
        for poll in range(CREDENTIAL_CONNECT_WINDOW_POLLS):
            xml = self._dump(
                adb, run_dir, f"seed-credential-connected-{poll:02d}")
            events = fixture.snapshot()[window_start:]
            issued = {e["redirect_issued"] for e in events
                      if e.get("redirect_issued")}
            correlated = any(
                e.get("redirect_consumed") in issued for e in events
                if "redirect_consumed" in e)
            connected = (
                xml is not None
                and credential_connected_card(xml, endpoint) is not None
                and any(e["route"] == "libraries"
                        and e["authority"] == "configured"
                        and e["authorization_matched_fixture"]
                        and e["response_completed"] for e in events)
                and any(e["route"] == "library-envelope"
                        and e["status"] == 200
                        and e["response_completed"] for e in events)
                and correlated
            )
            if connected:
                break
            if poll + 1 < CREDENTIAL_CONNECT_WINDOW_POLLS:
                # the LIVE-PROVEN post-Connect recovery: bounded UP swipes
                # ONLY (finger DOWN the screen) after every failed poll —
                # the mixed walk moved the viewport AWAY on the signed
                # fixture, while this exact form recovered the card on it
                adb.shell("input", "swipe", "540", "730", "540", "1460",
                          "300")
                _sleep(1)
        leaked = [e for e in events
                  if e["authority"] != "configured"
                  and e["authorization_present"]]
        if leaked:
            raise CheckFailed(
                f"{len(leaked)} request(s) on the OTHER loopback authority "
                f"carried an Authorization header during the SEED connect; "
                f"the credential scope was widened before the upgrade"
            )
        if not connected:
            matched = sum(1 for e in events if e["route"] == "libraries"
                          and e["authority"] == "configured"
                          and e["authorization_matched_fixture"])
            envelopes = sum(1 for e in events
                            if e["route"] == "library-envelope"
                            and e["status"] == 200 and e["response_completed"])
            raise CheckFailed(
                "the connected card and both controlled exchanges were not "
                f"observed together within "
                f"{CREDENTIAL_CONNECT_WINDOW_POLLS} read-only polls with "
                f"bounded viewport recovery: matched configured library "
                f"calls={matched}, completed anonymous envelopes="
                f"{envelopes}"
            )
        accepted = [e for e in events
                    if e["route"] == "login" and e["status"] == 200]
        if len(accepted) != 1:
            raise CheckFailed(
                f"expected exactly ONE accepted sign-in during the connect, "
                f"observed {len(accepted)}"
            )
        captures.append(self._saved_archive(
            run_dir, "seed-credential-connected-final", xml))
        # the diagnostic-proven stop boundary: capture the LIVE PID, return
        # Home, then STOP the predecessor and affirm its DEPARTURE (pidof
        # rc=1 with EMPTY output only) BEFORE the candidate install
        pid = adb.shell("pidof", self.manifest["package"]).strip()
        if not pid:
            raise CheckFailed(
                "the predecessor process was not running after the "
                "connected confirmation; the stop boundary cannot be "
                "seeded"
            )
        self._credential_close_settings(adb, run_dir, "seed-credential")
        return {
            "control": "credentials_scope",
            "label": "Settings › Audiobookshelf account",
            "initial_state": {"connected": False},
            "state_before_upgrade": {
                "endpoint": endpoint,
                "predecessor_pid": pid,
                "login_accepted": len(accepted),
                "matched_libraries": sum(
                    1 for e in events if e["route"] == "libraries"
                    and e["authority"] == "configured"
                    and e["authorization_matched_fixture"]),
                "completed_envelopes": sum(
                    1 for e in events if e["route"] == "library-envelope"
                    and e["status"] == 200 and e["response_completed"]),
            },
            "captures": captures,
            "scope": ABS_CREDENTIAL_CLAIM_SCOPE,
        }

    def verify_credential_scope(self, adb, run_dir, seeded_state):
        """After the in-place upgrade and a new launch: the SAME connected
        endpoint reads back through the REAL Settings card with NO editable
        credential fields — the Audiobookshelf row grounds the section, the
        connected status card must FOLLOW the row in the same scroll run,
        and NO editable of ANY shape (nested-label or content-desc-only) is
        allowed in that section, EVEN when the expected 'Connected to' text
        is not composed. The retained credential authenticates with ZERO
        new sign-ins; the exchange correlation and scope checks are finally
        evaluated at verdict time from the fixture's immutable snapshot
        (the final window)."""
        handle = self._credential
        if handle is None:
            raise CheckFailed(
                "the credential fixture is not active during verify; "
                "refusing to assert credential retention from a missing "
                "fixture"
            )
        fixture = handle["fixture"]
        endpoint = seeded_state["endpoint"]
        captures = []
        settings_xml = self._open_settings(adb, run_dir, "verify-credential")
        sources_open = self._enter_discovery_sources(
            adb, run_dir, "verify-credential", settings_xml)
        # the cold readback polls READ-ONLY with bounded viewport recovery
        # (the measured blocker: the card renders below the connected label)
        connected_xml = None
        row_seen = False
        section_editables = []
        last_composed = None
        for poll in range(CREDENTIAL_CONNECTED_POLLS):
            xml = self._dump(
                adb, run_dir, f"verify-credential-connected-{poll:02d}")
            if xml is not None:
                if credential_connected_card(xml, endpoint) is not None:
                    connected_xml = xml
                    break
                editables = credential_section_editables(xml)
                if editables:
                    row_seen = True
                    section_editables = editables
                    last_composed = xml
                    break
            self._credential_recovery_swipe(
                adb, poll, CREDENTIAL_CANDIDATE_CONNECTED_RECOVERY)
        if connected_xml is None and section_editables:
            raise CheckFailed(
                f"state lost in upgrade: the connected account section "
                f"renders {len(section_editables)} editable control(s) of "
                f"ANY shape (nested-label or content-desc-only) "
                f"{section_editables}; a cold readback must not offer or "
                f"perform any credential edit, even when the expected "
                f"'Connected to' text is not composed"
            )
        if connected_xml is None:
            raise CheckFailed(
                f"state lost in upgrade: the connected card for "
                f"{endpoint!r} did not read back through Settings within "
                f"{CREDENTIAL_CONNECTED_POLLS} read-only polls with "
                f"bounded viewport recovery"
            )
        captures.append(self._saved_archive(
            run_dir, "verify-credential-connected-final", connected_xml))
        # the status-card association: the Audiobookshelf row precedes the
        # connected label inside the same scroll run
        root = _parse_ui_xml(connected_xml)
        nodes = list(root.iter("node"))
        row_index = next((i for i, n in enumerate(nodes)
                          if n.get("text") == ABS_CREDENTIAL_SECTION_ROW), None)
        label_index = next((i for i, n in enumerate(nodes)
                            if n.get("text")
                            == ABS_CREDENTIAL_CONNECTED_PREFIX + endpoint),
                           None)
        if row_index is None or label_index is None or row_index > label_index:
            raise CheckFailed(
                "the connected status card is not associated with its "
                "Audiobookshelf section row (the measured shape renders the "
                "row ABOVE the 'Connected to' endpoint inside the same "
                "scroll run)"
            )
        editables = credential_section_editables(connected_xml)
        if editables:
            raise CheckFailed(
                f"state lost in upgrade: the candidate renders "
                f"{len(editables)} editable control(s) of ANY shape "
                f"(nested-label or content-desc-only) "
                f"{editables} inside the connected account section; a cold "
                f"readback must observe the retained credential without "
                f"offering or performing any credential edit"
            )
        captures.append(self._saved_archive(
            run_dir, "verify-credential-settled-final", connected_xml))
        if sources_open:
            self._leave_discovery_sources(adb, run_dir, "verify-credential")
        self._credential_close_settings(adb, run_dir, "verify-credential")
        return {
            "control": "credentials_scope",
            "state_after_upgrade": {
                "endpoint": endpoint,
                "connected_label_present": True,
                "editable_credential_fields": 0,
                "captures_note": "exchange correlation is finally "
                                 "evaluated at verdict time over the "
                                 "complete captured window",
            },
            "captures": captures,
            "scope": ABS_CREDENTIAL_CLAIM_SCOPE,
        }

    # -- seed and verify -----------------------------------------------------

    def seed_state(self, adb, run_dir, predecessor, user_id):
        """Seed meaningful, persisted state through the REAL UI on the
        predecessor build: the discovery preference, the predecessor's own
        About version, then a bounded RETURN to the top source rows for the
        exclusions. Each seeded setting must show a DELIBERATE pre-to-post
        state change: a control already in the desired state means the
        fixture is not clean (Auto-Backup restore or prior seeding) and the
        run refuses to seed qualifying evidence over it."""
        self._launch_main(adb, user_id)
        # D01.1 saved_searches: seed ONE synthetic saved search through the
        # REAL Library › Saved searches route while the fixture is provably
        # EMPTY (the journey refuses a nonempty page), starting and ending
        # at Home so the existing settings flow below keeps its exact
        # semantics. The observation rides with the seed record.
        saved = self.seed_saved_search(adb, run_dir)
        # D01.1 credentials_scope: connect ONE synthetic Audiobookshelf
        # account through the REAL Settings form against the loopback
        # fixture (no-op when the manifest lane is disabled), starting and
        # ending at Home so the settings flow below keeps its exact
        # semantics. The observation rides with the seed record.
        credential = self.seed_credential_scope(adb, run_dir)
        self._open_settings(adb, run_dir, "seed")
        seed = {
            "controls": [
                {"control": "setting:include_external_in_recs",
                 "label": INCLUDE_EXTERNAL_LABEL, "desired": "true",
                 "description": SEED_CONTROL_DESCRIPTIONS.get(INCLUDE_EXTERNAL_LABEL)},
                {"control": "source:internet_archive",
                 "label": "Internet Archive", "desired": "false",
                 "description": SEED_CONTROL_DESCRIPTIONS.get("Internet Archive")},
                {"control": "source:knigavuhe",
                 "label": "Книга в Ухе", "desired": "true",
                 "description": SEED_CONTROL_DESCRIPTIONS.get("Книга в Ухе")},
            ],
            "observations": [],
        }
        # Discovery preference first (it sits above About on the real screen),
        # then the About version assertion, then RETURN to the top for sources.
        # Each observation captures the pre-seed state AND the seeded state —
        # the deliberate change is the clean-fixture evidence.
        for control in seed["controls"][:1]:
            initial, xml = self._toggle_switch(
                adb, run_dir, f"seed-{control['control']}",
                control["label"], control["desired"],
                description=control.get("description"), require_change=True,
            )
            observed = read_switch_exact(xml, control["label"],
                                         control.get("description"))
            if observed != control["desired"]:
                raise CheckFailed(
                    f"seed read-back for {control['label']!r} is {observed!r}, "
                    f"expected {control['desired']!r}"
                )
            seed["observations"].append({
                "control": control["control"],
                "label": control["label"],
                "initial_state": initial,
                "state_before_upgrade": observed,
            })
        self._assert_about_version(adb, run_dir, "seed-version", predecessor["version_name"])
        self._scroll_to_top(
            adb, run_dir, "seed-return-to-top",
            lambda xml: find_label_center(xml, "LibriVox") is not None,
        )
        final = ""
        for control in seed["controls"][1:]:
            initial, xml = self._toggle_switch(
                adb, run_dir, f"seed-{control['control']}",
                control["label"], control["desired"],
                description=control.get("description"), require_change=True,
            )
            final = self._dump(adb, run_dir, f"seed-{control['control']}-readback") or ""
            observed = read_switch_exact(final, control["label"],
                                         control.get("description"))
            if observed != control["desired"]:
                raise CheckFailed(
                    f"seed read-back for {control['label']!r} is {observed!r}, "
                    f"expected {control['desired']!r}"
                )
            seed["observations"].append(
                {"control": control["control"], "label": control["label"],
                 "initial_state": initial,
                 "state_before_upgrade": observed}
            )
        with open(os.path.join(run_dir, "seed-final.xml"), "w", encoding="utf-8") as handle:
            handle.write(self._credential_redact(final))
        # D01.1 shelf_order: seed the deliberate nondefault reorder through
        # the REAL Settings › Home shelves controls. Runs AFTER seed-final.xml
        # so the existing evidence slice keeps its exact semantics; the shelf
        # journey archives its own captures and appends its observation.
        seed["observations"].append(saved)
        if credential is not None:
            seed["observations"].append(credential)
        shelf = self.seed_home_shelf_order(adb, run_dir)
        seed["observations"].append(shelf)
        return seed

    def verify_state(self, adb, run_dir, predecessor, candidate, seed, user_id):
        """After the in-place upgrade: relaunch, prove the new version through
        the REAL About section, return to the top source rows, and prove each
        seeded control independently with exact switch reads."""
        self._launch_main(adb, user_id)
        home = self._wait_home(adb, run_dir, "verify")
        for tab in ("Home", "Library", "Discover"):
            if find_text_center(home, tab) is None:
                raise CheckFailed(f"bottom tab {tab!r} missing after upgrade")
        # D01.1 saved_searches: read the seeded row back through the REAL
        # Library › Saved route after the in-place upgrade and new launch,
        # BEFORE the settings flow (the journey starts and ends at Home, so
        # the settings flow below keeps its exact semantics). Refuses from
        # a missing seed: retention is never asserted from thin air.
        seeded = {obs["control"]: obs
                  for obs in seed["observations"]}.get("saved_search")
        if seeded is None:
            raise CheckFailed(
                "the seed record carries no saved_search observation; "
                "the verify journey refuses to assert saved-search "
                "retention from a missing seed"
            )
        observations = []
        observations.append(self.verify_saved_search(
            adb, run_dir, seeded["state_before_upgrade"]))
        # D01.1 credentials_scope: the cold readback through the REAL
        # Settings card — the retained endpoint, no editable credential
        # fields, zero sign-ins, and both controlled exchanges observed
        # after the verified predecessor exit boundary (no-op when the
        # fixture lane is disabled).
        seeded_credential = {obs["control"]: obs
                             for obs in seed["observations"]}.get(
            "credentials_scope")
        if self._credential is not None:
            if seeded_credential is None:
                raise CheckFailed(
                    "the credential fixture is active but the seed record "
                    "carries no credentials_scope observation; retention "
                    "is never asserted from a missing seed"
                )
            observations.append(self.verify_credential_scope(
                adb, run_dir, seeded_credential["state_before_upgrade"]))
        self._open_settings(adb, run_dir, "verify")
        xml, ie_observed = self._read_control(
            adb, run_dir, "verify-setting-include_external",
            INCLUDE_EXTERNAL_LABEL, "true",
            description=SEED_CONTROL_DESCRIPTIONS.get(INCLUDE_EXTERNAL_LABEL),
        )
        observations.append({
            "control": "setting:include_external_in_recs",
            "label": INCLUDE_EXTERNAL_LABEL,
            "state_after_upgrade": ie_observed,
        })
        self._assert_about_version(
            adb, run_dir, "verify-version",
            expected=candidate["version_name"],
            forbid=(predecessor["version_name"],),
        )
        xml = self._scroll_to_top(
            adb, run_dir, "verify-return-to-top", self._source_navigation_visible,
        )
        sources_open = self._enter_discovery_sources(adb, run_dir, "verify", xml)
        for control in seed["controls"]:
            if control["control"] == "setting:include_external_in_recs":
                continue
            xml, observed = self._read_control(
                adb, run_dir, f"verify-{control['control']}",
                control["label"], control["desired"],
                description=control.get("description"),
            )
            observations.append({
                "control": control["control"],
                "label": control["label"],
                "state_after_upgrade": observed,
            })
        with open(os.path.join(run_dir, "verify-final.xml"), "w", encoding="utf-8") as handle:
            handle.write(self._credential_redact(xml))
        if sources_open:
            self._leave_discovery_sources(adb, run_dir, "verify")
        # D01.1 shelf_order: read the seeded order back through the same
        # REAL Settings controls after the in-place upgrade and new launch.
        # Runs AFTER verify-final.xml so the existing evidence slice keeps
        # its exact semantics.
        seeded = {obs["control"]: obs
                  for obs in seed["observations"]}.get("home_shelf_order")
        if seeded is None:
            raise CheckFailed(
                "the seed record carries no home_shelf_order observation; "
                "the verify journey refuses to assert shelf retention from "
                "a missing seed"
            )
        observations.append(self.verify_home_shelf_order(
            adb, run_dir, seeded["state_before_upgrade"]))
        return observations

    # -- retention register ---------------------------------------------------

    def retention_requirements(self, seed_observations, after_observations,
                              enabled_lanes=()):
        """The D01.1 retention register with explicit per-requirement status.
        Asserted rows carry ONLY their own controls' evidence (no shared
        oracle); open rows carry their prerequisite and are never claimed as
        covered. A STRING `executable` value names a gated lane: the row is
        asserted only when that lane is enabled — an absent fixture leaves
        the row open with its prerequisite."""
        before = {obs["control"]: obs for obs in seed_observations}
        after = {obs["control"]: obs for obs in after_observations}
        rows = []
        for requirement in D01_1_RETENTION_REQUIREMENTS:
            row = dict(requirement)
            executable = requirement.get("executable")
            lane = executable if isinstance(executable, str) else None
            if lane is not None:
                executable = lane in enabled_lanes
            if executable:
                controls = requirement["evidence_controls"]
                missing_seed = [c for c in controls if c not in before]
                missing_after = [c for c in controls if c not in after]
                if missing_seed or missing_after:
                    raise CheckFailed(
                        f"missing retention evidence for {requirement['id']}: "
                        f"seed={missing_seed!r}, after_upgrade={missing_after!r}"
                    )
                row["status"] = "asserted"
                row["evidence"] = {
                    "seed": [
                        {"control": before[c]["control"],
                         "state_before_upgrade": before[c]["state_before_upgrade"]}
                        for c in controls
                    ],
                    "after_upgrade": [
                        {"control": after[c]["control"],
                         "state_after_upgrade": after[c]["state_after_upgrade"]}
                        for c in controls
                    ],
                }
                row["evidence_controls"] = list(controls)
                row.pop("prerequisite", None)
            else:
                row["status"] = "open"
                row["prerequisite"] = requirement["prerequisite"]
            rows.append(row)
        return rows

    # -- package truth -------------------------------------------------------

    def _package_state(self, adb):
        out = adb.shell("dumpsys", "package", self.manifest["package"])
        parsed = parse_dumpsys_package(out)
        missing = [key for key, value in parsed.items() if value is None]
        if missing:
            raise CheckFailed(f"dumpsys package missing fields {missing}")
        return parsed

    def _install(self, adb, staged, role, user_id=0):
        """Install the staged artifact bound to its verified bytes, scoped to
        the preflight user: one read of the staged copy, digest re-verified,
        then exactly those bytes streamed as binary stdin to the on-device
        package manager: `adb -s <serial> shell -T pm install --user <uid>
        -r -S <size>`. The user is ALWAYS explicit — on API 29 `pm install`
        without --user targets ALL users. There is no trailing `-` (real
        API 29 rejects it with "Unknown option -") and no pathname reopen
        between the final hash and adb."""
        with open(staged["path"], "rb") as handle:
            data = handle.read()
        digest = sha256_bytes(data)
        if digest != staged["sha256"]:
            raise CheckFailed(
                f"staged {role} bytes changed after validation (read {digest} != "
                f"validated {staged['sha256']}); refusing to install mutated bytes"
            )
        rc, out, err = adb.shell_command(
            ["pm", "install", "--user", str(user_id),
             "-r", "-S", str(len(data))],
            timeout=600, stdin_bytes=data, disable_pty=True)
        if rc != 0 or "Success" not in out:
            raise CheckFailed(
                f"{role} streamed install failed rc={rc}: {(out or err).strip()[:300]}; "
                f"`adb -s <serial> shell -T pm install --user <uid> -r -S <size>` is "
                f"required so the installed bytes are the verified bytes, scoped to "
                f"the preflight user"
            )
        _sleep(SETTLE_AFTER_INSTALL_S)

    def _crash_buffer_marker(self, adb):
        """Run-scoped crash reading: take the DEVICE's current time as the
        lower bound ONCE per case (before anything is installed) instead of
        clearing the buffer — clearing would erase other apps' crash evidence
        and a prior run's entries behind an unchecked result."""
        marker = adb.shell("date", "+%m-%d %H:%M:%S.000").strip()  # shell() quotes
        if not re.fullmatch(r"\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}", marker):
            raise CheckFailed(
                f"could not read the device time for run-scoped crash scoping "
                f"(got {marker!r})"
            )
        return marker

    def _crash_entries(self, adb, since):
        """Read the crash buffer entries newer than the run's marker, with the
        command's return code checked. The buffer is never cleared, so every
        entry — ours and other apps' — survives behind the verdict."""
        rc, out, err = adb.shell_command(
            ["logcat", "-b", "crash", "-d", "-v", "raw", "-T", since], timeout=60)
        if rc != 0:
            raise CheckFailed(
                f"logcat crash buffer read failed rc={rc}: {err[:120]}"
            )
        return out

    def _count_app_crashes(self, entries):
        """Match the exact package in Android's Java and native crash headers.

        The raw logcat format exposes each payload directly, including a
        standalone native Cmdline identity when the rest of its header has
        aged out of the buffer.
        """
        package = self.manifest["package"]
        cmdline_header = f"Cmdline: {package}"
        blocks = re.split(r"--------- beginning of crash", entries)
        hits = []
        for block in blocks:
            java = f"Process: {package}," in block
            native_header = f">>> {package} <<<" in block
            native_cmdline = any(
                line.strip() == cmdline_header
                for line in block.splitlines())
            native_paren = f"({package})" in block
            if java or native_header or native_cmdline or native_paren:
                hits.append(block)
        return len(hits), hits

    # -- one executed case ---------------------------------------------------

    def _run_name(self, case, run_index):
        """Directory name bounded by the case ID: labels may be long (they are
        evidence identifiers, kept whole in the records), but file and
        directory names must never overflow filesystem limits."""
        slug = "-".join(
            re.sub(r"[^A-Za-z0-9]+", "-", label).strip("-").lower()
            for label in case["labels"][:2]
        )
        return f"run-{run_index:02d}-{slug}"[:96]

    def _write_run_evidence(self, record, run_dir, adb):
        record["finished_utc"] = _now_utc()
        record["record_path"] = os.path.join(run_dir, "record.json")
        with open(record["record_path"], "w", encoding="utf-8") as handle:
            json.dump(record, handle, indent=2, ensure_ascii=False)
        with open(os.path.join(run_dir, "adb.log"), "w", encoding="utf-8") as handle:
            handle.writelines(json.dumps(argv) + "\n" for argv in adb.issued)
        self.runs.append(record)

    def _failed_case_record(self, adb, case, run_index, exc, device):
        """A record for a case that failed before its own runner started
        (per-case preflight or staging). Device evidence is LOCAL to this
        case: a later case never inherits an earlier case's metadata."""
        run_name = self._run_name(case, run_index)
        run_dir = os.path.join(self.invocation_dir, run_name)
        os.makedirs(run_dir, exist_ok=True)
        record = {
            "driver_version": DRIVER_VERSION,
            "invocation_id": self.invocation_id,
            "started_utc": _now_utc(),
            "serial": adb.serial,
            "device": device,
            "predecessor": {
                "labels": case["labels"],
                "paths": [entry["path"] for entry in case["entries"]],
                "labels_share_identical_bytes": case["labels_share_identical_bytes"],
                "label_evidence": case.get("label_evidence", {}),
                "sha256": case["pin"]["sha256"],
                "version_code": case["pin"]["version_code"],
                "version_name": case["pin"]["version_name"],
            },
            "steps": [],
            "failure": str(exc),
            "result": "fail",
            "qualifying": False,
        }
        self._write_run_evidence(record, run_dir, adb)
        print(f"FAIL: [{run_name}] {exc}", file=sys.stderr)
        return record

    def run_one(self, adb, case, device, candidate_info, pred_staged, cand_staged,
                run_index, eligible):
        run_name = self._run_name(case, run_index)
        run_dir = os.path.join(self.invocation_dir, run_name)
        os.makedirs(run_dir, exist_ok=True)
        pin = case["pin"]
        user_id = case["flags"].get("user_id", 0)
        isolated = bool(device and device.get("isolated_install"))
        backup_ok = bool(device and device.get("backup_verified_disabled"))
        restore_off = bool(device and device.get("auto_restore_verified_off"))
        eligible = bool(eligible and isolated and backup_ok and restore_off)
        case_kind = ("isolated-upgrade" if eligible
                     else "existing-install-diagnostic" if not isolated
                     else "backup-state-diagnostic")
        record = {
            "driver_version": DRIVER_VERSION,
            "invocation_id": self.invocation_id,
            "started_utc": _now_utc(),
            "serial": adb.serial,
            "device": device,
            "case_kind": case_kind,
            "isolated_install_eligible": isolated,
            "backup_verified_disabled": backup_ok,
            "qualifying": False,
            "predecessor": {
                "labels": case["labels"],
                "paths": [entry["path"] for entry in case["entries"]],
                "labels_share_identical_bytes": case["labels_share_identical_bytes"],
                "label_evidence": case["label_evidence"],
                "staged": pred_staged,
                "isolated_install": isolated,
                "sha256": pin["sha256"],
                "version_code": pin["version_code"],
                "version_name": pin["version_name"],
            },
            "candidate": dict(candidate_info,
                              label=self.manifest["candidate"].get("label", DEFAULT_CANDIDATE_LABEL),
                              staged=cand_staged),
            "steps": [],
            "result": "fail",
        }

        def step(name, detail=""):
            detail = self._credential_redact(detail)
            record["steps"].append({"step": name, "status": "pass", "detail": detail})
            print(f"PASS: [{run_name}] {name}" + (f" - {detail}" if detail else ""))

        # the D01.1 credentials_scope lane handle (None unless the fixture
        # lane is enabled); evidence is archived on BOTH verdict paths
        credential_handle = None
        cleanup_problem = None
        try:
            # Run-scoped crash reading: no buffer clearing — take the device
            # time marker BEFORE anything is installed, and verify presence
            # probe and installs in that order.
            crash_since = self._crash_buffer_marker(adb)
            self._install(adb, pred_staged, "predecessor",
                          user_id=case["flags"].get("user_id", 0))
            step("install_predecessor", ", ".join(case["labels"]))

            rc, listed, _err = adb.shell_command(
                ["pm", "list", "packages", "-u", "--user",
                 str(case["flags"].get("user_id", 0)), self.manifest["package"]])
            present = rc == 0 and parse_package_list(listed, self.manifest["package"])
            if not present:
                raise CheckFailed(
                    "predecessor install reported Success but the package list does "
                    f"not show exactly {self.manifest['package']!r} (rc={rc})"
                )
            step("predecessor_present", present[0])

            before = self._package_state(adb)
            if int(before["versionCode"]) != pin["version_code"]:
                raise CheckFailed(
                    f"installed versionCode {before['versionCode']} != pinned predecessor "
                    f"{pin['version_code']}"
                )
            record["in_place_evidence"] = {"before": before}
            step("predecessor_package_state", json.dumps(before, sort_keys=True))

# D01.1 credentials_scope lane: the loopback listener + the ONE exact
            # owned reverse tuple live from here until the verify journeys
            # are done, on every exit path (conservative ownership-checked
            # cleanup + redacted evidence archived even on failure).
            try:
                credential_handle = self._credential_fixture_open(adb, run_dir)
                seed = self.seed_state(adb, run_dir, pin, case["flags"].get("user_id", 0))
                record["seed"] = seed
                step("seed_state_via_ui", json.dumps(seed["observations"], ensure_ascii=False))

                # Re-verify user isolation immediately before the candidate
                # install: the package replacement must never run against an
                # unexpected foreground user or a multi-user device.
                try:
                    record["user_isolation_before_candidate"] = self._verify_single_user(
                        adb, user_id
                    )
                except Refused as exc:
                    raise CheckFailed(
                        f"user isolation check failed before candidate install: {exc}"
                    ) from exc
                if credential_handle is not None:
                    self._credential_stop_predecessor(adb, seed, user_id)
                self._install(adb, cand_staged, "candidate", user_id=user_id)
                step("install_candidate_in_place", candidate_info["version_name"])

                after = self._package_state(adb)
                record["in_place_evidence"]["after"] = after
                if int(after["versionCode"]) != candidate_info["version_code"]:
                    raise CheckFailed(
                        f"installed versionCode {after['versionCode']} != pinned candidate "
                        f"{candidate_info['version_code']}"
                    )
                if after["firstInstallTime"] != before["firstInstallTime"]:
                    raise CheckFailed(
                        f"firstInstallTime changed {before['firstInstallTime']!r} -> "
                        f"{after['firstInstallTime']!r}: the install was NOT in place "
                        f"(uninstall/reinstall or data reset)"
                    )
                if after["lastUpdateTime"] == before["lastUpdateTime"]:
                    raise CheckFailed(
                        "lastUpdateTime did not change across the upgrade; candidate bytes "
                        "may not have been applied"
                    )
                step("package_state_in_place",
                     f"firstInstallTime stable at {after['firstInstallTime']!r}, "
                     f"lastUpdateTime {before['lastUpdateTime']!r} -> {after['lastUpdateTime']!r}")

                # D01.1 credentials_scope: the affirmative predecessor exit
                # boundary (the exact seed-captured PID is GONE after the
                # in-place install) — only then is the fixture sequence cursor
                # taken, so stale predecessor traffic can never substitute for
                # the candidate-phase restore.
                if credential_handle is not None:
                    record["credential_boundary"] = self._credential_boundary(
                        adb, record)

                record["state_after_upgrade"] = self.verify_state(
                    adb, run_dir, pin, candidate_info, seed,
                    case["flags"].get("user_id", 0)
                )
            finally:
                credential_handle = credential_handle or self._credential
                if credential_handle is not None:
                    try:
                        self._credential_fixture_close(adb, credential_handle)
                    except CheckFailed as cleanup_exc:
                        cleanup_problem = str(cleanup_exc)
                    except (OSError, subprocess.TimeoutExpired) as cleanup_exc:
                        cleanup_problem = (
                            "cleanup adb failure "
                            f"({type(cleanup_exc).__name__})")

            if cleanup_problem is not None:
                raise CheckFailed(f"credential cleanup failed: {cleanup_problem}")
            if credential_handle is not None:
                record["credential_final_window"] = \
                    self._credential_final_window(credential_handle)
                after_observation = next(
                    (o for o in record["state_after_upgrade"]
                     if o.get("control") == "credentials_scope"), None)
                if after_observation is not None:
                    after_observation["state_after_upgrade"].update({
                        "login_attempts_after_boundary":
                            record["credential_final_window"][
                                "login_attempts_after_seed_login"],
                        "matched_libraries_after_boundary":
                            record["credential_final_window"][
                                "candidate_matched_libraries"],
                        "completed_envelopes_after_boundary":
                            record["credential_final_window"][
                                "candidate_completed_envelopes"],
                        "cross_authority_authorization_after_boundary":
                            record["credential_final_window"][
                                "cross_authority_authorization"],
                        "correlated_receivers_after_boundary":
                            record["credential_final_window"][
                                "candidate_correlated_receivers"],
                    })
            step("verify_retained_state_via_ui",
                 json.dumps(record["state_after_upgrade"], ensure_ascii=False))

            entries = self._crash_entries(adb, crash_since)
            # Preserve the entries behind the verdict, then count the app's
            # crashes (Java or native identity) within the run scope only.
            entries_path = os.path.join(run_dir, "crash-buffer-since.txt")
            entries = self._credential_redact(entries)
            with open(entries_path, "w", encoding="utf-8") as handle:
                handle.write(entries)
            crashes, hits = self._count_app_crashes(entries)
            record["crashes_in_buffer"] = crashes
            record["crash_buffer"] = {
                "since": crash_since,
                "entries_archived": entries_path,
                "app_crash_blocks": [block[:400] for block in hits],
                "buffer_cleared": False,
            }
            if crashes != 0:
                raise CheckFailed(f"{crashes} app crashes in the run-scoped crash buffer")
            step("crash_buffer_run_scoped_clean",
                 "0 app crashes since marker (buffer preserved, not cleared)")

            record["retention_requirements"] = self.retention_requirements(
                seed["observations"], record["state_after_upgrade"],
                enabled_lanes=((CREDENTIAL_FIXTURE_LANE,)
                               if self.credential_lane_enabled() else ()),
            )
            record["retention_asserted"] = sum(
                1 for row in record["retention_requirements"] if row["status"] == "asserted"
            )
            record["retention_total"] = len(D01_1_RETENTION_REQUIREMENTS)
            step("d01_1_retention_register",
                 f"{record['retention_asserted']}/{record['retention_total']} asserted; "
                 f"open rows carry stated prerequisites and are not claimed as covered")
            record["result"] = "pass"
        except CheckFailed as exc:
            record["failure"] = self._credential_redact(str(exc))
            print(f"FAIL: [{run_name}] {record['failure']}", file=sys.stderr)
        if cleanup_problem is not None:
            # fail-closed cleanup: reported separately and NEVER masking a
            # primary failure — an otherwise-green run FAILS on it. The
            # verdict is applied BEFORE the phase evidence is written, so a
            # failed run can never say "observed".
            cleanup_problem = self._credential_redact(cleanup_problem)
            record["cleanup_failure"] = cleanup_problem
        failed_handle = credential_handle or self._credential
        if failed_handle is not None:
            setup_recovery_failure = failed_handle.get("setup_recovery_failure")
            if setup_recovery_failure is not None:
                record["credential_setup_recovery_failure"] = (
                    self._credential_redact(setup_recovery_failure))
            self._credential_evidence(failed_handle, record, run_dir)
        # Qualification is SEPARATE from isolation eligibility: eligibility
        # (isolated fixture + verified backup-disabled state) is recorded
        # above; a case only QUALIFIES when it was eligible AND its checks
        # passed. Failed cases are never qualifying.
        record["qualifying"] = bool(eligible and record["result"] == "pass")
        if self._credential_redactor is not None:
            record.update(json.loads(self._credential_redact(
                json.dumps(record, ensure_ascii=False))))
        self._write_run_evidence(record, run_dir, adb)
        self._credential_redactor = None
        return record

    # -- orchestration -------------------------------------------------------

    def _new_invocation_dir(self):
        """A fresh per-invocation evidence directory, created BEFORE any
        check runs so every refusal has a durable outcome. Refuses if the
        computed directory already exists (no stale-evidence mixing)."""
        stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S")
        for _attempt in range(5):
            invocation_id = f"inv-{stamp}-{secrets.token_hex(2)}"
            path = os.path.join(self.output_dir, invocation_id)
            if not os.path.exists(path):
                os.makedirs(path)
                return invocation_id, path
        raise Refused(f"could not create a fresh invocation directory under {self.output_dir}")

    def _write_execution(self, execution):
        with open(os.path.join(self.invocation_dir, "execution.json"), "w",
                  encoding="utf-8") as handle:
            json.dump(execution, handle, indent=2, ensure_ascii=False)

    def execute(self):
        self.invocation_id, self.invocation_dir = self._new_invocation_dir()
        execution = {
            "driver_version": DRIVER_VERSION,
            "invocation_id": self.invocation_id,
            "started_utc": _now_utc(),
            "outcome": "completed",
            "package": self.manifest["package"],
            "runs": [],
        }
        try:
            global_serial, serial_sources = self.resolve_serial_context()
            execution["serial_selection"] = serial_sources
            self._validate_identity_bindings()
            candidate_info = self.validate_artifact(self.manifest["candidate"], "candidate")
            # Every logical label's artifact is validated BEFORE grouping: each
            # label must individually resolve to its own pinned exact bytes.
            label_evidence = {}
            for index, pred in enumerate(self.manifest["predecessors"]):
                for label in pred["labels"]:
                    evidence = self.validate_artifact(
                        pred, f"predecessors[{index}] label {label!r}"
                    )
                    if label in REQUIRED_PREDECESSOR_IDENTITIES:
                        evidence["approved_identity"] = True
                    label_evidence[label] = evidence
            groups = group_validated_predecessors(self.manifest)
            cases = self.plan_cases(groups, global_serial, self.serial_override)
            cand_staged = self.stage_artifact(candidate_info, "candidate", 0)
            print(f"INVOCATION {self.invocation_id}: evidence in {self.invocation_dir}; "
                  f"serials from {serial_sources}")
            for index, case in enumerate(cases, start=1):
                audit_path = os.path.join(self.invocation_dir, "adb-audit.jsonl")
                adb = Adb(self.tools["adb"], case["serial"], audit_path)
                case["label_evidence"] = {
                    label: label_evidence[label] for label in case["labels"]
                }
                case_device = None  # per-case evidence; never inherited
                try:
                    if index == 1:
                        # Nothing has touched any device yet: a first-case
                        # preflight failure refuses the whole invocation.
                        case_device = self.preflight(adb, case["flags"])
                    else:
                        # Per-case preflight for every later case; a failure
                        # fails exactly that case (earlier cases already ran).
                        try:
                            case_device = self.preflight(adb, case["flags"])
                        except Refused as exc:
                            raise CheckFailed(f"case preflight failed: {exc}") from exc
                    isolated_install = case_device["isolated_install"]
                    backup_eligible = (
                        case_device.get("backup_verified_disabled", False)
                        and case_device.get("auto_restore_verified_off", False))
                    pred_staged = self.stage_artifact(
                        {"path": case["pin"]["path"], "sha256": case["pin"]["sha256"]},
                        "predecessor", index,
                    )
                    record = self.run_one(adb, case, case_device, candidate_info,
                                          pred_staged, cand_staged, index,
                                          isolated_install and backup_eligible)
                except CheckFailed as exc:
                    record = self._failed_case_record(adb, case, index, exc, case_device)
                except OSError as exc:
                    # Expected filesystem failures (name limits, ENOSPC,
                    # permissions) are recorded as case failures with the
                    # invocation outcome written either way — never a silent
                    # crash after earlier cases already completed.
                    record = self._failed_case_record(
                        adb, case, index,
                        CheckFailed(f"filesystem failure: {exc.__class__.__name__}: {exc}"),
                        case_device)
                execution["runs"].append({
                    "labels": record["predecessor"]["labels"],
                    "serial": record["serial"],
                    "isolated_install": record["predecessor"].get("isolated_install"),
                    "result": record["result"],
                    "record_path": record.get("record_path"),
                })
        except Refused as exc:
            execution["outcome"] = "refused"
            execution["refusal"] = str(exc)
            execution["finished_utc"] = _now_utc()
            self._write_execution(execution)
            print(f"REFUSED: {exc}", file=sys.stderr)
            return REFUSAL_EXIT
        except OSError as exc:
            # Expected filesystem failures (name limits, ENOSPC, permissions —
            # e.g. an unreadable candidate artifact) get a durable outcome
            # like every other refusal.
            execution["outcome"] = "refused"
            execution["refusal"] = f"filesystem failure: {exc.__class__.__name__}: {exc}"
            execution["finished_utc"] = _now_utc()
            self._write_execution(execution)
            print(f"REFUSED: {execution['refusal']}", file=sys.stderr)
            return REFUSAL_EXIT
        execution["finished_utc"] = _now_utc()
        execution["results"] = [r["result"] for r in self.runs]
        execution["qualifying"] = bool(self.runs) and all(
            r.get("qualifying", False) for r in self.runs
        )
        asserted = sum(r.get("retention_asserted", 0) for r in self.runs)
        total = len(D01_1_RETENTION_REQUIREMENTS) * max(len(self.runs), 1)
        execution["retention"] = {
            "asserted": asserted, "total": total,
            "open_note": "open D01.1 journeys are NOT claimed as covered; "
                         "each carries its prerequisite in the run records",
        }
        self._write_execution(execution)
        if self.runs and all(result == "pass" for result in execution["results"]):
            labels = sum((r["predecessor"]["labels"] for r in self.runs), [])
            if execution["qualifying"]:
                print(f"UPGRADE DRIVER GREEN: labels {labels} recorded; "
                      f"D01.1 retention assertions {asserted}/{total} "
                      f"(open rows carry stated prerequisites; not covered); "
                      f"evidence: {self.invocation_dir}")
            else:
                print(f"UPGRADE DRIVER GREEN (NON-QUALIFYING): labels {labels} ran "
                      f"as existing-install diagnostics on pre-existing app state; "
                      f"NOT qualifying upgrade evidence; "
                      f"D01.1 retention assertions {asserted}/{total} "
                      f"(open rows carry stated prerequisites; not covered); "
                      f"evidence: {self.invocation_dir}")
            return 0
        print("UPGRADE DRIVER FAILED", file=sys.stderr)
        return FAILURE_EXIT


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="D01.4 signed in-place upgrade driver (explicit device required)")
    parser.add_argument("--manifest", required=True, help="run manifest JSON (see README)")
    parser.add_argument("--serial", help="explicitly selected device serial")
    parser.add_argument("--output-dir", help="evidence output base directory")
    parser.add_argument("--adb", default=os.path.expanduser("~/Library/Android/sdk/platform-tools/adb"))
    parser.add_argument("--aapt", help="aapt from Android build-tools (default: autodetect)")
    parser.add_argument("--apksigner", help="apksigner from build-tools (default: autodetect)")
    args = parser.parse_args(argv)

    for tool in ("adb", "aapt", "apksigner"):
        value = getattr(args, tool)
        if value is None:
            value = _autodetect_tool(tool)
        setattr(args, tool, value)
        if not value or not os.path.isfile(value):
            print(f"REFUSED: {tool} not found ({value})", file=sys.stderr)
            return REFUSAL_EXIT

    manifest = None
    try:
        manifest = load_manifest(args.manifest)
    except Refused as exc:
        # A manifest that never loaded leaves no output base to write to
        # unless the operator passed --output-dir; record there when present.
        if args.output_dir:
            try:
                os.makedirs(args.output_dir, exist_ok=True)
                with open(os.path.join(args.output_dir, "refusal.json"), "w",
                          encoding="utf-8") as handle:
                    json.dump({"driver_version": DRIVER_VERSION, "outcome": "refused",
                               "stage": "manifest-load", "refusal": str(exc),
                               "finished_utc": _now_utc()}, handle, indent=2)
            except OSError:
                pass
        print(f"REFUSED: {exc}", file=sys.stderr)
        return REFUSAL_EXIT
    output_dir = args.output_dir or manifest.get("output_dir") or "build/upgrade-run-records"
    try:
        driver = UpgradeDriver(manifest, args.adb, args.aapt, args.apksigner,
                               output_dir, serial_override=args.serial)
        return driver.execute()
    except Refused as exc:
        print(f"REFUSED: {exc}", file=sys.stderr)
        return REFUSAL_EXIT


def _autodetect_tool(name):
    sdk = os.path.expanduser("~/Library/Android/sdk")
    if name == "adb":
        candidate = os.path.join(sdk, "platform-tools", "adb")
        return candidate if os.path.isfile(candidate) else None
    build_tools = os.path.join(sdk, "build-tools")
    if os.path.isdir(build_tools):
        for version in sorted(os.listdir(build_tools), reverse=True):
            candidate = os.path.join(build_tools, version, name)
            if os.path.isfile(candidate):
                return candidate
    return None


if __name__ == "__main__":
    sys.exit(main())
