#!/bin/bash
# Manual end-to-end smoke test of the release APK on the connected emulator.
# Walks the flows from docs/e2e-testing.md against the minified artifact.
# Assertions use visible text / content-desc (uiautomator does not expose
# Compose testTags). Emulator locale is en-US -> English strings.
#
# Usage: scripts/smoke-test-release.sh
# Exit status: the number of FAILED checks (0 = green, capped at 124);
#              125 when the run could not start (no APK, adb install failed,
#              target refused - see below). The refusal code is kept apart so
#              "refused" never reads as "two checks failed".
#
# Safety (review remediation plan F0.7): the script wipes the app's data
# (`pm clear`) and drives the UI, so it refuses to run unless the target is an
# emulator (ro.kernel.qemu=1) or ANDROID_SERIAL names the device explicitly.
# XML dumps go to a private temporary directory that is removed on exit (the
# scratch file on the device goes with it).
set -u

ADB=~/Library/Android/sdk/platform-tools/adb
APK=app/build/outputs/apk/release/app-release.apk
# The release application id. Debug builds install as org.readaloud.app.debug
# and are not touched by this script.
PACKAGE=org.readaloud.app
# Scratch file the uiautomator dumps are written to on the device.
DEVICE_DUMP=/sdcard/smoke.xml
PASS=0
FAIL=0

# A refusal ("the run cannot start") exits 125; FAILED checks are counted and
# their number is the exit status, capped at 124 so it can never collide with
# the refusal code.
REFUSAL=125

refuse() { # refuse <reason>: the run cannot start; nothing has been touched
  echo "REFUSED: $1" >&2
  exit "$REFUSAL"
}

[ -x "$ADB" ] || refuse "adb not found at $ADB"
[ -f "$APK" ] || refuse "release APK not found at $APK - run ./gradlew assembleRelease first"

# Emulator guard. Without ANDROID_SERIAL, adb's default target must prove it is
# an emulator; with ANDROID_SERIAL the operator has named the device on purpose.
# (With several devices connected and no ANDROID_SERIAL, adb answers "more than
# one device/emulator", the property reads empty and the run is refused.)
if [ -z "${ANDROID_SERIAL:-}" ]; then
  TARGET_QEMU="$("$ADB" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')"
  [ "$TARGET_QEMU" = "1" ] || refuse "the adb target is not an emulator (ro.kernel.qemu='$TARGET_QEMU'); this script wipes app data. Use an emulator, or set ANDROID_SERIAL=<serial> to name the device."
fi

TMP=$(mktemp -d "${TMPDIR:-/tmp}/readaloud-smoke.XXXXXX") || refuse "could not create a temporary directory"
# Whatever way the script ends, the host-side dumps and the device-side scratch file go away.
trap 'rm -rf "$TMP"; "$ADB" shell rm -f "$DEVICE_DUMP" >/dev/null 2>&1' EXIT

check() { # check <name> <fixed-string> <xml-file>
  if grep -qF "$2" "$3"; then
    echo "PASS: $1"; PASS=$((PASS+1))
  else
    echo "FAIL: $1 ('$2' not found)"; FAIL=$((FAIL+1))
  fi
}

check_absent() {
  if ! grep -qF "$2" "$3"; then
    echo "PASS: $1"; PASS=$((PASS+1))
  else
    echo "FAIL: $1 ('$2' unexpectedly found)"; FAIL=$((FAIL+1))
  fi
}

dump() {
  $ADB shell uiautomator dump "$DEVICE_DUMP" >/dev/null 2>&1
  $ADB shell cat "$DEVICE_DUMP" > "$1" 2>/dev/null
}

