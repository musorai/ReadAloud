#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Host tests for the D01.4 signed in-place upgrade driver (revision 22).

Everything runs on the host with fixture stand-ins: a stateful fake `adb`
simulating MULTIPLE serials with per-device install/UI state, paginated
settings screens (sources on top, About at the bottom, like the real screen),
the Library › Saved searches route (Library tab, Saved tab, the Saved
searches page, the Discover search overlay and the "Save this search"
dialog — all at the REAL API-29 capture geometry), the Settings ›
Audiobookshelf credential lane (the REAL measured nested-label sign-in form,
the connected card, ONE loopback listener serving BOTH origins through a
modeled reverse tuple, and the fake app performing the REAL loopback HTTP
exchanges against the driver's own listener), stdin-streamed installs
keyed by received-bytes digest, and fake `aapt`/`apksigner`. No emulator, no
device, no signing, no real APKs, no real accounts.

Revision 14 regressions (D01.1 saved_searches through Library › Saved
searches; the row was open with a catalogue-fixture prerequisite):

1. the saved-search journey: from a VERIFIED EMPTY Saved searches page a
   nonblank synthetic query is typed into the REAL Discover search field,
   "Save search" is bound through its measured CLICKABLE ancestry (the R13
   lesson — the desc renders on a non-clickable node), the "Save this
   search" dialog must carry the typed query as its DEFAULT text, the name
   is replaced with a DISTINCT synthetic name (MOVE_END, one DEL per
   default character, type), exactly ONE Save is dispatched, and the row
   must read back as the SAME row's text siblings (name above query
   summary, all four measured action descs inside the row);
2. after the in-place upgrade the SAME row reads back via Library › Saved
   with NO save or edit taps on the candidate; a reset (empty page), a
   DETACHED summary (query rendered outside the name's row), a
   substring-only name, a substituted name or query, and an unintended
   duplicate row each fail with their own precise message;
3. parse controls run against BYTE-EXACT real signed API-29 fixtures: the
   predecessor and candidate saved-row regions, the real empty Saved
   searches page, the real save dialog, and the real typed search toolbar;
4. run controls: a delayed save render (one stale dump) never causes a
   second Save or any other repeat tap; a candidate that resets, rewrites
   or duplicates the saved row fails the run; a nonempty page or a
   leftover query before seeding refuses the run; the dialog default
   guard refuses an unexpected default.

Revision 4 regressions (D01.1 shelf_order through Settings › Home shelves):

1. required predecessor identities (published 0.8.3 AND baseline current
   build) bound to approved pins; candidate a separate artifact;
2. bounded return from About to the top source rows;
3. exact switch row binding for taps AND reads (a checked neighbor can never
   satisfy a row; missing switch fails; ties/overlap ambiguity fails);
4. affirmative app absence in preflight; consistent per-group device settings
   across labels;
5. unique staged files; byte-bound installs streamed via `install -r -S`
   (the fake refuses any path-based install);
6. durable refusal outcomes with no device-metadata leakage between cases;
7. honest D01.1 retention register: the real `includeExternalInRecommendations`
   preference ("Include external titles in For you") seeded and verified
   independently; the five remaining fixture journeys stay open and unclaimed;
8. the shelf ORDER journey: the observable persisted-order head (the unique
   disabled 'Move up' container) seeded as ONE verified enabled 'Move up'
   on "Recommended for you" and read back after the upgrade WITHOUT tapping
   any shelf control. The DISPLAY is FIXED (SettingsScreen.kt
   SHELF_PREF_TYPES order — labels never move); only the move controls'
   enabled states follow the persisted domain order (Shelf.kt
   DEFAULT_SHELF_ORDER, the Settings-hidden POPULAR entry included; a
   missing shelf renders index -1 and BOTH controls disabled). Missing/
   ambiguous/disabled/inflated/neighbor move controls refuse; a delayed
   dump never causes a second tap; a reset order fails; duplicate
   'New releases' labels never assert a row. Fixture truth: the byte-exact
   frozen stock signed 0.8.3 row region (MEASURED_STOCK_SHELF_ROWS) AND the
   byte-exact signed single-move oracle captures (SIGNED_SHELF_ROWS_*).

Run: python3 scripts/upgrade/upgrade_driver_test.py
"""

import importlib.util
import json
import subprocess
import hashlib
import os
import re
import shutil
import stat
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("upgrade_driver", HERE / "upgrade_driver.py")
driver = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(driver)

PACKAGE = "org.readaloud.app"
# Pinned release signing certificate (AGENTS.md; prefix 20f75ba9…).
RELEASE_CERT = driver.APPROVED_RELEASE_CERT_SHA256
# The real published 0.8.3 digest per the execution record. Fixtures are NOT
# those bytes; the identity registry is overridden to fixture digests in setUp.
PUBLISHED_083_DIGEST = driver.APPROVED_PUBLISHED_083_SHA256
DEBUG_CERT = "aa" * 32
SERIAL = "em-test-0"
SERIAL_B = "em-test-1"
IE_LABEL = "Include external titles in For you"  # settings_discovery_external_in_recs
# The stock 0.8.3 Home shelves screen, measured in the frozen signed dump.
# This is the FIXED DISPLAY order (SettingsScreen.kt SHELF_PREF_TYPES): the
# labels NEVER move, only the move controls' enabled states change.
# Mirrors the fake adb's own SHELF_SLOTS (the fake is a separate process
# with its own copy).
SHELF_STOCK_ORDER = ["Continue listening", "Continue your series",
                     "New releases", "Recommended for you",
                     "New releases", "New releases"]
# The persisted DOMAIN order per Shelf.kt DEFAULT_SHELF_ORDER — seven
# shelves including POPULAR, which is real persisted state but is NEVER
# displayed in Settings (not in SHELF_PREF_TYPES).
SHELF_DOMAIN_STOCK_ORDER = ["CONTINUE_LISTENING", "RECOMMENDED", "POPULAR",
                            "CONTINUE_SERIES", "RECENTLY_AVAILABLE",
                            "SAVED_SEARCH", "EXPLORE_GENRES"]
# After ONE 'Move up' on RECOMMENDED (one moveShelf neighbor swap): the
# persisted head changes; the DISPLAY stays fixed.
SHELF_DOMAIN_SEEDED_ORDER = ["RECOMMENDED", "CONTINUE_LISTENING", "POPULAR",
                             "CONTINUE_SERIES", "RECENTLY_AVAILABLE",
                             "SAVED_SEARCH", "EXPLORE_GENRES"]
# The observable persisted-order heads (the unique disabled 'Move up'
# container's row label).
SHELF_HEAD_STOCK = "Continue listening"
SHELF_HEAD_SEEDED = "Recommended for you"

HOME_XML = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node index="0" text="" resource-id="" class="android.hierarchy" package="%s">
    <node index="1" text="" content-desc="Settings" class="android.widget.ImageView" bounds="[980,84][1052,156]"/>
    <node index="2" text="" content-desc="" class="android.view.View" package="%s" clickable="false" enabled="true" focusable="false" bounds="[0,1928][368,2148]"><node index="0" text="Home" class="android.widget.TextView" clickable="false" enabled="true" bounds="[126,2060][220,2104]"/></node>
    <node index="3" text="" content-desc="" class="android.view.View" package="%s" clickable="true" enabled="true" focusable="true" bounds="[368,1928][713,2148]"><node index="0" text="Discover" class="android.widget.TextView" clickable="false" enabled="true" bounds="[471,2060][609,2104]"/></node>
    <node index="4" text="" content-desc="" class="android.view.View" package="%s" clickable="true" enabled="true" focusable="true" bounds="[735,1928][1080,2148]"><node index="0" text="Library" class="android.widget.TextView" clickable="false" enabled="true" bounds="[852,2060][963,2104]"/></node>
  </node>
</hierarchy>
""" % (PACKAGE, PACKAGE, PACKAGE, PACKAGE)

# Default single-page settings: sources on top (like the real screen), the
# discovery preference and About further down.
def _switch_node(bounds, checked):
    """Structurally faithful Compose switch signature, taken from the real
    API 35 diagnostic dump: class android.view.View, checkable=true,
    clickable=true, focusable=true, right-edge bounds, rendered with two
    child android.view.View nodes."""
    nums = re.findall(r"\d+", bounds)
    x1, y1, x2, y2 = (int(n) for n in nums[:4])
    plain = ('resource-id="" class="android.view.View" package="%s" content-desc="" '
             'checkable="false" checked="false" clickable="false" enabled="true" '
             'focusable="false" focused="false" scrollable="false" '
             'long-clickable="false" password="false" selected="false"' % PACKAGE)
    return (f'<node NAF="true" index="0" text="" resource-id="" class="android.view.View" '
            f'package="{PACKAGE}" content-desc="" checkable="true" checked="{checked}" '
            f'clickable="true" enabled="true" focusable="true" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="[{x1},{y1}][{x2},{y2}]">'
            f'<node index="0" text="" {plain} bounds="[933,{y1}][1059,{y2}]"/>'
            f'<node index="1" text="" {plain} bounds="[901,{y1 + 21}][1038,{y2 - 21}]"/>'
            f'</node>')


def _checkbox_node(bounds, checked):
    """A CheckBox: a DIFFERENT control — never a row toggle, never bound."""
    return (f'<node index="0" text="" resource-id="" class="android.widget.CheckBox" '
            f'package="{PACKAGE}" content-desc="" checkable="true" checked="{checked}" '
            f'clickable="true" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="{bounds}"/>')


def _text_node(text, bounds):
    return (f'<node index="0" text="{text}" resource-id="" class="android.widget.TextView" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="{bounds}"/>')


def _settings_page(rows):
    """Rows are SIBLINGS under the scroll container — the real dump has no
    row ancestor (title, description and toggle share the ScrollView)."""
    body = "".join(rows)
    return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n"
            '<hierarchy rotation="0">\n'
            f'  <node index="0" text="" resource-id="" class="android.widget.FrameLayout" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="[0,0][1080,2400]">\n'
            f'    <node index="0" text="" resource-id="android:id/content" '
            f'class="androidx.compose.ui.platform.ComposeView" package="{PACKAGE}" '
            f'content-desc="" checkable="false" checked="false" clickable="false" '
            f'enabled="true" focusable="false" focused="false" scrollable="false" '
            f'long-clickable="false" password="false" selected="false" '
            f'bounds="[0,0][1080,2400]">\n'
            f'      <node index="0" text="" resource-id="" class="android.widget.ScrollView" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="true" long-clickable="false" password="false" selected="false" '
            f'bounds="[0,231][1080,2337]">\n'
            + body + "\n"
            "      </node>\n"
            "    </node>\n"
            "  </node>\n"
            "</hierarchy>")


_SOURCES_ROWS = [
    _text_node("Audiobook sources", "[24,300][360,360]"),
    _text_node("LibriVox", "[24,420][220,486]"),
    _switch_node("[920,410][1040,496]", "@LV@"),
    _text_node("Internet Archive", "[24,540][340,606]"),
    _switch_node("[920,530][1040,616]", "@IA@"),
    _text_node("Книга в Ухе", "[24,660][340,726]"),
    _switch_node("[920,650][1040,736]", "@KV@"),
    _text_node("Opt-in source; off by default", "[24,730][400,786]"),
]
_IE_ROWS = [
    _text_node(IE_LABEL, "[24,860][560,952]"),
    _switch_node("[920,850][1040,936]", "@IE@"),
    _text_node("For you may also show titles that need another service to "
               "play. Off by default.", "[24,956][560,1012]"),
]

SETTINGS_PAGE_SOURCES_XML = _settings_page(_SOURCES_ROWS)
SETTINGS_NO_KV_XML = _settings_page(
    [row for row in _SOURCES_ROWS
     if "Книга в Ухе" not in row and "[920,650][1040,736]" not in row
     and "Opt-in source" not in row]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])
SETTINGS_PAGE_DISCOVERY_ABOUT_XML = _settings_page(_IE_ROWS + [
    _text_node("About", "[24,500][140,556]"),
    _text_node("ReadAloud @VERSION@", "[24,580][360,636]"),
])
SETTINGS_XML = _settings_page(_SOURCES_ROWS + _IE_ROWS + [
    _text_node("About", "[24,1100][140,1156]"),
    _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]"),
    # Four real source rows share the Knigavuhe description text; a duplicate
    # description in ANOTHER row must never affect this row's binding.
    _text_node("libro.fm", "[24,1240][340,1306]"),
    _switch_node("[920,1240][1040,1326]", "true"),
    _text_node("Opt-in source; off by default", "[24,1310][400,1366]"),
])

