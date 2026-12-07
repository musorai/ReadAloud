#!/bin/bash
# Manual end-to-end smoke test of the release APK on the connected emulator.
# Walks the flows from docs/e2e-testing.md against the minified artifact.
# Assertions use visible text / content-desc (uiautomator does not expose
# Compose testTags). Emulator locale is en-US -> English strings.
# Usage: scripts/smoke-test-release.sh
set -u
ADB=~/Library/Android/sdk/platform-tools/adb
APK=app/build/outputs/apk/release/app-release.apk
PASS=0
FAIL=0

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
  $ADB shell uiautomator dump /sdcard/smoke.xml >/dev/null 2>&1
  $ADB shell cat /sdcard/smoke.xml > "$1" 2>/dev/null
}

topmost_coords_of() { # like coords_of but picks the topmost match (top bar vs bottom bar)
  python3 -I -c "
import re
xml = open('$1').read()
best = None
for m in re.finditer(r'$2[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', xml):
    y = (int(m.group(2))+int(m.group(4)))//2
    x = (int(m.group(1))+int(m.group(3)))//2
    if best is None or y < best[1]:
        best = (x, y)
if best:
    print(best[0], best[1])
else:
    print('NOTFOUND')"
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

scroll_to_top() { # swipe down repeatedly to reach the top of a long column
  local i
  for i in 1 2 3 4 5 6 7 8; do
    $ADB shell input swipe 540 800 540 1700 250; sleep 0.3
  done
}

coords_of() { # coords_of <xml> <attr-regex-before-bounds> -> "x y" or NOTFOUND
  python3 -I -c "
import sys, re
xml = open('$1').read()
m = re.search(r'$2[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', xml)
if m:
    print((int(m.group(1))+int(m.group(3)))//2, (int(m.group(2))+int(m.group(4)))//2)
else:
    print('NOTFOUND')"
}

tap_coords() {
  [ "$1" = "NOTFOUND" ] && { echo "  (tap skipped: NOTFOUND)"; return 1; }
  set -- $1
  $ADB shell input tap "$1" "$2"
}

echo "=== Installing release APK ==="
$ADB install -r "$APK" 2>&1 | tail -1
# Fresh app state: clears saved positions so the detail button deterministically
# says "Play" (not "Resume") and playback state starts clean.
$ADB shell pm clear org.readaloud.app >/dev/null 2>&1
$ADB logcat -c -b crash 2>/dev/null
$ADB logcat -c 2>/dev/null
$ADB shell am start -n org.readaloud.app/.MainActivity >/dev/null 2>&1
sleep 10

echo "=== Flow 1: Home launches ==="
dump /tmp/s1.xml
check "home: new releases header" "New releases" /tmp/s1.xml
check "home: bottom tab Home" 'text="Home"' /tmp/s1.xml
check "home: bottom tab Library" 'text="Library"' /tmp/s1.xml
check_absent "home: no Downloads tab" 'text="Downloads"' /tmp/s1.xml

echo "=== Flow 2: Discover tab (unified catalogue) ==="
C=$(coords_of /tmp/s1.xml 'text="Discover"')
tap_coords "$C"; sleep 3
dump /tmp/s2.xml
# The top bar no longer carries a source dropdown: sources are enabled in
# Settings and the query composes them. The federated genre chip bar is the
# browse landing.
check "discover: genre chip Drama" 'text="Drama"' /tmp/s2.xml
check "discover: all-sources facet chip" 'text="All sources"' /tmp/s2.xml
C=$(topmost_coords_of /tmp/s2.xml 'content-desc="Search"')
tap_coords "$C"; sleep 2
dump /tmp/s2.xml
check "discover: field label after open" "Search audiobooks" /tmp/s2.xml

echo "=== Flow 3: book detail ==="
C=$(coords_of /tmp/s2.xml 'text="Search audiobooks"')
tap_coords "$C"; sleep 1
$ADB shell input text "count"
# The feed is network-bound; poll instead of sleeping a fixed window.
wait_for "Count of Monte Cristo" /tmp/s3.xml 25 || dump /tmp/s3.xml
check "search: results contain Count of Monte Cristo" "Count of Monte Cristo" /tmp/s3.xml
# Availability-first: the results header offers the explicit expansion.
check "discover: availability-first mode chip" "Available audiobooks" /tmp/s3.xml
C=$(coords_of /tmp/s3.xml 'text="Count of Monte Cristo"')
tap_coords "$C"
wait_for "Count of Monte Cristo" /tmp/s4.xml 15 || dump /tmp/s4.xml
check "detail: title" "Count of Monte Cristo" /tmp/s4.xml
# Phase 12's narrator row adds height: the chapters line and the action row
# can sit below the fold. Scroll them into view instead of polling for them.
scroll_until_found "chapters" /tmp/s4.xml 4
check "detail: chapters count" "chapters" /tmp/s4.xml
# Button reads "Play" fresh, "Resume" when a saved position exists - accept both
C=$(coords_of /tmp/s4.xml 'text="Play"')
[ "$C" = "NOTFOUND" ] && C=$(coords_of /tmp/s4.xml 'text="Resume"')
if [ "$C" = "NOTFOUND" ]; then
  scroll_until_found "Play" /tmp/s4.xml 2 || scroll_until_found "Resume" /tmp/s4.xml 2
  C=$(coords_of /tmp/s4.xml 'text="Play"')
  [ "$C" = "NOTFOUND" ] && C=$(coords_of /tmp/s4.xml 'text="Resume"')
fi
if [ "$C" != "NOTFOUND" ]; then echo "PASS: detail: play/resume button"; PASS=$((PASS+1)); else echo "FAIL: detail: play/resume button"; FAIL=$((FAIL+1)); fi
check "detail: back arrow" 'content-desc="Back"' /tmp/s4.xml

echo "=== Flow 4: play -> player ==="
tap_coords "$C"
wait_for "Count of Monte Cristo" /tmp/s5.xml 12 || dump /tmp/s5.xml
# notification permission dialog may appear AFTER the tap - check the post-tap dump
C=$(coords_of /tmp/s5.xml 'text="Allow"')
if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 2; dump /tmp/s5.xml; fi
check "player: book title" "Count of Monte Cristo" /tmp/s5.xml
check "player: chapters button" 'text="Chapters"' /tmp/s5.xml
check "player: back arrow" 'content-desc="Back"' /tmp/s5.xml
check_absent "player: bottom bar hidden (no Library tab)" 'text="Library"' /tmp/s5.xml

echo "=== Flow 5: player back -> detail ==="
C=$(coords_of /tmp/s5.xml 'content-desc="Back"')
tap_coords "$C"
sleep 2
scroll_until_found "chapters" /tmp/s6.xml 4
check "back on detail: chapters" "chapters" /tmp/s6.xml
check "detail: bottom bar visible" 'text="Library"' /tmp/s6.xml

echo "=== Flow 6: mini-player on search ==="
$ADB shell input keyevent KEYCODE_BACK
wait_for "Count of Monte Cristo" /tmp/s7.xml 12 || dump /tmp/s7.xml
check "mini-player: title shown" "Count of Monte Cristo" /tmp/s7.xml
check "mini-player: play/pause control" 'content-desc="Pause"' /tmp/s7.xml
C=$(python3 -I -c "
import re
xml = open('/tmp/s7.xml').read()
# mini-player sits above the bottom bar: find the Pause control's y, tap left of it
m = re.search(r'content-desc=\"Pause\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', xml)
if m:
    y = (int(m.group(2))+int(m.group(4)))//2
    print(300, y)
else:
    print('NOTFOUND')")
tap_coords "$C"; sleep 3
dump /tmp/s8.xml
check "mini-player tap opens player" 'text="Chapters"' /tmp/s8.xml
C=$(coords_of /tmp/s8.xml 'content-desc="Back"')
tap_coords "$C"; sleep 2

echo "=== Flow 7: settings flow ==="
# Flow 6 ends on a tab screen (gear visible); back once only if the gear is absent.
dump /tmp/s9.xml
C=$(coords_of /tmp/s9.xml 'content-desc="Settings"')
if [ "$C" = "NOTFOUND" ]; then
  $ADB shell input keyevent KEYCODE_BACK; sleep 2
  dump /tmp/s9.xml
  C=$(coords_of /tmp/s9.xml 'content-desc="Settings"')
fi
tap_coords "$C"; sleep 3
dump /tmp/s10.xml
check "settings: rendered" "Audiobook sources" /tmp/s10.xml
check_absent "settings: no bottom bar" 'text="Library"' /tmp/s10.xml
check "settings: back arrow" 'content-desc="Back"' /tmp/s10.xml
C=$(coords_of /tmp/s10.xml 'content-desc="Back"')
tap_coords "$C"; sleep 2

echo "=== Flow 8: library tabs ==="
C=$(coords_of /tmp/s9.xml 'text="Library"')
[ "$C" = "NOTFOUND" ] && { dump /tmp/s11.xml; C=$(coords_of /tmp/s11.xml 'text="Library"'); }
tap_coords "$C"; sleep 3
dump /tmp/s12.xml
check "library: All tab" 'text="All"' /tmp/s12.xml
check "library: Downloaded tab" 'text="Downloaded"' /tmp/s12.xml

echo "=== Flow 10: Audiobookshelf live server (gated) ==="
if curl -s -o /dev/null http://localhost:13378/; then
  # Navigate to settings from wherever we are: tap the gear if present.
  dump /tmp/s13.xml
  C=$(coords_of /tmp/s13.xml 'content-desc="Settings"')
  if [ "$C" = "NOTFOUND" ]; then
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
    dump /tmp/s13.xml
    C=$(coords_of /tmp/s13.xml 'content-desc="Settings"')
  fi
  tap_coords "$C"; sleep 3
  # Settings grew (shelf preferences, notification controls): scroll until the
  # ABS section is on screen instead of assuming it is.
  scroll_until_found "Audiobookshelf server" /tmp/s14.xml 8
  check "abs: section rendered" "Audiobookshelf server" /tmp/s14.xml
  # The soft keyboard covers lower fields after each input: dismiss it and
  # re-dump before every field so taps land on the field, not a key.
  type_into() { # type_into <label-text> <value> [dismiss-keyboard]
    if [ "${3:-}" = "back" ]; then
      $ADB shell input keyevent KEYCODE_BACK; sleep 1
    fi
    dump /tmp/sf.xml
    local C
    C=$(coords_of /tmp/sf.xml "text=\"$1\"")
    if [ "$C" = "NOTFOUND" ]; then
      # The field may sit just below the fold after the keyboard dismiss.
      $ADB shell input swipe 540 1500 540 900 300; sleep 1
      dump /tmp/sf.xml
      C=$(coords_of /tmp/sf.xml "text=\"$1\"")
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
  scroll_until_found "Connect" /tmp/s15.xml 5
  C=$(coords_of /tmp/s15.xml 'text="Connect"'); tap_coords "$C"; sleep 4
  scroll_until_found "Connected to" /tmp/s16.xml 10
  check "abs: connected" "Connected to" /tmp/s16.xml
  # The default-source chip is retired (unified catalogue): a configured
  # server joins the discovery scope automatically. Prove it through the
  # source facet dialog on Discover, which lists eligible sources only.
  # Settings hides the bottom bar: go back to a tab screen first.
  dump /tmp/s16.xml
  C=$(coords_of /tmp/s16.xml 'content-desc="Back"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 2; fi
  scroll_to_top
  sleep 1
  dump /tmp/s16.xml
  C=$(coords_of /tmp/s16.xml 'text="Discover"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 3; fi
  dump /tmp/s17.xml
  C=$(coords_of /tmp/s17.xml 'text="All sources"')
  if [ "$C" = "NOTFOUND" ]; then
    echo "FAIL: abs: source facet chip not found"; FAIL=$((FAIL+1))
  else
    tap_coords "$C"; sleep 2
    dump /tmp/s17.xml
    check "abs: server eligible in source facet" "Audiobookshelf" /tmp/s17.xml
    C=$(coords_of /tmp/s17.xml 'text="Done"')
    [ "$C" = "NOTFOUND" ] && C=$(coords_of /tmp/s17.xml 'content-desc="Back"')
    tap_coords "$C"; sleep 1
  fi
  dump /tmp/s18.xml
  C=$(coords_of /tmp/s18.xml 'text="Home"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 4; fi
  dump /tmp/s18.xml
  # Live browse/play/copy against the real server is the manual register's
  # job (uiautomator cannot reliably drive the Compose top bar); here we
  # prove the release build survives the source configuration and Home renders.
  check "abs: home renders after configuration" "New releases" /tmp/s18.xml
else
  echo "SKIP: no local Audiobookshelf server on :13378"
fi

echo "=== Flow 11: Knigavuhe (opt-in source, live) ==="
# Live-provider register entry (design 6): the opt-in source enables from
# Settings, a Cyrillic search federates it, and a result opens with hosted
# chapters. Gated on site reachability, like the ABS flow.
if curl -s -o /dev/null -m 12 -A "Mozilla/5.0" https://knigavuhe.org/; then
  dump /tmp/s19.xml
  C=$(coords_of /tmp/s19.xml 'content-desc="Settings"')
  if [ "$C" = "NOTFOUND" ]; then
    $ADB shell input keyevent KEYCODE_BACK; sleep 1
    dump /tmp/s19.xml
    C=$(coords_of /tmp/s19.xml 'content-desc="Settings"')
  fi
  tap_coords "$C"; sleep 3

  # Helpers: tap the Switch on a source row's right edge; read its state.
  # The Python lives in a temp file (heredoc): inline quoting through bash
  # double quotes mangles the regexes.
  KV_HELPER=$(mktemp)
  cat > "$KV_HELPER" <<'KVHELPER'
import re, sys
mode, label = sys.argv[1], sys.argv[2]
xml = open("/tmp/skv.xml").read()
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
    scroll_until_found "$1" /tmp/skv.xml 8 || true
    # Let the list settle before computing coordinates: a tap during
    # scroll inertia lands on a moved row (the failed-run pattern).
    sleep 1
    dump /tmp/skv.xml
    local xy
    xy=$(python3 "$KV_HELPER" y "$1")
    if [ "$xy" = "NOTFOUND" ]; then echo "  (row $1 switch not found)"; return 1; fi
    $ADB shell input tap $xy; sleep 1
  }
  set_source_state() { # <label> <true|false> - tap until the state reads back
    local label="$1" want="$2" i st
    for i in 1 2 3; do
      tap_row_switch "$label" || true
      dump /tmp/skv.xml
      st=$(switch_state "$label")
      if [ "$st" = "$want" ]; then return 0; fi
      sleep 1
    done
    return 1
  }
  switch_state() { # <label> -> true/false/NOTFOUND
    python3 "$KV_HELPER" s "$1"
  }

  # Isolation: LibriVox and Akniga off (they carry the genre vocabularies),
  # Internet Archive left ON deliberately: it contributes no genre vocabulary,
  # and disabling the LAST default source trips the pre-existing collapse
  # quirk (an empty list re-enables everything). With LV+AK off and KV on,
  # the Explore Genres lane can only be backed by Knigavuhe. Each toggle is
  # verified by reading the switch state back, with retries.
  for label in "LibriVox" "Akniga"; do
    if set_source_state "$label" "false"; then
      echo "PASS: kv: $label disabled"; PASS=$((PASS+1))
    else
      echo "FAIL: kv: $label disable"; FAIL=$((FAIL+1))
    fi
  done
  scroll_until_found "Книга в Ухе" /tmp/skv.xml 8 || true
  check "kv: toggle row rendered" "Книга в Ухе" /tmp/skv.xml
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
  C=$(coords_of /tmp/skv.xml 'content-desc="Back"')
  tap_coords "$C"; sleep 2
  dump /tmp/s20.xml
  C=$(coords_of /tmp/s20.xml 'text="Home"')
  if [ "$C" != "NOTFOUND" ]; then tap_coords "$C"; sleep 3; fi
  dump /tmp/s20.xml
  # The first Knigavuhe genre chip: the lane is a horizontal LazyRow, so only
  # composed chips are visible to uiautomator. With the genre-carrying
  # sources disabled, the first chip IS Knigavuhe's.
  if scroll_until_found "Фантастика и фэнтези" /tmp/s20.xml 6; then
    check "kv: genre lane shows the Knigavuhe vocabulary" "Фантастика и фэнтези" /tmp/s20.xml
  else
    echo "FAIL: kv: genre lane vocabulary missing"
    FAIL=$((FAIL+1))
  fi
else
  echo "SKIP: knigavuhe.org unreachable"
fi

echo "=== Flow 9: crash buffer ==="
# Count only crashes in the app's process - uiautomator's own UiAutomation
# conflicts ("already registered") are harness artifacts, not app crashes.
CRASHES=$($ADB logcat -b crash -d 2>/dev/null | grep -A1 "FATAL EXCEPTION" | grep -c "Process: org.readaloud.app")
if [ "$CRASHES" = "0" ]; then
  echo "PASS: zero app crashes"; PASS=$((PASS+1))
else
  echo "FAIL: $CRASHES app crashes"; FAIL=$((FAIL+1))
  $ADB logcat -b crash -d 2>/dev/null | grep -A8 "FATAL EXCEPTION" | grep -B1 -A7 "org.readaloud.app" | head -15
fi

echo ""
echo "=== SMOKE RESULT: $PASS passed, $FAIL failed ==="
[ "$FAIL" = "0" ] && echo "RELEASE SMOKE TEST GREEN" || echo "RELEASE SMOKE TEST FAILED"