# Both read the XML file and the attribute regex from argv, never from Python
# source: the file path comes from the run's temporary directory (so from the
# caller's TMPDIR), and a quote or backslash in either would break code that
# interpolates them into a string literal.
find_bounds() { # find_bounds <first|topmost> <xml> <attr-regex-before-bounds> -> "x y" or NOTFOUND
  python3 -I - "$1" "$2" "$3" <<'PY'
import re, sys
mode, xml_path, attr = sys.argv[1], sys.argv[2], sys.argv[3]
with open(xml_path, encoding="utf-8") as f:
    xml = f.read()
best = None
for m in re.finditer(attr + r'[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    x1, y1, x2, y2 = (int(m.group(i)) for i in range(1, 5))
    if x2 <= x1 or y2 <= y1:
        continue
    x = (x1 + x2) // 2
    y = (y1 + y2) // 2
    if best is None or (mode == "topmost" and y < best[1]):
        best = (x, y)
print("NOTFOUND" if best is None else f"{best[0]} {best[1]}")
PY
}

coords_of() { # coords_of <xml> <attr-regex-before-bounds> -> centre of the FIRST match
  find_bounds first "$@"
}

coords_containing() { # coords_containing <xml> <substring> -> centre of first node whose text contains it
  python3 -I - "$1" "$2" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
pat = r'text="[^"]*' + re.escape(sys.argv[2]) + r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
out = "NOTFOUND"
for m in re.finditer(pat, xml):
    x1, y1, x2, y2 = (int(m.group(i)) for i in range(1, 5))
    if x2 <= x1 or y2 <= y1:
        continue
    out = f"{(x1 + x2) // 2} {(y1 + y2) // 2}"
    break
print(out)
PY
}

topmost_coords_of() { # like coords_of but picks the topmost match (top bar vs bottom bar)
  find_bounds topmost "$@"
}

wait_for() { # wait_for <text> <xml-out> [timeout_s] - poll the dump until the text appears
  local text="$1" out="$2" timeout="${3:-12}" i=0
  while [ "$i" -lt "$timeout" ]; do
    dump "$out"
    if grep -qF "$text" "$out"; then return 0; fi
    sleep 1; i=$((i+1))
  done
  return 1
}

scroll_until_found() { # scroll_until_found <text> <xml-out> [max_swipes]
  local text="$1" out="$2" max="${3:-8}" i=0
  while [ "$i" -lt "$max" ]; do
    dump "$out"
    if grep -qF "$text" "$out"; then return 0; fi
    $ADB shell input swipe 540 1700 540 800 300; sleep 1; i=$((i+1))
  done
  return 1
}

# Landing swaps to Results on the first keystroke, which can recreate the
# EditText mid-`input text` and drop trailing characters. Type the first char,
# focus the mounted Results field, and append the remaining suffix without
# clearing to blank (blank query switches back to Landing and unmounts field).
type_text_query() { # type_text_query <text>
  local text="$1" first rest xy
  first="${text:0:1}"
  rest="${text:1}"
  $ADB shell input text "$first"
  sleep 3
  $ADB shell uiautomator dump "$DEVICE_DUMP" >/dev/null 2>&1
  $ADB shell cat "$DEVICE_DUMP" > "$TMP/type-field.xml" 2>/dev/null
  xy=$(python3 -I - "$TMP/type-field.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
out = ""
for n in root.iter("node"):
    a = n.attrib
    if a.get("class") == "android.widget.EditText":
        b = a.get("bounds", "[0,0][0,0]").replace("[", "").replace("]", ",").split(",")
        nums = [int(v) for v in b if v != ""]
        if len(nums) == 4 and nums[2] > nums[0] and nums[3] > nums[1]:
            out = f"{(nums[0]+nums[2])//2} {(nums[1]+nums[3])//2}"
            break
print(out)
PY
)
  # Move to end and append the rest WITHOUT clearing to blank (blank query returns to Landing).
  if [ -n "$xy" ]; then
    $ADB shell input tap $xy
    sleep 1
    $ADB shell input keyevent KEYCODE_MOVE_END
  fi
  [ -n "$rest" ] && $ADB shell input text "$rest"
}

scroll_to_top() { # swipe down repeatedly to reach the top of a long column
  local i
  for i in 1 2 3 4 5 6 7 8; do
    $ADB shell input swipe 540 800 540 1700 250; sleep 0.3
  done
}

tap_coords() {
  [ "$1" = "NOTFOUND" ] && { echo "  (tap skipped: NOTFOUND)"; return 1; }
  set -- $1
  $ADB shell input tap "$1" "$2"
}

echo "=== Installing release APK ==="
# The install is the one step that must never continue on error. It runs under
# `set -euo pipefail` in a subshell: `pipefail` stops `tail` from hiding a
# failed `adb install` (exit code 1 on INSTALL_FAILED_*), `set -e` ends the
# subshell there, and the exit code is checked. A failed install or a failed
# data wipe refuses the run (exit 125) instead of driving a stale or absent
# app.
#
# The subshell is a STANDALONE command on purpose. Inside an `if ! ( ... )` or
# an `||` list bash runs it with errexit ignored, `set -e` inside has no
# effect, and the subshell returns the status of its last command (the wipe)
# rather than the install's.
(
  set -euo pipefail
  "$ADB" install -r "$APK" 2>&1 | tail -1
  # Fresh app state: clears saved positions so the detail button deterministically
  # says "Play" (not "Resume") and playback state starts clean.
  "$ADB" shell pm clear "$PACKAGE" >/dev/null
)
INSTALL_STATUS=$?
[ "$INSTALL_STATUS" -eq 0 ] || refuse "adb install or pm clear failed (exit $INSTALL_STATUS) for $APK"
$ADB logcat -c -b crash 2>/dev/null
$ADB logcat -c 2>/dev/null
"$ADB" shell am start -n "$PACKAGE/.MainActivity" >/dev/null 2>&1 ||
  refuse "could not start $PACKAGE/.MainActivity"
sleep 10

echo "=== Flow 1: Home launches ==="
dump "$TMP/s1.xml"
check "home: default profile shelf header" 'text="Balanced"' "$TMP/s1.xml"
check "home: bottom tab Home" 'text="Home"' "$TMP/s1.xml"
check "home: bottom tab Library" 'text="Library"' "$TMP/s1.xml"
check_absent "home: no Downloads tab" 'text="Downloads"' "$TMP/s1.xml"

echo "=== Flow 2: Discover tab (persistent search + Browse by) ==="
C=$(coords_of "$TMP/s1.xml" 'text="Discover"')
tap_coords "$C"; sleep 3
dump "$TMP/s2.xml"
# P1 landing: persistent body search field, Browse-by directory cards and the
# source-scoped shelf; no landing facet chips or raw genre chip bar.
check "discover: browse-by header" "Browse by" "$TMP/s2.xml"
check "discover: categories card" 'text="Categories"' "$TMP/s2.xml"
check "discover: top rated switch tab" 'text="Top rated"' "$TMP/s2.xml"
check "discover: persistent field on landing" "Search audiobooks" "$TMP/s2.xml"
check_absent "discover: no landing sources facet chip" 'text="All sources"' "$TMP/s2.xml"
C=$(topmost_coords_of "$TMP/s2.xml" 'content-desc="Search"')
tap_coords "$C"; sleep 2
dump "$TMP/s2.xml"
check "discover: field label after focus" "Search audiobooks" "$TMP/s2.xml"

echo "=== Flow 3: book detail ==="
C=$(coords_containing "$TMP/s2.xml" "Search audiobooks")
tap_coords "$C"; sleep 1
type_text_query "count"
# The feed is network-bound; poll instead of sleeping a fixed window.
wait_for "Count of Monte Cristo" "$TMP/s3.xml" 25 || dump "$TMP/s3.xml"
check "search: results contain Count of Monte Cristo" "Count of Monte Cristo" "$TMP/s3.xml"
$ADB shell input swipe 540 700 540 1200 250 >/dev/null 2>&1 || true; sleep 1
dump "$TMP/s3.xml"
# Results action bar carries Sources / Sort / Filters; Available/Expanded mode
# lives inside the Filter sheet on Results.
check "discover: results sources action" 'text="All sources"' "$TMP/s3.xml"
check "discover: results filters action" 'text="Filter"' "$TMP/s3.xml"
C=$(coords_containing "$TMP/s3.xml" "Count of Monte Cristo")
tap_coords "$C"
wait_for "Count of Monte Cristo" "$TMP/s4.xml" 15 || dump "$TMP/s4.xml"
check "detail: title" "Count of Monte Cristo" "$TMP/s4.xml"
# Phase 12's narrator row adds height: the chapters line and the action row
# can sit below the fold. Scroll them into view instead of polling for them.
# Play header can sit below a long narrator row on group-read LibriVox titles.
scroll_until_found "chapters" "$TMP/s4.xml" 6 || true
check "detail: chapters count" "chapters" "$TMP/s4.xml"
# Main header CTA sits on the left half of the Play/Download row (x < 700),
# unlike per-chapter Play labels at the right edge (x ~ 940). Search from top.
main_play_xy() { # find Play/Resume text on the left half in a dump, else NOTFOUND
  python3 - "$1" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
for text in ("Play", "Resume"):
    for m in re.finditer(r'text="' + text + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        cx = (int(m.group(1)) + int(m.group(3))) // 2
        cy = (int(m.group(2)) + int(m.group(4))) // 2
        if cx < 700 and cy > 210 and cy < 2120:
            print(f"{cx} {cy}")
            raise SystemExit
print("NOTFOUND")
PY
}
scroll_to_top
for i in 1 2 3 4 5 6; do
  dump "$TMP/s4p.xml"
  C=$(main_play_xy "$TMP/s4p.xml")
  [ "$C" != "NOTFOUND" ] && break
  $ADB shell input swipe 540 1700 540 950 350; sleep 1
done
if [ "$C" != "NOTFOUND" ]; then echo "PASS: detail: play/resume button"; PASS=$((PASS+1)); else echo "FAIL: detail: play/resume button"; FAIL=$((FAIL+1)); fi
check "detail: back arrow" 'content-desc="Back"' "$TMP/s4p.xml"

echo "=== Flow 4: play -> player ==="
tap_coords "$C"
wait_for "Count of Monte Cristo" "$TMP/s5.xml" 12 || dump "$TMP/s5.xml"
# notification permission dialog may appear AFTER the tap - check the post-tap dump
C=$(coords_of "$TMP/s5.xml" 'text="Allow"')
if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 2; dump "$TMP/s5.xml"; fi
check "player: book title" "Count of Monte Cristo" "$TMP/s5.xml"
check "player: chapters button" 'text="Chapters"' "$TMP/s5.xml"
check "player: back arrow" 'content-desc="Back"' "$TMP/s5.xml"
check_absent "player: bottom bar hidden (no Library tab)" 'text="Library"' "$TMP/s5.xml"

echo "=== Flow 5: player back -> detail ==="
C=$(coords_of "$TMP/s5.xml" 'content-desc="Back"')
tap_coords "$C"
sleep 2
scroll_until_found "chapters" "$TMP/s6.xml" 6 || true
check "back on detail: chapters" "chapters" "$TMP/s6.xml"
check "detail: bottom bar visible" 'text="Library"' "$TMP/s6.xml"

echo "=== Flow 6: mini-player on search ==="
$ADB shell input keyevent KEYCODE_BACK
wait_for "Count of Monte Cristo" "$TMP/s7.xml" 12 || dump "$TMP/s7.xml"
check "mini-player: title shown" "Count of Monte Cristo" "$TMP/s7.xml"
check "mini-player: play/pause control" 'content-desc="Pause"' "$TMP/s7.xml"
# mini-player sits above the bottom bar: use the Pause control's y, tap left of it
C=$(coords_of "$TMP/s7.xml" 'content-desc="Pause"')
if [ "$C" = "NOTFOUND" ]; then
  echo "  (mini-player tap skipped: Pause control not found)"
else
  tap_coords "300 ${C#* }"
fi
sleep 3
dump "$TMP/s8.xml"
check "mini-player tap opens player" 'text="Chapters"' "$TMP/s8.xml"
C=$(coords_of "$TMP/s8.xml" 'content-desc="Back"')
tap_coords "$C"; sleep 2

echo "=== Flow 7: settings flow ==="
# Flow 6 ends on a tab screen (gear visible); back once only if the gear is absent.
dump "$TMP/s9.xml"
C=$(coords_of "$TMP/s9.xml" 'content-desc="Settings"')
if [ "$C" = "NOTFOUND" ]; then
  $ADB shell input keyevent KEYCODE_BACK; sleep 2
  dump "$TMP/s9.xml"
  C=$(coords_of "$TMP/s9.xml" 'content-desc="Settings"')
fi
tap_coords "$C"; sleep 3
dump "$TMP/s10.xml"
check "settings: rendered" "Audiobook sources" "$TMP/s10.xml"
check_absent "settings: no bottom bar" 'text="Library"' "$TMP/s10.xml"
check "settings: back arrow" 'content-desc="Back"' "$TMP/s10.xml"
C=$(coords_of "$TMP/s10.xml" 'content-desc="Back"')
tap_coords "$C"; sleep 2

echo "=== Flow 8: library tabs ==="
C=$(coords_of "$TMP/s9.xml" 'text="Library"')
[ "$C" = "NOTFOUND" ] && { dump "$TMP/s11.xml"; C=$(coords_of "$TMP/s11.xml" 'text="Library"'); }
tap_coords "$C"; sleep 3
dump "$TMP/s12.xml"
check "library: All tab" 'text="All"' "$TMP/s12.xml"
check "library: Downloaded tab" 'text="Downloaded"' "$TMP/s12.xml"

open_discovery_sources() {
  local xml=$1
  dump "$xml"
  local target
  target=$(coords_of "$xml" 'text="Discovery sources"')
  if [ "$target" = "NOTFOUND" ]; then
    echo "FAIL: Discovery sources entry missing"
    FAIL=$((FAIL+1))
    return 1
  fi
  tap_coords "$target"; sleep 2
}

back_from_discovery_sources() {
  $ADB shell input keyevent KEYCODE_BACK; sleep 1
  $ADB shell input keyevent KEYCODE_BACK; sleep 1
}

echo "=== Flow 10: Audiobookshelf live server (gated) ==="
if curl -s -o /dev/null http://localhost:13378/; then
  # Navigate to settings from wherever we are: tap the gear if present.
  dump "$TMP/s13.xml"
  C=$(coords_of "$TMP/s13.xml" 'content-desc="Settings"')
  if [ "$C" = "NOTFOUND" ]; then
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
    dump "$TMP/s13.xml"
    C=$(coords_of "$TMP/s13.xml" 'content-desc="Settings"')
  fi
  tap_coords "$C"; sleep 3
  open_discovery_sources "$TMP/s14.xml" || exit 1
  scroll_until_found "Audiobookshelf server" "$TMP/s14.xml" 8
  check "abs: section rendered" "Audiobookshelf server" "$TMP/s14.xml"
  # The soft keyboard covers lower fields after each input: dismiss it and
  # re-dump before every field so taps land on the field, not a key.
  type_into() { # type_into <label-text> <value> [dismiss-keyboard]
    if [ "${3:-}" = "back" ]; then
      $ADB shell input keyevent KEYCODE_BACK; sleep 1
    fi
    dump "$TMP/sf.xml"
    local C
    C=$(coords_of "$TMP/sf.xml" "text=\"$1\"")
    if [ "$C" = "NOTFOUND" ]; then
      # The field may sit just below the fold after the keyboard dismiss.
      $ADB shell input swipe 540 1500 540 900 300; sleep 1
      dump "$TMP/sf.xml"
      C=$(coords_of "$TMP/sf.xml" "text=\"$1\"")
    fi
    if [ "$C" = "NOTFOUND" ]; then
      echo "FAIL: abs: field $1 not found"; FAIL=$((FAIL+1)); return
    fi
    tap_coords "$C"; sleep 1
    $ADB shell input text "$2"; sleep 1
  }
  type_into "Server URL" "http://10.0.2.2:13378"
  type_into "Username" "root" back
  type_into "Password" "testpass123" back
  # Dismiss the keyboard (it covers Connect) before tapping. Settings grew
  # (source enablement, notification controls): scroll Connect into view.
  $ADB shell input keyevent KEYCODE_BACK; sleep 1
  scroll_until_found "Connect" "$TMP/s15.xml" 5
  C=$(coords_of "$TMP/s15.xml" 'text="Connect"'); tap_coords "$C"; sleep 4
  scroll_until_found "Connected to" "$TMP/s16.xml" 10
  check "abs: connected" "Connected to" "$TMP/s16.xml"
  # The default-source chip is retired (unified catalogue): a configured
  # server joins the discovery scope automatically. Prove it through the
  # source facet dialog on Discover, which lists eligible sources only.
  # Settings hides the bottom bar: go back to a tab screen first.
  back_from_discovery_sources
  scroll_to_top
  sleep 1
  dump "$TMP/s16.xml"
  C=$(coords_of "$TMP/s16.xml" 'text="Discover"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 3; fi
  dump "$TMP/s17.xml"
  # "All sources" sits on the Results action bar; run a text query first.
  C=$(coords_of "$TMP/s17.xml" 'text="Search audiobooks"')
  if [ "$C" != "NOTFOUND" ]; then
    tap_coords "$C"; sleep 1
    $ADB shell input text "book"; sleep 3
  fi
  dump "$TMP/s17.xml"
  C=$(coords_of "$TMP/s17.xml" 'text="All sources"')
  if [ "$C" = "NOTFOUND" ]; then
    echo "FAIL: abs: source facet chip not found"; FAIL=$((FAIL+1))
  else
    tap_coords "$C"; sleep 2
    dump "$TMP/s17.xml"
    check "abs: server eligible in source facet" "Audiobookshelf" "$TMP/s17.xml"
    C=$(coords_of "$TMP/s17.xml" 'text="Done"')
    [ "$C" = "NOTFOUND" ] && C=$(coords_of "$TMP/s17.xml" 'content-desc="Back"')
    tap_coords "$C"; sleep 1
  fi
  dump "$TMP/s18.xml"
  C=$(coords_of "$TMP/s18.xml" 'text="Home"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 4; fi
  dump "$TMP/s18.xml"
  # Live browse/play/copy against the real server is the manual register's
  # job (uiautomator cannot reliably drive the Compose top bar); here we
  # prove the release build survives the source configuration and Home renders.
  check "abs: home renders after configuration" "New releases" "$TMP/s18.xml"
else
  echo "SKIP: no local Audiobookshelf server on :13378"
fi

echo "=== Flow 11: Knigavuhe (opt-in source, live) ==="
# Live-provider register entry (design 6): the opt-in source enables from
# Settings, a Cyrillic search federates it, and a result opens with hosted
# chapters. Gated on site reachability, like the ABS flow.
if curl -s -o /dev/null -m 12 -A "Mozilla/5.0" https://knigavuhe.org/; then
  dump "$TMP/s19.xml"
  C=$(coords_of "$TMP/s19.xml" 'content-desc="Settings"')
  if [ "$C" = "NOTFOUND" ]; then
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
    dump "$TMP/s19.xml"
    C=$(coords_of "$TMP/s19.xml" 'content-desc="Settings"')
  fi
  tap_coords "$C"; sleep 3

  open_discovery_sources "$TMP/s19.xml" || exit 1
  # Helpers: tap the Switch on a source row's right edge; read its state.
  # The Python lives in a file inside the run's temporary directory (a heredoc
  # with a quoted delimiter, so the regexes stay literal): the XML path is
  # passed as the third argument.
  KV_HELPER="$TMP/kvhelper.py"
  cat > "$KV_HELPER" <<'KVHELPER'
import re, sys
mode, label, xml_path = sys.argv[1], sys.argv[2], sys.argv[3]
xml = open(xml_path).read()
pat = r'text="' + re.escape(label) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
m = re.search(pat, xml)
if mode == "y":
    # The nearest checked-able switch node to the label's row: description
    # rows place the switch below the label, so the node wins over the y.
    if not m:
        print("NOTFOUND")
        raise SystemExit
    ty = (int(m.group(2)) + int(m.group(4))) // 2
    best = None
    for node in re.findall(r"<node[^>]*/?>", xml):
        if "checked" not in node:
            continue
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if not b:
            continue
        sy = (int(b.group(2)) + int(b.group(4))) // 2
        sx = (int(b.group(1)) + int(b.group(3))) // 2
        if sx < 900:  # switches sit on the row's right edge
            continue
        if best is None or abs(sy - ty) < abs(best[0] - ty):
            best = (sy, sx)
    if best is None or abs(best[0] - ty) > 120:
        print("NOTFOUND")
    else:
        print(f"{best[1]} {best[0]}")
elif mode == "s":
    if not m:
        print("NOTFOUND")
        raise SystemExit
    ty = (int(m.group(2)) + int(m.group(4))) // 2
    # Right-edge nodes only: the row's label TextView carries its own
    # checked=false semantics and would shadow the switch. Overlapping
    # switch sub-nodes disagree, so ANY true wins.
    states = []
    for node in re.findall(r"<node[^>]*/?>", xml):
        if "checked" not in node:
            continue
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if not b:
            continue
        sy = (int(b.group(2)) + int(b.group(4))) // 2
        sx = (int(b.group(1)) + int(b.group(3))) // 2
        if sx < 900:
            continue
        if abs(sy - ty) < 90:
            states.append('checked="true"' in node)
    if not states:
        print("NOTFOUND")
    else:
        print("true" if any(states) else "false")
KVHELPER

  tap_row_switch() { # <label>
    scroll_until_found "$1" "$TMP/skv.xml" 8 || true
    # Let the list settle before computing coordinates: a tap during
    # scroll inertia lands on a moved row (the failed-run pattern).
    sleep 1
    dump "$TMP/skv.xml"
    local xy
    xy=$(python3 "$KV_HELPER" y "$1" "$TMP/skv.xml")
    if [ "$xy" = "NOTFOUND" ]; then echo "  (row $1 switch not found)"; return 1; fi
    $ADB shell input tap $xy; sleep 1
  }
  set_source_state() { # <label> <true|false> - tap until the state reads back
    local label="$1" want="$2" i st
    for i in 1 2 3; do
      tap_row_switch "$label" || true
      dump "$TMP/skv.xml"
      st=$(switch_state "$label")
      if [ "$st" = "$want" ]; then return 0; fi
      sleep 1
    done
    return 1
  }
  switch_state() { # <label> -> true/false/NOTFOUND
    python3 "$KV_HELPER" s "$1" "$TMP/skv.xml"
  }

  # Isolation: LibriVox and Akniga off (they carry the genre vocabularies),
  # Internet Archive stays enabled because it contributes no genre vocabulary.
  # With LibriVox and Akniga off and Knigavuhe on,
  # the Explore Genres lane can only be backed by Knigavuhe. Each toggle is
  # verified by reading the switch state back, with retries.
  for label in "LibriVox" "Akniga"; do
    if set_source_state "$label" "false"; then
      echo "PASS: kv: $label disabled"; PASS=$((PASS+1))
    else
      echo "FAIL: kv: $label disable"; FAIL=$((FAIL+1))
    fi
  done
  scroll_until_found "Книга в Ухе" "$TMP/skv.xml" 8 || true
  check "kv: toggle row rendered" "Книга в Ухе" "$TMP/skv.xml"
  if set_source_state "Книга в Ухе" "true"; then
    echo "PASS: kv: opt-in enabled"; PASS=$((PASS+1))
  else
    echo "FAIL: kv: opt-in enable"; FAIL=$((FAIL+1))
  fi
  # Leave settings: the opt-in source must now reach discovery. With the
  # default sources disabled above, the Explore Genres lane can only be
  # backed by Knigavuhe - a KV-only genre label proves the federation sees
  # it. (A live Cyrillic search belongs to the manual register: adb input
  # text cannot type it.)
  back_from_discovery_sources
  dump "$TMP/s20.xml"
  C=$(coords_of "$TMP/s20.xml" 'text="Home"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 3; fi
  dump "$TMP/s20.xml"
  # The first Knigavuhe genre chip: the lane is a horizontal LazyRow, so only
  # composed chips are visible to uiautomator. With the genre-carrying
  # sources disabled, the first chip IS Knigavuhe's.
  if scroll_until_found "Фантастика и фэнтези" "$TMP/s20.xml" 6; then
    check "kv: genre lane shows the Knigavuhe vocabulary" "Фантастика и фэнтези" "$TMP/s20.xml"
  else
    echo "FAIL: kv: genre lane vocabulary missing"
    FAIL=$((FAIL+1))
  fi
else
  echo "SKIP: knigavuhe.org unreachable"
fi

echo "=== Flow 9: crash buffer ==="
# Count only crashes in the RELEASE app's process (the trailing comma ends the
# process name, so a org.readaloud.app.debug process is not matched) -
# uiautomator's own UiAutomation conflicts ("already registered") are harness
# artifacts, not app crashes.
CRASHES=$($ADB logcat -b crash -d 2>/dev/null | grep -A1 "FATAL EXCEPTION" | grep -c "Process: $PACKAGE,")
if [ "$CRASHES" = "0" ]; then
  echo "PASS: zero app crashes"; PASS=$((PASS+1))
else
  echo "FAIL: $CRASHES app crashes"; FAIL=$((FAIL+1))
  $ADB logcat -b crash -d 2>/dev/null | grep -A8 "FATAL EXCEPTION" | grep -B1 -A7 "$PACKAGE" | head -15
fi

echo ""
echo "=== SMOKE RESULT: $PASS passed, $FAIL failed ==="
if [ "$FAIL" = "0" ]; then
  echo "RELEASE SMOKE TEST GREEN"
else
  echo "RELEASE SMOKE TEST FAILED"
fi
# Exit with the failure count (0 = green), capped at 124 - below the refusal
# code 125 - so a refusal is never misread as a check count.
if [ "$FAIL" -le 124 ]; then exit "$FAIL"; else exit 124; fi