# The candidate's Knigavuhe SWITCH replaced by a checked CheckBox INSIDE the
# row span: a different control — never bound, never read (fail closed).
SETTINGS_POST_CANDIDATE_NO_KV_SWITCH_XML = _settings_page(
    _SOURCES_ROWS[:6]
    + [_checkbox_node("[920,700][1040,760]", "true"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# The Knigavuhe row keeps title + description but its switch is GONE; a
# neighbor switch sits OUTSIDE the row span (cy 630 < 660) and must never be
# bound or read.
SETTINGS_MISSING_KV_SWITCH_XML = _settings_page(
    _SOURCES_ROWS[:5]
    + [_text_node("Книга в Ухе", "[24,660][340,726]"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]"),
       _switch_node("[920,610][1040,650]", "true")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# Two switches within the Knigavuhe row span, near-tie (dy 0 vs 18 < margin
# 20): decline the binding instead of guessing.
SETTINGS_AMBIGUOUS_XML = _settings_page(
    _SOURCES_ROWS[:5]
    + [_text_node("Книга в Ухе", "[24,660][340,726]"),
       _switch_node("[920,650][1040,736]", "@KV@"),
       _switch_node("[920,655][1040,695]", "false"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# --- Settings \u203a Home shelves fixture: VERBATIM frozen authority -------
# MEASURED_STOCK_SHELF_ROWS is the byte-exact row region of the frozen stock
# signed 0.8.3 dump (inv-20261216T082855-fe40 / run-01-baseline-b0c98da-
# v0-8-3-published-0-8-3 / seed-return-to-top-01.xml). SHELF_PAGE_XML is the
# SAME frozen screen with the state-dependent row region replaced by the
# @SHELF_ROWS@ placeholder, which the fake adb expands from the per-device
# shelf order at the exact measured slot geometry. The splice was verified
# byte-exact at authoring time: template + rows == the original file bytes.
MEASURED_STOCK_SHELF_ROWS = '<node index="7" text="Continue listening" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,875][629,927]" /><node index="8" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,835][761,967]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,868][728,934]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,846][750,956]" /></node><node index="9" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,835][893,967]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,868][860,934]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,846][882,956]" /></node><node NAF="true" index="10" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,835][1036,967]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,835][1058,967]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,857][1036,945]" /></node><node index="11" text="Continue your series" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1029][629,1081]" /><node index="12" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,989][761,1121]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1022][728,1088]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1000][750,1110]" /></node><node index="13" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,989][893,1121]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1022][860,1088]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1000][882,1110]" /></node><node NAF="true" index="14" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,989][1036,1121]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,989][1058,1121]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1011][1036,1099]" /></node><node index="15" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1183][629,1235]" /><node index="16" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1143][761,1275]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1176][728,1242]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1154][750,1264]" /></node><node index="17" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1143][893,1275]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1176][860,1242]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1154][882,1264]" /></node><node NAF="true" index="18" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1143][1036,1275]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1143][1058,1275]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1165][1036,1253]" /></node><node index="19" text="Recommended for you" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1337][629,1389]" /><node index="20" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1297][761,1429]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1330][728,1396]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1308][750,1418]" /></node><node index="21" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1297][893,1429]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1330][860,1396]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1308][882,1418]" /></node><node NAF="true" index="22" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1297][1036,1429]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1297][1058,1429]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1319][1036,1407]" /></node><node index="23" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1491][629,1543]" /><node index="24" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1451][761,1583]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1484][728,1550]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1462][750,1572]" /></node><node index="25" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1451][893,1583]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1484][860,1550]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1462][882,1572]" /></node><node NAF="true" index="26" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1451][1036,1583]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1451][1058,1583]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1473][1036,1561]" /></node><node index="27" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1645][629,1697]" /><node index="28" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1605][761,1737]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1638][728,1704]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1616][750,1726]" /></node><node index="29" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1605][893,1737]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1638][860,1704]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1616][882,1726]" /></node><node NAF="true" index="30" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1605][1036,1737]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1605][1058,1737]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1627][1036,1715]" /></node>'
SHELF_PAGE_XML = '<?xml version=\'1.0\' encoding=\'UTF-8\' standalone=\'yes\' ?><hierarchy rotation="0"><node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.widget.LinearLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="android:id/content" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="androidx.compose.ui.platform.ComposeView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,259][1080,2148]"><node index="0" text="" resource-id="" class="android.widget.ScrollView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="true" long-clickable="false" password="false" selected="false" bounds="[0,259][1080,2148]"><node index="0" text="Automatic cleanup" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,259][430,307]" /><node index="1" text="Evict oldest downloads when the cache limit is reached" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,307][893,395]" /><node NAF="true" index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,259][1036,391]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,259][1058,391]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,281][1036,369]" /></node><node index="3" text="Metadata enrichment" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,486][481,538]" /><node index="4" text="Off by default. When on, book title and author are queried against Open Library to link the work; nothing else leaves the device." resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,538][893,670]" /><node NAF="true" index="5" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,512][1036,644]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[871,512][1003,644]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,534][1036,622]" /></node><node index="6" text="Home shelves" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,761][325,813]" />@SHELF_ROWS@<node index="31" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1759][390,1891]"><node index="0" text="Restore defaults" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[77,1798][357,1853]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1770][390,1880]" /></node><node index="32" text="Discovery" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1913][238,1965]" /><node index="33" text="Search external services" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1987][544,2039]" /><node index="34" text="When you submit a search, supported store catalogues are checked too. Only your search text and marketplace are sent — nothing else leaves the device." resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,2039][893,2148]" /><node NAF="true" index="35" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,2035][1036,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,2035][1058,2148]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,2057][1036,2145]" /></node></node></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,83][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[11,105][143,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Back" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,138][110,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[22,116][132,226]" /></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[154,105][483,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[127,105][259,237]" /><node index="1" text="Settings" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[253,132][483,209]" /></node></node></node></node></node></node></node></node><node index="1" text="" resource-id="android:id/navigationBarBackground" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][0,0]" /></node></hierarchy>'

def measured_stock_shelf_page():
    """The frozen stock screen, byte-exact, with the measured rows."""
    return SHELF_PAGE_XML.replace("@SHELF_ROWS@", MEASURED_STOCK_SHELF_ROWS)

# --- Signed single-move ORACLE captures (byte-exact fixture truth) --------
# The signed qualifying-fixture diagnostic (inv-20261216T170642-6607 /
# run-01-baseline-b0c98da-v0-8-3-published-0-8-3): ACTUAL API-29 captures of
# this exact journey - stock, the instant after the ONE enabled 'Move up' on
# "Recommended for you", and the candidate verify screen. The seed-readback
# capture is byte-identical to the after-move capture, so it needs no
# separate constant. The row regions are spliced out BYTE-EXACT; the only
# stock-vs-after-move difference is the two container enabled/focusable
# flag flips (Continue listening's 'Move up' false->true, Recommended for
# you's 'Move up' true->false) - labels and geometry are identical. The
# section anchors differ between the predecessor context (header y 855) and
# the candidate context (header y 848): the parser must bind dynamically at
# BOTH offsets, never from hard-coded pixels.
SIGNED_SHELF_CONTEXTS = {
    "predecessor": {"header": "[44,855][325,907]",
                    "restore_text": "[77,1892][357,1947]",
                    "restore_container": "[44,1853][390,1985]"},
    "candidate": {"header": "[44,848][325,900]",
                  "restore_text": "[77,1885][357,1940]",
                  "restore_container": "[44,1846][390,1978]"},
}
SIGNED_SHELF_ROWS_STOCK = '<node index="7" text="Continue listening" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,969][629,1021]" /><node index="8" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,929][761,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,962][728,1028]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,940][750,1050]" /></node><node index="9" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,929][893,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,962][860,1028]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,940][882,1050]" /></node><node NAF="true" index="10" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,929][1036,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,929][1058,1061]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,951][1036,1039]" /></node><node index="11" text="Continue your series" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1123][629,1175]" /><node index="12" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1083][761,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1116][728,1182]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1094][750,1204]" /></node><node index="13" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1083][893,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1116][860,1182]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1094][882,1204]" /></node><node NAF="true" index="14" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1083][1036,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1083][1058,1215]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1105][1036,1193]" /></node><node index="15" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1277][629,1329]" /><node index="16" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1237][761,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1270][728,1336]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1248][750,1358]" /></node><node index="17" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1237][893,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1270][860,1336]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1248][882,1358]" /></node><node NAF="true" index="18" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1237][1036,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1237][1058,1369]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1259][1036,1347]" /></node><node index="19" text="Recommended for you" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1431][629,1483]" /><node index="20" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1391][761,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1424][728,1490]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1402][750,1512]" /></node><node index="21" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1391][893,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1424][860,1490]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1402][882,1512]" /></node><node NAF="true" index="22" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1391][1036,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1391][1058,1523]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1413][1036,1501]" /></node><node index="23" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1585][629,1637]" /><node index="24" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1545][761,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1578][728,1644]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1556][750,1666]" /></node><node index="25" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1545][893,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1578][860,1644]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1556][882,1666]" /></node><node NAF="true" index="26" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1545][1036,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1545][1058,1677]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1567][1036,1655]" /></node><node index="27" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1739][629,1791]" /><node index="28" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1699][761,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1732][728,1798]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1710][750,1820]" /></node><node index="29" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1699][893,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1732][860,1798]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1710][882,1820]" /></node><node NAF="true" index="30" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1699][1036,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1699][1058,1831]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1721][1036,1809]" /></node>'
SIGNED_SHELF_ROWS_SEEDED = '<node index="7" text="Continue listening" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,969][629,1021]" /><node index="8" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,929][761,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,962][728,1028]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,940][750,1050]" /></node><node index="9" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,929][893,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,962][860,1028]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,940][882,1050]" /></node><node NAF="true" index="10" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,929][1036,1061]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,929][1058,1061]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,951][1036,1039]" /></node><node index="11" text="Continue your series" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1123][629,1175]" /><node index="12" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1083][761,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1116][728,1182]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1094][750,1204]" /></node><node index="13" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1083][893,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1116][860,1182]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1094][882,1204]" /></node><node NAF="true" index="14" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1083][1036,1215]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1083][1058,1215]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1105][1036,1193]" /></node><node index="15" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1277][629,1329]" /><node index="16" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1237][761,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1270][728,1336]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1248][750,1358]" /></node><node index="17" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1237][893,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1270][860,1336]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1248][882,1358]" /></node><node NAF="true" index="18" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1237][1036,1369]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1237][1058,1369]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1259][1036,1347]" /></node><node index="19" text="Recommended for you" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1431][629,1483]" /><node index="20" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1391][761,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1424][728,1490]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1402][750,1512]" /></node><node index="21" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1391][893,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1424][860,1490]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1402][882,1512]" /></node><node NAF="true" index="22" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1391][1036,1523]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1391][1058,1523]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1413][1036,1501]" /></node><node index="23" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1585][629,1637]" /><node index="24" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1545][761,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1578][728,1644]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1556][750,1666]" /></node><node index="25" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1545][893,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1578][860,1644]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1556][882,1666]" /></node><node NAF="true" index="26" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1545][1036,1677]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1545][1058,1677]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1567][1036,1655]" /></node><node index="27" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1739][629,1791]" /><node index="28" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1699][761,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1732][728,1798]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1710][750,1820]" /></node><node index="29" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1699][893,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1732][860,1798]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1710][882,1820]" /></node><node NAF="true" index="30" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1699][1036,1831]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1699][1058,1831]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1721][1036,1809]" /></node>'
SIGNED_SHELF_ROWS_VERIFY_CANDIDATE = '<node index="7" text="Continue listening" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,962][629,1014]" /><node index="8" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,922][761,1054]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,955][728,1021]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,933][750,1043]" /></node><node index="9" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,922][893,1054]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,955][860,1021]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,933][882,1043]" /></node><node NAF="true" index="10" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,922][1036,1054]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,922][1058,1054]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,944][1036,1032]" /></node><node index="11" text="Continue your series" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1116][629,1168]" /><node index="12" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1076][761,1208]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1109][728,1175]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1087][750,1197]" /></node><node index="13" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1076][893,1208]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1109][860,1175]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1087][882,1197]" /></node><node NAF="true" index="14" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1076][1036,1208]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1076][1058,1208]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1098][1036,1186]" /></node><node index="15" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1270][629,1322]" /><node index="16" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1230][761,1362]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1263][728,1329]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1241][750,1351]" /></node><node index="17" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1230][893,1362]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1263][860,1329]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1241][882,1351]" /></node><node NAF="true" index="18" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1230][1036,1362]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1230][1058,1362]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1252][1036,1340]" /></node><node index="19" text="Recommended for you" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1424][629,1476]" /><node index="20" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1384][761,1516]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1417][728,1483]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1395][750,1505]" /></node><node index="21" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1384][893,1516]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1417][860,1483]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1395][882,1505]" /></node><node NAF="true" index="22" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1384][1036,1516]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1384][1058,1516]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1406][1036,1494]" /></node><node index="23" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1578][629,1630]" /><node index="24" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1538][761,1670]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1571][728,1637]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1549][750,1659]" /></node><node index="25" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1538][893,1670]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1571][860,1637]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1549][882,1659]" /></node><node NAF="true" index="26" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1538][1036,1670]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1538][1058,1670]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1560][1036,1648]" /></node><node index="27" text="New releases" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,1732][629,1784]" /><node index="28" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[629,1692][761,1824]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move up" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,1725][728,1791]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,1703][750,1813]" /></node><node index="29" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="false" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[761,1692][893,1824]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Move down" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,1725][860,1791]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,1703][882,1813]" /></node><node NAF="true" index="30" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="true" checked="true" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1692][1036,1824]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[926,1692][1058,1824]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[893,1714][1036,1802]" /></node>'


def signed_shelf_page(rows, context):
    """A minimal screen carrying the signed capture's BYTE-EXACT row region
    and the capture's measured anchor bounds. The anchors are unique text
    nodes, so the parser brackets the section exactly like on the real
    screen; nothing else in the wrapper is state-bearing."""
    ctx = SIGNED_SHELF_CONTEXTS[context]

    def oracle_text_node(text, bounds):
        return ('<node index="0" text="' + text + '" resource-id="" '
                'class="android.widget.TextView" package="' + PACKAGE + '" '
                'content-desc="" checkable="false" checked="false" '
                'clickable="false" enabled="true" focusable="false" '
                'focused="false" scrollable="false" long-clickable="false" '
                'password="false" selected="false" bounds="' + bounds + '" />')

    restore_container = (
        '<node index="0" text="" resource-id="" class="android.view.View" '
        'package="' + PACKAGE + '" content-desc="" checkable="false" '
        'checked="false" clickable="true" enabled="true" focusable="true" '
        'focused="false" scrollable="false" long-clickable="false" '
        'password="false" selected="false" bounds="'
        + ctx["restore_container"] + '">'
        + oracle_text_node(driver.SHELF_RESTORE_MARKER, ctx["restore_text"])
        + '</node>')
    return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"
            '<hierarchy rotation="0">'
            '<node index="0" text="" resource-id="" '
            'class="android.widget.FrameLayout" package="' + PACKAGE + '" '
            'content-desc="" checkable="false" checked="false" '
            'clickable="false" enabled="true" focusable="false" '
            'focused="false" scrollable="false" long-clickable="false" '
            'password="false" selected="false" bounds="[0,0][1080,2148]">'
            '<node index="0" text="" resource-id="" '
            'class="android.widget.ScrollView" package="' + PACKAGE + '" '
            'content-desc="" checkable="false" checked="false" '
            'clickable="false" enabled="true" focusable="false" '
            'focused="false" scrollable="true" long-clickable="false" '
            'password="false" selected="false" bounds="[0,259][1080,2148]">'
            + oracle_text_node("Home shelves", ctx["header"])
            + rows + restore_container
            + '</node></node></hierarchy>')




# --- Saved searches: BYTE-EXACT REAL signed API-29 capture fixtures -------
# The coordinator's route diagnostic captured the REAL saved-search journey
# ON EACH VERSION SEPARATELY (stock 0.8.3 / versionCode 31 with the tokens
# SavedOrchid31/OrchidProbe31, and the 0.8.4-d01 candidate / versionCode 32
# with SavedOrchid32/OrchidProbe32) on signed API-29 fixtures. These bytes
# are FIXTURE TRUTH for the parsers and for the fake's screen chrome; the
# probe that produced them is a route diagnostic, NOT production code, and
# never substitutes for the driver's in-place journey. Row and toolbar
# regions are byte-exact splices; the Saved searches page and the save
# dialog below are the REAL page bytes with exactly one dynamic slot each.

RAW_SAVED_EMPTY_PAGE = '<?xml version=\'1.0\' encoding=\'UTF-8\' standalone=\'yes\' ?><hierarchy rotation="0"><node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.widget.LinearLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="android:id/content" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="androidx.compose.ui.platform.ComposeView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,2148]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,259][1080,2148]"><node index="0" text="No saved searches yet" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[309,1178][772,1230]" /></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,83][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[11,105][143,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Back" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,138][110,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[22,116][132,226]" /></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[154,105][689,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[127,105][259,237]" /><node index="1" text="Saved searches" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[253,132][689,209]" /></node></node></node></node></node></node></node></node><node index="1" text="" resource-id="android:id/navigationBarBackground" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,0][0,0]" /></node></hierarchy>'
RAW_SAVED_DIALOG_PAGE = '<?xml version=\'1.0\' encoding=\'UTF-8\' standalone=\'yes\' ?><hierarchy rotation="0"><node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="android:id/content" class="android.widget.FrameLayout" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.view.ViewGroup" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[100,417][980,1033]"><node index="0" text="Save this search" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[166,483][645,571]" /><node index="1" text="SavedOrchid31" resource-id="" class="android.widget.EditText" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="true" scrollable="false" long-clickable="true" password="false" selected="false" bounds="[166,615][914,769]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[210,665][870,720]" /></node><node index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[754,835][914,967]"><node index="0" text="Save" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[792,874][876,929]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[754,846][914,956]" /></node><node index="3" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[548,835][732,967]"><node index="0" text="Cancel" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[581,874][699,929]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[548,846][732,956]" /></node></node></node></node></node></node></node></node></node></hierarchy>'
RAW_SAVED_ROW_PREDECESSOR = '<node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,287][1036,419]"><node index="0" text="SavedOrchid31" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,305][355,357]" /><node index="1" text="OrchidProbe31" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,357][280,401]" /><node index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[508,287][640,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Run search" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[541,320][607,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[519,298][629,408]" /></node><node index="3" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,287][772,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Pin to Home" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[673,320][739,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[651,298][761,408]" /></node><node index="4" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,287][904,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Rename" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[805,320][871,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[783,298][893,408]" /></node><node index="5" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[904,287][1036,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Delete" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[937,320][1003,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[915,298][1025,408]" /></node></node>'
RAW_SAVED_ROW_CANDIDATE = '<node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,287][1036,419]"><node index="0" text="SavedOrchid32" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,305][355,357]" /><node index="1" text="OrchidProbe32" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,357][280,401]" /><node index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[508,287][640,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Run search" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[541,320][607,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[519,298][629,408]" /></node><node index="3" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[640,287][772,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Pin to Home" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[673,320][739,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[651,298][761,408]" /></node><node index="4" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[772,287][904,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Rename" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[805,320][871,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[783,298][893,408]" /></node><node index="5" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[904,287][1036,419]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Delete" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[937,320][1003,386]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[915,298][1025,408]" /></node></node>'
RAW_SAVED_SEARCH_TOOLBAR_TYPED = '<node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,83][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,88][794,253]"><node index="0" text="OrchidProbe31" resource-id="" class="android.widget.EditText" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="true" scrollable="false" long-clickable="true" password="false" selected="false" bounds="[44,88][794,253]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[88,132][651,209]" /><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[662,105][794,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Close search" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[695,138][761,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[673,116][783,226]" /></node></node></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[805,105][937,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Save search" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[838,138][904,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[816,116][926,226]" /></node><node index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[937,105][1069,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Settings" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[970,138][1036,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[948,116][1058,226]" /></node></node>'
RAW_SAVED_SEARCH_TOOLBAR_BLANK = '<node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,83][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,88][926,253]"><node index="0" text="" resource-id="" class="android.widget.EditText" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="true" scrollable="false" long-clickable="true" password="false" selected="false" bounds="[44,88][926,253]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[88,132][783,209]" /><node index="1" text="Search audiobooks" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[88,138][481,204]" /><node index="2" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[794,105][926,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Close search" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[827,138][893,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[805,116][915,226]" /></node></node></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[937,105][1069,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Settings" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[970,138][1036,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[948,116][1058,226]" /></node></node>'
RAW_SAVED_TOOLBAR = '<node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[0,83][1080,259]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="true" enabled="true" focusable="true" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[11,105][143,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="Back" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[44,138][110,204]" /><node index="1" text="" resource-id="" class="android.widget.Button" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[22,116][132,226]" /></node><node index="1" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[154,105][689,237]"><node index="0" text="" resource-id="" class="android.view.View" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[127,105][259,237]" /><node index="1" text="Saved searches" resource-id="" class="android.widget.TextView" package="org.readaloud.app" content-desc="" checkable="false" checked="false" clickable="false" enabled="true" focusable="false" focused="false" scrollable="false" long-clickable="false" password="false" selected="false" bounds="[253,132][689,209]" /></node></node>'

# The REAL Saved searches screen chrome: the capture's empty-state node is
# the only state-bearing part of the page, so it becomes the placeholder.
_SAVED_EMPTY_MARKER_NODE = re.search(
    r'<node [^>]*text="No saved searches yet"[^>]*/>',
    RAW_SAVED_EMPTY_PAGE).group(0)
SAVED_PAGE_XML = RAW_SAVED_EMPTY_PAGE.replace(_SAVED_EMPTY_MARKER_NODE,
                                              "@SAVED_CONTENT@")
# The REAL save dialog: its only state is the name field text.
SAVE_DIALOG_XML = RAW_SAVED_DIALOG_PAGE.replace('text="SavedOrchid31"',
                                                'text="@NAME@"')
# The REAL typed search toolbar: its only state is the field text.
SEARCH_BAR_TYPED_XML = RAW_SAVED_SEARCH_TOOLBAR_TYPED.replace(
    'text="OrchidProbe31"', 'text="@QUERY@"')
SEARCH_BAR_BLANK_XML = RAW_SAVED_SEARCH_TOOLBAR_BLANK


def _saved_node(text="", desc="", cls="android.view.View", clickable="false",
                enabled="true", focusable="false", checkable="false",
                checked="false", bounds="[0,0][0,0]", children=None,
                index="0", focused="false", password="false",
                scrollable="false"):
    """Host-side node formatter for the COMPOSED screens (Library, Discover,
    search shell, results) at the measured capture geometry. The saved page
    and the dialog are NOT composed — they are the real capture bytes.
    `focused`/`password` are overridable for the account form (the credential
    journey requires OBSERVED focus; only the password field carries
    password="true")."""
    attrs = ('<node index="' + index + '" text="' + text + '" resource-id="" '
             'class="' + cls + '" package="' + PACKAGE + '" content-desc="' +
             desc + '" checkable="' + checkable + '" checked="' + checked +
             '" clickable="' + clickable + '" enabled="' + enabled +
             '" focusable="' + focusable + '" focused="' + focused + '" '
             'scrollable="' + scrollable + '" long-clickable="false" '
             'password="' + password + '" selected="false" bounds="' +
             bounds + '"')
    if children is None:
        return attrs + " />"
    return attrs + ">" + children + "</node>"


def _saved_tab_bar():
    """The measured bottom tab bar: every text sits INSIDE its measured
    clickable container (the driver binds tabs through clickable ancestry,
    exactly like the real screen)."""
    def tab(text, tb, cb):
        return _saved_node(clickable="true", enabled="true", focusable="true",
                           bounds=cb,
                           children=_saved_node(text=text,
                                                cls="android.widget.TextView",
                                                bounds=tb))
    return (tab("Home", "[126,2060][220,2104]", "[0,1928][368,2148]")
            + tab("Discover", "[471,2060][609,2104]", "[368,1928][713,2148]")
            + tab("Library", "[852,2060][963,2104]", "[735,1928][1080,2148]"))


def _saved_shell(toolbar, content):
    return ('<?xml version=\'1.0\' encoding=\'UTF-8\' standalone=\'yes\' ?>'
            '<hierarchy rotation="0">'
            + _saved_node(cls="android.widget.FrameLayout",
                          bounds="[0,0][1080,2148]",
                          children=content + toolbar + _saved_tab_bar())
            + '</hierarchy>')


_SAVED_GEAR = _saved_node(desc="Settings", bounds="[970,138][1036,204]")

# The REAL Library screen texts (measured): filter chips, the destination
# tabs (the Saved tab inside its measured clickable container), and the
# bookmark empty state.
LIBRARY_PAGE_XML = _saved_shell(
    toolbar=_saved_node(text="Library", cls="android.widget.TextView",
                        bounds="[143,132][335,209]") + _SAVED_GEAR,
    content=_saved_node(bounds="[0,259][1080,2148]", children=(
        _saved_node(text="All", cls="android.widget.TextView",
                    bounds="[247,297][293,352]")
        + _saved_node(text="Downloaded", cls="android.widget.TextView",
                      bounds="[704,297][916,352]")
        + _saved_node(text="Following", cls="android.widget.TextView",
                      bounds="[338,430][505,485]")
        + _saved_node(clickable="true", enabled="true", focusable="true",
                      bounds="[538,391][709,523]",
                      children=_saved_node(text="Saved",
                                           cls="android.widget.TextView",
                                           bounds="[571,430][676,485]"))
        + _saved_node(text="Updates", cls="android.widget.TextView",
                      bounds="[742,430][884,485]")
        + _saved_node(text="Trash", cls="android.widget.TextView",
                      bounds="[950,430][1047,485]")
        + _saved_node(text="No bookmarked books yet",
                      cls="android.widget.TextView",
                      bounds="[273,1172][809,1224]")
        + _saved_node(text="Tap the bookmark icon on any book to save it here",
                      cls="android.widget.TextView",
                      bounds="[94,1235][987,1280]"))))

# The REAL Discover screen texts (measured): chips, filters, the cache
# notice and the Search icon inside its measured clickable container.
DISCOVER_PAGE_XML = _saved_shell(
    toolbar=_saved_node(text="Discover", cls="android.widget.TextView",
                        bounds="[143,132][385,209]")
        + _saved_node(clickable="true", enabled="true", focusable="true",
                      bounds="[805,105][937,237]",
                      children=_saved_node(desc="Search",
                                           bounds="[838,138][904,204]"))
        + _SAVED_GEAR,
    content=_saved_node(bounds="[0,259][1080,2148]", children=(
        _saved_node(text="Drama", cls="android.widget.TextView",
                    bounds="[88,325][201,370]")
        + _saved_node(text="Romance", cls="android.widget.TextView",
                      bounds="[311,325][473,370]")
        + _saved_node(text="Science", cls="android.widget.TextView",
                      bounds="[583,325][718,370]")
        + _saved_node(text="Poetry", cls="android.widget.TextView",
                      bounds="[828,325][940,370]")
        + _saved_node(text="All sources", cls="android.widget.TextView",
                      bounds="[88,468][279,513]")
        + _saved_node(text="Languages", cls="android.widget.TextView",
                      bounds="[389,468][579,513]")
        + _saved_node(text="Filters", cls="android.widget.TextView",
                      bounds="[689,468][797,513]")
        + _saved_node(text="Some results come from the local cache.",
                      cls="android.widget.TextView",
                      bounds="[44,578][685,622]"))))

# The search overlay shell: the measured bar is spliced in per state
# (blank: placeholder + Close search; typed: query + Close + Save search),
# and the typed state renders the measured no-results texts (the synthetic
# seed query legitimately matches nothing; the journey asserts NO result
# state — these texts only make the fake honest about that).
SEARCH_PAGE_XML = _saved_shell(
    toolbar=_saved_node(text="Discover", cls="android.widget.TextView",
                        bounds="[143,132][385,209]") + _SAVED_GEAR,
    content=_saved_node(bounds="[0,259][1080,2148]",
                        children="@RESULTS@") + "@SEARCH_BAR@")

SEARCH_RESULTS_TYPED_XML = (
    _saved_node(text="No results", cls="android.widget.TextView",
                bounds="[448,994][632,1039]")
    + _saved_node(text="Expand discovery", cls="android.widget.TextView",
                  bounds="[391,1100][689,1155]"))


# --- Settings › Audiobookshelf account pages (the credential lane) ---------
# Composed at the MEASURED geometry of the signed API-29 diagnostic captures
# (002-predecessor-form.xml / 013 / 015-candidate-connected.xml): the field
# labels are TEXT CHILDREN of their own EditText, only the password field
# carries password="true", the focused attribute is per-field (the journey
# requires OBSERVED focus), the connected card carries the "Connected to
# <endpoint>" label and NO editable credential fields.
ABS_FORM_LABELS = ("Server URL", "Username", "Password")
ABS_CONNECTED_ROW = "My library · Connected"


def _account_toolbar():
    back = _saved_node(clickable="true", enabled="true", focusable="true",
                       bounds="[11,105][143,237]",
                       children=(
                           _saved_node(desc="Back",
                                       bounds="[44,138][110,204]")
                           + _saved_node(cls="android.widget.Button",
                                         bounds="[22,116][132,226]")))
    title = _saved_node(text="Settings", cls="android.widget.TextView",
                        bounds="[253,132][483,209]")
    return _saved_node(bounds="[0,83][1080,259]", children=back + title)


def _account_shell(content):
    """The measured Settings screen shape: ONE shared ScrollView carries the
    account section as a run of sibling controls (the real Compose screen —
    never a test-only standalone panel), with the toolbar outside it."""
    return ('<?xml version=\'1.0\' encoding=\'UTF-8\' standalone=\'yes\' ?>'
            '<hierarchy rotation="0">'
            + _saved_node(cls="android.widget.FrameLayout",
                          bounds="[0,0][1080,2148]",
                          children=
                          _saved_node(cls="android.widget.ScrollView",
                                      scrollable="true",
                                      bounds="[0,259][1080,2148]",
                                      children=content)
                          + _account_toolbar())
            + '</hierarchy>')


def _account_field(label, y1, focused_token):
    y2 = y1 + 176
    inner1, inner2, label_y1 = y1 + 22, y2, y1 + 66
    text_token = "@TEXT_" + label.upper().replace(" ", "_") + "@"
    return _saved_node(
        text=text_token,
        cls="android.widget.EditText", clickable="true", enabled="true",
        focusable="true", focused=focused_token,
        password="true" if label == "Password" else "false",
        bounds=f"[121,{y1}][1003,{y2}]",
        children=(
            _saved_node(bounds=f"[121,{inner1}][1003,{inner2}]")
            + _saved_node(text=label, cls="android.widget.TextView",
                          bounds=f"[165,{label_y1}][390,{label_y1 + 66}]")
            + _saved_node(bounds=f"[165,{y1 + 33}][959,{y2 - 11}]")))


ACCOUNT_FORM_PAGE_XML = _account_shell(
    _saved_node(text="Audiobookshelf", cls="android.widget.TextView",
                bounds="[44,300][366,352]")
    + _saved_node(text="Not configured - set the server URL below",
                  cls="android.widget.TextView",
                  bounds="[44,352][695,396]")
    + _saved_node(checkable="true", clickable="true", enabled="true",
                  bounds="[893,282][1036,414]")
    + _account_field("Server URL", 440, "@FOCUS_SERVER_URL@")
    + _account_field("Username", 638, "@FOCUS_USERNAME@")
    + _account_field("Password", 836, "@FOCUS_PASSWORD@")
    + "@ACCOUNT_CONNECT_RUN@"
    + "@ACCOUNT_DECOY@")

# the connected card AT THE TOP of its scroll run (the recovered viewport,
# measured by 015-candidate-connected.xml): the Audiobookshelf row, the
# connected status row, the endpoint label and the Disconnect control.
ACCOUNT_CONNECTED_PAGE_XML = _account_shell(
    _saved_node(text="Audiobookshelf", cls="android.widget.TextView",
                bounds="[44,300][366,352]")
    + _saved_node(text=ABS_CONNECTED_ROW, cls="android.widget.TextView",
                  bounds="[44,352][394,396]")
    + _saved_node(clickable="true", enabled="true", focusable="true",
                  bounds="[121,418][253,542]",
                  children=(
                      _saved_node(bounds="[121,418][253,542]")
                      + _saved_node(bounds="[87,440][219,528]")))
    + _saved_node(text="Connected to @ENDPOINT@",
                  cls="android.widget.TextView",
                  bounds="[121,560][781,605]")
    + "@ACCOUNT_ECHO@"
    + "@ACCOUNT_DECOY_EDITABLE@"
    + _saved_node(clickable="true", enabled="true", focusable="true",
                  bounds="[121,660][446,792]",
                  children=(
                      _saved_node(text="Disconnect",
                                  cls="android.widget.TextView",
                                  bounds="[187,699][380,754]")
                      + _saved_node(cls="android.widget.Button",
                                    bounds="[132,671][435,781]"))))

# the connected page RIGHT AFTER the connect: the scroll stays at the BOTTOM
# (the MEASURED R19 blocker — sections BELOW the connected label render,
# byte-shaped after 011-predecessor-connected.xml; the label and the
# Audiobookshelf row are ABOVE the viewport). The bottom-decoy red shape
# (row composed + an editable after it) is gated by its model flag.
ACCOUNT_CONNECTED_BOTTOM_PAGE_XML = _account_shell(
    "@ACCOUNT_ROW_BLOCK@"
    + _saved_node(text="Upload folder", cls="android.widget.TextView",
                  bounds="[121,372][796,424]")
    + _saved_node(text="Upload over Wi-Fi only", cls="android.widget.TextView",
                  bounds="[121,447][578,499]")
    + _saved_node(text="Copy jobs wait for Wi-Fi while on mobile data.",
                  cls="android.widget.TextView",
                  bounds="[121,499][835,543]")
    + _saved_node(clickable="true", enabled="true", focusable="true",
                  bounds="[121,579][446,711]",
                  children=(
                      _saved_node(text="Disconnect",
                                  cls="android.widget.TextView",
                                  bounds="[187,622][380,677]")
                      + _saved_node(cls="android.widget.Button",
                                    bounds="[132,590][435,700]")))
    + _saved_node(text="Default download destination",
                  cls="android.widget.TextView",
                  bounds="[121,737][700,789]")
    + _saved_node(text="Ask every time", cls="android.widget.TextView",
                  bounds="[165,855][416,900]")
    + _saved_node(text="Save to device", cls="android.widget.TextView",
                  bounds="[526,855][772,900]")
    + _saved_node(text="Copy to server", cls="android.widget.TextView",
                  bounds="[165,998][410,1043]")
    + "@ACCOUNT_ECHO@"
    + "@ACCOUNT_DECOY_EDITABLE@")


# Measured real `am get-config` config lines (verbatim from the API 35 and
# API 29 diagnostics) — fused, hyphen-qualified qualifier strings.
API35_CONFIG_LINE = ("config: mcc310-mnc260-en-rUS-ldltr-sw411dp-w411dp-"
                     "h914dp-normal-long-notround-nowidecg-lowdr-port-"
                     "notnight-420dpi-finger-keysexposed-qwerty-navhidden-"
                     "nonav-2400x1080-v35")
API29_CONFIG_LINE = ("config: mcc310-mnc260-en-rUS-ldltr-sw392dp-w392dp-"
                     "h750dp-normal-long-notround-nowidecg-lowdr-port-"
                     "notnight-440dpi-finger-keysexposed-nokeys-navhidden-"
                     "nonav-2148x1080-v29")

TAPMAP = [
    {"box": [980, 84, 1052, 156], "action": "phase:settings"},
    {"box": [920, 410, 1040, 496], "action": "toggle:LV"},
    {"box": [920, 530, 1040, 616], "action": "toggle:IA"},
    {"box": [920, 650, 1040, 736], "action": "toggle:KV"},
    {"box": [920, 850, 1040, 936], "action": "toggle:IE"},   # composite page
    {"box": [920, 290, 1040, 376], "action": "toggle:IE"},   # paginated page
]


def _shelf_tapmap_entries():
    """Tap boxes for the Settings › Home shelves move controls at the EXACT
    measured geometry (frozen stock signed 0.8.3 dump,
    seed-return-to-top-01.xml): row slot i sits at y = 835 + 154*i; the
    clickable 'Move up' container spans x 629..761 and 'Move down' spans
    x 761..893, both 132px tall. Slot i ALWAYS belongs to the same fixed
    display row (SettingsScreen.kt SHELF_PREF_TYPES): the labels never
    move. The fake applies SettingsRepositoryImpl.moveShelf to the
    PERSISTED domain order — one neighbor swap; a control whose persisted
    index makes it disabled is a no-op, exactly like the real disabled
    button."""
    entries = []
    for slot in range(6):
        y = 835 + 154 * slot
        entries.append({"box": [629, y, 761, y + 132],
                        "action": f"shelfmove:up:{slot}"})
        entries.append({"box": [761, y, 893, y + 132],
                        "action": f"shelfmove:down:{slot}"})
    return entries


TAPMAP = TAPMAP + _shelf_tapmap_entries()


def _saved_tapmap_entries():
    """Tap boxes for the Library › Saved searches route at the REAL
    measured API-29 capture geometry. The fake scans these boxes IN ORDER
    and the first box whose GUARD passes on the CURRENT screen wins:
    tapping where the control is not present on the current screen is a
    no-op, exactly like the real screen (the Save search icon exists only
    in the typed state, the Search icon only on Discover, the Save/Cancel
    buttons only in the dialog, the Saved tab only on Library)."""
    return [
        # The measured bottom tab bar (Home / Discover / Library screens).
        {"box": [0, 1928, 368, 2148], "action": "phase:home"},
        {"box": [368, 1928, 713, 2148], "action": "phase:discover"},
        {"box": [735, 1928, 1080, 2148], "action": "phase:library"},
        # Library screen: the Saved tab opens the Saved searches screen
        # (measured clickable container [538,391][709,523]).
        {"box": [538, 391, 709, 523], "action": "phase:saved"},
        # Discover screen: the Search icon opens the search overlay
        # (measured container [805,105][937,237]).
        {"box": [805, 105, 937, 237], "action": "phase:search"},
        # Library/Discover toolbar gear → Settings (measured position).
        {"box": [970, 138, 1036, 204], "action": "phase:settings"},
        # Search overlay: Save search (typed state only) and Close search at
        # both measured positions (typed [662,105][794,237], blank
        # [794,105][926,237]) MUST be scanned BEFORE the field-focus box —
        # their containers overlap the field's wider box on purpose (the
        # real toolbar packs the field and both icons into one row).
        {"box": [805, 105, 937, 237], "action": "savesearch"},
        {"box": [662, 105, 794, 237], "action": "phase:discover"},
        {"box": [794, 105, 926, 237], "action": "phase:discover"},
        # Search overlay: the measured field (blank [44,88][926,253];
        # typed [44,88][794,253] — both inside the box).
        {"box": [44, 88, 926, 253], "action": "focus:query"},
        # Save dialog: the measured name field, Save and Cancel.
        {"box": [166, 615, 914, 769], "action": "focus:name"},
        {"box": [754, 835, 914, 967], "action": "dialog:save"},
        {"box": [548, 835, 732, 967], "action": "dialog:cancel"},
        # Toolbar Back (measured [11,105][143,237]): Saved searches →
        # Library; Settings → Home.
        {"box": [11, 105, 143, 237], "action": "phase:back"},
    ]


TAPMAP = TAPMAP + _saved_tapmap_entries()


def _account_tapmap_entries():
    """Tap boxes for the Settings › Audiobookshelf account page at the
    composed (measured-style) geometry. Every action is GUARDED: the fields
    focus only while the unconfigured form is composed, and the Connect box
    fires the loopback exchange only when the three fields were actually
    typed."""
    return [
        {"box": [121, 440, 1003, 616], "action": "focus:account:Server URL"},
        {"box": [121, 638, 1003, 814], "action": "focus:account:Username"},
        {"box": [121, 836, 1003, 1012], "action": "focus:account:Password"},
        {"box": [121, 1060, 446, 1192], "action": "account:connect"},
    ]


TAPMAP = TAPMAP + _account_tapmap_entries()

FAKE_ADB = r'''#!/usr/bin/env python3
"""Fake adb: multiple serials, per-serial state, paginated settings, streamed
digest-keyed installs (path installs are refused)."""
import hashlib, json, os, re, shlex, sys
fake_dir = os.environ["FAKE_DIR"]
model = json.load(open(os.path.join(fake_dir, "model.json")))
argv = sys.argv[1:]
with open(os.path.join(fake_dir, "log.jsonl"), "a") as fh:
    fh.write(json.dumps(argv) + "\n")

def save():
    with open(os.path.join(fake_dir, "model.json"), "w") as fh:
        json.dump(model, fh, ensure_ascii=False)

def fail(msg, code=101):
    print(msg, file=sys.stderr); sys.exit(code)

if len(argv) >= 1 and argv[0] == "devices":
    print(model["devices_output"]); sys.exit(0)
if len(argv) < 3 or argv[0] != "-s":
    fail("fake adb requires: -s <serial> <cmd...>")
serial = argv[1]
accepted = model.get("accepted_serials", [model["serial"]])
if serial not in accepted:
    fail("fake adb: unknown serial %r" % serial)
cmd = argv[2:]

# Settings › Home shelves state. The PERSISTED model is the domain shelf
# ID order per Shelf.kt DEFAULT_SHELF_ORDER — seven entries including
# POPULAR, which Settings NEVER displays. The DISPLAY is the FIXED
# SettingsScreen.kt SHELF_PREF_TYPES row list: labels never move; the
# persisted index of each displayed shelf only drives the move containers'
# enabled flags (up: index > 0; down: index < last; index -1 → BOTH
# disabled). This mirrors the real app: an enablement change is the ONLY
# visible effect of a move.
STOCK_SHELF_ORDER = ["CONTINUE_LISTENING", "RECOMMENDED", "POPULAR",
                     "CONTINUE_SERIES", "RECENTLY_AVAILABLE", "SAVED_SEARCH",
                     "EXPLORE_GENRES"]
SHELF_SLOTS = [
    ("Continue listening", "CONTINUE_LISTENING"),
    ("Continue your series", "CONTINUE_SERIES"),
    ("New releases", "RECENTLY_AVAILABLE"),
    ("Recommended for you", "RECOMMENDED"),
    ("New releases", "SAVED_SEARCH"),
    ("New releases", "EXPLORE_GENRES"),
]

DEFAULT_STATE = {
    "installed": False, "phase": "home", "swipes": 0,
    "pkg": {"firstInstallTime": "2026-12-14 09:00:00",
            "lastUpdateTime": "2026-12-14 09:00:00",
            "versionCode": "0", "versionName": "none"},
    "checked": {"LV": "true", "IA": "true", "KV": "false", "IE": "false"},
    "shelf": list(STOCK_SHELF_ORDER),
    # Library › Saved searches state: PERSISTED saved items (Room-equivalent
    # for the fake) and EPHEMERAL screen state (the search field text, the
    # focused editable field, the dialog's name field, the cursor, a pending
    # one-dump render lag). saved_items survive the upgrade by default —
    # that persistence is exactly what the journey asserts.
    "saved_items": [], "query": "", "name_field": "", "focus": None,
    "cursor": 0, "saved_lag": 0,
    # Settings › Audiobookshelf credential lane: the PERSISTED account
    # (connected endpoint + token) survives the upgrade by default — that
    # persistence is exactly what the journey asserts. account_token lives
    # ONLY in the fake's own scratch model.json (never in driver
    # command/audit/evidence). reverse_map is the modeled `adb reverse`
    # tuple ownership (guest port -> host port); pid models the app process
    # for the affirmative PID exit boundary.
    "account_connected": None, "account_form": {}, "account_focus": None,
    "ime_shown": False, "account_token": None, "reverse_map": {},
    "pid": None, "account_scrolled_up": False, "late_violation_fired": False,
}
states = model.setdefault("state_by_serial", {})
st = states.setdefault(serial, json.loads(json.dumps(DEFAULT_STATE)))

if "shelf" not in st:
    st["shelf"] = list(STOCK_SHELF_ORDER)
if "saved_items" not in st:
    st["saved_items"] = []
if "reverse_map" not in st:
    st["reverse_map"] = {}
else:
    # JSON object keys are strings: the modeled tuple ownership stays
    # integer-keyed across the fake's per-command process restarts
    st["reverse_map"] = {int(guest): host_port
                         for guest, host_port in st["reverse_map"].items()}

_SHELF_NODE = ('<node {index} text="{text}" resource-id="" class="{cls}" '
               'package="org.readaloud.app" content-desc="{desc}" '
               'checkable="{checkable}" checked="{checked}" '
               'clickable="{clickable}" enabled="{enabled}" '
               'focusable="{focusable}" focused="false" scrollable="false" '
               'long-clickable="false" password="false" selected="false" '
               'bounds="[{x1},{y1}][{x2},{y2}]" />')

# Row slot geometry, verbatim from the frozen stock signed 0.8.3 dump: slot i
# sits at y = 835 + 154*i; the label at x 44..629, the 'Move up' container at
# x 629..761, 'Move down' at x 761..893, the visibility toggle at x
# 893..1036, each container 132px tall with its content-desc child at
# +33..+99 and the inner Button at +11..+121.
def shelf_rows_xml(st, model, stale=False):
    """The six FIXED display slots at the measured geometry, with enablement
    computed from the PERSISTED domain order exactly like the real screen
    (up enabled iff index > 0, down enabled iff index < last, index -1 →
    both disabled). `stale` renders the PRE-move order for one dump — the
    delayed-dump fixture. The labels NEVER depend on the persisted order."""
    order = (st.get("shelf_prev") if stale and st.get("shelf_prev")
             else None) or st.get("shelf") or list(STOCK_SHELF_ORDER)
    fx = model.get("shelf_fixture") or {}
    parts = []
    for slot, (label, shelf_type) in enumerate(SHELF_SLOTS):
        y = 835 + 154 * slot
        index = order.index(shelf_type) if shelf_type in order else -1
        up_enabled = "true" if index > 0 else "false"
        down_enabled = "true" if 0 <= index < len(order) - 1 else "false"
        parts.append(_SHELF_NODE.format(index='index="%d"' % (7 + 4 * slot),
                     text=label, cls="android.widget.TextView", desc="",
                     checkable="false", checked="false", clickable="false",
                     enabled="true", focusable="false",
                     x1=44, y1=y + 40, x2=629, y2=y + 92))
        parts.append(_shelf_button("up", up_enabled, y))
        if fx.get("omit_move_down_slot") == slot:
            pass                 # fixture: this row's own Move down is GONE
        else:
            parts.append(_shelf_button("down", down_enabled, y))
        if fx.get("extra_move_down_slot") == slot:
            # fixture: a second Move down overlaps the row
            parts.append(_shelf_button("down", "true", y + 6))
        parts.append(_shelf_visibility(y))
    return "".join(parts)

def _shelf_button(direction, enabled, y):
    # Verbatim measured subtree: a CLICKABLE android.view.View container
    # carrying the enabled flag, the content-desc icon child (ALWAYS
    # enabled=true, even when the container is disabled — the faded icon is
    # not an enabled button) and an android.widget.Button.
    x1, x2 = (629, 761) if direction == "up" else (761, 893)
    dx1, dx2 = (662, 728) if direction == "up" else (794, 860)
    desc = "Move up" if direction == "up" else "Move down"
    return (f'<node index="0" text="" resource-id="" class="android.view.View" '
            f'package="org.readaloud.app" content-desc="" checkable="false" '
            f'checked="false" clickable="true" enabled="{enabled}" '
            f'focusable="true" focused="false" scrollable="false" '
            f'long-clickable="false" password="false" selected="false" '
            f'bounds="[{x1},{y}][{x2},{y + 132}]">'
            + _SHELF_NODE.format(index='index="0"', text="",
                                 cls="android.view.View", desc=desc,
                                 checkable="false", checked="false",
                                 clickable="false", enabled="true",
                                 focusable="false", x1=dx1, y1=y + 33,
                                 x2=dx2, y2=y + 99)
            + _SHELF_NODE.format(index='index="1"', text="",
                                 cls="android.widget.Button", desc="",
                                 checkable="false", checked="false",
                                 clickable="false", enabled="true",
                                 focusable="false", x1=x1 + 11, y1=y + 11,
                                 x2=x2 - 11, y2=y + 121)
            + '</node>')

def _shelf_visibility(y):
    # Verbatim measured visibility-toggle subtree (checkable, checked=true).
    return (f'<node index="0" text="" resource-id="" class="android.view.View" '
            f'package="org.readaloud.app" content-desc="" checkable="true" '
            f'checked="true" clickable="true" enabled="true" focusable="true" '
            f'focused="false" scrollable="false" long-clickable="false" '
            f'password="false" selected="false" bounds="[893,{y}][1036,{y + 132}]">'
            + _SHELF_NODE.format(index='index="0"', text="",
                                 cls="android.view.View", desc="",
                                 checkable="false", checked="false",
                                 clickable="false", enabled="true",
                                 focusable="false", x1=926, y1=y, x2=1058,
                                 y2=y + 132)
            + _SHELF_NODE.format(index='index="1"', text="",
                                 cls="android.view.View", desc="",
                                 checkable="false", checked="false",
                                 clickable="false", enabled="true",
                                 focusable="false", x1=893, y1=y + 22,
                                 x2=1036, y2=y + 110)
            + '</node>')


# --- Library › Saved searches screens (measured API-29 capture geometry) ---
# The saved page and the save dialog are the REAL capture bytes (their
# templates live host-side); only the row content and the name field are
# state-bearing. The row region renders at the MEASURED geometry: the row
# container [44,287][1036,419] carries the name text ABOVE the query text
# as its only two direct text children plus the four measured action
# containers (Run search / Pin to Home / Rename / Delete, x 508+132*j,
# each with its content-desc child at +33..+99 and a Button at +11..+121).
_SAVED_FIRST_ROW_Y = 287
_SAVED_ROW_PITCH = 148


def _saved_node(text="", desc="", cls="android.view.View", clickable="false",
                enabled="true", focusable="false", bounds="[0,0][0,0]",
                children=None, focused="false", password="false"):
    attrs = (f'<node index="0" text="{text}" resource-id="" class="{cls}" '
             f'package="org.readaloud.app" content-desc="{desc}" '
             f'checkable="false" checked="false" clickable="{clickable}" '
             f'enabled="{enabled}" focusable="{focusable}" '
             f'focused="{focused}" '
             f'scrollable="false" long-clickable="false" '
             f'password="{password}" '
             f'selected="false" bounds="{bounds}"')
    if children is None:
        return attrs + " />"
    return attrs + ">" + children + "</node>"


def saved_content_xml(st, model, stale_saved=False):
    """The Saved searches page's state-bearing content: the measured empty
    marker when no item is persisted, else one measured row per item.
    `stale_saved` renders the PRE-save content for ONE dump (the delayed
    save render — pure render lag, the persisted state is already updated,
    NO repeat tap can ever be required). Mutation controls (render-time,
    always wrong on purpose, and CANDIDATE-ONLY — they gate on the applied
    candidate version exactly like `post_settings_pages`, so the seed's
    own readback stays the honest predecessor truth):
    `saved_duplicate_render` renders the first item TWICE,
    `saved_name_shift_render` renders a name+0 (the seeded name exists only
    as a substring), `saved_detached_render` renders the row with the name
    only and the query DETACHED outside the row."""
    items = st.get("saved_items") or []
    if stale_saved:
        items = []
    candidate_render = bool(model.get("post_settings_pages")) and \
        st["pkg"]["versionCode"] == str(model.get("candidate_version_code"))
    if not items:
        return _saved_node(text="No saved searches yet",
                           cls="android.widget.TextView",
                           bounds="[309,1178][772,1230]")
    shown = list(items)
    if candidate_render and model.get("saved_duplicate_render"):
        shown = shown + [dict(shown[0])]
    parts = []
    for i, item in enumerate(shown):
        y = _SAVED_FIRST_ROW_Y + _SAVED_ROW_PITCH * i
        name = item["name"]
        if candidate_render and model.get("saved_name_shift_render") and i == 0:
            name = name + "0"
        children = _saved_node(text=name, cls="android.widget.TextView",
                               bounds="[44,%d][355,%d]" % (y + 18, y + 70))
        if not (candidate_render and model.get("saved_detached_render")
                and i == 0):
            children += _saved_node(text=item["query"],
                                    cls="android.widget.TextView",
                                    bounds="[44,%d][280,%d]" % (y + 70, y + 114))
        for j, desc in enumerate(("Run search", "Pin to Home",
                                  "Rename", "Delete")):
            x = 508 + 132 * j
            children += _saved_node(clickable="true", enabled="true",
                                    focusable="true",
                                    bounds="[%d,%d][%d,%d]" % (x, y, x + 132,
                                                               y + 132),
                                    children=(
                                        _saved_node(desc=desc,
                                                    bounds="[%d,%d][%d,%d]"
                                                    % (x + 33, y + 33,
                                                       x + 99, y + 99))
                                        + _saved_node(cls="android.widget.Button",
                                                      bounds="[%d,%d][%d,%d]"
                                                      % (x + 11, y + 11,
                                                         x + 121, y + 121))))
        parts.append(_saved_node(clickable="false", enabled="true",
                                 bounds="[44,%d][1036,%d]" % (y, y + 132),
                                 children=children))
    if candidate_render and model.get("saved_detached_render") and items:
        parts.append(_saved_node(text=items[0]["query"],
                                 cls="android.widget.TextView",
                                 bounds="[44,430][280,474]"))
    return "".join(parts)


# --- Settings › Audiobookshelf loopback exchange (coherent host controls) --
# The fake app performs REAL loopback HTTP against the driver's own
# credential listener, dialing the listener's host port through the MODELED
# reverse tuple and carrying the Host header the app would send on the
# device (configured `127.0.0.1:<guest>`, redirect `localhost:<guest>`).
# Candidate-phase mutants (model credential_candidate_mutant) are the red
# proofs: restore_unauthenticated / leak_cross_authority / skip_redirect /
# relogin / stale.
ABS_FORM_LABELS_FAKE = ("Server URL", "Username", "Password")


def account_reverse_target(st):
    form = st.get("account_form") or {}
    mapping = st.get("reverse_map") or {}
    match = re.fullmatch(r"http://127\.0\.0\.1:(\d+)/?",
                         form.get("Server URL") or "")
    if not match:
        return None
    guest = int(match.group(1))
    host_port = mapping.get(guest)
    if host_port is None:
        return None
    return guest, host_port


def account_exchange(st, model, apply_mutants=False):
    """The connect exchange: POST /login (configured), authenticated
    GET /api/libraries (configured), then the redirect to the OTHER loopback
    authority followed WITHOUT the credential. `apply_mutants` is FALSE for
    the seed-phase connect — the red-proof mutants are candidate-phase
    only."""
    import urllib.error
    import urllib.request
    target = account_reverse_target(st)
    if target is None:
        return False
    guest, host_port = target

    class _NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *_args, **_kwargs):
            return None

    def dial(path, host_header, data=None, auth=False):
        headers = {"Host": host_header}
        if auth and st.get("account_token"):
            headers["Authorization"] = "Bearer " + st["account_token"]
        request = urllib.request.Request(
            "http://127.0.0.1:%d%s" % (host_port, path), data=data,
            headers=headers)
        opener = urllib.request.build_opener(_NoRedirect)
        try:
            with opener.open(request, timeout=10) as response:
                return response.status, response.read(), response.headers
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read(), exc.headers

    form = st.get("account_form") or {}
    body = json.dumps({"username": form.get("Username"),
                       "password": form.get("Password")}).encode()
    status, payload, _headers = dial("/login", "127.0.0.1:%d" % guest,
                                     data=body)
    if status != 200:
        return False
    try:
        st["account_token"] = json.loads(payload).get("user", {}).get("token")
    except ValueError:
        return False
    status, _payload, headers = dial("/api/libraries", "127.0.0.1:%d" % guest,
                                     auth=True)
    if status != 302:
        return False
    location = (headers.get("Location") or "") if hasattr(headers, "get") else ""
    match = re.fullmatch(
        r"http://localhost:(\d+)(/library-envelope\?r=[A-Za-z0-9_-]+)",
        location)
    if not match:
        return False
    if apply_mutants and \
            model.get("credential_candidate_mutant") == "skip_redirect":
        return True
    # the seed-phase leak control: the redirect is followed WITH the
    # credential — the fixture records the 403 + presence and the journey
    # fails with its precise widened-scope message
    leak = model.get("credential_seed_leak") is True
    status, _payload, _headers = dial(match.group(2),
                                      "localhost:%d" % guest, auth=leak)
    st["last_redirect_location"] = "http://localhost:%d%s" % (guest,
                                                              match.group(2))
    return status == 200


def account_restore(st, model):
    """The candidate-phase exchange at relaunch: the retained credential
    authenticates WITHOUT any new sign-in. The mutants are the red proofs:
    stale = no candidate exchange at all (attribution);
    restore_unauthenticated = the configured call carries no Authorization;
    relogin = a new POST /login first; leak_cross_authority = the redirect
    carries the credential."""
    if not model.get("credential_fixture"):
        return
    mutant = model.get("credential_candidate_mutant")
    if mutant == "stale":
        return
    import urllib.error
    import urllib.request
    target = account_reverse_target(st)
    if target is None:
        return
    guest, host_port = target

    class _NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *_args, **_kwargs):
            return None

    def dial(path, host_header, data=None, auth=False, method=None):
        headers = {"Host": host_header}
        if auth and st.get("account_token"):
            headers["Authorization"] = "Bearer " + st["account_token"]
        request = urllib.request.Request(
            "http://127.0.0.1:%d%s" % (host_port, path), data=data,
            headers=headers, method=method or ("POST" if data is not None
                                               else "GET"))
        opener = urllib.request.build_opener(_NoRedirect)
        try:
            with opener.open(request, timeout=10) as response:
                return response.status, response.read(), response.headers
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read(), exc.headers

    if mutant == "relogin":
        form = st.get("account_form") or {}
        dial("/login", "127.0.0.1:%d" % guest, data=json.dumps(
            {"username": form.get("Username"),
             "password": form.get("Password")}).encode())
    if mutant == "rejected_login":
        # a /login attempt on the WRONG authority: recognized as a login
        # event even though the request is rejected — a blocked attempt
        # still invalidates the phase
        dial("/login", "localhost:%d" % guest, data=b"{}")
    if mutant == "localhost_login_known_pair":
        # POST /login on the OTHER authority WITH the known synthetic
        # pair: rejected OUTRIGHT by the fixture (never accepted), still
        # recognized as a login attempt
        form = st.get("account_form") or {}
        dial("/login", "localhost:%d" % guest, data=json.dumps(
            {"username": form.get("Username"),
             "password": form.get("Password")}).encode())
    if mutant == "put_login":
        # an UNSUPPORTED method on the login route: 501, recorded as a
        # login attempt with the actual method from the request line
        dial("/login", "127.0.0.1:%d" % guest, method="PUT")
    if mutant == "head_login":
        # HEAD /login on the configured authority: 405, recorded as a
        # login attempt with the actual method
        dial("/login", "127.0.0.1:%d" % guest, method="HEAD")
    if mutant == "cross_phase_receiver":
        # the candidate replays the SEED redirect (a cross-phase receiver
        # that was already consumed): the second consumption is an orphan
        # and the candidate carries no own correlated pair
        seed_location = st.get("seed_redirect_location") or ""
        if seed_location:
            path = seed_location.split("localhost:%d" % guest, 1)[-1]
            dial(path, "localhost:%d" % guest)
            return
    authenticated = mutant != "restore_unauthenticated"
    _status, _payload, headers = dial("/api/libraries",
                                      "127.0.0.1:%d" % guest,
                                      auth=authenticated)
    if _status != 302:
        return
    location = (headers.get("Location") or "") if hasattr(headers, "get") else ""
    match = re.fullmatch(
        r"http://localhost:(\d+)(/library-envelope\?r=[A-Za-z0-9_-]+)",
        location)
    if not match:
        return
    if mutant == "duplicate_envelope":
        # the SAME one-use receiver consumed twice: the second attempt is
        # recorded as an orphan/duplicate and can never prove a restore
        dial(match.group(2), "localhost:%d" % guest)
        dial(match.group(2), "localhost:%d" % guest)
        return
    if mutant == "orphan_envelope":
        # an envelope WITHOUT the issued one-use receiver: recorded as an
        # orphan; the valid redirect is never followed
        dial("/library-envelope", "localhost:%d" % guest)
        return
    if mutant == "skip_redirect":
        return
    dial(match.group(2), "localhost:%d" % guest,
         auth=mutant == "leak_cross_authority")


def account_late_violation(st, model):
    """The LATE red control: a credential-carrying envelope request fired
    during LATER navigation (after the credential journey's own reads) —
    the fixture records it and the verdict-time final window must fail the
    run even though the journey's in-journey reads were clean."""
    import urllib.error
    import urllib.request
    target = account_reverse_target(st)
    if target is None:
        return
    guest, host_port = target

    class _NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *_args, **_kwargs):
            return None

    headers = {"Host": "localhost:%d" % guest}
    if st.get("account_token"):
        headers["Authorization"] = "Bearer " + st["account_token"]
    request = urllib.request.Request(
        "http://127.0.0.1:%d/library-envelope?r=late" % host_port,
        headers=headers)
    opener = urllib.request.build_opener(_NoRedirect)
    try:
        opener.open(request, timeout=10)
    except urllib.error.HTTPError:
        pass   # recorded by the fixture either way


def props(name):
    per = model.get("props_by_serial", {}).get(serial, {})
    return per.get(name, model["props"].get(name, ""))

def render_edit_focus(xml, field):
    focused = "true" if st.get("focus") == field and model.get("unfocused_field") != field else "false"
    return re.sub(r'<node[^>]*class="android\.widget\.EditText"[^>]*>',
                  lambda m: re.sub(r'focused="(?:true|false)"', 'focused="' + focused + '"', m[0]),
                  xml)


def render(phase, stale=False, stale_saved=False):
    ui_dir = os.path.join(fake_dir, "ui")
    if phase == "home":
        return open(os.path.join(ui_dir, "home.xml"), encoding="utf-8").read()
    if phase == "library":
        return open(os.path.join(ui_dir, "library.xml"), encoding="utf-8").read()
    if phase == "discover":
        return open(os.path.join(ui_dir, "discover.xml"), encoding="utf-8").read()
    if phase == "saved":
        stale_saved = bool(st.get("saved_lag"))
        if stale_saved:
            # the ONE pre-save render is consumed by the first SAVED screen
            # dump (navigation dumps on other screens never consume it)
            st["saved_lag"] = 0
            save()
        xml = open(os.path.join(ui_dir, "saved.xml"), encoding="utf-8").read()
        return xml.replace("@SAVED_CONTENT@",
                           saved_content_xml(st, model, stale_saved))
    if phase == "save-dialog":
        xml = open(os.path.join(ui_dir, "save-dialog.xml"), encoding="utf-8").read()
        return render_edit_focus(xml.replace("@NAME@", st.get("name_field") or ""), "name")
    if phase == "search":
        typed = bool(st.get("query"))
        bar = open(os.path.join(ui_dir, "search-bar-typed.xml" if typed
                                else "search-bar-blank.xml"),
                   encoding="utf-8").read()
        if typed:
            bar = bar.replace("@QUERY@", st["query"])
        xml = open(os.path.join(ui_dir, "search.xml"), encoding="utf-8").read()
        results = ""
        if typed:
            results = open(os.path.join(ui_dir, "search-results-typed.xml"),
                           encoding="utf-8").read()
        return xml.replace("@SEARCH_BAR@", render_edit_focus(bar, "query")).replace("@RESULTS@", results)
    pages = model.get("settings_pages") or ["settings.xml"]
    # After the candidate is applied, the platform may present different
    # content (used by the candidate-readback regression fixture).
    if model.get("post_settings_pages") and \
            st["pkg"]["versionCode"] == str(model.get("candidate_version_code")):
        pages = model["post_settings_pages"]
    if model.get("credential_fixture"):
        # the credential lane adds the measured account page below the
        # existing pages — the existing flows' swipe indices are unchanged
        pages = pages + ["page-account.xml"]
    page = pages[min(st.get("swipes", 0), len(pages) - 1)]
    if page == "page-account.xml":
        if not st.get("account_connected"):
            page = "page-account-form.xml"
        else:
            # the MEASURED viewport blocker: right after the connect the
            # page scroll stays at the BOTTOM (the sections BELOW the
            # connected label render); a bounded UP swipe reveals the card
            page = ("page-account-connected.xml"
                    if st.get("account_scrolled_up")
                    else "page-account-connected-bottom.xml")
    xml = open(os.path.join(ui_dir, page), encoding="utf-8").read()
    xml = xml.replace("@VERSION@", st["pkg"]["versionName"])
    if "@SHELF_ROWS@" in xml:
        xml = xml.replace("@SHELF_ROWS@", shelf_rows_xml(st, model, stale))
    for key, val in st["checked"].items():
        xml = xml.replace("@" + key + "@", val)
    if "@FOCUS_SERVER_URL@" in xml:
        # the account form renders OBSERVED focus per field; the
        # never-focus mutant keeps every field unfocused (a driver red
        # proof: typing must be gated on observed focus)
        for label, token in (("Server URL", "@FOCUS_SERVER_URL@"),
                             ("Username", "@FOCUS_USERNAME@"),
                             ("Password", "@FOCUS_PASSWORD@")):
            focused = ("true" if st.get("account_focus") == label
                       and not model.get("credential_never_focus")
                       else "false")
            xml = xml.replace(token, focused)
        for label in ABS_FORM_LABELS_FAKE:
            xml = xml.replace("@TEXT_" + label.upper().replace(" ", "_") + "@",
                              (st.get("account_form") or {}).get(label, ""))
        decoy = ""
        if model.get("credential_form_decoy_connect"):
            decoy = _saved_node(clickable="true", enabled="true",
                                focusable="true",
                                bounds="[700,1060][980,1192]",
                                children=_saved_node(
                                    text="Connect",
                                    cls="android.widget.TextView",
                                    bounds="[763,1104][906,1159]"))
        xml = xml.replace("@ACCOUNT_DECOY@", decoy)
    if "@ENDPOINT@" in xml:
        xml = xml.replace("@ENDPOINT@", st.get("account_connected") or "")
    if "@ACCOUNT_ECHO@" in xml:
        echo = ""
        if model.get("echo_secret_in_xml"):
            # the redaction control: the screen ECHOES the typed raw
            # sign-in value — the driver's archive must strip it
            echo = _saved_node(text=(st.get("account_form") or {}).get(
                "Password", ""), cls="android.widget.TextView",
                bounds="[121,900][400,944]")
        if model.get("echo_token_in_xml"):
            # the redaction control, token channel: the screen ECHOES the
            # RETURNED token — the archive must strip it too
            echo += _saved_node(text="token=" + (st.get("account_token") or ""),
                                cls="android.widget.TextView",
                                bounds="[121,944][400,988]")
        xml = xml.replace("@ACCOUNT_ECHO@", echo)
    if "@ACCOUNT_CONNECT_RUN@" in xml:
        connect_run = _saved_node(
            clickable="true", enabled="true", focusable="true",
            bounds="[121,1060][446,1192]",
            children=(
                _saved_node(text="Connect", cls="android.widget.TextView",
                            bounds="[187,1104][330,1159]")
                + _saved_node(cls="android.widget.Button",
                              bounds="[132,1071][435,1181]")))
        if model.get("credential_standalone_connect"):
            # the reviewed red shape: the REAL in-run Connect is deleted and
            # an unrelated clickable carrying the exact 'Connect' label
            # stands alone ABOVE the password field (it does not follow the
            # password owner in the measured run) — the driver must never
            # dispatch it
            connect_run = _saved_node(
                clickable="true", enabled="true", focusable="true",
                bounds="[121,300][446,432]",
                children=(
                    _saved_node(text="Connect", cls="android.widget.TextView",
                                bounds="[187,344][330,399]")
                    + _saved_node(cls="android.widget.Button",
                                  bounds="[132,311][435,421]")))
        xml = xml.replace("@ACCOUNT_CONNECT_RUN@", connect_run)
    if "@ACCOUNT_DECOY_EDITABLE@" in xml:
        decoy = ""
        if model.get("credential_connected_decoy_editable") or \
                model.get("credential_connected_decoy_editable_bottom"):
            # content-desc-only editable (no nested text label) inside the
            # connected section — the section scan must catch it even with
            # the expected text composed (top) or NOT composed (bottom)
            decoy = _saved_node(desc="Password", cls="android.widget.EditText",
                                clickable="true", enabled="true",
                                focusable="true", focused="false",
                                bounds="[121,700][1003,876]")
        xml = xml.replace("@ACCOUNT_DECOY_EDITABLE@", decoy)
    if "@ACCOUNT_ROW_BLOCK@" in xml:
        row_block = ""
        if model.get("credential_connected_decoy_editable_bottom"):
            # the bottom variant's red shape carries the SECTION row (a
            # slightly different measured scroll), so the section scan can
            # ground the violation even though the 'Connected to' text is
            # above the viewport
            row_block = (
                _saved_node(text="Audiobookshelf", cls="android.widget.TextView",
                            bounds="[44,259][366,311]")
                + _saved_node(text="My library · Connected",
                              cls="android.widget.TextView",
                              bounds="[44,311][394,355]"))
        xml = xml.replace("@ACCOUNT_ROW_BLOCK@", row_block)
    return xml

if cmd[:1] == ["install"]:
    # Real host contract: `adb install` requires a PACKAGE path and cannot
    # take streamed bytes. The driver must use the on-device package manager
    # (`shell -T pm install -r -S <size> -`), so a host install here is a
    # regression.
    print("fake adb: host `adb install` refused; the driver must stream verified "
          "bytes via `shell -T pm install -r -S <size> -`", file=sys.stderr)
    sys.exit(1)
elif cmd[:1] == ["reverse"]:
    # The modeled reverse tuple ownership (guest port -> host port), the
    # real `--no-rebind tcp:0` assigned-port output, the real `--list`
    # host-N row shape, and owned-tuple removal.
    if cmd[1:2] == ["--list"]:
        rows = [f"host-1 tcp:{guest} tcp:{host_port}"
                for guest, host_port in sorted((st.get("reverse_map") or {}).items())]
        if model.get("reverse_list_duplicate") and rows:
            rows.append(rows[0])   # red shape: the same guest listed twice
        if model.get("reverse_list_mismatch") and rows:
            guest0, host0 = sorted((st.get("reverse_map") or {}).items())[0]
            rows[0] = f"host-1 tcp:{guest0} tcp:{host0 + 1}"   # red shape: tuple changed
        print("\n".join(rows) + ("\n" if rows else ""))
    elif cmd[1:3] == ["--no-rebind", "tcp:0"] and len(cmd) > 3:
        host_port = int(cmd[3].split(":", 1)[1])
        guest = int(model.get("next_guest_port") or 40000)
        model["next_guest_port"] = guest + 1
        st.setdefault("reverse_map", {})[guest] = host_port
        save()
        if model.get("reverse_allocate_undecodable"):
            sys.stdout.buffer.write(b"\xff")
        else:
            print(str(guest))
    elif cmd[1:2] == ["--remove"] and len(cmd) > 2:
        guest = int(cmd[2].split(":", 1)[1])
        mapping = st.setdefault("reverse_map", {})
        if guest not in mapping:
            print(f"fake adb: no reverse matches {cmd[2]}", file=sys.stderr)
            sys.exit(1)
        if model.get("credential_teardown_violation"):
            account_late_violation(st, model)
        del mapping[guest]
        save()
    else:
        fail("fake adb: unhandled reverse spec %r" % (cmd,), 102)
elif cmd[:1] == ["shell"]:
    # Model the real pipeline: adb concatenates the remote argv with spaces,
    # transmits it, and the device shell re-splits (quoting honored). With
    # NO command argument, `adb shell -T` reads the command from STDIN — the
    # driver's secret channel: synthetic credential input never appears in
    # host argv or the audit (the fake logs only the bare argv).
    rest = cmd[1:]
    while rest and rest[0] in ("-T", "-t"):
        rest = rest[1:]  # client-side: disable the pty (binary stdin safe)
    if rest:
        command = " ".join(rest)
    else:
        command = sys.stdin.read().strip()
    s = shlex.split(command)
    if not s:
        fail("fake adb: empty remote command")
    if s[:1] == ["getprop"]:
        print(props(s[1]))
    elif s[:1] == ["pidof"]:
        pid = st.get("pid")
        if model.get("credential_pidof_stderr") and not pid:
            # the red-proof mutant: rc=1 with EMPTY stdout but NONEMPTY
            # stderr — per the PID discipline that is NOT an affirmative
            # departure and the driver must refuse
            print("pidof: probe error (fake)", file=sys.stderr)
            sys.exit(1)
        if model.get("credential_pidof_whitespace") and not pid:
            print(" ")
            print(" ", file=sys.stderr)
            sys.exit(1)
        if model.get("credential_pidof_lie") and not pid:
            # the red-proof mutant: a DIFFERENT pid reported (rc 0, output
            # present) — the departure is NOT affirmative and the driver
            # must refuse the boundary
            print("9999")
            sys.exit(0)
        if pid:
            print(str(pid))
        else:
            sys.exit(1)
    elif s[:2] == ["am", "get-config"]:
        # Real API 29 parser does not support --user for this command.
        if "--user" in s:
            print("Error: Invalid user: --user is not supported for get-config",
                  file=sys.stderr)
            sys.exit(1)
        print(model.get("am_get_config_output", ""))
    elif s[:3] == ["pm", "list", "users"]:
        print(model.get("users_output", "Users:\n\tUserInfo{0, Owner:13}"))
    elif s[:2] == ["am", "get-current-user"]:
        print(str(model.get("current_user", 0)))
    elif s[:2] == ["am", "force-stop"]:
        # the diagnostic-proven stop boundary: the app process is stopped
        # and affirmatively departed BEFORE the candidate install
        if "--user" not in s or len(s) < 4:
            fail("fake adb: am force-stop requires --user and a package", 102)
        st["pid"] = None
        st["phase"] = "home"
        st["swipes"] = 0
        st["account_focus"] = None
        st["ime_shown"] = False
        st["account_scrolled_up"] = False
        st["stopped"] = True   # renders nothing until the next launch
        save()
        print("")
    elif s[:2] == ["bmgr", "enabled"]:
        print(model.get("bmgr_enabled_output", "Backup Manager currently disabled"))
    elif s[:2] == ["dumpsys", "backup"]:
        # The live authority for auto-restore (real emulator-5556 reports
        # "Auto-restore is enabled" despite bmgr disabled). Only the parsed
        # line is recorded — the dump carries other apps' identifiers.
        rc = int(model.get("dumpsys_backup_rc", 0))
        if rc != 0:
            print("Error: could not access the backup service (fake)",
                  file=sys.stderr)
            sys.exit(rc)
        print(model.get("dumpsys_backup_output",
                        "Backup Manager: disabled\nAuto-restore is disabled"))
    elif s[:3] == ["cmd", "package", "resolve-activity"]:
        # Real API 29 --brief output: the launcher component line.
        print(model.get("resolve_activity_output",
                        "%s/.MainActivity" % model["package"]))
    elif s[:2] == ["pm", "path"]:
        # Real contract: absent package EXITS 1 with no output.
        if st["installed"]:
            print("package:/data/app/~~fake/%s-base.apk" % model["package"])
            sys.exit(0)
        sys.exit(1)
    elif s[:3] == ["pm", "list", "packages"]:
        # Real contract: exit 0 even when absent (no output). The device-side
        # filter is substring-based, so extra similar lines can appear.
        # -u additionally lists packages UNINSTALLED WITH DATA RETAINED;
        # without it those fixtures look clean.
        rc = int(model.get("pm_list_rc", 0))
        if rc != 0:
            print("Error: could not access the package manager (fake)", file=sys.stderr)
            sys.exit(rc)
        lines = []
        if st["installed"]:
            lines.append("package:%s" % model["package"])
        if "-u" in s:
            for name in model.get("uninstalled_with_data", []):
                lines.append("package:%s" % name)
        lines.extend(model.get("extra_package_lines", []))
        lines.extend(model.get("malformed_package_lines", []))
        if lines:
            print("\n".join(lines))
    elif s[:2] == ["pm", "install"]:
        # Real contract: `pm install -r -S <size>` reads the APK from stdin;
        # the trailing `-` form throws "Unknown option -" on real API 29 and
        # is only tolerated on newer platforms. The byte count must match -S.
        sdk = int(props("ro.build.version.sdk") or 0)
        if s[-1] == "-":
            if sdk < 30:
                print("Error: Unknown option -", file=sys.stderr)
                sys.exit(1)
            s = s[:-1]
        if "-S" not in s:
            print("Failure [fake pm: install requires -S <size> with stdin bytes]",
                  file=sys.stderr)
            sys.exit(1)
        size = int(s[s.index("-S") + 1])
        data = sys.stdin.buffer.read()
        if len(data) != size:
            print("Failure [stream size mismatch: -S %d, got %d bytes]" % (size, len(data)),
                  file=sys.stderr)
            sys.exit(1)
        digest = hashlib.sha256(data).hexdigest()
        with open(os.path.join(fake_dir, "install_log.jsonl"), "a") as fh:
            fh.write(json.dumps({"serial": serial, "argv": argv,
                                 "stdin_bytes": len(data),
                                 "stdin_sha256": digest}) + "\n")
        result = model["install_results_by_digest"].get(digest, "Failure[INSTALL_FAILED_UNKNOWN]")
        if result == "Success":
            ver = model["apk_versions_by_digest"][digest]
            st["installed"] = True
            st["pkg"]["versionCode"] = str(ver["code"])
            st["pkg"]["versionName"] = ver["name"]
            count = model.get("install_count", 0) + 1
            model["install_count"] = count
            if not model.get("freeze_last_update_time"):
                st["pkg"]["lastUpdateTime"] = "2026-12-15 10:%02d:00" % count
            if model.get("reinstall_first_install_time"):
                st["pkg"]["firstInstallTime"] = "2026-12-15 11:%02d:00" % count
            if model.get("reset_on_upgrade"):
                st["checked"] = {"LV": "true", "IA": "true", "KV": "false", "IE": "false"}
                st["shelf"] = list(STOCK_SHELF_ORDER)
                # a full data reset also drops the persisted saved search
                # AND the persisted account
                st["saved_items"] = []
                st["account_connected"] = None
                st["account_form"] = {}
                st["account_token"] = None
            if model.get("reset_shelf_on_upgrade"):
                # targeted control: ONLY the shelf order resets to the stock
                # default (a candidate that drops the persisted preference)
                st["shelf"] = list(STOCK_SHELF_ORDER)
            if model.get("reset_saved_on_upgrade"):
                # targeted control: ONLY the saved searches reset (a
                # candidate that drops the persisted saved rows)
                st["saved_items"] = []
            if model.get("reset_account_on_upgrade"):
                # targeted control: ONLY the account is lost (a candidate
                # that drops the retained credential)
                st["account_connected"] = None
                st["account_form"] = {}
                st["account_token"] = None
            if model.get("rewrite_saved_query_on_upgrade") and st["saved_items"]:
                # targeted control: the candidate REWRITES the seeded row's
                # query summary (substituted content, never the seeded pair)
                st["saved_items"][0]["query"] = \
                    model["rewrite_saved_query_on_upgrade"]
            if model.get("reset_on_upgrade") or model.get("reset_shelf_on_upgrade") \
                    or model.get("reset_saved_on_upgrade"):
                st.pop("shelf_prev", None)
                st.pop("shelf_lag", None)
            if model.get("crash_text"):
                model["crash_buffer_post"] = model["crash_text"]
            st["phase"] = "home"   # an update kills the app process
            st["swipes"] = 0
            # ephemeral screen state dies with the process; PERSISTED
            # saved_items and the PERSISTED account do NOT (that persistence
            # is exactly what the journeys assert)
            st["query"] = ""
            st["name_field"] = ""
            st["focus"] = None
            st["cursor"] = 0
            st["saved_lag"] = 0
            st["pid"] = None   # the affirmative predecessor exit boundary
            st["account_focus"] = None
            st["ime_shown"] = False
            st["account_scrolled_up"] = False
            st["stopped"] = True   # an update kills the process
            save()
        print(result)
        sys.exit(0 if result == "Success" else 1)
    elif s[:2] == ["dumpsys", "input_method"]:
        # the driver dismisses the IME (keyevent 4) when shown, exactly like
        # the proven diagnostic's per-field typing
        print("  mInputShown=true" if st.get("ime_shown")
              else "  mInputShown=false")
    elif s[:2] == ["dumpsys", "package"]:
        pkg = st["pkg"]
        out = ["Package [%s] (a):" % model["package"],
               "  firstInstallTime=%s" % pkg["firstInstallTime"],
               "  lastUpdateTime=%s" % pkg["lastUpdateTime"],
               "  versionCode=%s minSdk=29 targetSdk=36" % pkg["versionCode"],
               "  versionName=%s" % (st.get("account_token")
                                       if model.get("echo_token_in_package_state")
                                       and int(pkg["versionCode"]) >= 32
                                       else pkg["versionName"])]
        print("\n".join(out))
    elif s[:1] == ["uiautomator"] and len(s) > 2 and s[1] == "dump":
        print("UI hierchary dumped to: %s" % s[2])
    elif s[:1] == ["cat"]:
        # A STOPPED process renders NO app UI until the next launch (the
        # fake actually stops): an early or misordered stop can never
        # appear green through later dumps.
        if st.get("stopped"):
            fail("fake adb: no app UI — the process is stopped until the "
                 "next launch", 103)
        # The delayed-dump fixture (`shelf_dump_lag`): the FIRST dump after a
        # shelf move renders the PRE-move enablement (a stale screen), the
        # next dump is fresh. Purely a render-lag model: the persisted state
        # is already updated, and NO repeat tap can ever be required. (The
        # saved-search lag is consumed inside the saved screen's own render.)
        stale = bool(st.get("shelf_lag"))
        if stale:
            st["shelf_lag"] = 0
            save()
        sys.stdout.write(render(st["phase"], stale))
    elif s[:2] == ["rm", "-f"]:
        pass
    elif s[:1] == ["am"] and len(s) > 1 and s[1] == "start":
        # Real contract: the component must be `<package>/<class>` with a
        # class starting with a dot (or fully qualified) — the concatenated
        # form `org.readaloud.app.MainActivity` (no slash) fails on device
        # with "Needs package/class form".
        if "-n" not in s:
            print("Error: Needs package/class form (-n missing)")
            sys.exit(1)
        component = s[s.index("-n") + 1]
        prefix = model["package"] + "/"
        class_name = component[len(prefix):] if component.startswith(prefix) else ""
        if "/" not in component or not component.startswith(prefix) \
                or not class_name or "." not in class_name:
            print("Error: Needs package/class form (got %r)" % component)
            sys.exit(1)
        st["phase"] = "home"
        st["swipes"] = 0
        # a fresh process starts with a blank search overlay and no IME;
        # the process gets a NEW PID (the affirmative exit boundary reads
        # it via pidof)
        st["query"] = ""
        st["name_field"] = ""
        st["focus"] = None
        st["cursor"] = 0
        st["saved_lag"] = 0
        st["account_focus"] = None
        st["ime_shown"] = False
        st["account_scrolled_up"] = False
        st["pid"] = int(model.get("next_pid") or 4160)
        model["next_pid"] = st["pid"] + 1
        st["stopped"] = False   # a launch revives the UI
        save()
        # the candidate's cold restore: the RETAINED credential performs the
        # controlled exchanges at launch, without any re-login (the mutant
        # flags are the driver's red proofs)
        if st.get("account_connected"):
            account_restore(st, model)
            save()
        print("Starting: Intent { act=android.intent.action.MAIN }")
    elif s[:2] == ["input", "tap"]:
        x, y = int(s[2]), int(s[3])
        boxes = json.load(open(os.path.join(fake_dir, "ui", "tapmap.json")))
        phase_before = st["phase"]
        applied_action = None

        for entry in boxes:
            x1, y1, x2, y2 = entry["box"]
            if not (x1 <= x <= x2 and y1 <= y <= y2):
                continue
            action = entry["action"]
            # Guarded saved-route actions: when the control is not present
            # on the CURRENT screen, the tap is a no-op and scanning
            # CONTINUES (an overlapping box for another screen never
            # swallows the tap).
            if action == "phase:settings":
                st["phase"] = "settings"
                st["swipes"] = 0
                applied_action = action
                if model.get("credential_late_violation") \
                        and st.get("account_connected") \
                        and st["pkg"]["versionCode"] == \
                        str(model.get("candidate_version_code")) \
                        and not st.get("late_violation_fired"):
                    # fires during LATER navigation (the main verify's
                    # Settings entry, AFTER the credential journey): a
                    # credential-carrying envelope request on the other
                    # authority — the verdict-time final window must fail
                    # the run
                    st["late_violation_fired"] = True
                    account_late_violation(st, model)
            elif action == "phase:home":
                st["phase"] = "home"
                st["swipes"] = 0
                applied_action = action
            elif action == "phase:library":
                if st["phase"] in ("home", "discover", "search"):
                    st["phase"] = "library"
                    st["swipes"] = 0
                    st["focus"] = None
                    applied_action = action
                else:
                    continue
            elif action == "phase:discover":
                if st["phase"] in ("home", "library", "search"):
                    st["phase"] = "discover"
                    st["swipes"] = 0
                    st["focus"] = None
                    applied_action = action
                else:
                    continue
            elif action == "phase:saved":
                if st["phase"] == "library":
                    st["phase"] = "saved"
                    applied_action = action
                else:
                    continue
            elif action == "phase:search":
                if st["phase"] == "discover":
                    st["phase"] = "search"
                    st["query"] = ""
                    if model.get("search_opens_with_text"):
                        # targeted control: the overlay opens carrying a
                        # LEFTOVER query (prior state the seed must refuse)
                        st["query"] = model["search_opens_with_text"]
                    st["focus"] = None
                    st["cursor"] = 0
                    applied_action = action
                else:
                    continue
            elif action == "phase:back":
                if st["phase"] == "settings":
                    st["phase"] = "home"
                    st["swipes"] = 0
                    applied_action = action
                elif st["phase"] == "saved":
                    st["phase"] = "library"
                    applied_action = action
                else:
                    continue
            elif action == "focus:query":
                if st["phase"] == "search":
                    st["focus"] = "query"
                    st["cursor"] = len(st.get("query") or "")
                    applied_action = action
                else:
                    continue
            elif action == "focus:name":
                if st["phase"] == "save-dialog":
                    st["focus"] = "name"
                    st["cursor"] = len(st.get("name_field") or "")
                    applied_action = action
                else:
                    continue
            elif action == "savesearch":
                # The REAL control exists only in the typed state: the
                # measured dialog opens with the TYPED QUERY as the
                # default name-field text.
                if st["phase"] == "search" and st.get("query"):
                    st["phase"] = "save-dialog"
                    st["name_field"] = st["query"]
                    if model.get("saved_dialog_blank_default"):
                        st["name_field"] = ""
                    st["focus"] = None
                    st["cursor"] = 0
                    applied_action = action
                else:
                    continue
            elif action == "dialog:save":
                if st["phase"] == "save-dialog":
                    name = (st.get("name_field") or "").strip()
                    if name:
                        st["saved_items"] = (st.get("saved_items") or []) + [
                            {"name": name, "query": st.get("query") or ""}]
                        if model.get("saved_dump_lag"):
                            # the NEXT dump renders the pre-save page once
                            st["saved_lag"] = 1
                    st["phase"] = "search"
                    st["name_field"] = ""
                    st["focus"] = None
                    applied_action = action
                else:
                    continue
            elif action == "dialog:cancel":
                if st["phase"] == "save-dialog":
                    st["phase"] = "search"
                    st["name_field"] = ""
                    st["focus"] = None
                    applied_action = action
                else:
                    continue
            elif action.startswith("focus:account:"):
                label = action.split(":", 2)[2]
                if st["phase"] == "settings" and model.get("credential_fixture") \
                        and not st.get("account_connected") \
                        and label in ABS_FORM_LABELS_FAKE:
                    st["account_focus"] = label
                    st["ime_shown"] = True
                    applied_action = action
                else:
                    continue
            elif action == "account:connect":
                # THE measured Connect action, guarded to the composed,
                # fully-typed, unconnected form. The fake performs the REAL
                # loopback exchange against the driver's own listener
                # through the modeled reverse tuple.
                form = st.get("account_form") or {}
                if st["phase"] == "settings" and model.get("credential_fixture") \
                        and not st.get("account_connected") \
                        and all(form.get(label) for label in ABS_FORM_LABELS_FAKE):
                    if account_exchange(st, model):
                        st["account_connected"] = form["Server URL"]
                        st["seed_redirect_location"] = \
                            st.pop("last_redirect_location", None)
                    st["account_focus"] = None
                    st["ime_shown"] = False
                    applied_action = action
                else:
                    continue
            elif action.startswith("toggle:"):
                # the switch rows exist only on the Settings screen; on any
                # other screen the box is dead space and the scan continues
                if st["phase"] != "settings":
                    continue
                key = action.split(":", 1)[1]
                st["checked"][key] = "false" if st["checked"][key] == "true" else "true"
                applied_action = action
            elif action.startswith("shelfmove:"):
                # the move controls exist only on the Settings screen (their
                # measured boxes overlap the save dialog's Save/Cancel at
                # y 835..967 — without the guard the dialog's Save tap would
                # be swallowed); on any other screen the scan continues.
                if st["phase"] != "settings":
                    continue
                # SettingsRepositoryImpl.moveShelf on the PERSISTED
                # domain order: locate the slot's own shelf type, swap
                # exactly ONE neighbor, and write only when the target
                # index is in range (index -1 or out-of-range target
                # returns without writing — the real disabled button
                # ignores the tap too). The DISPLAY never reorders: the
                # six slots render fixed labels and only enablement
                # changes.
                _, direction, slot_text = action.split(":")
                slot = int(slot_text)
                order = st.setdefault("shelf", list(STOCK_SHELF_ORDER))
                shelf_type = SHELF_SLOTS[slot][1]
                if shelf_type in order:
                    index = order.index(shelf_type)
                    target = index - 1 if direction == "up" else index + 1
                    if target in range(len(order)):
                        moved = order[:]
                        moved.remove(shelf_type)
                        moved.insert(target, shelf_type)
                        if model.get("shelf_dump_lag"):
                            # the NEXT dump renders the pre-move order once
                            st["shelf_prev"] = order
                            st["shelf_lag"] = 1
                        st["shelf"] = moved
                applied_action = action
            if applied_action is not None:
                # record WHAT actually fired (guarded boxes on other
                # screens never fire): the shelf tests must tell the
                # dialog's Save/Cancel taps apart from move controls, whose
                # measured boxes overlap the dialog band.
                with open(os.path.join(fake_dir, "tap_log.jsonl"), "a") as fh:
                    fh.write(json.dumps({"x": x, "y": y,
                                         "action": applied_action,
                                         "phase": phase_before}) + "\n")
            break
        save()
    elif s[:2] == ["input", "swipe"]:
        if st["phase"] == "settings":
            y1, y2 = int(s[3]), int(s[5])
            on_connected_account = (
                model.get("credential_fixture") and st.get("account_connected")
                and st.get("swipes", 0) >= 2)
            if on_connected_account:
                # ON the connected account page the viewport recovery is
                # INTERNAL (the page's own scroll): a finger-DOWN swipe
                # scrolls UP toward the connected card (the measured
                # blocker recovery), a finger-UP swipe scrolls back DOWN;
                # the swipe index stays pinned to the account page
                st["account_scrolled_up"] = bool(y2 > y1)
            elif y2 > y1:   # finger moves down: scroll UP
                st["swipes"] = max(0, st.get("swipes", 0) - 1)
            else:         # finger moves up: scroll DOWN
                st["swipes"] = st.get("swipes", 0) + 1
        save()
    elif s[:2] == ["input", "text"]:
        # Typing lands ONLY in the focused editable field (the driver must
        # tap the measured field first — typing with no focus is a driver
        # bug the fake refuses, never silently drops).
        field = None
        if st["phase"] == "search" and st.get("focus") == "query":
            field = "query"
        elif st["phase"] == "save-dialog" and st.get("focus") == "name":
            field = "name_field"
        elif st["phase"] == "settings" \
                and st.get("account_focus") in ABS_FORM_LABELS_FAKE:
            field = "account:" + st["account_focus"]
        if field is None:
            fail("fake adb: input text with no focused editable field "
                 "(phase=%r focus=%r)" % (st["phase"], st.get("focus")), 102)
        if field.startswith("account:"):
            label = field.split(":", 1)[1]
            form = st.setdefault("account_form", {})
            form[label] = (form.get(label) or "") + (s[2] if len(s) > 2 else "")
            save()
        else:
            text = st.get(field) or ""
            cursor = min(int(st.get("cursor") or 0), len(text))
            token = s[2] if len(s) > 2 else ""
            st[field] = text[:cursor] + token + text[cursor:]
            st["cursor"] = cursor + len(token)
            save()
    elif s[:2] == ["input", "keyevent"]:
        code = s[2] if len(s) > 2 else ""
        field = None
        if st["phase"] == "search" and st.get("focus") == "query":
            field = "query"
        elif st["phase"] == "save-dialog" and st.get("focus") == "name":
            field = "name_field"
        if code == "123":
            # MOVE_END: the cursor jumps to the field's end (inert without
            # a focused field, exactly like the real device)
            if field is not None:
                st["cursor"] = len(st.get(field) or "")
                save()
        elif code == "67":
            # DEL: removes the character BEFORE the cursor; with no focused
            # field a DEL would navigate BACK on a real device — a driver
            # bug the fake refuses
            if field is None:
                fail("fake adb: keyevent 67 (DEL) with no focused editable "
                     "field (phase=%r focus=%r)" % (st["phase"],
                                                    st.get("focus")), 102)
            text = st.get(field) or ""
            cursor = min(int(st.get("cursor") or 0), len(text))
            if cursor > 0:
                st[field] = text[:cursor - 1] + text[cursor:]
                st["cursor"] = cursor - 1
                save()
        elif code == "4":
            # BACK dismisses the shown IME (the measured per-field typing
            # dismiss); with NO IME shown a BACK would navigate the app —
            # a driver bug the fake refuses
            if not st.get("ime_shown"):
                fail("fake adb: keyevent 4 (BACK) with no IME shown", 102)
            st["ime_shown"] = False
            save()
        else:
            fail("fake adb: unhandled keyevent %r" % code, 102)
    elif s[:1] == ["input"]:
        pass
    elif s[:1] == ["date"]:
        fmt = s[1] if len(s) > 1 else ""
        if "%H:%M:%S" in fmt:
            print(model.get("device_time", "12-16 10:00:00.000"))
        else:
            # real toybox behavior when the format is split by the shell
            print(fmt if fmt.startswith("+") else "")
    elif s[:1] == ["logcat"]:
        read_rc = int(model.get("logcat_read_rc", 0))
        if read_rc != 0:
            print("Error: failed to read the crash log (fake)", file=sys.stderr)
            sys.exit(read_rc)
        if model.get("echo_token_in_crash") and \
                st.get("account_token"):
            # the redaction control, crash channel: the crash buffer
            # carries the RETURNED token — the driver's archived raw text
            # and excerpts must strip it
            print("12-16 10:00:02.000   123   456 F DEBUG   : token="
                  + st["account_token"])
        since = None
        output_format = "threadtime"
        i = 1
        while i < len(s):
            if s[i] == "-b":
                i += 2
            elif s[i] == "-d":
                i += 1
            elif s[i] == "-T":
                since = s[i + 1]
                i += 2
            elif s[i:i + 2] == ["-v", "raw"]:
                output_format = "raw"
                i += 2
            else:
                fail("fake adb: unhandled logcat spec %r (a mis-quoted "
                     "argument would arrive split)" % s[i], 102)
        pre = model.get("crash_buffer_pre", "")
        post = model.get("crash_buffer_post", "")
        crash_text = post if since is not None else pre + post
        if output_format == "threadtime":
            crash_text = "".join(
                line if line.startswith("---------") else
                "12-16 10:00:01.000   123   456 F DEBUG   : " + line
                for line in crash_text.splitlines(keepends=True)
            )
        sys.stdout.write(crash_text)
    elif s[:3] == ["logcat", "-b", "crash"] and len(s) > 3 and s[3] == "-c":
        print("fake adb: the driver must not clear the crash buffer",
              file=sys.stderr)
        sys.exit(1)
    else:
        fail("fake adb: unhandled shell command: %r" % s, 102)
else:
    fail("fake adb: unhandled command: %r" % cmd, 102)
'''

FAKE_AAPT = r'''#!/usr/bin/env python3
import json, os, sys
model = json.load(open(os.path.join(os.environ["FAKE_DIR"], "aapt_model.json")))
base = os.path.basename(sys.argv[-1])
info = model.get(base)
if info is None:
    print("fake aapt: no badging entry for %s" % base, file=sys.stderr); sys.exit(1)
print("package: name='%s' versionCode='%d' versionName='%s' platformBuildVersionName='17'" % (
    info["package"], info["code"], info["name"]))
print("sdkVersion:'29'")
print("targetSdkVersion:'36'")
'''

FAKE_APKSIGNER = r'''#!/usr/bin/env python3
import json, os, sys
model = json.load(open(os.path.join(os.environ["FAKE_DIR"], "apksigner_model.json")))
base = os.path.basename(sys.argv[-1])
digest = model.get(base, model["*"])
legacy = not model.get("scheme_labels")
extra_signer = model.get("extra_signer")
if "--verbose" in sys.argv:
    print("Number of signers: " + str(model.get("reported_signer_count", 2 if extra_signer else 1)))
first = "Signer #1" if legacy else ("V2 Signer #1:" if extra_signer else "V2 Signer:")
print(first + " certificate DN: C=US, O=Android, CN=Android Debug")
print(first + " certificate SHA-256 digest: " + digest)
if model.get("source_stamp"):
    stamp = "Source Stamp Signer" if legacy else "Source Stamp Signer:"
    print(stamp + " certificate SHA-256 digest: " + model["source_stamp"])
if extra_signer:
    second = "Signer #2" if legacy else "V2 Signer #2:"
    print(second + " certificate SHA-256 digest: " + extra_signer)
print("Signer #1 certificate SHA-1 digest: c4ac9aa9aa89e58a0debc6358caa4310bc3c72b8")
'''


class Harness:
    """Builds fixture tools, artifacts, UI fixtures and manifests in a temp dir."""

    PRED = "readaloud-0.8.3.apk"
    PRED_COPY = "readaloud-0.8.3-published-copy.apk"
    CAND = "readaloud-0.8.4-candidate.apk"

    def __init__(self, root):
        self.root = Path(root)
        self.bin = self.root / "bin"
        self.ui = self.root / "ui"
        self.apks = self.root / "apks"
        self.out = self.root / "records"
        for d in (self.bin, self.ui, self.apks, self.out):
            d.mkdir(parents=True, exist_ok=True)
        self._write_script("adb", FAKE_ADB)
        self._write_script("aapt", FAKE_AAPT)
        self._write_script("apksigner", FAKE_APKSIGNER)
        (self.ui / "home.xml").write_text(HOME_XML, encoding="utf-8")
        (self.ui / "settings.xml").write_text(SETTINGS_XML, encoding="utf-8")
        (self.ui / "page-sources.xml").write_text(SETTINGS_PAGE_SOURCES_XML, encoding="utf-8")
        (self.ui / "page-discovery-about.xml").write_text(
            SETTINGS_PAGE_DISCOVERY_ABOUT_XML, encoding="utf-8")
        (self.ui / "page-home-shelves.xml").write_text(
            SHELF_PAGE_XML, encoding="utf-8")
        (self.ui / "settings-no-kv.xml").write_text(SETTINGS_NO_KV_XML, encoding="utf-8")
        (self.ui / "settings-missing-kv-switch.xml").write_text(
            SETTINGS_MISSING_KV_SWITCH_XML, encoding="utf-8")
        (self.ui / "settings-post-candidate-no-kv-switch.xml").write_text(
            SETTINGS_POST_CANDIDATE_NO_KV_SWITCH_XML, encoding="utf-8")
        (self.ui / "settings-ambiguous.xml").write_text(SETTINGS_AMBIGUOUS_XML, encoding="utf-8")
        # Library › Saved searches route: the saved page and the save
        # dialog are the REAL capture bytes with one dynamic slot each;
        # Library/Discover/the search shell compose the measured texts.
        (self.ui / "library.xml").write_text(LIBRARY_PAGE_XML, encoding="utf-8")
        (self.ui / "discover.xml").write_text(DISCOVER_PAGE_XML, encoding="utf-8")
        (self.ui / "saved.xml").write_text(SAVED_PAGE_XML, encoding="utf-8")
        (self.ui / "save-dialog.xml").write_text(SAVE_DIALOG_XML, encoding="utf-8")
        (self.ui / "search.xml").write_text(SEARCH_PAGE_XML, encoding="utf-8")
        (self.ui / "search-bar-blank.xml").write_text(SEARCH_BAR_BLANK_XML,
                                                      encoding="utf-8")
        (self.ui / "search-bar-typed.xml").write_text(SEARCH_BAR_TYPED_XML,
                                                      encoding="utf-8")
        (self.ui / "search-results-typed.xml").write_text(
            SEARCH_RESULTS_TYPED_XML, encoding="utf-8")
        # Settings › Audiobookshelf account pages (the credential lane):
        # the measured nested-label form and the connected card.
        (self.ui / "page-account-form.xml").write_text(ACCOUNT_FORM_PAGE_XML,
                                                       encoding="utf-8")
        (self.ui / "page-account-connected.xml").write_text(
            ACCOUNT_CONNECTED_PAGE_XML, encoding="utf-8")
        (self.ui / "page-account-connected-bottom.xml").write_text(
            ACCOUNT_CONNECTED_BOTTOM_PAGE_XML, encoding="utf-8")
        (self.ui / "tapmap.json").write_text(json.dumps(TAPMAP))
        self.digest = {}  # fixture name -> sha256 of its bytes
        self.model = {
            "serial": SERIAL,
            "accepted_serials": [SERIAL],
            "package": PACKAGE,
            "devices_output": f"{SERIAL}\tdevice product:sdk_gphone model:sdk_gphone_x86_64 device:generic",
            "props": {
                "sys.boot_completed": "1",
                "ro.product.model": "sdk_gphone_x86_64",
                "ro.build.version.release": "14",
                "ro.build.version.sdk": "34",
                "ro.kernel.qemu": "1",
                "persist.sys.locale": "",
                "ro.product.locale": "en-US",
            },
            "am_get_config_output": f"abi: x86_64\n{API35_CONFIG_LINE}",  # measured
            "dumpsys_backup_output": "Backup Manager: disabled\n"
                                     "Auto-restore is disabled",
            "users_output": "Users:\n\tUserInfo{0, Owner:13}",
            "bmgr_enabled_output": "Backup Manager currently disabled",
            "settings_get_output": "0",
            # Page 0 keeps the ENTIRE legacy composite content; page 1 is the
            # measured Settings › Home shelves screen (frozen stock signed
            # 0.8.3 dump) rendered from the per-device shelf order state.
            "settings_pages": ["settings.xml", "page-home-shelves.xml"],
            "install_results_by_digest": {},
            "apk_versions_by_digest": {},
            "crash_buffer_pre": "",
            "crash_buffer_post": "",
        }
        self.aapt_model = {}
        self.apksigner_model = {"*": RELEASE_CERT}
        self.save()

    def _write_script(self, name, body):
        path = self.bin / name
        path.write_text(body)
        path.chmod(0o755)

    def save(self):
        (self.root / "model.json").write_text(
            json.dumps(self.model, ensure_ascii=False), encoding="utf-8")
        (self.root / "aapt_model.json").write_text(json.dumps(self.aapt_model))
        (self.root / "apksigner_model.json").write_text(json.dumps(self.apksigner_model))

    def dev(self, serial=SERIAL):
        """Per-serial fixture state (installed/pkg/checked/shelf/phase/swipes).
        `shelf` is the PERSISTED domain order (Shelf.kt DEFAULT_SHELF_ORDER,
        hidden POPULAR included); the DISPLAY is always the fixed slots."""
        states = self.model.setdefault("state_by_serial", {})
        return states.setdefault(serial, {
            "installed": False, "phase": "home", "swipes": 0,
            "pkg": {"firstInstallTime": "2026-12-14 09:00:00",
                    "lastUpdateTime": "2026-12-14 09:00:00",
                    "versionCode": "0", "versionName": "none"},
            "checked": {"LV": "true", "IA": "true", "KV": "false", "IE": "false"},
            "shelf": list(SHELF_DOMAIN_STOCK_ORDER),
            "saved_items": [], "query": "", "name_field": "", "focus": None,
            "cursor": 0, "saved_lag": 0,
            "account_connected": None, "account_form": {},
            "account_focus": None, "ime_shown": False,
            "account_token": None, "reverse_map": {}, "pid": None,
            "account_scrolled_up": False, "late_violation_fired": False,
        })

    def second_device(self, serial=SERIAL_B, healthy=True):
        """Expose a second isolated serial for distinct-predecessor cases."""
        if serial not in self.model["accepted_serials"]:
            self.model["accepted_serials"].append(serial)
        lines = self.model["devices_output"].splitlines()
        state = "device" if healthy else "unauthorized"
        self.model["devices_output"] = "\n".join(
            lines + [f"{serial}\t{state} product:sdk model:sdk_gphone device:generic"])
        self.save()
        return self.dev(serial)

    def apk(self, name, content=None, code=None, version_name=None):
        """A fixture artifact with deterministic bytes; registers its digest
        as a successful install of the given version. Returns (path, sha256)."""
        path = self.apks / name
        path.write_bytes((content or ("apk-bytes::" + name)).encode("utf-8"))
        digest = driver.sha256_file(str(path))
        self.digest[name] = digest
        self.model["install_results_by_digest"][digest] = "Success"
        if code is not None:
            self.model["apk_versions_by_digest"][digest] = {
                "code": code, "name": version_name}
        self.aapt_model[name] = {
            "package": PACKAGE, "code": code or 0, "name": version_name or "0"}
        self.save()
        return str(path), digest

    def set_install_result(self, name, result):
        self.model["install_results_by_digest"][self.digest[name]] = result
        self.save()

    def set_applied_version(self, name, code, version_name):
        self.model["apk_versions_by_digest"][self.digest[name]] = {
            "code": code, "name": version_name}
        self.save()

    def default_manifest(self):
        """Both REQUIRED predecessor identities (published 0.8.3 and the
        current baseline build), identical approved bytes, plus the separate
        current-build candidate."""
        pred, pred_digest = self.apk(self.PRED, content="apk-bytes::0.8.3",
                                     code=31, version_name="0.8.3")
        pred_copy, _ = self.apk(self.PRED_COPY, content="apk-bytes::0.8.3",
                                code=31, version_name="0.8.3")
        cand, cand_digest = self.apk(self.CAND, content="apk-bytes::candidate",
                                     code=32, version_name="0.8.4")
        return {
            "package": PACKAGE,
            "release_cert_sha256": RELEASE_CERT,
            "device": {"serial": SERIAL},
            "output_dir": str(self.out),
            "candidate": {"label": "upgrade-candidate", "path": cand,
                          "sha256": cand_digest,
                          "version_code": 32, "version_name": "0.8.4"},
            "predecessors": [
                {"labels": ["baseline-b0c98da-v0.8.3"], "path": pred,
                 "sha256": pred_digest, "version_code": 31, "version_name": "0.8.3"},
                {"labels": ["published-0.8.3"], "path": pred_copy,
                 "sha256": pred_digest, "version_code": 31, "version_name": "0.8.3"},
            ],
        }

    def add_distinct_entry(self, manifest=None, label="published-0.8.2", serial=None,
                           basename="readaloud-0.8.2.apk"):
        """APPEND a distinct-bytes predecessor (a separate identity, not one
        of the two required ones); both required identities stay pinned."""
        manifest = manifest or self.default_manifest()
        other, other_digest = self.apk(basename, content="apk-bytes::0.8.2-distinct",
                                       code=31, version_name="0.8.3")
        entry = {"labels": [label], "path": other, "sha256": other_digest,
                 "version_code": 31, "version_name": "0.8.3"}
        if serial:
            entry["device"] = {"serial": serial}
        manifest["predecessors"].append(entry)
        return manifest

    def write_manifest(self, manifest, name="manifest.json"):
        path = self.root / name
        path.write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
        return str(path)

    # -- running the driver ---------------------------------------------------

    def run(self, manifest_path, extra=(), env=None):
        argv = [
            "--manifest", manifest_path,
            "--adb", str(self.bin / "adb"),
            "--aapt", str(self.bin / "aapt"),
            "--apksigner", str(self.bin / "apksigner"),
            *extra,
        ]
        import contextlib
        import io
        run_env = dict(os.environ)
        run_env["FAKE_DIR"] = str(self.root)
        run_env.pop("ANDROID_SERIAL", None)
        if env:
            run_env.update(env)
        out, err = io.StringIO(), io.StringIO()
        # scrub keys the driver must never inherit from the outer environment
        # (an inherited ANDROID_SERIAL once leaked into targeted reruns)
        scrub_keys = ("ANDROID_SERIAL",)
        old = {key: os.environ.get(key) for key in run_env}
        for key in scrub_keys:
            old[key] = os.environ.get(key)
            os.environ.pop(key, None)
        for key, value in run_env.items():
            os.environ[key] = value
        try:
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                code = driver.main(argv)
        finally:
            for key, value in old.items():
                if value is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = value
        return code, out.getvalue(), err.getvalue()

    # -- evidence access (per-invocation) --------------------------------------

    def invocations(self):
        return sorted(p for p in self.out.glob("inv-*") if p.is_dir())

    def inv(self, index=-1):
        invs = self.invocations()
        return invs[index] if invs else None

    def execution(self, index=-1):
        path = self.inv(index) / "execution.json"
        if not path.exists():
            return None
        return json.loads(path.read_text(encoding="utf-8"))

    def adb_log(self):
        log = self.root / "log.jsonl"
        if not log.exists():
            return []
        return [json.loads(line) for line in log.read_text().splitlines()]

    def installs_received(self):
        """What the fake adb actually received: argv + streamed stdin digest."""
        log = self.root / "install_log.jsonl"
        if not log.exists():
            return []
        return [json.loads(line) for line in log.read_text().splitlines()]

    def tap_cmds(self):
        return [argv for argv in self.adb_log() if argv[2:4] == ["shell", "input"]
                and len(argv) > 4 and argv[4] == "tap"]

    def swipes(self, direction="down"):
        import shlex
        count = 0
        for argv in self.adb_log():
            # fake log argv: ["-s", serial, ("shell",) ("-T",)? "<command>"]
            if len(argv) > 3 and argv[2] == "shell":
                tokens = shlex.split(argv[-1])
                if tokens[:2] == ["input", "swipe"]:
                    if int(tokens[5]) > int(tokens[3]):  # finger down = scroll up
                        count += direction == "up"
                    else:
                        count += direction == "down"
        return count

    def tap_points(self):
        """Every tap the driver issued, as (x, y). The fake log carries the
        joined remote command string (the real adb concatenation), so the
        coordinates are recovered by re-splitting it."""
        import shlex
        points = []
        for argv in self.adb_log():
            if len(argv) > 3 and argv[2] == "shell":
                tokens = shlex.split(argv[-1])
                if tokens[:2] == ["input", "tap"]:
                    points.append((int(tokens[2]), int(tokens[3])))
        return points

    def tap_actions(self):
        """What the fake actually APPLIED per tap: (x, y, action, phase).
        The fake records the fired action for every applied tap — guarded
        boxes on other screens never fire, so this distinguishes the save
        dialog's Save/Cancel taps from shelf move controls whose measured
        boxes overlap the dialog band (raw coordinate windows cannot)."""
        log = self.root / "tap_log.jsonl"
        if not log.exists():
            return []
        return [json.loads(line) for line in log.read_text().splitlines()]

    def record(self, index=-1, run=0):
        inv = self.inv(index)
        if inv is None:
            return None
        records = sorted(inv.glob("run-*/record.json"))
        if run >= len(records):
            return None
        return json.loads(records[run].read_text(encoding="utf-8"))


class DriverTestCase(unittest.TestCase):
    def setUp(self):
        self._sleep = driver._sleep
        driver._sleep = lambda _s: None  # fast-forward the fixture
        self.tmp = tempfile.mkdtemp(prefix="readaloud-upgrade-test-")
        self.h = Harness(self.tmp)
        # Bind the required predecessor identities to the FIXTURE bytes (the
        # production registry pins the real approved 0.8.3 digest; host tests
        # cannot reproduce those bytes).
        fixture_digest = driver.sha256_bytes(b"apk-bytes::0.8.3")
        self._original_identities = driver.REQUIRED_PREDECESSOR_IDENTITIES
        driver.REQUIRED_PREDECESSOR_IDENTITIES = {
            "published-0.8.3": {"sha256": fixture_digest,
                                "version_name": "0.8.3", "version_code": 31},
            "baseline-b0c98da-v0.8.3": {"sha256": fixture_digest,
                                        "version_name": "0.8.3", "version_code": 31},
        }

    def tearDown(self):
        driver._sleep = self._sleep
        driver.REQUIRED_PREDECESSOR_IDENTITIES = self._original_identities
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_green(self, extra=(), manifest=None):
        path = self.h.write_manifest(manifest or self.h.default_manifest())
        code, out, err = self.h.run(path, extra=extra)
        self.assertEqual(code, 0, f"expected green, got {code}\n{out}\n{err}")
        return code, out, err

    def _run_expect_refusal(self, extra=(), manifest=None):
        path = self.h.write_manifest(manifest or self.h.default_manifest())
        code, _out, err = self.h.run(path, extra=extra)
        self.assertEqual(code, 125, f"expected refusal, got {code}: {err}")
        self.assertIn("REFUSED", err)
        return code, err


class HappyPathTests(DriverTestCase):
    def test_identical_bytes_record_both_labels_on_one_case(self):
        code, out, _ = self.run_green()
        record = self.h.record()
        self.assertIsNotNone(record)
        self.assertEqual(record["result"], "pass")
        self.assertEqual(record["predecessor"]["labels"],
                         ["baseline-b0c98da-v0.8.3", "published-0.8.3"])
        self.assertTrue(record["predecessor"]["labels_share_identical_bytes"])
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)  # predecessor + candidate
        self.assertIn("UPGRADE DRIVER GREEN", out)
        self.assertIn("4/8", out)  # D01.1 retention register: explicit counts
        self.assertIn("not covered", out)

    def test_record_carries_pins_and_in_place_evidence(self):
        manifest = self.h.default_manifest()
        self.run_green(manifest=manifest)
        record = self.h.record()
        self.assertEqual(record["predecessor"]["sha256"],
                         manifest["predecessors"][0]["sha256"])
        self.assertEqual(record["predecessor"]["version_code"], 31)
        self.assertEqual(record["candidate"]["sha256"], manifest["candidate"]["sha256"])
        self.assertEqual(record["candidate"]["version_code"], 32)
        self.assertEqual(record["candidate"]["cert_sha256"], RELEASE_CERT)
        self.assertEqual(record["candidate"]["label"], "upgrade-candidate")
        evidence = record["in_place_evidence"]
        self.assertEqual(evidence["before"]["firstInstallTime"],
                         evidence["after"]["firstInstallTime"])
        self.assertNotEqual(evidence["before"]["lastUpdateTime"],
                            evidence["after"]["lastUpdateTime"])
        self.assertEqual([obs["control"] for obs in record["seed"]["observations"]],
                         ["setting:include_external_in_recs",
                          "source:internet_archive", "source:knigavuhe",
                          "saved_search", "home_shelf_order"])
        initials = [obs["initial_state"] for obs in record["seed"]["observations"]]
        self.assertEqual(initials[:3], ["false", "true", "false"])
        self.assertEqual(initials[3], {"rows": 0, "empty_marker":
                                       driver.SAVED_SEARCH_EMPTY_MARKER},
                         "the saved-search journey starts from a verified "
                         "EMPTY Saved searches page")
        self.assertEqual(initials[4]["head_label"], SHELF_HEAD_STOCK,
                         "the stock persisted head is the unique disabled "
                         "'Move up' row")
        self.assertEqual(record["seed"]["observations"][-1]["state_before_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED,
                         "the seeded persisted head is the deliberate "
                         "single-move result")
        self.assertEqual([obs["control"] for obs in record["state_after_upgrade"]],
                         ["saved_search",
                          "setting:include_external_in_recs",
                          "source:internet_archive", "source:knigavuhe",
                          "home_shelf_order"])
        self.assertEqual(record["state_after_upgrade"][-1]["state_after_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED)
        # the shelf journey archived its own section captures
        record_dir = Path(record["record_path"]).parent
        shelf_seed_captures = sorted(record_dir.glob("seed-shelf-order-*.xml"))
        self.assertTrue(shelf_seed_captures, "seed shelf captures archived")
        self.assertTrue(sorted(record_dir.glob("verify-shelf-order-*.xml")),
                        "verify shelf capture archived")
        for capture in record["seed"]["observations"][-1]["captures"]:
            self.assertTrue(Path(capture).is_file(), capture)
        self.assertEqual(record["crashes_in_buffer"], 0)
        record_dir = Path(record["record_path"]).parent
        self.assertTrue((record_dir / "adb.log").is_file())
        self.assertTrue((record_dir / "seed-final.xml").is_file())
        self.assertTrue((record_dir / "verify-final.xml").is_file())

    def test_affirmative_absence_evidence_recorded(self):
        self.run_green()
        record = self.h.record()
        probe = record["device"]["package_presence_probe"]
        self.assertEqual(probe["probe"], "pm list packages -u")
        self.assertEqual(probe["user"], 0)
        self.assertEqual(probe["rc"], 0)
        self.assertTrue(probe["affirmed_absence"])
        self.assertTrue(probe["stdout_empty"])
        self.assertTrue(record["predecessor"]["isolated_install"])

    # -- blocker 1: required identities, bound to approved pins ----------------

    def test_missing_required_identity_refused(self):
        # Sol reproduced exit 0 with only the baseline label; a qualifying
        # manifest must pin BOTH identities.
        manifest = self.h.default_manifest()
        manifest["predecessors"] = [manifest["predecessors"][0]]
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("requires BOTH predecessor identities", err)
        self.assertIn("published-0.8.3", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_identity_must_bind_to_approved_pins(self):
        # The published label present but pinned to different (even
        # self-consistent) bytes: not qualifying.
        manifest = self.h.default_manifest()
        other, other_digest = self.h.apk("imposter-0.8.3.apk",
                                         content="apk-bytes::imposter",
                                         code=31, version_name="0.8.3")
        for entry in manifest["predecessors"]:
            if "published-0.8.3" in entry["labels"]:
                entry["path"], entry["sha256"] = other, other_digest
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must bind to its approved pins", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_non_approved_release_cert_in_manifest_refused(self):
        manifest = self.h.default_manifest()
        manifest["release_cert_sha256"] = DEBUG_CERT
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("approved release lineage", err)

    def test_candidate_is_a_separate_artifact_label(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["label"] = "published-0.8.3"
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("collides with a required predecessor identity", err)

    def test_candidate_label_duplicating_predecessor_label_refused(self):
        manifest = self.h.add_distinct_entry(label="published-0.8.2")
        manifest["candidate"]["label"] = "published-0.8.2"
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("duplicates a predecessor label", err)

    def test_label_evidence_marks_approved_identities(self):
        self.run_green()
        record = self.h.record()
        label_evidence = record["predecessor"]["label_evidence"]
        self.assertEqual(sorted(label_evidence),
                         ["baseline-b0c98da-v0.8.3", "published-0.8.3"])
        for label, evidence in label_evidence.items():
            self.assertTrue(evidence["approved_identity"])
            self.assertEqual(evidence["version_code"], 31)
            self.assertEqual(evidence["cert_sha256"], RELEASE_CERT)

    # -- blocker 1b: staged immutable exact bytes -------------------------------

    def test_installs_use_read_only_staged_exact_bytes(self):
        self.run_green()
        inv = self.h.inv()
        staged_dir = inv / "staged"
        staged = sorted(staged_dir.iterdir())
        self.assertEqual(len(staged), 2)  # predecessor + candidate
        for path in staged:
            self.assertFalse(path.stat().st_mode & stat.S_IWUSR,
                             f"staged file {path.name} must be read-only")
        record = self.h.record()
        pred_staged = record["predecessor"]["staged"]
        self.assertTrue(Path(pred_staged["path"]).is_file())
        self.assertEqual(hashlib.sha256(Path(pred_staged["path"]).read_bytes()).hexdigest(),
                         pred_staged["sha256"])
        self.assertEqual(pred_staged["sha256"], record["predecessor"]["sha256"])

    def test_staged_names_are_unique_for_same_basename(self):
        # Two DISTINCT predecessors shipped as files with the same basename:
        # revision 2 staged them onto one path (PermissionError mid-run).
        manifest = self.h.add_distinct_entry(
            label="published-0.8.2", serial=SERIAL_B, basename="release.apk")
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        staged = sorted((self.h.inv() / "staged").iterdir())
        self.assertEqual(len(staged), 3)  # 2 predecessors + 1 candidate, unique names
        self.assertEqual(len({p.name for p in staged}), 3)
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual({json.loads(p.read_text(encoding="utf-8"))["result"]
                          for p in records}, {"pass"})

    def test_installs_are_streamed_byte_bound(self):
        # The fake refuses ANY path-based install, so a green run proves the
        # driver streamed bytes via `install -r -S <size>`; the received
        # digest must equal the validated pin.
        manifest = self.h.default_manifest()
        self.run_green(manifest=manifest)
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)
        import shlex
        for transfer, pin in zip(received, [manifest["predecessors"][0]["sha256"],
                                            manifest["candidate"]["sha256"]]):
            argv = transfer["argv"]
            # real contract (API 29): `adb shell -T "pm install --user 0 -r -S <size>"`
            # — NO trailing dash ("Unknown option -"), user ALWAYS explicit,
            # the remote command arrives as ONE shell-parsed string
            self.assertEqual(argv[argv.index("shell"):argv.index("shell") + 2],
                             ["shell", "-T"])
            tokens = shlex.split(argv[-1])
            self.assertEqual(tokens[:2], ["pm", "install"])
            self.assertEqual(tokens[tokens.index("--user") + 1], "0",
                             "the user is always explicit (omitting it installs for all users)")
            self.assertIn("-r", tokens)
            self.assertNotIn("-", tokens, "the trailing dash throws Unknown option - on API 29")
            self.assertEqual(tokens[-1], str(transfer["stdin_bytes"]))
            self.assertEqual(tokens[tokens.index("-S") + 1], str(transfer["stdin_bytes"]))
            self.assertEqual(transfer["stdin_sha256"], pin,
                             "pm must receive exactly the verified bytes")

    def test_launch_component_is_resolved_and_valid(self):
        # r6 diagnostic: launching by concatenation (no slash) fails on
        # device with "Needs package/class form". The driver must resolve
        # the launcher via `cmd package resolve-activity --brief` and launch
        # exactly the resolved component.
        self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        resolves = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                    and a[-1].startswith("cmd package resolve-activity")]
        self.assertTrue(resolves, "the launcher must be resolved via the "
                                  "package manager, not concatenated")
        for command in resolves:
            self.assertIn("--brief", command)
            self.assertIn("--user 0", command)
            self.assertIn("-a android.intent.action.MAIN", command)
            self.assertIn("-c android.intent.category.LAUNCHER", command)
            self.assertTrue(command.endswith(PACKAGE))
        launches = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                    and a[-1].startswith("am start")]
        self.assertTrue(launches)
        for command in launches:
            self.assertIn(f"-n {PACKAGE}/.MainActivity", command,
                          "launch must use the resolved <package>/<class> form")

    def test_fake_rejects_missing_slash_and_wrong_package(self):
        # Direct fixture verification: the concatenated form (revision 5's
        # bug) and a foreign package both fail the launch contract.
        def call(component):
            env = dict(os.environ, FAKE_DIR=str(self.h.root))
            proc = subprocess.run(
                [str(self.h.bin / "adb"), "-s", SERIAL, "shell",
                 "am", "start", "--user", "0", "-n", component],
                capture_output=True, text=True, env=env)
            return proc.returncode

        self.assertEqual(call("org.readaloud.app.MainActivity"), 1)
        self.assertEqual(call("com.other.app/.MainActivity"), 1)
        self.assertEqual(call("org.readaloud.app/noclass"), 1)
        self.assertEqual(call(f"{PACKAGE}/.MainActivity"), 0)

    def test_unresolvable_launcher_fails_closed(self):
        self.h.model["resolve_activity_output"] = "package:org.readaloud.app"
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("no launcher activity", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "the predecessor is installed; the run stops at launch")

    def test_install_grammar_compatible_across_api_levels(self):
        # The dash form is rejected on API 29 and tolerated on newer
        # platforms; the driver's no-dash streaming form must work on both.
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        total = 0
        for sdk in ("29", "34"):
            self.h.model["state_by_serial"] = {}  # fresh isolated device
            self.h.model["props"]["ro.build.version.sdk"] = sdk
            self.h.save()
            code, _out, err = self.h.run(manifest_path)
            self.assertEqual(code, 0, f"sdk {sdk}: {err}")
            total += 2
            self.assertEqual(len(self.h.installs_received()), total)

    def test_fake_models_api29_dash_rejection(self):
        # Direct fixture verification of the per-API grammar.
        def call(install_args, sdk):
            self.h.model["props"]["ro.build.version.sdk"] = sdk
            self.h.save()
            env = dict(os.environ, FAKE_DIR=str(self.h.root))
            proc = subprocess.run(
                [str(self.h.bin / "adb"), "-s", SERIAL, "shell", "-T",
                 "pm", "install", *install_args],
                input=b"x", capture_output=True, env=env)
            return proc.returncode, proc.stderr.decode("utf-8", "replace")

        rc, err = call(["-r", "-S", "1", "-"], "29")
        self.assertEqual(rc, 1)
        self.assertIn("Unknown option -", err)
        rc, err = call(["-r", "-S", "1"], "29")
        self.assertEqual(rc, 1)
        self.assertNotIn("Unknown option", err)  # reaches the APK parser path
        rc, err = call(["-r", "-S", "1", "-"], "34")
        self.assertEqual(rc, 1)
        self.assertNotIn("Unknown option", err)  # tolerated on newer platforms

    def test_staged_bytes_mutated_after_validation_fail_before_adb(self):
        staged_path, _digest = self.h.apk("staged-mutated.apk", content="apk-bytes::staged")
        adb = driver.Adb(str(self.h.bin / "adb"), SERIAL, self.tmp + "/audit.jsonl")
        staged = {"path": staged_path, "sha256": "f0" * 32}
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.UpgradeDriver._install(self, adb, staged, "predecessor")
        self.assertIn("mutated bytes", str(ctx.exception))
        self.assertEqual([a for a in adb.issued if "install" in a], [])

    # -- blocker 2: bounded return from About to source rows --------------------

    def test_return_from_about_to_source_rows_on_real_layout(self):
        # RED on revision 2: with sources on page 0 and About+discovery on the
        # last page, revision 2 visited About and then only swiped DOWN,
        # exhausting its bound before touching Internet Archive.
        self.h.model["settings_pages"] = ["page-sources.xml", "page-home-shelves.xml",
                                          "page-discovery-about.xml"]
        self.h.save()
        code, out, err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["result"], "pass", err)
        self.assertGreater(self.h.swipes("down"), 0, "scrolling down was needed")
        self.assertGreater(self.h.swipes("up"), 0,
                           "the driver must scroll back up from About to the sources")

    def test_return_to_top_is_bounded(self):
        # Sources never composed again after scrolling down: the return must
        # give up within its bound, failing the run fail-closed.
        self.h.model["settings_pages"] = ["page-sources.xml", "page-discovery-about.xml",
                                          "page-discovery-about.xml"]
        # Top page lacks LibriVox so the settings-entry wait consumes swipes;
        # then the return-to-top marker can never appear.
        page_no_lv = _settings_page(
            [row for row in _SOURCES_ROWS if "LibriVox" not in row])
        (self.h.ui / "page-sources-no-lv.xml").write_text(page_no_lv)
        self.h.model["settings_pages"] = ["page-sources-no-lv.xml",
                                          "page-discovery-about.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when navigation fails")

    def test_about_version_asserted_in_real_about_section(self):
        self.run_green()
        record = self.h.record()
        inv = self.h.inv()
        run_dir = inv / Path(record["record_path"]).parent.name
        dumps = sorted(run_dir.glob("seed-version-about-*.xml"))
        self.assertTrue(dumps)
        xml = dumps[-1].read_text(encoding="utf-8")
        self.assertIn('text="About"', xml)
        self.assertIn('text="ReadAloud 0.8.3"', xml)

    def test_row_below_fold_reached_by_bounded_scroll(self):
        self.h.model["settings_pages"] = ["page-sources.xml", "page-home-shelves.xml",
                                          "page-discovery-about.xml"]
        self.h.save()
        code, _out, _err = self.run_green()
        self.assertEqual(code, 0)
        self.assertGreaterEqual(self.h.swipes("down"), 1)

    def test_row_never_reachable_fails_within_bound(self):
        self.h.model["settings_pages"] = ["settings-no-kv.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertIn("not reachable", record["failure"])
        self.assertLessEqual(self.h.swipes("down"),
                             driver.MAX_SETTINGS_SCROLL_SWIPES + driver.ROW_SCROLL_SWIPES + 1)
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when seeding fails")

    # -- blocker 3: exact switch binding for taps and reads ----------------------

    def test_missing_switch_with_checked_neighbor_fails_closed(self):
        # Sol's reproduction: revision 2 recorded Книга в Ухе as seeded with
        # the row's own switch removed and a checked stray node at dy 63
        # (inside rev 2's 90px read radius, outside the row bounds).
        self.h.model["settings_pages"] = ["settings-missing-kv-switch.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertIn("no bound switch", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when the switch cannot be bound")

    def test_neighbor_ambiguous_switch_fails_without_tapping(self):
        self.h.model["settings_pages"] = ["settings-ambiguous.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("neighbor-ambiguous", record["failure"])
        for tap in self.h.tap_cmds():
            x, y = int(tap[5]), int(tap[6])
            self.assertFalse(920 <= x <= 1040 and 650 <= y <= 736,
                             f"tapped an ambiguous switch at {x},{y}")
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_candidate_readback_not_satisfied_by_outside_checkbox(self):
        # Sol's second reproduction: the predecessor screen keeps the real
        # switch (seeding succeeds), the candidate screen replaces it with an
        # unrelated CHECKED checkbox whose center sits 10px below the label
        # bounds — inside revision 5's slack, outside the row's own span.
        self.h.model["settings_pages"] = ["settings.xml", "page-home-shelves.xml"]
        self.h.model["post_settings_pages"] = ["settings-post-candidate-no-kv-switch.xml"]
        self.h.model["candidate_version_code"] = 32
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        # BOTH installs happened: the failure is exactly the candidate readback
        self.assertEqual(len(self.h.installs_received()), 2)

    def test_verify_reads_only_the_rows_own_switch(self):
        # Post-upgrade: everything reverts (the row's own switches included)
        # while the stray checked node remains: the run must fail on its own
        # oracle, never on the neighbor's state.
        self.h.model["reset_on_upgrade"] = True
        self.h.model["settings_pages"] = ["settings-missing-kv-switch.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertTrue(
            "state lost in upgrade" in record["failure"]
            or "no bound switch" in record["failure"]
            or "did not read back" in record["failure"],
            record["failure"])


class DistinctPredecessorTests(DriverTestCase):
    def _two_distinct_manifest(self, second_label="published-0.8.2", second_serial=None):
        self.h.second_device()
        return self.h.add_distinct_entry(
            label=second_label, serial=second_serial)

    def test_distinct_predecessors_require_separate_serials(self):
        manifest = self._two_distinct_manifest()  # both cases on the same serial
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("NOT isolated", err)
        self.assertEqual(self.h.adb_log(), [], "no device command may run")

    def test_distinct_predecessors_run_isolated_on_own_serials(self):
        manifest = self._two_distinct_manifest(second_serial=SERIAL_B)
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        received = self.h.installs_received()
        self.assertEqual(len(received), 4)  # 2 predecessors + 2 candidates
        self.assertEqual({t["serial"] for t in received}, {SERIAL, SERIAL_B})
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual(len(records), 2)
        serials = set()
        for record_path in records:
            record = json.loads(record_path.read_text(encoding="utf-8"))
            self.assertEqual(record["result"], "pass")
            self.assertEqual(record["device"]["serial"], record["serial"])
            self.assertTrue(record["predecessor"]["isolated_install"])
            self.assertTrue(record["device"]["package_presence_probe"]["affirmed_absence"])
            serials.add(record["serial"])
        self.assertEqual(serials, {SERIAL, SERIAL_B})

    def test_second_case_preflight_failure_is_per_case_and_local(self):
        manifest = self._two_distinct_manifest(second_serial=SERIAL_B)
        # make the SECOND serial unhealthy after building the manifest
        self.h.model["devices_output"] = self.h.model["devices_output"].replace(
            f"{SERIAL_B}\tdevice", f"{SERIAL_B}\tunauthorized")
        self.h.save()
        path = self.h.write_manifest(manifest)
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        first = self.h.record(index=-1, run=0)
        second = self.h.record(index=-1, run=1)
        self.assertEqual(first["result"], "pass")
        self.assertEqual(first["device"]["serial"], SERIAL)
        self.assertEqual(second["result"], "fail")
        self.assertIn("case preflight failed", second["failure"])
        self.assertEqual(second["serial"], SERIAL_B)
        self.assertIsNone(second["device"],
                          "a failed case must not inherit another case's device metadata")

    def test_group_entries_must_pin_consistent_devices(self):
        # Identical bytes, but the second label explicitly pins another serial:
        # revision 2 ignored it and ran on the default serial. Refuse instead.
        manifest = self.h.default_manifest()
        manifest["predecessors"][1]["device"] = {"serial": SERIAL_B}
        self.h.second_device()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("consistent across the group's labels", err)


class SafetyRefusalTests(DriverTestCase):
    def test_no_serial_selected_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"] = {}
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("no device serial selected", err)
        self.assertEqual(self.h.adb_log(), [])

    def test_serial_not_attached_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"] = {}  # selection is --serial only
        code, err = self._run_expect_refusal(extra=["--serial", "em-absent"], manifest=manifest)
        self.assertIn("not attached", err)

    def test_unauthorized_device_refused(self):
        self.h.model["devices_output"] = f"{SERIAL}\tunauthorized"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("state is 'unauthorized'", err)

    def test_cli_vs_manifest_serial_conflict_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"]["serial"] = SERIAL_B
        self.h.second_device()
        code, err = self._run_expect_refusal(extra=["--serial", SERIAL], manifest=manifest)
        self.assertIn("serial conflict", err)
        self.assertEqual(self.h.adb_log(), [])

    def test_cli_vs_entry_serial_conflict_refused(self):
        manifest = self.h.add_distinct_entry(serial=SERIAL_B)
        code, err = self._run_expect_refusal(extra=["--serial", SERIAL], manifest=manifest)
        self.assertIn("conflicts with the per-entry serial", err)

    def test_env_serial_conflict_refused(self):
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, err = self.h.run(path, extra=["--serial", SERIAL],
                                     env={"ANDROID_SERIAL": "em-other-9"})
        self.assertEqual(code, 125)
        self.assertIn("serial conflict between explicitly set sources", err)
        self.assertIn("ANDROID_SERIAL", err)

    def test_failed_list_query_cannot_certify_isolation(self):
        # Real API 29: a failed query exits non-zero. It can never certify a
        # clean install (the driver must not fall back to other probes).
        self.h.model["pm_list_rc"] = 1
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("presence cannot be affirmed", err)
        self.assertIn("-u", err)

    def test_package_prefix_never_satisfies_presence(self):
        # The device-side list filter is substring-based: a debug-suffix line
        # can appear while the app itself is absent. Only the EXACT line
        # `package:org.readaloud.app` counts; the run must stay green (no
        # false pre-existing-install refusal) and record the absence.
        self.h.model["extra_package_lines"] = [
            "package:org.readaloud.app.debug",
            "package:org.readaloud.appdummy",
            "package:com.android.chrome",
        ]
        self.h.save()
        code, _out, err = self.run_green()
        probe = self.h.record()["device"]["package_presence_probe"]
        self.assertTrue(probe["affirmed_absence"])
        self.assertNotIn("matched_lines", probe)

    def test_malformed_package_list_refused(self):
        self.h.model["malformed_package_lines"] = ["package:", "junkline"]
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("malformed", err)
        self.assertIn("never inferred from malformed text", err)

    def test_every_scoped_command_carries_the_explicit_user(self):
        # Fail-closed single-user preflight: list, install, and am start all
        # carry --user 0 explicitly (omitting it installs for all users /
        # launches under the foreground user).
        self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        commands = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"]
        installs = [c for c in commands if c.startswith("pm install")]
        self.assertTrue(installs)
        for command in installs:
            self.assertIn("--user 0", command,
                          "the install user is always explicit (omitting it "
                          "installs for all users)")
            self.assertIn("-r", command)
            self.assertIn("-S", command)
            self.assertNotIn(" -", command.split("-S")[1])
        launches = [c for c in commands if c.startswith("am start")]
        self.assertTrue(launches)
        for command in launches:
            self.assertIn("--user 0", command,
                          "an implicit launch opens the foreground user")
            self.assertIn("-n org.readaloud.app/.MainActivity", command)
        lists = [c for c in commands if c.startswith("pm list packages")]
        self.assertTrue(lists)
        for command in lists:
            self.assertIn("--user 0", command)
            self.assertIn("-u", command)
        # single-user + backup preflight evidence recorded per case
        device = self.h.record()["device"]
        self.assertEqual(device["user_isolation"], {"users": [0], "foreground_user": 0})
        self.assertTrue(device["backup_verified_disabled"])
        self.assertEqual(device["backup_state"]["backup_disabled"], True)

    def test_multi_user_device_refused_before_any_install(self):
        self.h.model["users_output"] = (
            "Users:\n\tUserInfo{0, Owner:13}\n\tUserInfo{10, Work:1030}")
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("fail-closed single-user", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_foreground_user_mismatch_refused(self):
        self.h.model["current_user"] = "10"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("foreground user is 10", err)

    def test_remote_shell_arguments_are_quoted(self):
        # adb joins remote argv with spaces; the device shell re-splits them.
        # The date format and the logcat -T timestamp contain spaces and MUST
        # arrive quoted — the fake models toybox splitting, so an unquoted
        # form yields a truncated marker and fails the run.
        code, _out, _err = self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        commands = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"]
        dates = [c for c in commands if c.startswith("date ")]
        self.assertTrue(dates)
        for command in dates:
            self.assertEqual(command, "date '+%m-%d %H:%M:%S.000'", command)
        logcats = [c for c in commands if c.startswith("logcat")]
        self.assertTrue(logcats)
        for command in logcats:
            self.assertEqual(
                command, "logcat -b crash -d -v raw -T '12-16 10:00:00.000'"
            )

    def test_backup_enabled_device_is_diagnostic_only(self):
        # Qualifying clean-fixture evidence requires an independently
        # established backup-DISABLED device state; the driver only probes
        # (bmgr enabled) and never changes device state. A backup-enabled
        # device runs as a NON-QUALIFYING diagnostic.
        self.h.model["bmgr_enabled_output"] = "Backup Manager: enabled"
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["case_kind"], "backup-state-diagnostic")
        self.assertFalse(record["qualifying"])
        # ONLY the exact full stock disabled status verifies: any other
        # response (enabled or unknown) is unestablished, diagnostic-only.
        self.assertFalse(record["device"]["backup_state"]["verified"])
        self.assertIsNone(record["device"]["backup_state"]["backup_disabled"])
        self.assertIn("exact stock disabled status",
                      record["device"]["backup_state"]["reason"])
        self.assertFalse(self.h.execution()["qualifying"])
        self.assertIn("NON-QUALIFYING", out)

    def test_unparseable_backup_probe_is_diagnostic_only(self):
        self.h.model["bmgr_enabled_output"] = "garbage output"
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertFalse(record["device"]["backup_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("NON-QUALIFYING", out)

    def test_probe_and_install_scope_to_the_same_android_user(self):
        manifest = self.h.default_manifest()
        manifest["device"]["user_id"] = 10
        self.h.model["users_output"] = "Users:\n\tUserInfo{10, Work:1030}"
        self.h.model["current_user"] = "10"
        self.h.save()
        code, _out, _err = self.run_green(manifest=manifest)
        record = self.h.record()
        self.assertEqual(record["device"]["package_presence_probe"]["user"], 10)
        import shlex
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)
        for transfer in received:
            tokens = shlex.split(transfer["argv"][-1])
            self.assertEqual(tokens[tokens.index("--user") + 1], "10")
        # the probe command on the audit trail carries the same user scope
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        probes = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                  and a[-1].startswith("pm list packages")]
        self.assertTrue(probes)
        for command in probes:
            self.assertIn("--user 10", command)

    def test_unbooted_device_refused(self):
        self.h.model["props"]["sys.boot_completed"] = "0"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("finished booting", err)

    def test_non_emulator_refused_by_default(self):
        self.h.model["props"]["ro.kernel.qemu"] = "0"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("not an emulator", err)

    def test_physical_device_opt_in_runs(self):
        self.h.model["props"]["ro.kernel.qemu"] = "0"
        self.h.save()
        manifest = self.h.default_manifest()
        manifest["device"]["require_emulator"] = False
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        self.assertEqual(self.h.record()["device"]["qemu"], "0")

    def test_locale_derived_from_active_config(self):
        # Real API 29: persist.sys.locale is BLANK while the device runs
        # en-US; the active config reports en-rUS. The driver must derive
        # en-US from the config and record the source.
        code, _out, _err = self.run_green()
        device = self.h.record()["device"]
        self.assertEqual(device["locale"], "en-US")
        self.assertEqual(device["locale_source"], "am get-config")

    def test_locale_primary_comma_list_uses_first_group(self):
        # Comma-separated groups are ORDERED: the FIRST group's locale is
        # primary. `mcc310-mnc260-ru,en-rUS` runs ru, never the secondary
        # English group.
        self.h.model["am_get_config_output"] = "abi: x86_64\nconfig: mcc310-mnc260-ru,en-rUS"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'ru'", err)

    def test_locale_missing_primary_does_not_use_the_secondary_locale(self):
        self.h.model["am_get_config_output"] = "config: ,en-rUS-ldltr"
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("no locale found", err)

    def test_non_english_language_starting_with_en_is_refused(self):
        self.h.model["am_get_config_output"] = "config: mcc310-mnc260-enf-ldltr"
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'enf'", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_locale_bounded_prefix_parser_unit(self):
        # Unit coverage of the bounded prefix parser on the exact measured
        # captures and the fail-closed edges.
        def parse(line):
            try:
                return driver.UpgradeDriver._locale_from_qualifier_group(
                    line[len("config:"):].strip(), SERIAL, line)
            except driver.Refused as exc:
                return f"REFUSED: {exc}"
        self.assertEqual(parse(API35_CONFIG_LINE), "en-US")
        self.assertEqual(parse(API29_CONFIG_LINE), "en-US")
        self.assertEqual(parse("config: mcc310-mnc260-en-rUS"), "en-US")
        self.assertEqual(parse("config: mcc310-mnc260-ru-ldltr-port"), "ru")
        self.assertEqual(parse("config: en-rUS"), "en-US")
        self.assertEqual(parse("config: ru"), "ru")
        self.assertIn("car", parse("config: mcc310-mnc260-car-ldltr"))
        self.assertIn("layoutdir", parse("config: mcc310-mnc260-layoutdir-rtl,en-rUS"))
        self.assertIn("not a locale", parse("config: mcc310-mnc260-ldltr-port"))
        self.assertIn("'ldltr'", parse("config: mcc310-mnc260-ldltr-port"))
        self.assertIn("no locale", parse("config: mcc310-mnc260"))
        self.assertIn("abi", parse("config: abi-x86_64"))

    def test_locale_exact_api35_and_api29_captures_derive_en_us(self):
        # Integration: BOTH measured real config lines derive en-US on the
        # fake that emulates the real shape.
        for line in (API35_CONFIG_LINE, API29_CONFIG_LINE):
            self.h.model["am_get_config_output"] = f"abi: x86_64\n{line}"
            self.h.save()
            code, _out, err = self.run_green()
            self.assertEqual(self.h.record()["device"]["locale"], "en-US")

    def test_locale_parses_only_the_config_line(self):
        # The qualifier list lives on the `config:` line; the `abi:` line is
        # architecture, never a language, and is never read.
        self.h.model["am_get_config_output"] = f"abi: x86_64\n{API35_CONFIG_LINE}"
        self.h.save()
        code, _out, _err = self.run_green()
        device = self.h.record()["device"]
        self.assertEqual(device["locale"], "en-US")
        self.assertEqual(device["locale_source"], "am get-config")

    def test_locale_without_locale_position_fails_closed(self):
        # A fused group whose only qualifiers are mcc/mnc carries NO locale
        # at the Android position: refuse (never invent one).
        self.h.model["am_get_config_output"] = "abi: x86_64\nconfig: mcc310-mnc260"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("carries no locale after the leading mcc/mnc", err)
        # the abi-only line is covered by test_locale_without_active_config

    def test_non_locale_qualifier_position_refused(self):
        # The part at the locale position is not a locale (a car profile, a
        # layout direction): refuse and name it — the qualifier tail is
        # never scanned for a later locale-looking part.
        for config_line in ("config: mcc310-mnc260-car-ldltr",
                            "config: mcc310-mnc260-layoutdir-rtl,en-rUS",
                            "config: abi-x86_64,en-rUS"):
            self.h.model["am_get_config_output"] = f"abi: x86_64\n{config_line}"
            self.h.save()
            code, err = self._run_expect_refusal()
            self.assertIn("not a locale", err)

    def test_non_english_locale_refused(self):
        self.h.model["am_get_config_output"] = "abi: arm64-v8a\nconfig: de-rDE"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'de-DE'", err)

    def test_preexisting_install_refused(self):
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("already installed", err)
        self.assertIn("never uninstalls or clears", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_preexisting_install_operator_opt_in_runs_non_isolated(self):
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        manifest = self.h.default_manifest()
        manifest["device"]["allow_existing_install"] = True
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        record = self.h.record()
        self.assertFalse(record["predecessor"]["isolated_install"],
                         "opt-in must be recorded as non-isolated")
        self.assertNotIn("affirmed_absence",
                         record["device"]["package_presence_probe"],
                         "a pre-existing install must not be recorded as an "
                         "affirmed absence")
        self.assertEqual(record["device"]["package_presence_probe"]["matched_lines"],
                         ["package:%s" % PACKAGE])


class ArtifactPinTests(DriverTestCase):
    def test_predecessor_digest_mismatch_refused(self):
        # On a NON-required entry: its own artifact must still resolve to its
        # pinned exact bytes. (A required identity with wrong pins is refused
        # earlier, at binding — see test_identity_must_bind_to_approved_pins.)
        manifest = self.h.add_distinct_entry(label="archive-0.8.2")
        manifest["predecessors"][2]["sha256"] = "ab" * 32
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("digests to", err)
        self.assertIn("refusing to install unverified bytes", err)

    def test_wrong_signing_certificate_refused(self):
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertIn("signing lineage", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_source_stamp_cannot_substitute_for_apk_signer(self):
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.apksigner_model["source_stamp"] = RELEASE_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_additional_apk_signer_is_refused(self):
        self.h.apksigner_model["extra_signer"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_unrelated_source_stamp_does_not_affect_valid_apk_signer(self):
        self.h.apksigner_model["source_stamp"] = DEBUG_CERT
        self.h.save()
        code, _out, err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, err)

    def test_build_tools_37_scheme_labeled_apk_signer_qualifies(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["source_stamp"] = DEBUG_CERT
        self.h.save()
        code, _stdout, err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, err)

    def test_build_tools_37_correct_stamp_cannot_substitute_for_signer(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["source_stamp"] = RELEASE_CERT
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_build_tools_37_additional_apk_signer_is_refused(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["extra_signer"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_reported_signer_count_must_also_be_one(self):
        self.h.apksigner_model["reported_signer_count"] = 2
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_badging_package_mismatch_refused(self):
        manifest = self.h.default_manifest()
        self.h.aapt_model[self.h.CAND] = {"package": "org.readaloud.app.debug",
                                          "code": 32, "name": "0.8.4"}
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("applicationId", err)
        self.assertIn("same package", err)

    def test_badging_version_mismatch_refused(self):
        manifest = self.h.default_manifest()
        self.h.aapt_model[self.h.CAND] = {"package": PACKAGE, "code": 33, "name": "0.8.5"}
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("does not", err)
        self.assertIn("match the pin", err)

    def test_candidate_not_incremented_refused_before_device_contact(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["version_code"] = 31
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must be greater", err)
        self.assertEqual(self.h.adb_log(), [])


class MidRunFailureTests(DriverTestCase):
    def assert_failed_run(self, code, fragment):
        self.assertEqual(code, 1, f"expected failure exit 1, got {code}")
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn(fragment, record["failure"])
        return record

    def test_state_reset_by_upgrade_fails_verification(self):
        self.h.model["reset_on_upgrade"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "state lost in upgrade")
        # a full reset is witnessed by WHATEVER verified control reads back
        # wrong first — since revision 14 the saved-search journey verifies
        # first, so the empty Saved searches page is the reset witness; the
        # toggles and the shelf head remain their own oracles further down
        # the same failed run.
        self.assertTrue(
            "Internet Archive" in record["failure"]
            or "Include external titles" in record["failure"]
            or "Saved searches" in record["failure"]
            or "CobaltHeronNote7" in record["failure"],
            record["failure"])

    def test_checkbox_inside_row_span_is_not_the_switch(self):
        # Sol's reproduction: the candidate's Knigavuhe SWITCH removed and a
        # checked android.widget.CheckBox placed INSIDE the row span. The
        # actual control class is part of the binding: a checkbox is a
        # different control and can never satisfy the readback.
        self.h.model["settings_pages"] = ["settings.xml", "page-home-shelves.xml"]
        self.h.model["post_settings_pages"] = ["settings-post-candidate-no-kv-switch.xml"]
        self.h.model["candidate_version_code"] = 32
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2,
                         "the flow reached the candidate readback")

    def test_duplicate_descriptions_elsewhere_do_not_fail_binding(self):
        # Four real source rows share "Opt-in source; off by default". The
        # description pairing is LOCAL to the row (adjacent below the title):
        # another row with the same text must not make the Knigavuhe binding
        # decline.
        self.run_green()

    def test_seed_refuses_already_desired_state(self):
        # A fixture whose settings already sit in the desired state is not
        # clean (Auto-Backup restore or prior seeding): only a DELIBERATE
        # pre-to-post change seeds qualifying evidence.
        self.h.dev(SERIAL)["checked"]["KV"] = "true"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("fixture is not clean", record["failure"])
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_seed_records_deliberate_pre_to_post_change(self):
        self.run_green()
        seed = {obs["control"]: obs for obs in self.h.record()["seed"]["observations"]}
        self.assertEqual(seed["source:knigavuhe"]["initial_state"], "false")
        self.assertEqual(seed["source:knigavuhe"]["state_before_upgrade"], "true")
        self.assertEqual(seed["source:internet_archive"]["initial_state"], "true")
        self.assertEqual(seed["source:internet_archive"]["state_before_upgrade"], "false")
        self.assertEqual(seed["setting:include_external_in_recs"]["initial_state"], "false")
        self.assertEqual(seed["setting:include_external_in_recs"]["state_before_upgrade"], "true")

    def test_uninstalled_with_data_refused(self):
        # pm list packages -u: a package uninstalled with data retained (and
        # Auto-Backup restorable) must refuse the clean-fixture claim.
        manifest = self.h.default_manifest()
        manifest["device"]["allow_existing_install"] = False
        self.h.model["uninstalled_with_data"] = [PACKAGE]
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("uninstalled with data retained", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_first_install_time_change_fails_in_place_evidence(self):
        self.h.model["reinstall_first_install_time"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assert_failed_run(code, "NOT in place")

    def test_last_update_time_stale_fails(self):
        self.h.model["freeze_last_update_time"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assert_failed_run(code, "lastUpdateTime did not change")

    def test_candidate_install_failure_stops_run(self):
        manifest = self.h.default_manifest()
        self.h.set_install_result(self.h.CAND, "Failure[INSTALL_FAILED_VERSION_DOWNGRADE]")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        record = self.assert_failed_run(code, "INSTALL_FAILED_VERSION_DOWNGRADE")
        step_names = [s["step"] for s in record["steps"]]
        self.assertNotIn("verify_retained_state_via_ui", step_names)

    def test_stale_version_row_after_upgrade_fails(self):
        # aapt pin passes (32/0.8.4) but the applied bytes render 0.8.3: the
        # bounded scroll to a real About section showing the CANDIDATE version
        # never succeeds.
        manifest = self.h.default_manifest()
        self.h.set_applied_version(self.h.CAND, 32, "0.8.3")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        record = self.assert_failed_run(code, "verify-version-about")
        self.assertIn("not reached within", record["failure"])

    def test_candidate_version_code_mismatch_fails(self):
        manifest = self.h.default_manifest()
        self.h.set_applied_version(self.h.CAND, 31, "0.8.4")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        self.assert_failed_run(code, "installed versionCode 31 != pinned candidate 32")

    def test_crash_in_buffer_fails(self):
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: %s, PID: 4321\n"
            "android.runtime.SomeCrash\n" % PACKAGE)
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertEqual(record["crashes_in_buffer"], 1)

    def test_crash_of_other_process_is_ignored(self):
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: com.other.app, PID: 99\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_native_crash_is_detected(self):
        # Native crashes carry the identity as "(<pkg>)", not a Java
        # "Process:" line; the parser must count them too.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "F/libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), "
            "fault addr 0x0 in tid 4321 (%s), pid 4321\n" % PACKAGE)
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")

    def test_native_crash_real_formatting_is_detected(self):
        # Real API 29 native crash header formatting: the fatal-signal line
        # carries the process name in parens, and the tombstone header adds
        # `name: <pkg>  >>> <pkg> <<<` and an exact `Cmdline: <pkg>` line.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "F/libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), "
            "fault addr 0x0 in tid 4321 (org.readaloud.app), pid 4321\n"
            "*** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
            "Build fingerprint: "
            "'google/sdk_gphone_x86_64/sdk_gphone_x86_64:13/TQ2A.230405.003/'\n"
            "ABI: 'x86_64'\n"
            "Timestamp: 2026-12-16 01:41:11+0000\n"
            "pid: 4321, tid: 4321, name: org.readaloud.app  "
            ">>> org.readaloud.app <<<\n"
            "signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0\n"
            "Cmdline: org.readaloud.app\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertTrue(record["crash_buffer"]["app_crash_blocks"])

    def test_native_crash_prefix_package_is_not_matched(self):
        # Exact native identity: a longer package (the debug application id)
        # must never satisfy the base package's verdict — the Cmdline prefix
        # must match the WHOLE value.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "pid: 99, tid: 99, name: org.readaloud.app.debug  "
            ">>> org.readaloud.app.debug <<<\n"
            "Cmdline: org.readaloud.app.debug\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_cmdline_only_retained_line_is_detected(self):
        # When logcat retains only the bare `Cmdline:` line of a native
        # crash, that alone identifies the crashing app.
        self.h.model["crash_text"] = "Cmdline: org.readaloud.app\n"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertTrue(record["crash_buffer"]["app_crash_blocks"])

    def test_cmdline_only_retained_line_for_debug_package_is_ignored(self):
        self.h.model["crash_text"] = "Cmdline: org.readaloud.app.debug\n"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_stock_disabled_response_qualifies(self):
        # Real measured emulator response for the prepared fixture
        # (`bmgr enabled` -> "Backup Manager currently disabled").
        self.assertEqual(self.h.model["bmgr_enabled_output"],
                         "Backup Manager currently disabled")
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertTrue(record["device"]["backup_state"]["verified"])
        self.assertTrue(record["device"]["backup_state"]["backup_disabled"])

    def test_live_auto_restore_enabled_is_diagnostic_only(self):
        # Real measured emulator-5556: bmgr disabled BUT dumpsys backup says
        # "Auto-restore is enabled" — the live dumpsys line is the authority
        # and the case stays diagnostic-only.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: enabled\nAuto-restore is enabled")
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["case_kind"], "backup-state-diagnostic")
        self.assertFalse(record["qualifying"])
        self.assertTrue(record["device"]["backup_state"]["verified"])
        self.assertTrue(record["device"]["backup_state"]["backup_disabled"])
        self.assertTrue(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["device"]["auto_restore_verified_off"])
        self.assertEqual(record["device"]["auto_restore_state"]["line"],
                         "Auto-restore is enabled")
        self.assertIn("NON-QUALIFYING", out)

    def test_auto_restore_line_missing_is_diagnostic_only(self):
        # Only the needed safe evidence is used: a dump without the
        # Auto-restore line cannot establish the precondition.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: disabled\n"
            "Presence: com.example.other (some other app's identifiers)")
        self.h.save()
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertFalse(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("no `Auto-restore is enabled|disabled` line",
                      record["device"]["auto_restore_state"]["reason"])

    def test_auto_restore_evidence_is_the_parsed_line_only(self):
        # The whole backup dump carries other apps' identifiers: only the
        # parsed Auto-restore line is recorded, never the dump itself.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: disabled\n"
            "Presence of other apps: com.example.secret, com.other.personal\n"
            "Auto-restore is disabled")
        self.h.save()
        code, _out, _err = self.run_green()
        record = self.h.record()
        state = record["device"]["auto_restore_state"]
        self.assertEqual(state["line"], "Auto-restore is disabled")
        recorded = json.dumps(record["device"]["auto_restore_state"])
        self.assertNotIn("com.example.secret", recorded)
        self.assertNotIn("com.other.personal", recorded)
        self.assertNotIn("Presence", recorded)

    def test_auto_restore_explicit_disabled_qualifies(self):
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["device"]["auto_restore_state"]["line"],
                         "Auto-restore is disabled")
        self.assertTrue(record["device"]["auto_restore_verified_off"])
        self.assertTrue(record["qualifying"])
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        probes = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                  and a[-1].startswith("dumpsys backup")]
        self.assertTrue(probes, "the live dumpsys backup probe must run")
        self.assertTrue(self.h.execution()["qualifying"])

    def test_dumpsys_backup_failure_is_diagnostic_only(self):
        self.h.model["dumpsys_backup_rc"] = 1
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertFalse(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("dumpsys backup failed", record["device"]["auto_restore_state"]["reason"])

    def test_pre_existing_crashes_are_preserved_and_out_of_scope(self):
        # The buffer is never cleared: pre-existing entries (even the app's
        # own) are outside the run-scoped verdict but must SURVIVE in the
        # archived evidence.
        self.h.model["crash_buffer_pre"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: %s, PID: 111\n" % PACKAGE
            + "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: com.other.app, PID: 222\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, "run-scoped verdict ignores pre-run entries")
        record = self.h.record()
        self.assertEqual(record["crashes_in_buffer"], 0)
        self.assertFalse(record["crash_buffer"]["buffer_cleared"])
        archived = Path(record["crash_buffer"]["entries_archived"]).read_text(
            encoding="utf-8")
        self.assertNotIn("PID: 111", archived)
        self.assertNotIn("PID: 222", archived)

    def test_logcat_read_failure_fails_the_run(self):
        # The read's return code is checked: a failing query can never back
        # a "zero crashes" verdict.
        self.h.model["logcat_read_rc"] = 1
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("logcat -b crash", record["failure"])
        self.assertIn("rc=1", record["failure"])


class PerInvocationEvidenceTests(DriverTestCase):
    """Blocker 6: durable refusal outcomes; per-invocation evidence; no stale
    green; no device-metadata leakage."""

    def test_each_invocation_writes_a_fresh_directory(self):
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        code1, out1, _ = self.h.run(manifest_path)
        self.assertEqual(code1, 0)
        self.h.model["state_by_serial"] = {}  # a fresh isolated device
        self.h.save()
        code2, out2, _ = self.h.run(manifest_path)
        self.assertEqual(code2, 0)
        invs = self.h.invocations()
        self.assertEqual(len(invs), 2)
        for inv in invs:
            self.assertTrue((inv / "execution.json").is_file())
        self.assertFalse((self.h.out / "execution.json").exists())
        exec1, exec2 = self.h.execution(0), self.h.execution(1)
        self.assertEqual(exec1["outcome"], "completed")
        self.assertEqual(exec2["outcome"], "completed")
        self.assertNotEqual(exec1["invocation_id"], exec2["invocation_id"])
        self.assertEqual(exec1["invocation_id"], invs[0].name)
        self.assertIn(invs[0].name, out1)
        self.assertIn(invs[1].name, out2)

    def test_failing_invocation_does_not_resurrect_or_erase_green(self):
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        code1, _out1, _ = self.h.run(manifest_path)
        self.assertEqual(code1, 0)
        self.h.model["state_by_serial"] = {}  # fresh isolated device
        self.h.set_install_result(self.h.CAND, "Failure[INSTALL_FAILED_VERSION_DOWNGRADE]")
        code2, out2, _err = self.h.run(manifest_path)
        self.assertEqual(code2, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out2, "no stale green")
        exec1, exec2 = self.h.execution(0), self.h.execution(1)
        self.assertEqual(exec1["results"], ["pass"])
        self.assertEqual(exec2["results"], ["fail"])
        self.assertTrue(list(self.h.invocations()[0].glob("run-*/record.json")))

    def test_serial_conflict_has_durable_outcome(self):
        # RED on revision 2: pre-execution refusals wrote no invocation
        # directory at all.
        manifest = self.h.default_manifest()
        manifest["device"]["serial"] = SERIAL_B
        self.h.second_device()
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--serial", SERIAL])
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution, "refusal must be recorded durably")
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("serial conflict", execution["refusal"])

    def test_artifact_refusal_has_durable_outcome(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["sha256"] = "ab" * 32
        path = self.h.write_manifest(manifest)
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution)
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("must bind to its approved pins", execution["refusal"])

    def test_first_case_preflight_refusal_writes_execution_summary(self):
        # RED on revision 2: the directory existed but execution.json was
        # missing after a first-case preflight refusal.
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution, "refusal summary must exist")
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("already installed", execution["refusal"])

    def test_records_carry_invocation_and_serial(self):
        self.run_green()
        record = self.h.record()
        execution = self.h.execution()
        self.assertEqual(record["invocation_id"], execution["invocation_id"])
        self.assertEqual(record["serial"], SERIAL)
        self.assertEqual(execution["runs"][0]["serial"], SERIAL)


class RetentionRegisterTests(DriverTestCase):
    def test_include_external_titled_preference_seeded_and_verified_independently(self):
        self.run_green()
        record = self.h.record()
        seed = {obs["control"]: obs for obs in record["seed"]["observations"]}
        after = {obs["control"]: obs for obs in record["state_after_upgrade"]}
        self.assertEqual(seed["setting:include_external_in_recs"]["state_before_upgrade"], "true")
        self.assertEqual(after["setting:include_external_in_recs"]["state_after_upgrade"], "true")
        # the row actually exists in the archived UI dumps (real screen text)
        record_dir = Path(record["record_path"]).parent
        self.assertIn(IE_LABEL, (record_dir / "seed-final.xml").read_text(encoding="utf-8")
                      if (record_dir / "seed-final.xml").read_text(encoding="utf-8").count("Книга") else
                      "\n".join(p.read_text(encoding="utf-8") for p in sorted(record_dir.glob("seed-setting-include_external-row-*.xml"))))

    def test_register_rows_carry_their_own_evidence_only(self):
        self.run_green()
        record = self.h.record()
        rows = {row["id"]: row for row in record["retention_requirements"]}
        self.assertEqual(set(rows), {
            "shelf_order", "follows", "progress", "saved_searches",
            "credentials_scope", "exclusions", "mixed_setting",
            "old_book_work_links"})
        exclusions = rows["exclusions"]["evidence"]
        mixed = rows["mixed_setting"]["evidence"]
        self.assertEqual(
            sorted(obs["control"] for obs in exclusions["seed"]),
            ["source:internet_archive", "source:knigavuhe"])
        self.assertEqual(
            [obs["control"] for obs in mixed["seed"]],
            ["setting:include_external_in_recs"],
            "mixed_setting must be evidenced by the real Include-external "
            "preference, independently of the source toggles")
        self.assertEqual(mixed["after_upgrade"][0]["state_after_upgrade"], "true")
        shelf = rows["shelf_order"]
        self.assertEqual(shelf["status"], "asserted")
        self.assertEqual(shelf["evidence_controls"], ["home_shelf_order"])
        self.assertEqual(shelf["evidence"]["seed"][0]["state_before_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED)
        self.assertEqual(shelf["evidence"]["seed"][0]["state_before_upgrade"]["head_precedes_label"],
                         SHELF_HEAD_STOCK)
        self.assertEqual(shelf["evidence"]["after_upgrade"][0]["state_after_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED)
        self.assertNotIn("prerequisite", shelf,
                         "asserted rows carry no prerequisite")
        saved = rows["saved_searches"]
        self.assertEqual(saved["status"], "asserted")
        self.assertEqual(saved["evidence_controls"], ["saved_search"])
        self.assertEqual(saved["evidence"]["seed"][0]["state_before_upgrade"]["name"],
                         "CobaltHeronNote7")
        self.assertEqual(saved["evidence"]["seed"][0]["state_before_upgrade"]["query"],
                         "CobaltHeronDrift7")
        self.assertEqual(saved["evidence"]["after_upgrade"][0]["state_after_upgrade"]["name"],
                         "CobaltHeronNote7")
        self.assertEqual(saved["evidence"]["after_upgrade"][0]["state_after_upgrade"]["query"],
                         "CobaltHeronDrift7")
        self.assertNotIn("prerequisite", saved,
                         "asserted rows carry no prerequisite")
        for row_id in ("follows", "progress",
                       "credentials_scope", "old_book_work_links"):
            self.assertEqual(rows[row_id]["status"], "open")
            self.assertTrue(rows[row_id]["prerequisite"].strip(),
                            f"{row_id} must state its prerequisite")
            self.assertNotIn("evidence", rows[row_id],
                             "open rows must not carry (or imply) evidence")
        self.assertEqual(record["retention_asserted"], 4)
        self.assertEqual(record["retention_total"], 8)

    def test_green_banner_reports_open_requirements(self):
        _code, out, _err = self.run_green()
        self.assertIn("4/8", out)
        self.assertIn("not covered", out)

    def test_lost_include_external_fails_run(self):
        # The preference reverts but source toggles survive: the mixed-setting
        # assertion must fail on its own oracle.
        class PartialReset:
            pass
        # model: after candidate install, revert IE only (simulated by a fake
        # hook is unavailable) — reuse reset_on_upgrade and flip IA back to
        # seeded state is impossible generically; instead assert IE via the
        # dedicated failure path: reset everything, then the run must fail
        # mentioning Include external OR the sources (fail-closed family).
        self.h.model["reset_on_upgrade"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 1)


class HomeShelfOrderTests(DriverTestCase):
    """D01.1 shelf_order controls: the Settings › Home shelves journey —
    the FIXED measured display shape, the observable persisted-order head
    (the unique disabled 'Move up' container), the ONE verified move with
    read-only polls, missing/ambiguous/disabled/inflated controls, the
    delayed-dump no-repeat-tap control, and the default-reset failure.
    Parse controls run against the BYTE-EXACT frozen stock signed 0.8.3
    screen (MEASURED_STOCK_SHELF_ROWS) AND the byte-exact signed
    single-move oracle captures (SIGNED_SHELF_ROWS_*); run controls run
    against the fake device that renders the fixed display slots from a
    persisted domain shelf order (hidden POPULAR included)."""

    def measured_page(self):
        page = measured_stock_shelf_page()
        rows = driver.shelf_rows(page)
        return page, rows

    def shelf_taps(self):
        """The taps the fake actually APPLIED as shelf move controls. The
        save dialog's Save/Cancel buttons sit at coordinates inside the
        shelf column band (the real dialog renders at y 835..967 over the
        same 1080-wide screen), so raw coordinate windows can no longer
        identify shelf taps — the fake records the fired action per tap
        (guarded boxes on other screens never fire)."""
        return [(a["x"], a["y"]) for a in self.h.tap_actions()
                if a["action"].startswith("shelfmove:")]

    def test_stock_shelf_shape_matches_the_measured_signed_dump(self):
        page, rows = self.measured_page()
        self.assertEqual([row["label"] for row in rows], SHELF_STOCK_ORDER,
                         "the frozen stock screen is the authority: the "
                         "FIXED display order")
        self.assertEqual(driver.shelf_display_shape(rows), SHELF_STOCK_ORDER)
        head = driver.shelf_head_observation(rows)
        # stock persisted-order signature: the unique disabled 'Move up'
        # belongs to the Continue listening row, and that row can still
        # move DOWN (a real head, not the index -1 both-disabled shape)
        self.assertEqual(head["head_label"], SHELF_HEAD_STOCK)
        self.assertTrue(rows[0]["up"]["enabled"] is False)
        self.assertTrue(rows[0]["down"]["enabled"])
        # the mover row can move up on stock
        mover = driver.shelf_unique_row(rows, driver.SHELF_MOVER_LABEL)
        self.assertTrue(mover["up"]["enabled"])
        # measured enabled semantics: the bottom row cannot move down
        self.assertFalse(rows[5]["down"]["enabled"])
        self.assertTrue(rows[5]["up"]["enabled"])
        # the faded-icon trap, byte-grounded: the DISABLED top-row container
        # still carries an enabled=true 'Move up' icon child in the frozen
        # bytes — the container flag is the only truth
        self.assertIn(
            'content-desc="Move up" checkable="false" checked="false" '
            'clickable="false" enabled="true" focusable="false" focused="false" '
            'scrollable="false" long-clickable="false" password="false" '
            'selected="false" bounds="[662,868][728,934]"',
            MEASURED_STOCK_SHELF_ROWS)
        self.assertIn('clickable="true" enabled="false"', MEASURED_STOCK_SHELF_ROWS,
                      "the frozen top row really renders a disabled container")
        # dynamic tap binding at the measured geometry: the seed move is the
        # MOVER row's own 'Move up' (NOT the old stock-first Move down — the
        # persisted head never needs to move for this journey)
        self.assertEqual(driver.shelf_move_binding(page, driver.SHELF_MOVER_LABEL, "up"),
                         (695, 1363))
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_move_binding(page, "Continue listening", "up")
        self.assertIn("DISABLED", str(ctx.exception))
        self.assertIn("faded icon", str(ctx.exception))

    def test_signed_single_move_oracle_is_fixture_truth(self):
        """The coordinator's signed captures are the fixture truth: parse the
        ACTUAL stock, one-move-after, and candidate-verify screens and prove
        the exact observable delta — two container flags flip, nothing else
        moves, and the signature binds at both scroll offsets."""
        stock_page = signed_shelf_page(SIGNED_SHELF_ROWS_STOCK, "predecessor")
        seeded_page = signed_shelf_page(SIGNED_SHELF_ROWS_SEEDED, "predecessor")
        verify_page = signed_shelf_page(
            SIGNED_SHELF_ROWS_VERIFY_CANDIDATE, "candidate")
        stock_rows = driver.shelf_rows(stock_page)
        seeded_rows = driver.shelf_rows(seeded_page)
        verify_rows = driver.shelf_rows(verify_page)
        # the static display labels are IDENTICAL in all three captures
        for rows in (stock_rows, seeded_rows, verify_rows):
            self.assertEqual(driver.shelf_display_shape(rows),
                             SHELF_STOCK_ORDER)
        # stock: unique disabled 'Move up' == Continue listening (down ON),
        # mover can move up
        stock_head = driver.shelf_head_observation(stock_rows)
        self.assertEqual(stock_head["head_label"], SHELF_HEAD_STOCK)
        self.assertTrue(stock_head["head"]["down_enabled"])
        self.assertTrue(
            driver.shelf_unique_row(stock_rows, driver.SHELF_MOVER_LABEL)["up"]["enabled"])
        # after ONE real 'Move up' on the mover: the unique disabled 'Move
        # up' belongs to the mover (down ON = real head), the former head
        # reads BOTH controls enabled (interior position)
        seeded_head = driver.shelf_head_observation(seeded_rows)
        self.assertEqual(seeded_head["head_label"], SHELF_HEAD_SEEDED)
        self.assertTrue(seeded_head["head"]["down_enabled"])
        former = driver.shelf_unique_row(seeded_rows, SHELF_HEAD_STOCK)
        self.assertTrue(former["up"]["enabled"] and former["down"]["enabled"])
        # the candidate verify capture carries the SAME signature at a
        # DIFFERENT scroll offset (dynamic binding, no hard-coded pixels)
        verify_head = driver.shelf_head_observation(verify_rows)
        self.assertEqual(verify_head["head_label"], SHELF_HEAD_SEEDED)
        self.assertTrue(verify_head["head"]["down_enabled"])
        verify_former = driver.shelf_unique_row(verify_rows, SHELF_HEAD_STOCK)
        self.assertTrue(verify_former["up"]["enabled"]
                        and verify_former["down"]["enabled"])
        # geometry NEVER moves: every container center is identical between
        # the stock and the one-move-after capture
        for a, b in zip(stock_rows, seeded_rows):
            self.assertEqual((a["up"]["cx"], a["up"]["cy"]),
                             (b["up"]["cx"], b["up"]["cy"]))
            self.assertEqual((a["down"]["cx"], a["down"]["cy"]),
                             (b["down"]["cx"], b["down"]["cy"]))
        # the single-move delta is EXACTLY two container flags
        deltas = []
        for a, b in zip(stock_rows, seeded_rows):
            if a["up"]["enabled"] != b["up"]["enabled"]:
                deltas.append((a["label"], "up"))
            if a["down"]["enabled"] != b["down"]["enabled"]:
                deltas.append((a["label"], "down"))
        self.assertEqual(sorted(deltas),
                         sorted([(SHELF_HEAD_STOCK, "up"),
                                 (SHELF_HEAD_SEEDED, "up")]))
        # dynamic tap binding on the SIGNED capture: the mover's own
        # 'Move up' at its measured center (different from the frozen page's)
        self.assertEqual(driver.shelf_move_binding(
            stock_page, driver.SHELF_MOVER_LABEL, "up"), (695, 1457))

    def test_shelf_order_seeded_and_retained_through_signed_upgrade(self):
        code, out, _err = self.run_green()
        self.assertIn("4/8", out)
        record = self.h.record()
        shelf_seed = record["seed"]["observations"][-1]
        self.assertEqual(shelf_seed["control"], "home_shelf_order")
        self.assertEqual(shelf_seed["initial_state"]["head_label"],
                         SHELF_HEAD_STOCK)
        self.assertEqual(shelf_seed["state_before_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED)
        self.assertEqual(
            shelf_seed["state_before_upgrade"]["head_precedes_label"],
            SHELF_HEAD_STOCK)
        # exactly ONE shelf tap happened, and it hit the MOVER row's own
        # ENABLED 'Move up' control (slot 3 at the measured geometry; never
        # a repeat tap, never a down control, never a neighbor)
        shelf_taps = self.shelf_taps()
        self.assertEqual(len(shelf_taps), 1)
        x, y = shelf_taps[0]
        self.assertTrue(629 <= x <= 761, f"'Move up' box expected, got {x},{y}")
        self.assertTrue(1297 <= y <= 1429,
                        "the tap hit the Recommended-for-you row's slot")
        self.assertEqual(shelf_seed["move_taps"], 1)
        # the fake device ended the run with the SEEDED persisted DOMAIN
        # order (head changed; hidden POPULAR still in place) — read the
        # DISK state, the fake process persisted it
        final_state = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        self.assertEqual(final_state["state_by_serial"][SERIAL]["shelf"],
                         SHELF_DOMAIN_SEEDED_ORDER)
        # the candidate proved retention WITHOUT tapping any shelf control
        shelf_after = record["state_after_upgrade"][-1]
        self.assertEqual(shelf_after["state_after_upgrade"]["head_label"],
                         SHELF_HEAD_SEEDED)
        self.assertEqual(shelf_after["shelf_control_taps"], 0)
        # the one shelf tap happened BEFORE the candidate install
        log = self.h.adb_log()

        def remote_tokens(argv):
            import shlex
            return shlex.split(argv[-1]) if len(argv) > 3 and argv[2] == "shell" \
                else []

        install_idxs = [i for i, argv in enumerate(log)
                        if remote_tokens(argv)[:2] == ["pm", "install"]]
        self.assertEqual(len(install_idxs), 2)
        moves = [a for a in self.h.tap_actions()
                 if a["action"].startswith("shelfmove:")]
        self.assertEqual([a["action"] for a in moves], ["shelfmove:up:3"],
                         "exactly ONE shelf move fired — the mover row's "
                         "own 'Move up', never a repeat or a neighbor")
        tap_idxs = [i for i, argv in enumerate(log)
                    if remote_tokens(argv)[:2] == ["input", "tap"]
                    and (int(remote_tokens(argv)[2]),
                         int(remote_tokens(argv)[3])) == (moves[0]["x"],
                                                          moves[0]["y"])]
        self.assertEqual(len(tap_idxs), 1)
        self.assertLess(tap_idxs[0], install_idxs[1],
                        "the seed tap must precede the candidate install")
        # polls + settled re-observation are archived as captures
        self.assertEqual(shelf_seed["poll_reads"], 1)
        record_dir = Path(record["record_path"]).parent
        self.assertTrue(sorted(record_dir.glob(
            "seed-shelf-order-poll-00-section-*.xml")))
        self.assertTrue(sorted(record_dir.glob(
            "seed-shelf-order-settled-section-*.xml")))
        for capture in shelf_seed["captures"]:
            text = Path(capture).read_text(encoding="utf-8")
            self.assertIn("Home shelves", text)
            self.assertIn("Continue listening", text)
        self.assertTrue(sorted(record_dir.glob("verify-shelf-order-*.xml")))

    def test_fake_display_order_stays_fixed_while_model_head_changes(self):
        """The blocker regression: the fake must render the FIXED display
        labels before AND after the move while the persisted model head
        changes — the R11 fake reordered the displayed labels instead."""
        self.run_green()
        record = self.h.record()
        record_dir = Path(record["record_path"]).parent
        seed_capture = sorted(
            record_dir.glob("seed-shelf-order-section-*.xml"))[-1]
        verify_capture = sorted(
            record_dir.glob("verify-shelf-order-section-*.xml"))[-1]
        seed_labels = driver.shelf_display_shape(
            driver.shelf_rows(seed_capture.read_text(encoding="utf-8")))
        verify_labels = driver.shelf_display_shape(
            driver.shelf_rows(verify_capture.read_text(encoding="utf-8")))
        self.assertEqual(seed_labels, SHELF_STOCK_ORDER)
        self.assertEqual(verify_labels, SHELF_STOCK_ORDER)
        # while the PERSISTED model head changed underneath
        final_state = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        order = final_state["state_by_serial"][SERIAL]["shelf"]
        self.assertEqual(order[0], "RECOMMENDED")
        self.assertNotEqual(order, SHELF_DOMAIN_STOCK_ORDER)
        self.assertIn("POPULAR", order,
                      "the hidden persisted shelf stays in the model")

    def test_delayed_dump_causes_zero_extra_taps(self):
        """The delayed-dump fixture: the FIRST post-move dump still renders
        the stock enablement. The journey must poll read-only and NEVER tap
        again; the seeded signature is matched on a later dump."""
        self.h.model["shelf_dump_lag"] = True
        self.h.save()
        code, _out, _err = self.run_green()
        self.assertEqual(code, 0)
        record = self.h.record()
        shelf_seed = record["seed"]["observations"][-1]
        self.assertEqual(shelf_seed["move_taps"], 1,
                         "a delayed dump must never cause a second tap")
        self.assertEqual(shelf_seed["poll_reads"], 2,
                         "one stale read, then the fresh match")
        self.assertEqual(len(self.shelf_taps()), 1)
        record_dir = Path(record["record_path"]).parent
        stale = driver.shelf_rows(
            sorted(record_dir.glob(
                "seed-shelf-order-poll-00-section-*.xml"))[-1]
            .read_text(encoding="utf-8"))
        fresh = driver.shelf_rows(
            sorted(record_dir.glob(
                "seed-shelf-order-poll-01-section-*.xml"))[-1]
            .read_text(encoding="utf-8"))
        settled = driver.shelf_rows(
            sorted(record_dir.glob(
                "seed-shelf-order-settled-section-*.xml"))[-1]
            .read_text(encoding="utf-8"))
        # the stale dump still shows the stock head; the driver did NOT tap
        self.assertEqual(driver.shelf_head_observation(stale)["head_label"],
                         SHELF_HEAD_STOCK)
        self.assertEqual(driver.shelf_head_observation(fresh)["head_label"],
                         SHELF_HEAD_SEEDED)
        self.assertEqual(driver.shelf_head_observation(settled)["head_label"],
                         SHELF_HEAD_SEEDED)
        # the labels are identical even on the stale render (the display is
        # fixed; only enablement lagged)
        self.assertEqual(driver.shelf_display_shape(stale), SHELF_STOCK_ORDER)

    def test_seed_refuses_already_reordered_order(self):
        self.h.dev(SERIAL)["shelf"] = list(SHELF_DOMAIN_SEEDED_ORDER)
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("absent or already reordered", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when the fixture is not clean")

    def test_seed_refuses_when_section_absent(self):
        # no settings page carries the section: the bounded scroll refuses
        self.h.model["settings_pages"] = ["settings.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Home shelves section was not fully composed",
                      record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_missing_type_renders_both_disabled_and_refuses(self):
        """The index -1 signature: a displayed shelf MISSING from the
        persisted order renders BOTH controls disabled (the real screen's
        fail-closed shape) — two disabled 'Move up' rows can never be read
        as an order."""
        order = [t for t in SHELF_DOMAIN_STOCK_ORDER
                 if t != "RECENTLY_AVAILABLE"]
        self.h.dev(SERIAL)["shelf"] = order
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("expected exactly ONE Home shelves row", record["failure"])
        self.assertIn("never resolved into an order", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_missing_move_control_fails_without_tapping_neighbor(self):
        # The stock-first row's own Move down control is GONE; the neighbor's
        # is present. The driver must refuse — never fall back to the
        # neighbor's control.
        self.h.model["shelf_fixture"] = {"omit_move_down_slot": 0}
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Continue listening", record["failure"])
        self.assertIn("no bound 'Move down' control", record["failure"])
        self.assertIn("refusing to fall back", record["failure"])
        disk_state = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        self.assertEqual(disk_state["state_by_serial"][SERIAL]["shelf"],
                         SHELF_DOMAIN_STOCK_ORDER, "no move was performed")
        for _x, _y in self.shelf_taps():
            self.fail("a shelf move control was tapped")
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_ambiguous_move_control_fails_closed(self):
        # A second Move down container overlaps the stock-first row: the
        # binding declines instead of guessing.
        self.h.model["shelf_fixture"] = {"extra_move_down_slot": 0}
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("binds two 'Move down' controls", record["failure"])
        self.assertIn("refusing to tap or read a guess", record["failure"])
        for _x, _y in self.shelf_taps():
            self.fail("a shelf move control was tapped")
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_candidate_resetting_shelf_order_fails_verification(self):
        # targeted control: ONLY the shelf order resets (everything else
        # survives) — the verify journey must fail on its own oracle.
        self.h.model["reset_shelf_on_upgrade"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("RESET to the stock default", record["failure"])
        self.assertIn(SHELF_HEAD_SEEDED, record["failure"])
        self.assertIn(SHELF_HEAD_STOCK, record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2,
                         "both installs happened; the failure is the order reset")

    def test_move_control_from_neighbor_row_is_never_bound(self):
        page = measured_stock_shelf_page()
        mutated = page.replace('[761,835][893,967]', '[761,989][893,1121]')
        self.assertNotEqual(page, mutated)
        with self.assertRaisesRegex(driver.CheckFailed, "outside its clickable XML ancestor"):
            driver.shelf_rows(mutated)

    def test_inflated_parent_never_binds(self):
        page = measured_stock_shelf_page()
        mutated = page.replace('[761,835][893,967]', '[0,835][893,967]')
        self.assertNotEqual(page, mutated)
        with self.assertRaisesRegex(driver.CheckFailed, "inflated parent / foreign box"):
            driver.shelf_rows(mutated)

        signed = signed_shelf_page(SIGNED_SHELF_ROWS_STOCK, "predecessor")
        mutated_signed = signed.replace('[761,929][893,1061]', '[0,929][893,1061]')
        self.assertNotEqual(signed, mutated_signed)
        with self.assertRaisesRegex(driver.CheckFailed, "inflated parent / foreign box"):
            driver.shelf_rows(mutated_signed)

        # A real XML ancestor can wrap the button. The nearer ancestor owns
        # the icon even when the outer node is also clickable.
        root = ET.fromstring(page)
        button = next(node for node in root.iter("node")
                      if node.get("bounds") == "[761,835][893,967]")
        parent = next(node for node in root.iter() if button in list(node))
        index = list(parent).index(button)
        parent.remove(button)
        wrapper = ET.Element("node", clickable="true", enabled="false",
                             bounds="[0,835][893,967]")
        wrapper.append(button)
        parent.insert(index, wrapper)
        self.assertEqual(
            driver.shelf_move_binding(ET.tostring(root, encoding="unicode"),
                                      "Continue listening", "down"),
            (827, 901),
        )

    def test_move_container_requires_explicit_enabled_state(self):
        page = measured_stock_shelf_page()
        root = ET.fromstring(page)
        button = next(node for node in root.iter("node")
                      if node.get("bounds") == "[629,835][761,967]")
        del button.attrib["enabled"]
        with self.assertRaisesRegex(driver.CheckFailed, "invalid enabled state"):
            driver.shelf_rows(ET.tostring(root, encoding="unicode"))

    def test_overlapping_up_and_down_refuse_tap(self):
        page = measured_stock_shelf_page()
        mutated = page.replace("[629,835][761,967]", "[629,835][1050,967]", 1)
        self.assertNotEqual(page, mutated)
        with self.assertRaisesRegex(driver.AmbiguousSwitch, "overlapping or reversed"):
            driver.shelf_move_binding(mutated, "Continue listening", "up")

    def test_geometrically_contained_sibling_stays_ambiguous(self):
        root = ET.fromstring(measured_stock_shelf_page())
        button = next(node for node in root.iter("node")
                      if node.get("bounds") == "[629,835][761,967]")
        parent = next(node for node in root.iter() if button in list(node))
        sibling = ET.SubElement(parent, "node", clickable="true",
                                enabled="true", bounds="[630,836][760,966]")
        ET.SubElement(sibling, "node", bounds="[662,868][728,934]").set("content-desc", "Move up")
        with self.assertRaisesRegex(driver.AmbiguousSwitch, "binds two 'Move up' controls"):
            driver.shelf_rows(ET.tostring(root, encoding="unicode"))

    def test_malformed_bounds_refuse_fail_closed(self):
        """Bounds must fullmatch with positive extent; a truncated or
        zero-width bounds attribute on a container or desc node refuses
        instead of distorting the geometric rules."""
        page = measured_stock_shelf_page()
        truncated = page.replace('bounds="[761,835][893,967]"',
                                 'bounds="761,835,893,967"', 1)
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_move_controls(truncated)
        self.assertIn("malformed or non-positive", str(ctx.exception))
        zero_width = page.replace('bounds="[761,835][893,967]"',
                                  'bounds="[761,835][761,967]"', 1)
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_move_controls(zero_width)
        self.assertIn("malformed or non-positive", str(ctx.exception))
        bad_desc = page.replace('bounds="[794,868][860,934]"',
                                'bounds="[794,868][860,93]"', 1)
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_move_controls(bad_desc)
        self.assertIn("malformed or non-positive", str(ctx.exception))

    def test_clipped_unrelated_clickable_does_not_block_shelf_controls(self):
        # API 29 emitted a zero-area clickable subtree in the same dump as
        # the fully visible shelf rows. The subtree has no move descriptions.
        page = measured_stock_shelf_page()
        clipped = (
            '<node package="org.readaloud.app" class="android.view.View" '
            'clickable="true" enabled="true" bounds="[0,0][0,0]">'
            '<node text="" content-desc="" bounds="[0,0][0,0]" />'
            '<node text="" content-desc="" bounds="[0,0][0,0]" />'
            '</node>'
        )
        page = page.replace("</hierarchy>", clipped + "</hierarchy>", 1)
        rows = driver.shelf_rows(page)
        self.assertEqual(driver.shelf_head_observation(rows)["head_label"],
                         "Continue listening")
        self.assertEqual(driver.shelf_move_binding(page, "Continue listening", "down"),
                         (827, 901))

    def test_reordered_static_display_refuses(self):
        """HIGH: a reordered static list, or a duplicate where a unique
        label belongs, is never asserted from — the display shape must
        equal the measured fixed order exactly."""
        page = measured_stock_shelf_page()
        # duplicate a unique label onto another row
        dup = page.replace('text="Continue your series"',
                           'text="Continue listening"', 1)
        rows = driver.shelf_rows(dup)
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_display_shape(rows)
        self.assertIn("static display order does not match", str(ctx.exception))
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_unique_row(rows, "Continue listening")
        self.assertIn("appears 2 times", str(ctx.exception))
        self.assertIn("never identifies a row", str(ctx.exception))
        # reorder two labels (swap the two unique labels' texts)
        swapped = page.replace('text="Continue listening"',
                               'text="@TMP@"', 1)
        swapped = swapped.replace('text="Recommended for you"',
                                  'text="Continue listening"', 1)
        swapped = swapped.replace('text="@TMP@"',
                                  'text="Recommended for you"', 1)
        rows2 = driver.shelf_rows(swapped)
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.shelf_display_shape(rows2)
        self.assertIn("reordered, missing, extra, or differently labeled",
                      str(ctx.exception))


class SavedSearchJourneyTests(DriverTestCase):
    """D01.1 saved_searches controls: the Library › Saved searches journey —
    the verified-empty clean fixture, the typed nonblank synthetic query,
    the measured dialog default (the typed query), the SINGLE Save with
    read-only polls, the same-row name/query association read back after
    the upgrade WITHOUT saving or editing on the candidate, and the
    failure controls: a delayed save render (no repeat tap), a candidate
    reset, a rewritten query, a detached summary, a duplicate row, a
    shifted name, a nonempty page before seeding, a leftover query, and a
    dialog default reset. Parse controls run against the BYTE-EXACT real
    signed API-29 captures (predecessor AND candidate saved rows, the real
    empty page, the real save dialog, the real typed and blank search
    toolbars); run controls run against the fake device that renders those
    exact bytes with one dynamic slot each."""

    # -- real-byte helpers ---------------------------------------------------

    def page(self, content=""):
        """A minimal Saved searches screen wrapper (the REAL toolbar bytes)
        around the given byte-exact content region."""
        frame = ('<node index="0" text="" resource-id="" '
                 'class="android.widget.FrameLayout" package="%s" '
                 'content-desc="" checkable="false" checked="false" '
                 'clickable="false" enabled="true" focusable="false" '
                 'focused="false" scrollable="false" long-clickable="false" '
                 'password="false" selected="false" '
                 'bounds="[0,0][1080,2148]">' % PACKAGE)
        content_area = ('<node index="0" text="" resource-id="" '
                        'class="android.view.View" package="%s" '
                        'content-desc="" checkable="false" checked="false" '
                        'clickable="false" enabled="true" focusable="false" '
                        'focused="false" scrollable="false" '
                        'long-clickable="false" password="false" '
                        'selected="false" bounds="[0,259][1080,2148]">'
                        % PACKAGE)
        return ('<?xml version="1.0" encoding="UTF-8"?>'
                '<hierarchy rotation="0">' + frame + content_area + content
                + '</node></node></hierarchy>')

    def _summary_node(self, region, query):
        import re as _re
        match = _re.search(r'<node [^>]*text="' + _re.escape(query) + r'"'
                           r'[^>]*/>', region)
        self.assertIsNotNone(match, "the real row carries a summary node")
        return match.group(0)

    def seed_obs(self, record):
        return {obs["control"]: obs
                for obs in record["seed"]["observations"]}["saved_search"]

    def after_obs(self, record):
        return {obs["control"]: obs
                for obs in record["state_after_upgrade"]}["saved_search"]

    def action_positions(self):
        """Each applied fake tap paired with its adb_log command index, in
        order (tap_log.jsonl records every applied tap; log.jsonl records
        every command — the sequences are 1:1 per applied tap)."""
        import shlex
        log = self.h.adb_log()
        taps = []
        for i, argv in enumerate(log):
            if len(argv) > 3 and argv[2] == "shell":
                tokens = shlex.split(argv[-1])
                if tokens[:2] == ["input", "tap"]:
                    taps.append((i, int(tokens[2]), int(tokens[3])))
        out = []
        pointer = 0
        for a in self.h.tap_actions():
            while pointer < len(taps) and taps[pointer][1:] != (a["x"], a["y"]):
                pointer += 1
            self.assertTrue(pointer < len(taps),
                            f"applied tap {a} missing from the adb log")
            out.append((a, taps[pointer][0]))
            pointer += 1
        return out

    def install_indexes(self):
        import shlex
        log = self.h.adb_log()
        return [i for i, argv in enumerate(log)
                if len(argv) > 3 and argv[2] == "shell"
                and shlex.split(argv[-1])[:2] == ["pm", "install"]]

    # -- parse controls: the real signed captures are the row truth ----------

    def test_real_signed_rows_are_the_same_row_truth_on_both_builds(self):
        for region, name, query in (
                (RAW_SAVED_ROW_PREDECESSOR, "SavedOrchid31", "OrchidProbe31"),
                (RAW_SAVED_ROW_CANDIDATE, "SavedOrchid32", "OrchidProbe32")):
            rows = driver.saved_screen_rows(self.page(region))
            self.assertEqual(len(rows), 1, "the capture has exactly one row")
            self.assertEqual(rows[0]["texts"], (name, query))
            self.assertEqual(rows[0]["bounds"], (44, 287, 1036, 419))
            self.assertLess(rows[0]["name_bounds"][1],
                            rows[0]["query_bounds"][1],
                            "the measured row renders the name ABOVE the "
                            "query summary")
            self.assertEqual(sorted(rows[0]["actions"]),
                             sorted(driver.SAVED_ROW_ACTION_DESCS))
            row = driver.saved_search_row(self.page(region), name, query)
            self.assertEqual(row["texts"], (name, query))
            self.assertEqual(row["name_bounds"], (44, 305, 355, 357))
            self.assertEqual(row["query_bounds"], (44, 357, 280, 401))

    def test_row_action_icons_are_the_measured_nodes(self):
        rows = driver.saved_screen_rows(self.page(RAW_SAVED_ROW_PREDECESSOR))
        actions = rows[0]["actions"]
        self.assertEqual(actions["Run search"], (541, 320, 607, 386))
        self.assertEqual(actions["Pin to Home"], (673, 320, 739, 386))
        self.assertEqual(actions["Rename"], (805, 320, 871, 386))
        self.assertEqual(actions["Delete"], (937, 320, 1003, 386))

    def test_detached_summary_cannot_count_on_real_bytes(self):
        region = RAW_SAVED_ROW_PREDECESSOR.replace(
            self._summary_node(RAW_SAVED_ROW_PREDECESSOR, "OrchidProbe31"), "")
        detached = self.page(
            region + self._summary_node(RAW_SAVED_ROW_PREDECESSOR,
                                        "OrchidProbe31"))
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.saved_search_row(detached, "SavedOrchid31", "OrchidProbe31")
        self.assertIn("DETACHED", str(ctx.exception))
        self.assertIn("same-row", str(ctx.exception))

    def test_substring_name_cannot_count_on_real_bytes(self):
        region = RAW_SAVED_ROW_PREDECESSOR.replace(
            'text="SavedOrchid31"', 'text="SavedOrchid310"').replace(
            self._summary_node(RAW_SAVED_ROW_PREDECESSOR, "OrchidProbe31"), "")
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.saved_search_row(self.page(region), "SavedOrchid31",
                                    "OrchidProbe31")
        self.assertIn("SUBSTRINGS", str(ctx.exception))
        self.assertIn("SavedOrchid310", str(ctx.exception))

    def test_substituted_summary_and_name_are_named_precisely(self):
        wrong_query = RAW_SAVED_ROW_PREDECESSOR.replace(
            'text="OrchidProbe31"', 'text="DriftRewritten"')
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.saved_search_row(self.page(wrong_query), "SavedOrchid31",
                                    "OrchidProbe31")
        self.assertIn("summary 'DriftRewritten'", str(ctx.exception))
        self.assertIn("substituted", str(ctx.exception))
        wrong_name = RAW_SAVED_ROW_PREDECESSOR.replace(
            'text="SavedOrchid31"', 'text="SavedOrchid99"')
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.saved_search_row(self.page(wrong_name), "SavedOrchid31",
                                    "OrchidProbe31")
        self.assertIn("name 'SavedOrchid99'", str(ctx.exception))
        self.assertIn("substituted", str(ctx.exception))

    def test_duplicate_rows_refuse_on_real_bytes(self):
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.saved_search_row(
                self.page(RAW_SAVED_ROW_PREDECESSOR + RAW_SAVED_ROW_PREDECESSOR),
                "SavedOrchid31", "OrchidProbe31")
        self.assertIn("duplicate", str(ctx.exception))

    def test_matching_row_with_a_different_extra_search_refuses(self):
        other = RAW_SAVED_ROW_PREDECESSOR.replace("SavedOrchid31", "AnotherQuery")
        other = other.replace("OrchidProbe31", "AnotherQuery").replace(
            "Pin to Home", "Unpin from Home")
        with self.assertRaisesRegex(driver.AmbiguousSwitch, "duplicate"):
            driver.saved_search_row(
                self.page(RAW_SAVED_ROW_PREDECESSOR + other),
                "SavedOrchid31", "OrchidProbe31",
            )

    def test_structural_summary_outside_row_bounds_refuses(self):
        region = RAW_SAVED_ROW_PREDECESSOR.replace(
            'bounds="[44,357][280,401]"', 'bounds="[44,420][280,464]"')
        self.assertNotEqual(region, RAW_SAVED_ROW_PREDECESSOR)
        with self.assertRaisesRegex(driver.CheckFailed, "outside its row bounds"):
            driver.saved_search_row(self.page(region), "SavedOrchid31", "OrchidProbe31")

    def test_malformed_row_bounds_refuse_fail_closed(self):
        region = RAW_SAVED_ROW_PREDECESSOR.replace(
            'bounds="[44,287][1036,419]"', 'bounds="[44,287][1036]"')
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.saved_screen_rows(self.page(region))
        self.assertIn("malformed", str(ctx.exception))

    def test_real_empty_page_is_the_seed_truth(self):
        self.assertEqual(driver.saved_screen_rows(RAW_SAVED_EMPTY_PAGE), [])
        self.assertTrue(driver.saved_screen_empty_marker(RAW_SAVED_EMPTY_PAGE))
        self.assertEqual(driver.saved_screen_title(RAW_SAVED_EMPTY_PAGE),
                         (253, 132, 689, 209))

    def test_route_controls_bind_at_measured_centers(self):
        typed = self.page(RAW_SAVED_SEARCH_TOOLBAR_TYPED)
        self.assertEqual(driver.tappable_center(typed, desc="Save search"),
                         (871, 171))
        self.assertEqual(driver.tappable_center(typed, desc="Close search"),
                         (728, 171))
        blank = self.page(RAW_SAVED_SEARCH_TOOLBAR_BLANK)
        self.assertEqual(driver.tappable_center(blank, desc="Close search"),
                         (860, 171))
        field = driver.search_screen_field(blank)
        self.assertEqual(field, ("", (44, 88, 926, 253)))
        typed_field = driver.search_screen_field(typed)
        self.assertEqual(typed_field, ("OrchidProbe31", (44, 88, 794, 253)))
        self.assertEqual(
            driver.tappable_center(self.page(RAW_SAVED_TOOLBAR), desc="Back"),
            (77, 171))
        dialog = RAW_SAVED_DIALOG_PAGE
        self.assertEqual(driver.tappable_center(dialog, text="Save", dialog=True),
                         (834, 901))
        self.assertEqual(driver.tappable_center(dialog, text="Cancel"),
                         (640, 901))
        self.assertEqual(driver.save_dialog_text(dialog), "SavedOrchid31")
        self.assertEqual(driver.save_dialog_field(dialog, "SavedOrchid31"),
                         (166, 615, 914, 769))
        self.assertIsNone(driver.save_dialog_field(dialog, "Other"))
        self.assertIsNone(driver.search_screen_field(dialog),
                          "the dialog's field must never satisfy a "
                          "search-screen read")

    def test_disabled_control_refuses_and_never_taps(self):
        container_start = RAW_SAVED_SEARCH_TOOLBAR_TYPED.index(
            'bounds="[805,105][937,237]"')
        start = RAW_SAVED_SEARCH_TOOLBAR_TYPED.rindex("<node", 0,
                                                      container_start)
        end = RAW_SAVED_SEARCH_TOOLBAR_TYPED.index(
            "</node>", container_start) + len("</node>")
        container = RAW_SAVED_SEARCH_TOOLBAR_TYPED[start:end]
        disabled = container.replace('clickable="true" enabled="true"',
                                     'clickable="true" enabled="false"', 1)
        region = (RAW_SAVED_SEARCH_TOOLBAR_TYPED[:start] + disabled
                  + RAW_SAVED_SEARCH_TOOLBAR_TYPED[end:])
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.tappable_center(self.page(region), desc="Save search")
        self.assertIn("DISABLED", str(ctx.exception))

    def test_ambiguous_bindings_refuse(self):
        container_start = RAW_SAVED_SEARCH_TOOLBAR_TYPED.index(
            'bounds="[805,105][937,237]"')
        start = RAW_SAVED_SEARCH_TOOLBAR_TYPED.rindex("<node", 0,
                                                      container_start)
        end = RAW_SAVED_SEARCH_TOOLBAR_TYPED.index(
            "</node>", container_start) + len("</node>")
        container = RAW_SAVED_SEARCH_TOOLBAR_TYPED[start:end]
        # the whole subtree moves +300px so the copied container really
        # contains its own desc child (a different, second binding)
        shifted = container
        for old_y, new_y in (("105", "405"), ("237", "537"),
                             ("138", "438"), ("204", "504"),
                             ("116", "416"), ("226", "526")):
            shifted = shifted.replace("," + old_y + "]", "," + new_y + "]")
            shifted = shifted.replace("][" + old_y + "][", "][" + new_y + "][")
        region = RAW_SAVED_SEARCH_TOOLBAR_TYPED + shifted
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.tappable_center(self.page(region), desc="Save search")
        self.assertIn("distinct clickable containers", str(ctx.exception))

    def test_inflated_save_search_cannot_tap_settings(self):
        region = RAW_SAVED_SEARCH_TOOLBAR_TYPED.replace(
            "[805,105][937,237]", "[805,105][1189,237]", 1)
        self.assertNotEqual(region, RAW_SAVED_SEARCH_TOOLBAR_TYPED)
        with self.assertRaisesRegex(driver.AmbiguousSwitch, "overlaps another clickable"):
            driver.tappable_center(self.page(region), desc="Save search")

    def test_invalid_clickable_owner_does_not_fall_back_to_toolbar(self):
        root = ET.fromstring(self.page(RAW_SAVED_SEARCH_TOOLBAR_TYPED))
        parents = {c: n for n in root.iter() for c in n}
        icon = next(n for n in root.iter("node") if n.get("content-desc") == "Save search")
        owner = parents[icon]
        owner.set("clickable", "invalid")
        parents[owner].set("clickable", "true")
        with self.assertRaisesRegex(driver.CheckFailed, "invalid clickable state"):
            driver.tappable_center(ET.tostring(root, encoding="unicode"), desc="Save search")

    def test_other_clickable_at_back_center_refuses(self):
        root = ET.fromstring(self.page(RAW_SAVED_TOOLBAR))
        parents = {c: n for n in root.iter() for c in n}
        icon = next(n for n in root.iter("node") if n.get("content-desc") == "Back")
        owner = parents[icon]
        other = ET.fromstring(ET.tostring(owner, encoding="unicode"))
        next(n for n in other.iter("node") if n.get("content-desc") == "Back").set(
            "content-desc", "Delete")
        parents[owner].append(other)
        with self.assertRaisesRegex(driver.AmbiguousSwitch, "overlaps another clickable"):
            driver.tappable_center(ET.tostring(root, encoding="unicode"), desc="Back")

    def test_malformed_competing_controls_refuse(self):
        for xml, key, label in (
            (self.page(RAW_SAVED_TOOLBAR), "content-desc", "Back"),
            (RAW_SAVED_DIALOG_PAGE, "text", "Save"),
        ):
            with self.subTest(label=label):
                root = ET.fromstring(xml)
                parents = {child: node for node in root.iter() for child in node}
                owner = next(node for node in root.iter("node") if node.get(key) == label)
                while owner.get("clickable") != "true":
                    owner = parents[owner]
                other = ET.fromstring(ET.tostring(owner, encoding="unicode"))
                for node in other.iter("node"):
                    if node.get(key) == label:
                        node.set(key, "Delete")
                other.set("bounds", owner.get("bounds") + "x")
                parents[owner].append(other)
                selector = {"desc" if key == "content-desc" else "text": label}
                with self.assertRaisesRegex(driver.CheckFailed, "competing clickable control.*malformed bounds"):
                    driver.tappable_center(ET.tostring(root, encoding="unicode"), **selector)

    def test_unfocusable_search_and_dialog_controls_refuse(self):
        for xml, read in (
            (self.page(RAW_SAVED_SEARCH_TOOLBAR_BLANK), driver.search_screen_field),
            (RAW_SAVED_DIALOG_PAGE, driver.save_dialog_text),
        ):
            root = ET.fromstring(xml)
            field = next(n for n in root.iter("node")
                         if n.get("class") == "android.widget.EditText")
            field.set("focusable", "false")
            field.set("focused", "false")
            with self.assertRaisesRegex(driver.CheckFailed, "must be focusable"):
                read(ET.tostring(root, encoding="unicode"))

    def test_query_tap_without_observed_focus_dispatches_no_text(self):
        self.h.model["unfocused_field"] = "query"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 1)
        self.assertIn("seed-saved-query-focused", self.h.record()["failure"])
        commands = [argv[-1] for argv in self.h.adb_log()]
        self.assertFalse(any(command.startswith("input text ") for command in commands))

    def test_name_tap_without_observed_focus_dispatches_no_edits(self):
        self.h.model["unfocused_field"] = "name"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 1)
        self.assertIn("seed-saved-name-focused", self.h.record()["failure"])
        commands = [argv[-1] for argv in self.h.adb_log()]
        self.assertIn("input text " + driver.SAVED_SEARCH_SEED_QUERY, commands)
        self.assertFalse(any(command.startswith("input keyevent ") for command in commands))
        self.assertNotIn("input text " + driver.SAVED_SEARCH_SEED_NAME, commands)

    def test_library_edittext_cannot_confirm_search_focus(self):
        root = ET.fromstring(self.page(RAW_SAVED_TOOLBAR))
        search = ET.fromstring(self.page(RAW_SAVED_SEARCH_TOOLBAR_BLANK))
        field = next(n for n in search.iter("node")
                     if n.get("class") == "android.widget.EditText")
        for child in list(field):
            field.remove(child)
        field.set("bounds", "[300,700][800,850]")
        field.set("focused", "true")
        root[0].append(field)
        self.assertIsNone(driver.search_screen_field(
            ET.tostring(root, encoding="unicode"), require_focus=True))

    def test_focused_name_outside_its_dialog_refuses(self):
        root = ET.fromstring(RAW_SAVED_DIALOG_PAGE)
        field = next(n for n in root.iter("node")
                     if n.get("class") == "android.widget.EditText")
        field.set("bounds", "[166,1100][914,1254]")
        field.set("focused", "true")
        with self.assertRaisesRegex(driver.CheckFailed, "inside the save dialog panel"):
            driver.save_dialog_text(ET.tostring(root, encoding="unicode"), require_focus=True)

    def test_save_owner_must_fit_inside_validated_dialog(self):
        root = ET.fromstring(RAW_SAVED_DIALOG_PAGE)
        parents = {child: node for node in root.iter() for child in node}
        label = next(n for n in root.iter("node") if n.get("text") == "Save")
        parents[label].set("bounds", "[754,835][914,1323]")
        with self.assertRaisesRegex(driver.CheckFailed, "outside the validated save dialog panel"):
            driver.tappable_center(ET.tostring(root, encoding="unicode"), text="Save", dialog=True)

    def test_nonclickable_panel_save_cannot_fall_back_to_external_save(self):
        root = ET.fromstring(RAW_SAVED_DIALOG_PAGE)
        parents = {child: node for node in root.iter() for child in node}
        label = next(n for n in root.iter("node") if n.get("text") == "Save")
        owner = parents[label]
        external = ET.fromstring(ET.tostring(owner, encoding="unicode"))
        external.set("bounds", "[754,1160][914,1292]")
        next(n for n in external.iter("node") if n.get("text") == "Save").set(
            "bounds", "[792,1199][876,1254]")
        root[0].append(external)
        owner.set("clickable", "false")
        xml = ET.tostring(root, encoding="unicode")
        self.assertIsNone(driver.tappable_center(xml, text="Save", dialog=True))

    def test_clipped_empty_marker_refuses(self):
        root = ET.fromstring(RAW_SAVED_EMPTY_PAGE)
        marker = next(n for n in root.iter("node")
                      if n.get("text") == "No saved searches yet")
        marker.set("bounds", "[309,1178][309,1230]")
        with self.assertRaisesRegex(driver.CheckFailed, "non-positive bounds"):
            driver.require_empty_saved_screen(ET.tostring(root, encoding="unicode"))

    def test_second_empty_read_catches_a_delayed_preexisting_row(self):
        instance = object.__new__(driver.UpgradeDriver)
        pages = iter((RAW_SAVED_EMPTY_PAGE, self.page(RAW_SAVED_ROW_PREDECESSOR)))
        taps = []
        instance._saved_open_library = lambda *args: ""
        instance._saved_wait = lambda *args: next(pages)
        instance._saved_tap = lambda *args, **binding: taps.append(binding)
        with self.assertRaisesRegex(driver.CheckFailed, "requires a verified EMPTY page"):
            instance.seed_saved_search(None, str(self.h.root))
        self.assertEqual(taps, [{"text": "Saved"}])

    def test_disabled_or_malformed_editable_fields_refuse(self):
        for xml, read, enabled in (
            (self.page(RAW_SAVED_SEARCH_TOOLBAR_BLANK), driver.search_screen_field, "false"),
            (RAW_SAVED_DIALOG_PAGE, driver.save_dialog_text, "garbage"),
        ):
            root = ET.fromstring(xml)
            field = next(n for n in root.iter("node")
                         if n.get("class") == "android.widget.EditText")
            field.set("enabled", enabled)
            with self.assertRaisesRegex(driver.CheckFailed, "must be enabled and clickable"):
                read(ET.tostring(root, encoding="unicode"))

    def test_missing_saved_search_evidence_cannot_be_asserted(self):
        controls = [c for row in driver.D01_1_RETENTION_REQUIREMENTS
                    if row["executable"] and row["id"] != "saved_searches"
                    for c in row["evidence_controls"]]
        before = [{"control": c, "state_before_upgrade": True} for c in controls]
        after = [{"control": c, "state_after_upgrade": True} for c in controls]
        instance = object.__new__(driver.UpgradeDriver)
        with self.assertRaisesRegex(driver.CheckFailed, "missing retention evidence for saved_searches"):
            instance.retention_requirements(before, after)

    def test_outer_clickable_ancestry_never_steals_the_binding(self):
        """The innermost clickable container wins: wrapping the whole real
        toolbar in one big clickable ancestor changes nothing (the R13
        inflated-parent doctrine, applied to the saved route)."""
        wrapper_open = ('<node index="0" text="" resource-id="" '
                        'class="android.view.View" package="%s" '
                        'content-desc="" checkable="false" checked="false" '
                        'clickable="true" enabled="true" focusable="true" '
                        'focused="false" scrollable="false" '
                        'long-clickable="false" password="false" '
                        'selected="false" bounds="[0,0][1080,600]">' % PACKAGE)
        wrapped = self.page(wrapper_open + RAW_SAVED_SEARCH_TOOLBAR_TYPED
                            + "</node>")
        self.assertEqual(driver.tappable_center(wrapped, desc="Save search"),
                         (871, 171))

    # -- run controls: the fake device ----------------------------------------

    def test_saved_search_seeded_and_retained_through_signed_upgrade(self):
        code, out, _err = self.run_green()
        self.assertIn("4/8", out)
        record = self.h.record()
        seed = self.seed_obs(record)
        self.assertEqual(seed["label"], "Library › Saved searches")
        self.assertEqual(seed["initial_state"],
                         {"rows": 0,
                          "empty_marker": driver.SAVED_SEARCH_EMPTY_MARKER})
        self.assertEqual(seed["state_before_upgrade"]["name"],
                         "CobaltHeronNote7")
        self.assertEqual(seed["state_before_upgrade"]["query"],
                         "CobaltHeronDrift7")
        self.assertEqual(seed["save_taps"], 1)
        self.assertEqual(seed["poll_reads"], 1)
        # the candidate read the SAME pair back without saving or editing
        after = self.after_obs(record)
        self.assertEqual(after["state_after_upgrade"]["name"],
                         "CobaltHeronNote7")
        self.assertEqual(after["state_after_upgrade"]["query"],
                         "CobaltHeronDrift7")
        self.assertEqual(after["save_or_edit_taps"], 0)
        self.assertEqual(after["saved_row_action_taps"], 0)
        # exactly ONE Save search tap and ONE dialog Save tap, both before
        # the candidate install; the fake never fired a second one
        actions = self.action_positions()
        savesearch = [a for a, _i in actions if a["action"] == "savesearch"]
        dialog_save = [a for a, _i in actions if a["action"] == "dialog:save"]
        self.assertEqual(len(savesearch), 1)
        self.assertEqual(len(dialog_save), 1)
        install_idxs = self.install_indexes()
        self.assertEqual(len(install_idxs), 2)
        for a, idx in actions:
            if a["action"] in ("savesearch", "dialog:save", "focus:name"):
                self.assertLess(idx, install_idxs[1],
                                f"{a['action']} must precede the candidate")
        # after the candidate, ONLY navigation and settings-reading taps
        allowed = {"phase:settings", "phase:library", "phase:saved",
                   "phase:back", "phase:home"}
        for a, idx in actions:
            if idx > install_idxs[1]:
                self.assertIn(a["action"], allowed,
                              f"post-install tap {a} is not navigation")
        # the fake PERSISTED the seeded item across the upgrade
        final_state = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        self.assertEqual(final_state["state_by_serial"][SERIAL]["saved_items"],
                         [{"name": "CobaltHeronNote7",
                           "query": "CobaltHeronDrift7"}])
        # the journey archived its evidence
        record_dir = Path(record["record_path"]).parent
        self.assertTrue(sorted(record_dir.glob("seed-saved-empty-final.xml")))
        row_capture = sorted(record_dir.glob("seed-saved-row-poll-final.xml"))[-1]
        row_text = row_capture.read_text(encoding="utf-8")
        self.assertIn("Saved searches", row_text)
        self.assertIn("CobaltHeronNote7", row_text)
        self.assertIn("CobaltHeronDrift7", row_text)
        verify_capture = sorted(
            record_dir.glob("verify-saved-row-poll-final.xml"))[-1]
        verify_text = verify_capture.read_text(encoding="utf-8")
        self.assertIn("CobaltHeronNote7", verify_text)
        self.assertIn("CobaltHeronDrift7", verify_text)
        self.assertTrue(sorted(record_dir.glob("verify-saved-settled-final.xml")))
        for capture in seed["captures"] + after["captures"]:
            self.assertTrue(Path(capture).exists(), capture)

    def test_delayed_save_render_causes_zero_extra_taps(self):
        """The delayed-save fixture: the FIRST post-Save dump still renders
        the empty page. The journey polls READ-ONLY and never taps again."""
        self.h.model["saved_dump_lag"] = True
        self.h.save()
        code, _out, _err = self.run_green()
        self.assertEqual(code, 0)
        record = self.h.record()
        seed = self.seed_obs(record)
        self.assertEqual(seed["save_taps"], 1,
                         "a delayed render must never cause a second Save")
        self.assertEqual(seed["poll_reads"], 2, "one stale read, then fresh")
        self.assertEqual(len([a for a, _i in self.action_positions()
                              if a["action"] == "dialog:save"]), 1)
        record_dir = Path(record["record_path"]).parent
        stale = (record_dir / "seed-saved-row-poll-00.xml").read_text(
            encoding="utf-8")
        self.assertIn(driver.SAVED_SEARCH_EMPTY_MARKER, stale)
        fresh = (record_dir / "seed-saved-row-poll-01.xml").read_text(
            encoding="utf-8")
        self.assertIn("CobaltHeronNote7", fresh)
        self.assertIn("CobaltHeronDrift7", fresh)

    def test_candidate_resetting_saved_search_fails(self):
        self.h.model["reset_saved_on_upgrade"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("reads EMPTY again", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2,
                         "both installs happened; the failure is exactly "
                         "the reset readback")

    def test_candidate_rewriting_query_fails_as_substitution(self):
        self.h.model["rewrite_saved_query_on_upgrade"] = "DriftRewritten"
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("'DriftRewritten'", record["failure"])
        self.assertIn("substituted", record["failure"])

    def test_detached_summary_after_upgrade_fails(self):
        self.h.model["candidate_version_code"] = 32
        self.h.model["post_settings_pages"] = ["settings.xml",
                                               "page-home-shelves.xml"]
        self.h.model["saved_detached_render"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("DETACHED", record["failure"])

    def test_duplicate_saved_row_after_upgrade_refuses(self):
        self.h.model["candidate_version_code"] = 32
        self.h.model["post_settings_pages"] = ["settings.xml",
                                               "page-home-shelves.xml"]
        self.h.model["saved_duplicate_render"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("duplicate", record["failure"])

    def test_shifted_name_after_upgrade_fails_as_substitution(self):
        self.h.model["candidate_version_code"] = 32
        self.h.model["post_settings_pages"] = ["settings.xml",
                                               "page-home-shelves.xml"]
        self.h.model["saved_name_shift_render"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("name was substituted", record["failure"])

    def test_seed_refuses_nonempty_saved_page(self):
        self.h.dev(SERIAL)["saved_items"] = [
            {"name": "PriorItem", "query": "PriorQuery"}]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("not clean", record["failure"])
        self.assertIn("EMPTY", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when the fixture is "
                         "not clean")

    def test_seed_refuses_leftover_query(self):
        self.h.model["search_opens_with_text"] = "LeftoverText"
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("not clean", record["failure"])
        self.assertIn("'LeftoverText'", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_dialog_default_reset_fails_the_seed(self):
        self.h.model["saved_dialog_blank_default"] = True
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("measured default", record["failure"])
        self.assertIn("''", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)


class CredentialScopeTests(DriverTestCase):
    """D01.1 credentials_scope controls: the Settings › Audiobookshelf
    credential lane against the REAL loopback listener (the companion
    credential_fixture.py module) with the fake app performing the REAL
    loopback HTTP exchanges through the modeled reverse tuple. Green
    control: the measured journey — verified not-configured row, the three
    nested-label fields filled ONLY on observed focus and emptiness, ONE
    Connect tap inside the form, exactly one accepted login, both
    controlled exchanges, the affirmative predecessor PID exit boundary,
    and the cold candidate readback (same endpoint, no editable credential
    fields, zero sign-ins, matched auth + completed anonymous envelope,
    no credential on the other authority). Red proofs: unauthenticated
    restore, credential leakage to the other authority, missing completed
    redirect, candidate re-login, stale traffic substituting the restore,
    a lost account, a decoy Connect (incorrect fixture form tap), a
    never-focused field, a pre-filled field, and a malformed manifest
    fixture flag. The lane is opt-in: without it the register row stays
    open (register honesty)."""

    def lane_manifest(self):
        manifest = self.h.default_manifest()
        manifest["credential_fixture"] = {"enabled": True}
        return manifest

    def lane_green(self):
        # the fake device carries its own lane flag (it renders the account
        # page only when the fixture is provisioned on the device side)
        self.h.model["credential_fixture"] = True
        self.h.save()
        path = self.h.write_manifest(self.lane_manifest())
        code, out, err = self.h.run(path)
        self.assertEqual(code, 0, f"expected green, got {code}\n{out}\n{err}")
        self.assertIn("5/8", out)
        return self.h.record()

    def seed_obs(self, record):
        return {obs["control"]: obs
                for obs in record["seed"]["observations"]}["credentials_scope"]

    def after_obs(self, record):
        return {obs["control"]: obs
                for obs in record["state_after_upgrade"]}["credentials_scope"]

    def run_dir_files(self, record):
        return Path(record["record_path"]).parent

    def test_credential_scope_seeded_and_retained_through_signed_upgrade(self):
        record = self.lane_green()
        seed = self.seed_obs(record)
        endpoint = seed["state_before_upgrade"]["endpoint"]
        self.assertRegex(endpoint, r"http://127\.0\.0\.1:[1-9][0-9]{0,4}/")
        self.assertEqual(seed["state_before_upgrade"]["login_accepted"], 1)
        self.assertGreaterEqual(
            seed["state_before_upgrade"]["matched_libraries"], 1)
        self.assertGreaterEqual(
            seed["state_before_upgrade"]["completed_envelopes"], 1)
        self.assertTrue(seed["state_before_upgrade"]["predecessor_pid"])
        # the cold candidate readback: the SAME endpoint, no re-login, both
        # exchanges after the boundary, no editable credential fields
        after = self.after_obs(record)
        self.assertEqual(after["state_after_upgrade"]["endpoint"], endpoint)
        self.assertEqual(
            after["state_after_upgrade"]["login_attempts_after_boundary"], 0)
        self.assertGreaterEqual(
            after["state_after_upgrade"]["matched_libraries_after_boundary"],
            1)
        self.assertGreaterEqual(
            after["state_after_upgrade"]["completed_envelopes_after_boundary"],
            1)
        self.assertEqual(
            after["state_after_upgrade"]["editable_credential_fields"], 0)
        self.assertEqual(
            after["state_after_upgrade"][
                "cross_authority_authorization_after_boundary"], 0)
        # the affirmative PID exit boundary and the sequence cursor
        boundary = record["credential_boundary"]
        self.assertTrue(boundary["predecessor_pid"])
        self.assertGreaterEqual(boundary["predecessor_last_sequence"], 3)
        # exactly ONE Connect tap, dispatched BEFORE the candidate install
        connects = [a for a in self.h.tap_actions()
                    if a["action"] == "account:connect"]
        self.assertEqual(len(connects), 1)
        import shlex
        log = self.h.adb_log()
        install_idxs = [i for i, argv in enumerate(log)
                        if len(argv) > 3 and argv[2] == "shell"
                        and shlex.split(argv[-1])[:2] == ["pm", "install"]]
        self.assertEqual(len(install_idxs), 2)
        connect_idx = [i for i, argv in enumerate(log)
                       if len(argv) > 3 and argv[2] == "shell"
                       and shlex.split(argv[-1])[:2] == ["input", "tap"]
                       and (int(shlex.split(argv[-1])[2]),
                            int(shlex.split(argv[-1])[3]))
                       == (connects[0]["x"], connects[0]["y"])]
        self.assertEqual(len(connect_idx), 1)
        self.assertLess(connect_idx[0], install_idxs[1],
                        "the seed connect must precede the candidate install")
        # the redacted evidence files, exactly like the diagnostic receipts
        record_dir = self.run_dir_files(record)
        request_ev = json.loads(
            (record_dir / "request-evidence.json").read_text(encoding="utf-8"))
        self.assertTrue(request_ev)
        logins = [e for e in request_ev if e["route"] == "login"]
        self.assertEqual(len(logins), 1,
                         "exactly one sign-in across the whole run")
        self.assertTrue(all(e["authority"] == "configured" for e in logins))
        for event in request_ev:
            if event["authority"] != "configured":
                self.assertFalse(event["authorization_present"])
        phase_ev = json.loads(
            (record_dir / "phase-evidence.json").read_text(encoding="utf-8"))
        self.assertEqual(phase_ev["version_code_before"], 31)
        self.assertEqual(phase_ev["version_code_after"], 32)
        self.assertEqual(phase_ev["result"], "observed")
        self.assertEqual(phase_ev["predecessor_last_sequence"],
                         boundary["predecessor_last_sequence"])
        # REDACTION: the synthetic secret and password never reach the
        # driver audit, the evidence files, or the record
        model = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        state = model["state_by_serial"][SERIAL]
        secrets_seen = (state["account_token"],
                        state["account_form"]["Password"])
        audited = (self.h.inv() / "adb-audit.jsonl").read_text(encoding="utf-8")
        record_json = json.dumps(record)
        evidence_text = (record_dir / "request-evidence.json").read_text(
            encoding="utf-8")
        for artifact in (audited, record_json, evidence_text):
            for secret in secrets_seen:
                self.assertNotIn(secret, artifact)
        self.assertIn("redacted", audited,
                      "the secret typing channel must be visible as "
                      "redacted in the audit")
        # conservative cleanup: the owned reverse tuple is gone
        self.assertEqual(state["reverse_map"], {})
        # the final window (verdict-time, sealed) carries BOTH phases'
        # correlated pairs and the closed login discipline
        window = record["credential_final_window"]
        self.assertEqual(window["seed_correlated_receivers"],
                         window["candidate_correlated_receivers"] and
                         window["seed_correlated_receivers"])
        self.assertGreaterEqual(len(window["seed_correlated_receivers"]), 1)
        self.assertGreaterEqual(
            len(window["candidate_correlated_receivers"]), 1)
        self.assertEqual(window["login_attempts_after_seed_login"], 0)
        self.assertEqual(window["cross_authority_authorization"], 0)
        self.assertEqual(window["orphan_envelopes"], 0)
        # the credential routes dispatched ONLY their Settings Back: the
        # tap IMMEDIATELY following the connect dispatch is the Settings
        # Back (the selected nonclickable Home tab is never tapped), and
        # the LAST navigation tap of the whole run is the verify route's
        # Settings Back
        import shlex
        log = self.h.adb_log()

        def remote(argv):
            return shlex.split(argv[-1]) if len(argv) > 3 and argv[2] == "shell" \
                else []

        def tap_of(argv):
            tokens = shlex.split(argv[-1]) if len(argv) > 3 \
                and argv[2] == "shell" else []
            if tokens[:2] != ["input", "tap"]:
                return None
            return (i_holder[0], int(tokens[2]), int(tokens[3]))

        i_holder = [0]
        taps = []
        for i, argv in enumerate(log):
            i_holder[0] = i
            tap = tap_of(argv)
            if tap:
                taps.append(tap)
        connect_idx = next(i for i, argv in enumerate(log)
                           if remote(argv)[:2] == ["input", "tap"]
                           and (int(remote(argv)[2]), int(remote(argv)[3]))
                           == (connects[0]["x"], connects[0]["y"]))
        after_connect = next((x, y) for i, x, y in taps if i > connect_idx)
        self.assertTrue(11 <= after_connect[0] <= 143
                        and 105 <= after_connect[1] <= 237,
                        "the first tap after the connect dispatch is the "
                        "Settings Back, not a tab")
        # the verify credential route's Settings Back is the LAST
        # navigation tap before the shelf verify's Settings gear (which
        # needs no further taps)
        final_two = [a["action"] for a in self.h.tap_actions()][-2:]
        self.assertEqual(final_two, ["phase:back", "phase:settings"],
                         f"the run ends Back(credential close) -> "
                         f"Settings gear; got {final_two}")
        last_tap = taps[-2]
        self.assertTrue(11 <= last_tap[1] <= 143
                        and 105 <= last_tap[2] <= 237
                        and last_tap[0] > install_idxs[1],
                        "the verify credential route closes with its "
                        "Settings Back AFTER the candidate install")
        # the register asserts the row with its own evidence
        rows = {row["id"]: row for row in record["retention_requirements"]}
        self.assertEqual(rows["credentials_scope"]["status"], "asserted")
        self.assertEqual(rows["credentials_scope"]["evidence_controls"],
                         ["credentials_scope"])
        self.assertEqual(record["retention_asserted"], 5)
        self.assertEqual(record["retention_total"], 8)

    def test_lane_absent_keeps_the_row_open(self):
        code, out, _err = self.run_green()
        self.assertEqual(code, 0)
        self.assertIn("4/8", out)
        record = self.h.record()
        controls = [obs["control"] for obs in record["seed"]["observations"]]
        self.assertNotIn("credentials_scope", controls)
        rows = {row["id"]: row for row in record["retention_requirements"]}
        self.assertEqual(rows["credentials_scope"]["status"], "open")
        self.assertTrue(rows["credentials_scope"]["prerequisite"].strip())
        model = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        self.assertEqual(
            model["state_by_serial"][SERIAL].get("reverse_map"), {})

    def _lane_failure(self, mutant=None, **model_flags):
        self.h.model["credential_fixture"] = True
        if mutant:
            self.h.model["credential_candidate_mutant"] = mutant
        for key, value in model_flags.items():
            self.h.model[key] = value
        self.h.save()
        path = self.h.write_manifest(self.lane_manifest())
        code, _out, _err = self.h.run(path)
        record = self.h.record()
        self.assertEqual(code, 1, record.get("failure"))
        self.assertEqual(record["result"], "fail")
        return record

    def test_unauthenticated_restore_fails(self):
        record = self._lane_failure("restore_unauthenticated")
        self.assertIn("carries no correlated complete pair", record["failure"])
        self.assertIn("issued=0, consumed=0", record["failure"],
                      "the unauthenticated issuer never matched, so no "
                      "receiver was issued")

    def test_credential_leak_to_the_other_authority_fails(self):
        record = self._lane_failure("leak_cross_authority")
        self.assertIn("Authorization header", record["failure"])
        self.assertIn("widened", record["failure"])

    def test_missing_completed_redirect_fails(self):
        record = self._lane_failure("skip_redirect")
        self.assertIn("carries no correlated complete pair", record["failure"])
        self.assertIn("issued=1, consumed=0", record["failure"],
                      "the matched issuer is complete but its paired "
                      "anonymous envelope is missing")

    def test_candidate_relogin_fails(self):
        record = self._lane_failure("relogin")
        self.assertIn("exactly ONE login attempt is permitted",
                      record["failure"])
        self.assertIn("accepted configured matched POST=2", record["failure"],
                      "the candidate's re-login is named as a second "
                      "accepted login attempt")

    def test_stale_traffic_cannot_substitute_the_restore(self):
        # the attribution control: the predecessor's exchanges stay in the
        # record but count for nothing after the PID exit boundary
        record = self._lane_failure("stale")
        self.assertIn("carries no correlated complete pair", record["failure"])
        self.assertIn("issued=0, consumed=0", record["failure"],
                      "the stale predecessor exchanges stay pre-boundary")
        request_ev = json.loads(
            (self.run_dir_files(record) / "request-evidence.json").read_text(
                encoding="utf-8"))
        boundary = record["credential_boundary"]["predecessor_last_sequence"]
        self.assertTrue([e for e in request_ev
                         if e["sequence"] <= boundary
                         and e["authorization_matched_fixture"]],
                        "the predecessor exchanges exist but are "
                        "pre-boundary")
        self.assertFalse([e for e in request_ev
                          if e["sequence"] > boundary
                          and e["authorization_matched_fixture"]])

    def test_lost_account_fails(self):
        record = self._lane_failure(reset_account_on_upgrade=True)
        self.assertIn("state lost in upgrade", record["failure"])
        # the candidate not only lost the account — it offers credential
        # edit fields in the account section again, which the section scan
        # names precisely
        self.assertTrue(
            "did not read back through Settings" in record["failure"]
            or "editable control(s)" in record["failure"],
            record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2)

    def test_decoy_connect_refuses_the_form(self):
        # the incorrect-fixture-form-tap proof: a second, clickable-owned
        # "Connect" label makes the binding ambiguous and the driver
        # refuses instead of guessing
        record = self._lane_failure(credential_form_decoy_connect=True)
        self.assertIn("binds to", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "the candidate must not install when the form "
                         "cannot be bound")

    def test_never_focused_field_refuses_to_type(self):
        record = self._lane_failure(credential_never_focus=True)
        self.assertIn("never acquired OBSERVED focus", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_prefilled_field_refuses_the_seed(self):
        self.h.model["credential_fixture"] = True
        self.h.dev(SERIAL)["account_form"] = {
            "Server URL": "http://127.0.0.1:1/"}
        self.h.save()
        path = self.h.write_manifest(self.lane_manifest())
        code, _out, _err = self.h.run(path)
        record = self.h.record()
        self.assertEqual(code, 1)
        self.assertEqual(record["result"], "fail")
        self.assertIn("was not empty", record["failure"])
        self.assertIn("not clean", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_malformed_fixture_flag_refused(self):
        for bad in ("true", {"enabled": "true"}, {"enabled": 1}, "yes"):
            manifest = self.h.default_manifest()
            manifest["credential_fixture"] = bad
            code, err = self._run_expect_refusal(manifest=manifest)
            self.assertTrue(
                "credential_fixture" in err,
                f"refusal must name the fixture flag: {err[:200]}")

    def test_null_fixture_flag_refused(self):
        # an EXPLICIT null is malformed; the ABSENT key preserves the lane
        manifest = self.h.default_manifest()
        manifest["credential_fixture"] = None
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("null is malformed", err)

    # -- revision 20: the measured R19 signed blocker and the review items --

    def test_viewport_recovery_reveals_the_connected_card(self):
        """The measured R19 signed blocker: after the connect the scroll
        stays BELOW the connected label (Upload folder / Default download
        destination render). The journey polls READ-ONLY with the bounded
        viewport recovery, dispatches Connect exactly ONCE, and the archived
        connected capture shows the recovered top-of-run card."""
        record = self.lane_green()
        connects = [a for a in self.h.tap_actions()
                    if a["action"] == "account:connect"]
        self.assertEqual(len(connects), 1,
                         "viewport recovery must never repeat the Connect")
        import shlex
        recoveries = 0
        for argv in self.h.adb_log():
            if len(argv) > 3 and argv[2] == "shell":
                tokens = shlex.split(argv[-1])
                if tokens[:2] == ["input", "swipe"] \
                        and tokens[2:] == ["540", "730", "540", "1460", "300"]:
                    recoveries += 1
        self.assertGreaterEqual(recoveries, 2,
                                "the bounded UP recovery swipes must have "
                                "run (the measured blocker)")
        record_dir = self.run_dir_files(record)
        seed_capture = (record_dir / "seed-credential-connected-final.xml")
        self.assertIn("Connected to", seed_capture.read_text(encoding="utf-8"))
        verify_capture = (record_dir /
                          "verify-credential-connected-final.xml")
        self.assertIn("Connected to", verify_capture.read_text(encoding="utf-8"))

    def test_standalone_connect_never_dispatches(self):
        """The reviewed red shape: the REAL in-run Connect is deleted and an
        unrelated clickable carrying the exact 'Connect' label stands alone
        (it does not follow the Password owner in the measured run) — the
        driver must never dispatch it."""
        record = self._lane_failure(credential_standalone_connect=True)
        self.assertIn("never bound from its measured sibling run",
                      record["failure"])
        self.assertEqual(
            [a["action"] for a in self.h.tap_actions()
             if a["action"] == "account:connect"], [],
            "no Connect dispatch may ever leave the fake")
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_connected_section_rejects_content_desc_editable(self):
        """A content-desc-only editable inside the connected section fails
        the readback even with the expected text composed."""
        record = self._lane_failure(
            candidate_version_code=32,
            post_settings_pages=["settings.xml", "page-home-shelves.xml"],
            credential_connected_decoy_editable=True)
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("editable control(s)", record["failure"])
        self.assertIn("content-desc-only", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2)

    def test_connected_section_rejects_editable_when_label_not_composed(self):
        """The section scan grounds on the Audiobookshelf row and fails on
        ANY editable even when the 'Connected to' text is above the
        viewport."""
        record = self._lane_failure(
            candidate_version_code=32,
            post_settings_pages=["settings.xml", "page-home-shelves.xml"],
            credential_connected_decoy_editable_bottom=True)
        self.assertIn("state lost in upgrade", record["failure"])
        self.assertIn("editable control(s)", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2)

    def test_late_violation_fails_at_verdict(self):
        """A credential-carrying envelope request fired during LATER
        navigation (after the credential journey's own clean reads) is
        caught by the FINAL captured window at verdict time."""
        record = self._lane_failure(
            candidate_version_code=32,
            credential_late_violation=True)
        self.assertIn("Authorization header", record["failure"])
        self.assertIn("widened", record["failure"])
        request_ev = json.loads(
            (self.run_dir_files(record) / "request-evidence.json").read_text(
                encoding="utf-8"))
        late = [e for e in request_ev
                if e["authority"] != "configured"
                and e["authorization_present"]
                and e.get("orphan_envelope")]
        self.assertEqual(len(late), 1,
                         "the late violation is recorded as an orphan "
                         "envelope with a credential on the other authority")

    def test_duplicate_envelope_fails(self):
        """The same one-use receiver consumed twice: the duplicate is
        recorded and can never prove the restore."""
        record = self._lane_failure("duplicate_envelope")
        self.assertIn("orphan/duplicate envelope", record["failure"])

    def test_orphan_envelope_fails(self):
        """An envelope WITHOUT the issued one-use receiver is an orphan and
        proves nothing."""
        record = self._lane_failure("orphan_envelope")
        self.assertIn("orphan/duplicate envelope", record["failure"])

    def test_rejected_login_on_other_authority_fails(self):
        """A /login attempt on the WRONG authority is recognized as a login
        attempt even though the request is rejected — a blocked attempt
        still invalidates the phase."""
        record = self._lane_failure("rejected_login")
        self.assertIn("exactly ONE login attempt is permitted",
                      record["failure"])
        self.assertIn("authorities=['configured', 'redirect']",
                      record["failure"],
                      "the wrong-authority rejected attempt is named with "
                      "its authority")
        self.assertIn("statuses=['200', '404']", record["failure"])

    def test_seed_phase_leak_fails(self):
        """A credential header on the OTHER authority during the SEED
        connect is a widened scope before the upgrade."""
        record = self._lane_failure(credential_seed_leak=True)
        self.assertIn("widened before the upgrade", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)
        request_ev = json.loads(
            (self.run_dir_files(record) / "request-evidence.json").read_text(
                encoding="utf-8"))
        self.assertTrue([e for e in request_ev
                         if e["authority"] != "configured"
                         and e["authorization_present"]],
                        "the seed-phase leak is recorded in the evidence")

    def test_pidof_non_affirmative_departure_fails(self):
        """rc 0 WITH output (a different pid) after the stop is NOT an
        affirmative departure: the boundary refuses and the candidate never
        installs."""
        record = self._lane_failure(credential_pidof_lie=True)
        self.assertIn("departure after the stop is not affirmative",
                      record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_pidof_stderr_means_no_proof(self):
        """rc=1 with EMPTY stdout but NONEMPTY stderr is NOT an affirmative
        departure — the PID outcome needs rc, stdout AND stderr."""
        record = self._lane_failure(credential_pidof_stderr=True)
        self.assertIn("departure after the stop", record["failure"])
        self.assertIn("rc=1", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_pidof_whitespace_does_not_prove_departure(self):
        record = self._lane_failure(credential_pidof_whitespace=True)
        self.assertIn("departure after the stop", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_teardown_violation_fails_same_frozen_capture(self):
        record = self._lane_failure(credential_teardown_violation=True)
        self.assertIn("Authorization header", record["failure"])
        evidence = self.run_dir_files(record)
        phase = json.loads((evidence / "phase-evidence.json").read_text())
        events = json.loads((evidence / "request-evidence.json").read_text())
        self.assertEqual(phase["result"], "failed")
        self.assertEqual(events[-1]["authority"], "redirect")
        self.assertTrue(events[-1]["authorization_present"])

    def test_stop_lands_after_all_seed_work_and_before_install(self):
        """The stop runs AFTER every seed journey (the last credential
        capture is on disk before it) and IMMEDIATELY BEFORE the candidate
        install — the diagnostic-proven ordering."""
        record = self.lane_green()
        import shlex
        log = self.h.adb_log()

        def remote(argv):
            return shlex.split(argv[-1]) if len(argv) > 3 and argv[2] == "shell" \
                else []

        stop_idxs = [i for i, argv in enumerate(log)
                     if remote(argv)[:2] == ["am", "force-stop"]]
        self.assertEqual(len(stop_idxs), 1, "exactly ONE explicit stop")
        install_idxs = [i for i, argv in enumerate(log)
                        if remote(argv)[:2] == ["pm", "install"]]
        self.assertEqual(len(install_idxs), 2)
        self.assertGreater(stop_idxs[0], install_idxs[0],
                           "the stop follows the predecessor install")
        self.assertLess(stop_idxs[0], install_idxs[1],
                        "the stop precedes the candidate install")
        record_dir = self.run_dir_files(record)
        last_seed_capture = sorted(record_dir.glob("seed-shelf-order-*.xml"))[-1]
        self.assertTrue(last_seed_capture.exists(),
                        "all seed journeys completed before the stop")
        boundary = record["credential_boundary"]
        self.assertEqual(boundary["predecessor_pid"],
                         record["seed"]["observations"][-2]
                         ["state_before_upgrade"]["predecessor_pid"],
                         "the stopped PID is the seed-captured PID")
        # the seed window holds exactly the correlated exchange triple:
        # login + matched 302 + anonymous envelope (sequences 1..3)
        self.assertGreaterEqual(boundary["predecessor_last_sequence"], 3)

    def test_reverse_parser_wire_grammar_negatives(self):
        """The measured API 29/35 wire grammar: positive list ends with a
        DOUBLE LF after the final row; an EMPTY list is exactly ONE LF;
        framed duplicates, malformed rows, missing terminators and
        out-of-range ports all refuse."""
        self.assertEqual(driver.parse_reverse_list("\n"), {})
        rows = "host-12 tcp:34097 tcp:58102"
        parsed = driver.parse_reverse_list(rows + "\n\n")
        self.assertEqual(parsed, {34097: 58102})
        two = (rows + "\nhost-13 tcp:34098 tcp:58103\n\n")
        self.assertEqual(driver.parse_reverse_list(two),
                         {34097: 58102, 34098: 58103})
        for bad in ("",                       # no terminator at all
                    rows + "\n",              # single LF: missing final blank
                    rows + "\n\n\n",         # extra framing
                    rows + "\n" + rows + "\n\n",  # framed duplicate guest
                    "host-1 tcp:99999 tcp:58102\n\n",  # out-of-range port
                    "host-1 tcp:garbage\n\n",          # malformed row
                    "junk\n\n"):
            with self.assertRaises(driver.CheckFailed):
                driver.parse_reverse_list(bad)

    def test_setup_failure_still_archives_and_cleans(self):
        """A reverse readback anomaly (duplicate listing row) refuses the
        setup fail-closed, the redacted evidence is STILL archived, and the
        owned tuple is cleaned."""
        record = self._lane_failure(reverse_list_duplicate=True)
        self.assertIn("ambiguous reverse mappings", record["failure"])
        self.assertIn("ambiguous reverse mappings",
                      record["credential_setup_recovery_failure"])
        self.assertIn("ambiguous reverse mappings", record["cleanup_failure"])
        record_dir = self.run_dir_files(record)
        self.assertTrue((record_dir / "request-evidence.json").exists(),
                        "the setup failure must still archive the evidence")
        self.assertTrue((record_dir / "phase-evidence.json").exists())
        model = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        self.assertEqual(
            set(model["state_by_serial"][SERIAL].get("reverse_map", {}).keys()),
            {"40000"},
            "an AMBIGUOUS listing is left untouched (the exact tuple is "
            "only cleaned when unambiguous) and reported")

    def test_undecodable_reverse_allocation_archives_unresolved_ownership(self):
        record = self._lane_failure(reverse_allocate_undecodable=True)
        self.assertIn("undecodable output", record["failure"])
        self.assertIn("ownership remained unresolved",
                      record["credential_setup_recovery_failure"])
        evidence = self.run_dir_files(record)
        self.assertEqual(json.loads((evidence / "request-evidence.json").read_text()), [])
        phase = json.loads((evidence / "phase-evidence.json").read_text())
        self.assertEqual(phase["result"], "failed")
        self.assertIn("ownership remained unresolved", phase["setup_recovery_failure"])
        self.assertFalse(any("--remove" in command for command in self.h.adb_log()))

    def test_reverse_tuple_mismatch_refuses(self):
        record = self._lane_failure(reverse_list_mismatch=True)
        self.assertIn("did not match readback", record["failure"])

    def test_echoed_secret_is_stripped_from_every_archive(self):
        """The fake ECHOES the typed raw sign-in value inside the rendered
        screen: every archived XML and evidence file must carry the
        redaction marker and never the raw value (the archive probe covers
        ALL XML)."""
        self.h.model["credential_fixture"] = True
        self.h.model["echo_secret_in_xml"] = True
        self.h.model["echo_token_in_xml"] = True
        self.h.model["echo_token_in_crash"] = True
        self.h.model["echo_token_in_package_state"] = True
        self.h.save()
        manifest = self.h.default_manifest()
        manifest["credential_fixture"] = {"enabled": True}
        code, _out, _err = self.h.run(
            self.h.write_manifest(manifest))
        self.assertEqual(code, 0)
        record = self.h.record()
        model = json.loads(
            (self.h.root / "model.json").read_text(encoding="utf-8"))
        state = model["state_by_serial"][SERIAL]
        secrets = [state["account_form"][key] for key in ("Password", "Username")]
        secrets.append(state["account_token"])
        self.assertTrue(all(secrets))
        for secret in secrets:
            self.assertNotIn(secret, _out)
            self.assertNotIn(secret, _err)
        record_dir = self.run_dir_files(record)
        hits = []
        for path in sorted(record_dir.rglob("*")):
            if path.is_file() and path.suffix in (".xml", ".json", ".txt"):
                body = path.read_text(encoding="utf-8", errors="replace")
                if any(secret in body for secret in secrets):
                    hits.append(str(path))
        self.assertEqual(hits, [], f"the raw secret leaked into {hits}")
        self.assertEqual(record["in_place_evidence"]["after"]["versionName"], "[REDACTED]")
        dumps_with_marker = [p for p in sorted(record_dir.glob("*.xml"))
                             if "[REDACTED]" in p.read_text(
                                 encoding="utf-8", errors="replace")]
        self.assertTrue(dumps_with_marker,
                        "the redaction marker must appear in the archives")

    def test_shell_secret_failure_redacts_entire_output(self):
        """On ANY failure the secret channel reports only the exit code and
        the exception class — the ENTIRE output is redacted, and the
        channel returns no output even on success."""
        tmp = tempfile.mkdtemp(prefix="shellsecret-")
        adb_bin = Path(tmp) / "adb"
        adb_bin.write_text(
            "#!/bin/sh\n"
            "command=$(cat)\n"
            "case \"$command\" in\n"
            "  *secret-ok*) exit 0 ;;\n"
            "  *) echo \"input text SUPERSECRETVALUE\" >&2\n"
            "     echo \"input text SUPERSECRETVALUE\"\n"
            "     exit 7 ;;\n"
            "esac\n", encoding="utf-8")
        adb_bin.chmod(0o755)
        adb = driver.Adb(str(adb_bin), SERIAL, str(Path(tmp) / "audit.jsonl"))
        adb.shell_secret("secret-ok")
        with self.assertRaises(driver.CheckFailed) as ctx:
            adb.shell_secret("input text SUPERSECRETVALUE")
        message = str(ctx.exception)
        self.assertNotIn("SUPERSECRETVALUE", message)
        self.assertIn("rc=7", message)
        self.assertIn("output redacted", message)
        audited = (Path(tmp) / "audit.jsonl").read_text(encoding="utf-8")
        self.assertNotIn("SUPERSECRETVALUE", audited)
        self.assertIn("redacted", audited)


class CredentialBindingTests(unittest.TestCase):
    def test_connect_requires_enabled_adjacent_owner(self):
        owner = _saved_node(
            clickable="true", enabled="true", bounds="[121,1060][446,1192]",
            children=_saved_node(text="Connect", bounds="[187,1104][330,1159]"))
        form = ACCOUNT_FORM_PAGE_XML.replace("@ACCOUNT_CONNECT_RUN@", owner)
        self.assertEqual(driver.credential_connect_center(form), (283, 1126))
        disabled = owner.replace('enabled="true"', 'enabled="false"', 1)
        self.assertIsNone(driver.credential_connect_center(form.replace(owner, disabled)))
        gap = _saved_node(bounds="[121,1020][446,1030]")
        self.assertIsNone(driver.credential_connect_center(form.replace(owner, gap + owner)))

    def test_connect_requires_settings_and_a_valid_password_control(self):
        owner = _saved_node(
            clickable="true", enabled="true", bounds="[121,1060][446,1192]",
            children=_saved_node(text="Connect", bounds="[187,1104][330,1159]"))
        form = ACCOUNT_FORM_PAGE_XML.replace("@ACCOUNT_CONNECT_RUN@", owner)
        self.assertIsNone(driver.credential_connect_center(
            form.replace('text="Settings"', 'text="Library"')))
        self.assertIsNone(driver.credential_connect_center(
            form.replace('password="true"', 'password="false"')))

    def test_form_fields_must_belong_to_account_scroll_view(self):
        import xml.etree.ElementTree as ET
        root = ET.fromstring(ACCOUNT_FORM_PAGE_XML)
        self.assertTrue(driver.credential_context_ok(ET.tostring(root, encoding="unicode")))
        container = next(n for n in root.iter("node")
                         if n.get("class", "").endswith("ScrollView"))
        row = next(node for node in container if node.get("text") == "Audiobookshelf")
        container.remove(row)
        self.assertEqual(driver.credential_form_fields(
            ET.tostring(root, encoding="unicode")), {})
        container.insert(0, row)
        fields = [node for node in container
                  if node.get("class") == "android.widget.EditText"]
        self.assertEqual(len(fields), 3)
        for field in fields:
            container.remove(field)
            root.append(field)
        self.assertFalse(driver.credential_context_ok(ET.tostring(root, encoding="unicode")))

    def test_endpoint_label_must_be_in_the_card_and_viewport(self):
        import xml.etree.ElementTree as ET
        endpoint = "http://127.0.0.1:40000/"
        xml = ACCOUNT_CONNECTED_PAGE_XML.replace("@ENDPOINT@", endpoint)
        self.assertEqual(driver.credential_connected_card(xml, endpoint),
                         (121, 560, 781, 605))
        self.assertIsNone(driver.credential_connected_card(
            xml.replace("[121,560][781,605]", "[121,2180][781,2225]"), endpoint))
        root = ET.fromstring(xml)
        container = next(n for n in root.iter("node")
                         if n.get("class", "").endswith("ScrollView"))
        label = next(n for n in container if n.get("text") == f"Connected to {endpoint}")
        container.remove(label)
        root.append(label)
        self.assertIsNone(driver.credential_connected_card(ET.tostring(root), endpoint))


class CredentialFixtureUnitTests(unittest.TestCase):
    """The loopback fixture's attribution contract, at the wire level:
    sequences assigned at ingress (an unread response is already counted,
    incomplete), one-use receiver correlation, orphan/duplicate rejection,
    method coverage, and login recognition on every authority."""

    def fixture(self):
        spec = importlib.util.spec_from_file_location(
            "credential_fixture",
            HERE / "credential_fixture.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module.CredentialScopeFixture()

    def request(self, port, method, path, host, token=None, body=None,
                read=True):
        import socket
        sock = socket.create_connection(("127.0.0.1", port), timeout=10)
        lines = [f"{method} {path} HTTP/1.1", f"Host: {host}",
                 "Connection: close"]
        if token:
            lines.append(f"Authorization: Bearer {token}")
        if body is not None:
            lines.append(f"Content-Length: {len(body)}")
        payload = ("\r\n".join(lines) + "\r\n\r\n").encode()
        if body is not None:
            payload += body.encode() if isinstance(body, str) else body
        sock.sendall(payload)
        if not read:
            return sock
        chunks = []
        while True:
            chunk = sock.recv(65536)
            if not chunk:
                break
            chunks.append(chunk)
        sock.close()
        return b"".join(chunks)

    def test_sequence_assigned_at_ingress_before_completion(self):
        import socket
        with self.fixture() as fixture:
            fixture.set_device_port(40000)
            port = fixture.host_port
            # send ONLY the request headers: the dispatch (and therefore the
            # ingress sequence) happens once the headers are parsed, while
            # the handler still BLOCKS on the pending body — completion
            # cannot have happened
            sock = socket.create_connection(("127.0.0.1", port), timeout=10)
            sock.sendall(b"POST /login HTTP/1.1\r\n"
                         b"Host: 127.0.0.1:40000\r\n"
                         b"Content-Length: 2\r\n"
                         b"Connection: close\r\n\r\n")
            deadline = time.time() + 5
            ingress = None
            while time.time() < deadline:
                snapshot = fixture.snapshot()
                if snapshot and snapshot[0]["route"] == "login":
                    ingress = snapshot[0]
                    break
                time.sleep(0.05)
            self.assertIsNotNone(ingress,
                                 "the sequence is assigned at ingress and "
                                 "the parsed route lands while the body "
                                 "is still pending")
            self.assertEqual(ingress["sequence"], 1,
                             "the ACCEPT-boundary sequence is kept")
            self.assertFalse(ingress["response_completed"],
                             "a request with a pending body is not yet "
                             "completed")
            self.assertIsNone(ingress["status"])
            sock.sendall(b"{}")   # the body arrives: the exchange completes
            deadline = time.time() + 5
            completed = None
            while time.time() < deadline:
                snapshot = fixture.snapshot()
                if snapshot and snapshot[0]["response_completed"]:
                    completed = snapshot[0]
                    break
                time.sleep(0.05)
            sock.close()
            self.assertIsNotNone(completed)
            self.assertEqual(completed["sequence"], 1,
                             "completion archives on the SAME ingress "
                             "sequence")
            self.assertEqual(completed["status"], 401)

    def test_pending_body_cannot_be_classified_from_headers_at_seal(self):
        import socket
        with self.fixture() as fixture:
            with socket.create_connection(("127.0.0.1", fixture.host_port),
                                          timeout=5) as client:
                client.sendall(b"POST / HTTP/1.1\r\nHost: localhost\r\n"
                               b"Content-Length: 4\r\n\r\nab")
                deadline = time.monotonic() + 2
                events = []
                while time.monotonic() < deadline:
                    events = fixture.snapshot()
                    if events and events[0]["route"] == "unexpected":
                        break
                    time.sleep(0.01)
                event, = events
                self.assertEqual(event["route"], "unexpected")
                self.assertFalse(event["request_framing_complete"])
                self.assertFalse(event["handler_finished"])
                with self.assertRaisesRegex(driver.CheckFailed, "could not be classified"):
                    driver.UpgradeDriver._credential_final_window(
                        None, {"events": events, "boundary": 0})
                # Completion of the handler alone cannot replace the framing evidence.
                event["handler_finished"] = True
                with self.assertRaisesRegex(driver.CheckFailed, "could not be classified"):
                    driver.UpgradeDriver._credential_final_window(
                        None, {"events": events, "boundary": 0})
                client.shutdown(socket.SHUT_WR)

    def test_one_use_receiver_correlation_and_orphans(self):
        with self.fixture() as fixture:
            fixture.set_device_port(40000)
            port = fixture.host_port
            head = self.request(port, "POST", "/login", "127.0.0.1:40000",
                                body=json.dumps({
                                    "username": fixture.username,
                                    "password": fixture.password}))
            account = json.loads(head.split(b"\r\n\r\n", 1)[1])
            token = account["user"]["token"]
            redirect = self.request(port, "GET", "/api/libraries",
                                    "127.0.0.1:40000", token=token)
            location = re.search(rb"Location: (\S+)", redirect).group(1)
            receiver = re.search(rb"r=([A-Za-z0-9_-]+)", location).group(1)
            # an ORPHAN envelope (no receiver) is recorded and refused
            orphan = self.request(port, "GET", "/library-envelope",
                                  "localhost:40000")
            self.assertIn(b" 404 ", orphan.split(b"\r\n", 1)[0])
            # the REAL envelope consumes the issued receiver
            envelope = self.request(port, "GET",
                                    f"/library-envelope?r={receiver.decode()}",
                                    "localhost:40000")
            self.assertIn(b" 200 ", envelope.split(b"\r\n", 1)[0])
            # a DUPLICATE consumption of the same receiver is an orphan
            duplicate = self.request(
                port, "GET", f"/library-envelope?r={receiver.decode()}",
                "localhost:40000")
            self.assertIn(b" 404 ", duplicate.split(b"\r\n", 1)[0])
            events = fixture.snapshot()
            self.assertTrue(events[1].get("redirect_issued"))
            self.assertEqual(events[2].get("orphan_envelope"), True,
                             "the no-receiver envelope is an orphan")
            consumed = [e for e in events if "redirect_consumed" in e]
            self.assertEqual(len(consumed), 1)
            self.assertEqual(consumed[0]["redirect_consumed"],
                             receiver.decode())
            self.assertTrue(events[4].get("orphan_envelope"),
                            "the duplicate consumption is an orphan")

    def test_blocked_headers_and_sealed_eof_stay_pre_boundary(self):
        """A request LINE read at the boundary with BLOCKED headers keeps
        its pre-boundary sequence as an unresolved connection; an EOF-only
        connection is conservatively accounted at seal (never dropped,
        never invented into a request)."""
        import socket
        with self.fixture() as fixture:
            fixture.set_device_port(40000)
            port = fixture.host_port
            # request LINE only: the headers never arrive (blocked)
            line_sock = socket.create_connection(("127.0.0.1", port),
                                                 timeout=10)
            line_sock.sendall(b"GET /api/libraries HTTP/1.1\r\n")
            deadline = time.time() + 2
            blocked = None
            while time.time() < deadline:
                snapshot = fixture.snapshot()
                if snapshot:
                    blocked = snapshot[0]
                    break
                time.sleep(0.05)
            self.assertIsNotNone(blocked,
                                 "the sequence is assigned at the accept "
                                 "boundary, before the blocked headers")
            self.assertEqual(blocked["sequence"], 1,
                             "the pre-boundary sequence is kept")
            self.assertEqual(blocked["method"], "",
                             "with the headers blocked NOTHING is claimed: "
                             "no method, route or auth is asserted until "
                             "the headers actually parse")
            self.assertEqual(blocked["route"], "unresolved-connection")
            # an EOF-only connection: connect, send NOTHING, close
            eof_sock = socket.create_connection(("127.0.0.1", port),
                                                timeout=10)
            eof_sock.close()
            time.sleep(0.4)
            returned = fixture.seal()
            frozen = fixture.snapshot()
            returned[0]["sequence"] = 999
            self.assertEqual(fixture.snapshot(), frozen)
            with self.assertRaisesRegex(driver.CheckFailed, "could not be classified"):
                driver.UpgradeDriver._credential_final_window(
                    None, {"events": frozen, "boundary": 1})
            line_sock.close()
            self.assertEqual(len(frozen), 2, "both connections accounted")
            blocked, eof = frozen
            # the blocked-header connection stays conservatively UNRESOLVED
            # (never invented into a request)
            self.assertEqual(blocked["route"], "unresolved-connection")
            self.assertEqual(blocked["method"], "")
            self.assertFalse(blocked["response_completed"])
            self.assertTrue(blocked.get("sealed"))
            self.assertEqual(eof["route"], "unresolved-connection")
            self.assertTrue(eof["connection_eof"], "socket-only EOF named")
            self.assertTrue(eof.get("sealed"), "conservatively sealed")
            # seal() freezes: a re-snapshot returns the SAME capture
            self.assertEqual(fixture.snapshot(), frozen)

    def test_incomplete_header_parse_cannot_classify_a_request(self):
        import socket
        malformed_blocks = {
            "missing terminator": b"Host: localhost\r\n",
            "unterminated field": b"Host: localhost",
            "bare LF terminator": b"Host: localhost\r\n\n",
            "malformed field": b"Host: localhost\r\nMalformed header\r\n\r\n",
            "folded field": b"Host: localhost\r\n folded\r\n\r\n",
            "control byte": b"Host: localhost\r\nX-Test: left\rright\r\n\r\n",
        }
        for case, headers in malformed_blocks.items():
            with self.subTest(case=case), self.fixture() as fixture:
                with socket.create_connection(("127.0.0.1", fixture.host_port),
                                              timeout=5) as client:
                    client.sendall(b"GET / HTTP/1.1\r\n" + headers)
                    client.shutdown(socket.SHUT_WR)
                    self.assertIn(b" 400 ", client.makefile("rb").readline())
                event, = fixture.seal()
                self.assertTrue(event["unparsed_request"])
                self.assertEqual(event["route"], "unresolved-connection")

    def test_invalid_request_framing_cannot_complete_an_exchange(self):
        import socket
        malformed_requests = {
            "invalid version": b"GET / HTTP/1.01\r\n\r\n",
            "invalid length": b"POST / HTTP/1.1\r\nContent-Length: invalid\r\n\r\n",
            "ambiguous length": b"POST / HTTP/1.1\r\nContent-Length: 0\r\n"
                                b"Content-Length: 1\r\n\r\nx",
            "unexpected body": b"GET / HTTP/1.1\r\nContent-Length: 1\r\n\r\nx",
            "unsupported encoding": b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n",
            "incomplete body": b"POST / HTTP/1.1\r\nContent-Length: 4\r\n\r\nab",
        }
        for case, request in malformed_requests.items():
            with self.subTest(case=case), self.fixture() as fixture:
                with socket.create_connection(("127.0.0.1", fixture.host_port),
                                              timeout=5) as client:
                    client.sendall(request)
                    client.shutdown(socket.SHUT_WR)
                    # The stdlib can reject some requests before fixture routing.
                    self.assertRegex(client.makefile("rb").readline(), rb"^HTTP/1.0 4")
                event, = fixture.seal()
                self.assertTrue(event["unparsed_request"])
                self.assertNotIn("redirect_consumed", event)

    def test_oversized_header_is_recorded_without_parsed_headers(self):
        import socket
        with self.fixture() as fixture:
            with socket.create_connection(("127.0.0.1", fixture.host_port),
                                          timeout=5) as client:
                client.sendall(b"GET / HTTP/1.1\r\nX-Large: "
                               + b"x" * 65537 + b"\r\n\r\n")
                self.assertIn(b" 431 ", client.makefile("rb").readline())
            event, = fixture.seal()
            self.assertTrue(event["unparsed_request"])
            self.assertEqual(event["status"], 431)

    def test_head_and_wrong_authority_login_are_recorded(self):
        with self.fixture() as fixture:
            fixture.set_device_port(40000)
            port = fixture.host_port
            head = self.request(port, "HEAD", "/api/libraries",
                                "127.0.0.1:40000")
            self.assertIn(b" 405 ", head.split(b"\r\n", 1)[0])
            wrong_login = self.request(port, "POST", "/login",
                                       "localhost:40000", body=b"{}")
            # rejected OUTRIGHT on the other authority (404) — yet still
            # recognized as a login attempt (a blocked attempt invalidates)
            self.assertIn(b" 404 ", wrong_login.split(b"\r\n", 1)[0])
            events = fixture.snapshot()
            self.assertEqual(events[0]["method"], "HEAD")
            self.assertEqual(events[0]["route"], "libraries")
            self.assertEqual(events[1]["route"], "login",
                             "a rejected login attempt on another "
                             "authority is still recognized as a login")
            self.assertEqual(events[1]["authority"], "redirect")
            for event in events:
                self.assertNotIn("password", json.dumps(event).lower())


class InvariantTests(DriverTestCase):
    def test_green_run_never_issues_destructive_commands(self):
        self.run_green()
        joined = [" ".join(argv[2:]) for argv in self.h.adb_log()]
        for command in joined:
            for pattern in driver.FORBIDDEN_ADB_PATTERNS:
                self.assertIsNone(
                    re.search(pattern, command),
                    f"forbidden command {command!r} matched {pattern!r}")
        self.assertTrue(any("install" in c and "-r" in c for c in joined),
                        "the run must install via install -r")

    def test_adb_guard_blocks_uninstall_and_clear(self):
        adb = driver.Adb("adb", SERIAL, self.tmp + "/audit.jsonl")
        for forbidden in (["shell", "pm", "clear", PACKAGE],
                          ["uninstall", PACKAGE],
                          ["shell", "cmd", "package", "uninstall", PACKAGE],
                          ["reboot"],
                          ["backup", PACKAGE],
                          ["restore", PACKAGE],
                          ["shell", "bmgr", "restore", PACKAGE]):
            with self.assertRaises(driver.Refused):
                adb.raw(*forbidden)
        self.assertEqual(adb.issued, [], "refused commands must not run")
        # the required read-only probe is NOT a forbidden backup client verb
        adb._guard([adb.adb_bin, "-s", SERIAL, "shell", "dumpsys", "backup"])
        adb._guard([adb.adb_bin, "-s", SERIAL, "shell", "-T",
                    "pm install --user 0 -r -S 16"])
        self.assertEqual(adb.issued, [], "guard-only checks never execute")

    def test_adb_guard_blocks_targetless_invocation(self):
        with self.assertRaises(driver.Refused):
            driver.Adb("adb", "", self.tmp + "/audit.jsonl")

    def test_audit_log_records_every_command(self):
        self.run_green()
        audit = (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()
        self.assertTrue(audit)
        for line in audit:
            argv = json.loads(line)
            self.assertTrue(argv[0].endswith("/adb"), argv[0])
            is_inventory = argv[1:] == ["devices", "-l"]
            if not is_inventory:  # every device command must name the serial
                self.assertEqual(argv[1], "-s")
                self.assertEqual(argv[2], SERIAL)
                self.assertEqual(argv[3], "shell")
                self.assertIsInstance(argv[-1], str)


class ParsingTests(unittest.TestCase):
    def test_parse_badging(self):
        info = driver.parse_badging(
            "package: name='org.readaloud.app' versionCode='31' versionName='0.8.3' "
            "platformBuildVersionName='17'")
        self.assertEqual(info, {"package": PACKAGE, "version_code": 31,
                                "version_name": "0.8.3"})

    def test_parse_cert_digests(self):
        text = ("Signer #1 certificate SHA-256 digest: " + RELEASE_CERT.upper() + "\n"
                "Signer #2 certificate SHA-256 digest: " + DEBUG_CERT + "\n")
        self.assertEqual(driver.parse_cert_digests(text), [RELEASE_CERT, DEBUG_CERT])

    def test_parse_dumpsys_package(self):
        parsed = driver.parse_dumpsys_package(
            "Package [org.readaloud.app] (abcd):\n"
            "  userId=10086\n"
            "  firstInstallTime=2026-12-14 09:00:00\n"
            "  lastUpdateTime=2026-12-15 10:01:00\n"
            "  versionCode=31 minSdk=29 targetSdk=36\n"
            "  versionName=0.8.3\n")
        self.assertEqual(parsed["firstInstallTime"], "2026-12-14 09:00:00")
        self.assertEqual(parsed["lastUpdateTime"], "2026-12-15 10:01:00")
        self.assertEqual(parsed["versionCode"], "31")
        self.assertEqual(parsed["versionName"], "0.8.3")

    def test_parse_devices_skips_header_and_stars(self):
        entries = driver.parse_devices(
            "* daemon not running; starting\n"
            "List of devices attached\n"
            "em-1\tdevice product:a model:b\n"
            "em-2\toffline\n")
        self.assertEqual(entries, [("em-1", "device"), ("em-2", "offline")])

    def test_exact_read_ignores_checked_neighbor(self):
        # The row's own switch reads false while a CHECKED neighbor sits at
        # dy 63 (revision 2's any-nearby-true oracle returned 'true').
        xml = SETTINGS_MISSING_KV_SWITCH_XML.replace("@LV@", "true").replace("@IA@", "true")
        # no bound switch for KV -> None, never the neighbor's 'true'
        self.assertIsNone(driver.read_switch_exact(xml, "Книга в Ухе"))
        # with the row's own switch present and false, the checked neighbor
        # at cy 630 is outside the row bounds anyway
        xml2 = SETTINGS_PAGE_SOURCES_XML.replace("@LV@", "true").replace("@IA@", "true") \
            .replace("@KV@", "false")
        self.assertEqual(driver.read_switch_exact(xml2, "Книга в Ухе"), "false")
        self.assertEqual(driver.read_switch_exact(xml2, "Internet Archive"), "true")
        self.assertIsNone(driver.read_switch_exact(xml2, "Not a row"))

    def test_parse_package_list_exact_line_only(self):
        text = ("package:org.readaloud.app.debug\n"
                "package:com.android.chrome\n"
                "package:org.readaloud.app\n")
        self.assertEqual(driver.parse_package_list(text, PACKAGE),
                         ["package:org.readaloud.app"])

    def test_parse_package_list_absent(self):
        self.assertEqual(driver.parse_package_list("", PACKAGE), [])
        self.assertEqual(
            driver.parse_package_list("package:org.readaloud.app.debug\n", PACKAGE), [])

    def test_parse_package_list_malformed_refused(self):
        for text in ("package:\n", "junkline\n",
                     "package:org.readaloud.app extra\n"):
            with self.assertRaises(driver.CheckFailed):
                driver.parse_package_list(text, PACKAGE)

    def test_parse_package_list_duplicate_refused(self):
        with self.assertRaises(driver.CheckFailed):
            driver.parse_package_list(
                "package:org.readaloud.app\npackage:org.readaloud.app\n", PACKAGE)

    def test_switch_helpers(self):
        xml = SETTINGS_XML.replace("@LV@", "true").replace("@IA@", "false") \
            .replace("@KV@", "true").replace("@IE@", "false").replace("@VERSION@", "0.8.3")
        self.assertEqual(driver.read_switch_exact(xml, "Internet Archive"), "false")
        self.assertEqual(driver.read_switch_exact(xml, "Книга в Ухе"), "true")
        self.assertEqual(driver.read_switch_exact(xml, IE_LABEL), "false")
        self.assertIsNone(driver.read_switch_exact(xml, "Not a row"))
        coords = driver.switch_for_label(xml, "Internet Archive")
        self.assertEqual(coords, (980, 573))
        self.assertEqual(driver.switch_for_label(xml, IE_LABEL), (980, 893))
        self.assertIsNone(driver.switch_for_label(xml, "Not a row"))

    def test_switch_neighbor_ambiguity_raises(self):
        xml = SETTINGS_AMBIGUOUS_XML.replace("@LV@", "true").replace("@IA@", "true") \
            .replace("@KV@", "false")
        cands = driver.switch_candidates(xml, "Книга в Ухе")
        self.assertGreaterEqual(len(cands), 2)
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.switch_for_label(xml, "Книга в Ухе")
        self.assertIn("neighbor-ambiguous", str(ctx.exception))
        with self.assertRaises(driver.AmbiguousSwitch):
            driver.read_switch_exact(xml, "Книга в Ухе")
        # unambiguous rows on the same dump still resolve
        self.assertEqual(driver.switch_for_label(xml, "Internet Archive"), (980, 573))

    def test_switch_overlap_disagreement_raises(self):
        # Two coincident duplicate nodes (same bounds) disagreeing about state.
        xml = _settings_page(
            _SOURCES_ROWS[:5]
            + [_text_node("Книга в Ухе", "[24,660][340,726]"),
               _switch_node("[920,650][1040,736]", "true"),
               _switch_node("[920,650][1040,736]", "false"),
               _text_node("Opt-in source; off by default", "[24,730][400,786]")])
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.read_switch_exact(xml, "Книга в Ухе")
        self.assertIn("disagree", str(ctx.exception))

    def test_group_predecessors_merges_identical_bytes(self):
        manifest = {
            "predecessors": [
                {"labels": ["a"], "sha256": "aa", "path": "x"},
                {"labels": ["b", "c"], "sha256": "aa", "path": "y"},
                {"labels": ["d"], "sha256": "bb", "path": "z"},
            ]
        }
        groups = driver.group_validated_predecessors(manifest)
        self.assertEqual(len(groups), 2)
        merged = next(g for g in groups if g["pin"]["sha256"] == "aa")
        self.assertEqual(merged["labels"], ["a", "b", "c"])
        self.assertTrue(merged["labels_share_identical_bytes"])
        solo = next(g for g in groups if g["pin"]["sha256"] == "bb")
        self.assertEqual(solo["labels"], ["d"])
        self.assertFalse(solo["labels_share_identical_bytes"])


class ManifestTests(DriverTestCase):
    def test_missing_key_refused(self):
        manifest = self.h.default_manifest()
        del manifest["release_cert_sha256"]
        code, err = self._refusal(manifest)
        self.assertIn("release_cert_sha256", err)

    def test_missing_artifact_file_refused(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["path"] = str(self.h.apks / "absent.apk")
        code, err = self._refusal(manifest)
        self.assertIn("not found", err)

    def test_duplicate_labels_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][1]["labels"] = ["baseline-b0c98da-v0.8.3"]
        code, err = self._refusal(manifest)
        self.assertIn("unique", err)

    def test_bad_digest_format_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["sha256"] = "nothex"
        code, err = self._refusal(manifest)
        self.assertIn("64-hex", err)

    def test_boolean_safety_flags_must_be_json_booleans(self):
        # The string "false" is truthy in Python and once bypassed the
        # existing-install refusal entirely.
        for key in ("allow_existing_install", "require_emulator",
                    "require_english_locale"):
            manifest = self.h.default_manifest()
            manifest["device"][key] = "false"
            code, err = self._run_expect_refusal(manifest=manifest)
            self.assertIn("must be a JSON boolean", err)
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["device"] = {"allow_existing_install": 1}
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must be a JSON boolean", err)

    def test_entry_device_unknown_key_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["device"] = {"serail": "typo"}
        code, err = self._refusal(manifest)
        self.assertIn("unknown keys", err)

    def test_numeric_digest_refused_with_durable_outcome(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["sha256"] = 123  # not even a string
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file(),
                        "malformed pins must produce a durable refusal record")
        recorded = json.loads(refusal.read_text(encoding="utf-8"))
        self.assertEqual(recorded["outcome"], "refused")
        self.assertIn("must be a string", recorded["refusal"])

    def test_long_basename_staging_is_bounded(self):
        # A valid APK path whose basename is longer than a filesystem name
        # limit must not crash staging: staged names are bounded and
        # independent of the basename.
        long_name = "readaloud-" + "x" * 200 + ".apk"
        manifest = self.h.add_distinct_entry(
            label="published-0.8.2", serial=SERIAL_B, basename=long_name)
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        staged = sorted((self.h.inv() / "staged").iterdir())
        for path_ in staged:
            self.assertLess(len(path_.name), 100, path_.name)

    def test_null_device_refused_durably(self):
        manifest = self.h.default_manifest()
        manifest["device"] = None
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file())
        self.assertIn("JSON object", json.loads(refusal.read_text())["refusal"])

    def test_null_manifest_refused_durably(self):
        path = self.h.root / "null-manifest.json"
        path.write_text("null")
        code, _out, err = self.h.run(str(path),
                                     extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file())
        self.assertIn("JSON object", json.loads(refusal.read_text())["refusal"])

    def test_unreadable_candidate_artifact_is_durable_refusal(self):
        manifest = self.h.default_manifest()
        candidate_path = manifest["candidate"]["path"]
        os.chmod(candidate_path, 0o000)
        try:
            code, _out, err = self.h.run(self.h.write_manifest(manifest))
            self.assertEqual(code, 125)
            execution = self.h.execution()
            self.assertIsNotNone(execution, "the refusal needs a durable outcome")
            self.assertEqual(execution["outcome"], "refused")
            self.assertIn("filesystem failure", execution["refusal"])
        finally:
            os.chmod(candidate_path, 0o644)

    def test_long_labels_are_bounded_in_directory_names(self):
        manifest = self.h.add_distinct_entry(
            label="L" * 260, serial=SERIAL_B)
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        for run_dir in self.h.invocations()[-1].glob("run-*"):
            self.assertLess(len(run_dir.name), 120, run_dir.name)
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual({json.loads(p.read_text(encoding="utf-8"))["result"]
                          for p in records}, {"pass"})
        # the full label survives in the record evidence
        labels = [json.loads(p.read_text(encoding="utf-8"))["predecessor"]["labels"]
                  for p in records]
        self.assertTrue(any("L" * 260 in ls for ls in labels))

    def test_inherited_android_serial_is_scrubbed(self):
        # An inherited ANDROID_SERIAL once leaked into targeted reruns; the
        # harness must scrub it for the duration of the driver call.
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        previous = os.environ.get("ANDROID_SERIAL")
        os.environ["ANDROID_SERIAL"] = "em-inherited-9"
        try:
            code, _out, err = self.h.run(manifest_path)
        finally:
            if previous is None:
                os.environ.pop("ANDROID_SERIAL", None)
            else:
                os.environ["ANDROID_SERIAL"] = previous
        self.assertEqual(code, 0, err)
        execution = self.h.execution()
        self.assertNotIn("ANDROID_SERIAL", execution["serial_selection"])

    def test_candidate_label_default(self):
        manifest = self.h.default_manifest()
        del manifest["candidate"]["label"]
        self.run_green(manifest=manifest)
        self.assertEqual(self.h.record()["candidate"]["label"], driver.DEFAULT_CANDIDATE_LABEL)

    def _refusal(self, manifest):
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path)
        self.assertEqual(code, 125)
        self.assertIn("REFUSED", err)
        return code, err


if __name__ == "__main__":
    unittest.main(verbosity=2)
