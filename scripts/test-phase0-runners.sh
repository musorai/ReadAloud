#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CERT=20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a
TMP="$(mktemp -d "${TMPDIR:-/tmp}/phase0-runners.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
gradle_fixture() {
  mkdir -p "$1/scripts"; cp "$ROOT/scripts/run-e2e-sequential.sh" "$1/scripts/"
  cat > "$1/gradlew" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
n=0; [ ! -f "count-$ANDROID_SERIAL" ] || n="$(cat "count-$ANDROID_SERIAL")"; n=$((n+1)); echo "$n" > "count-$ANDROID_SERIAL"
echo "$ANDROID_SERIAL|$n|$*" >> calls
failed=0
if [ "${MODE:-normal}" = recover ] && [ "$ANDROID_SERIAL" = emulator-5556 ] && [ "$n" = 1 ]; then failed=1; fi
if [ "${MODE:-normal}" = finalfail ] && [ "$ANDROID_SERIAL" = emulator-5556 ] && { [ "$n" = 1 ] || [ "$n" = 3 ]; }; then failed=1; fi
mkdir -p app/build/outputs/androidTest-results/connected app/build/reports/androidTests/connected
cat > app/build/outputs/androidTest-results/connected/result.xml <<XML
<testsuite tests="1" failures="$failed"><testcase classname="example.LoadTest" name="loads">$( [ "$failed" = 1 ] && echo '<failure message="load"/>' )</testcase></testsuite>
XML
echo '<html>result</html>' > app/build/reports/androidTests/connected/index.html
[ "$failed" = 0 ]
MOCK
  chmod +x "$1/gradlew"
}
release_fixture() {
  mkdir -p "$1/scripts" "$1/bin" "$1/app/build/outputs/apk/release"
  cp "$ROOT/scripts/release-smoke.sh" "$ROOT/scripts/restore-db-safety.sh" "$1/scripts/"
  printf tracked > "$1/tracked"; printf apk > "$1/app/build/outputs/apk/release/app-release.apk"
  printf '#!/usr/bin/env bash\nexit 0\n' > "$1/scripts/smoke-test-release.sh"
  cat > "$1/bin/apksigner" <<'MOCK'
#!/usr/bin/env bash
printf 'Signer #1 certificate SHA-256 digest: %s\n' "${FAKE_CERT:?}"
MOCK
  cat > "$1/bin/aapt" <<'MOCK'
#!/usr/bin/env bash
printf '%s\n' 'A: android:name="org.readaloud.app.ui.screens.recovery.SafeModeRecoveryActivity"'
MOCK
  cat > "$1/bin/adb" <<'MOCK'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "${ADB_CALLS:?}"
state_page() { cat "${ADB_STATE:?}/page"; }
state_scroll() { cat "${ADB_STATE:?}/scroll"; }
full_ui() {
  cat <<'XML'
<node text="Home" bounds="[0,0][1,1]"/><node text="Library" bounds="[0,0][1,1]"/><node text="Saved" bounds="[0,0][1,1]"/><node content-desc="Settings" bounds="[0,0][1,1]"/><node text="About" bounds="[0,0][1,1]"/><node text="Open-source licenses" bounds="[0,0][1,1]"/><node text="AGPL" bounds="[0,0][1,1]"/><node content-desc="Настройки" bounds="[0,0][1,1]"/><node text="О приложении" bounds="[0,0][1,1]"/><node text="Лицензии ПО" bounds="[0,0][1,1]"/>
XML
}
paged_ui() {
  local page; page="$(state_page)"
  case "$page" in
    home) if [ "$(cat "$ADB_STATE/locale")" = ru ]; then printf '%s\n' '<node content-desc="Настройки" bounds="[0,0][1,1]"/>'; else printf '%s\n' '<node text="Home" bounds="[0,0][1,1]"/><node text="Library" bounds="[0,0][1,1]"/>'; fi;;
    saved) printf '%s\n' '<node text="Saved" bounds="[0,0][1,1]"/><node content-desc="Settings" bounds="[0,0][1,1]"/>';;
    settings) if [ "${FAKE_UI_MODE:?}" = below-fold ] && [ "$(state_scroll)" -gt 0 ]; then printf '%s\n' '<node text="About" bounds="[0,0][1,1]"/>'; else printf '%s\n' '<node text="Settings" bounds="[0,0][1,1]"/>'; fi;;
    about) printf '%s\n' '<node text="Open-source licenses" bounds="[0,0][1,1]"/>';;
    licenses-en) printf '%s\n' '<node text="Open-source licenses" bounds="[0,0][1,1]"/><node text="AGPL" bounds="[0,0][1,1]"/>';;
    settings-ru) if [ "${FAKE_UI_MODE:?}" = below-fold ] && [ "$(state_scroll)" -gt 0 ]; then printf '%s\n' '<node text="О приложении" bounds="[0,0][1,1]"/>'; else printf '%s\n' '<node text="Настройки" bounds="[0,0][1,1]"/>'; fi;;
    about-ru) printf '%s\n' '<node text="Лицензии ПО" bounds="[0,0][1,1]"/>';;
    licenses-ru) printf '%s\n' '<node text="Лицензии ПО" bounds="[0,0][1,1]"/><node text="AGPL" bounds="[0,0][1,1]"/>';;
    *) exit 1;;
  esac
}
case "$*" in
  *"getprop ro.kernel.qemu"*) echo 1;;
  *"settings get system system_locales"*) echo en-US;;
  *"settings get system font_scale"*) echo 1.0;;
  *"settings get global wifi_on"*|*"settings get global mobile_data"*) echo 1;;
  *"cmd uimode night") echo 'Night mode: no';;
  *"shell am start"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then
      case "$*" in *"--activity-clear-task"*) printf home > "$ADB_STATE/page";; esac
      printf 0 > "$ADB_STATE/scroll"
    fi;;
  *"cmd locale set-app-locales"*"ru-RU"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then printf ru > "$ADB_STATE/locale"; fi;;
  *"shell uiautomator dump /sdcard/phase0-smoke.xml"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then : > "$ADB_STATE/dumped"; fi;;
  *"shell input swipe 540 1700 540 800 300"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then printf '%s' "$(( $(state_scroll) + 1 ))" > "$ADB_STATE/scroll"; fi;;
  *"shell input tap"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then
      local_page="$(state_page)"
      case "$local_page:$(cat "$ADB_STATE/locale")" in
        home:en) printf saved > "$ADB_STATE/page";;
        home:ru) printf settings-ru > "$ADB_STATE/page";;
        saved:*) printf settings > "$ADB_STATE/page";;
        settings:*) printf about > "$ADB_STATE/page";;
        about:*) printf licenses-en > "$ADB_STATE/page";;
        settings-ru:*) printf about-ru > "$ADB_STATE/page";;
        about-ru:*) printf licenses-ru > "$ADB_STATE/page";;
        *) exit 1;;
      esac
      printf 0 > "$ADB_STATE/scroll"
    fi;;
  *"shell cat /sdcard/phase0-smoke.xml"*)
    if [ -n "${FAKE_UI_MODE:-}" ]; then
      [ -f "$ADB_STATE/dumped" ] || exit 1
      rm -f "$ADB_STATE/dumped"
      paged_ui
    else
      full_ui
    fi
    ;;
  *"dumpsys package"*) :;;
  *"logcat -b crash -d"*) [ -z "${FAKE_CRASH:-}" ] || printf '%s\n' "$FAKE_CRASH";;
  *"logcat -d"*) [ -z "${FAKE_FATAL:-}" ] || printf '%s\n' "$FAKE_FATAL";;
  *"exec-out run-as"*"cat databases/readaloud.db") cat "$FAKE_DB";;
  *"exec-out run-as"*) exit 1;;
esac
MOCK
  chmod +x "$1/bin/adb" "$1/bin/apksigner" "$1/bin/aapt" "$1/scripts/smoke-test-release.sh"
  git -C "$1" init -q; git -C "$1" config user.email fixture@example.invalid; git -C "$1" config user.name Fixture
  git -C "$1" add tracked; git -C "$1" commit -qm initial
}
sequentialNoParallelDevice() {
  local f="$TMP/sequential"; gradle_fixture "$f"
  (cd "$f" && bash scripts/run-e2e-sequential.sh >/dev/null)
  [ "$(sed -n 1p "$f/calls")" = 'emulator-5556|1|connectedDebugAndroidTest' ] || fail "5556 did not run first"
  [ "$(sed -n 2p "$f/calls")" = 'emulator-5554|1|connectedDebugAndroidTest' ] || fail "5554 did not run second"
  python3 - "$f/build/e2e-evidence" <<'PY'
import json,pathlib,sys
s=json.loads(next(pathlib.Path(sys.argv[1]).glob("*/summary.json")).read_text())
assert s=={"contentionArtifacts":0,"failures":0,"finalStatus":"passed","soloReruns":0,"total":2},s
PY
  echo "PASS sequentialNoParallelDevice"
}
failureSoloThenFullEvidence() {
  local f="$TMP/recovery"; gradle_fixture "$f"
  (cd "$f" && MODE=recover bash scripts/run-e2e-sequential.sh >/dev/null)
  python3 - "$f/build/e2e-evidence" <<'PY'
import json,pathlib,sys
out=next(pathlib.Path(sys.argv[1]).glob("*")); s=json.loads((out/"summary.json").read_text())
assert s["soloReruns"]==1 and s["contentionArtifacts"]==1 and s["finalStatus"]=="passed",s
assert list(out.glob("*/*.xml")) and list(out.glob("*/*.html"))
PY
  grep -q 'emulator-5556|2|connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=example.LoadTest' "$f/calls" || fail "missing solo rerun"
  rm -f "$f/count-emulator-5556" "$f/count-emulator-5554"
  if (cd "$f" && MODE=finalfail E2E_EVIDENCE_DIR="$f/finalfail" bash scripts/run-e2e-sequential.sh >/dev/null); then fail "final failure was hidden"; fi
  python3 - "$f/finalfail/summary.json" <<'PY'
import json,sys
assert json.load(open(sys.argv[1]))["finalStatus"]=="failed"
PY
  echo "PASS failureSoloThenFullEvidence"
}
trapRestoresDeviceState() {
  local f="$TMP/release"; release_fixture "$f"
  (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT="$CERT" FAKE_DB="$f/fixture.db" FAKE_CRASH= FAKE_FATAL= ANDROID_SERIAL=emulator-5556 BUILD_DIR="$f/build" bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >/dev/null)
  if (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT="$CERT" FAKE_DB="$f/fixture.db" FAKE_CRASH='Fatal signal 11 (SIGSEGV)' FAKE_FATAL= ANDROID_SERIAL=emulator-5556 BUILD_DIR="$f/build" bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >"$f/crash-refusal.log" 2>&1); then fail "non-empty crash buffer accepted"; fi
  grep -q 'REFUSED: crash buffer not empty or FATAL in full log' "$f/crash-refusal.log" || fail "crash refusal was not explicit"
  if (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT="$CERT" FAKE_DB="$f/fixture.db" FAKE_CRASH= FAKE_FATAL='FATAL EXCEPTION: main' ANDROID_SERIAL=emulator-5556 BUILD_DIR="$f/build" bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >"$f/fatal-refusal.log" 2>&1); then fail "FATAL EXCEPTION in full log accepted"; fi
  grep -q 'REFUSED: crash buffer not empty or FATAL in full log' "$f/fatal-refusal.log" || fail "FATAL refusal was not explicit"
  for state in 'settings put system font_scale 1.0' 'cmd uimode night no' 'svc wifi enable' 'svc data enable' 'set-app-locales org.readaloud.app --locales en-US'; do grep -q "$state" "$f/adb.calls" || fail "state not restored: $state"; done
  grep -q 'settings put system font_scale 2.0' "$f/adb.calls"; grep -q 'svc wifi disable' "$f/adb.calls"
  python3 - "$f/fixture.db" <<'PY'
import sqlite3,sys
c=sqlite3.connect(sys.argv[1]); c.execute("create table sample(value)"); c.commit(); c.close()
PY
  if (cd "$f" && PACKAGE=org.readaloud.app ANDROID_SERIAL=emulator-5556 bash scripts/restore-db-safety.sh "$f/refused" >/dev/null 2>&1); then fail "release database was not refused"; fi
  (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" FAKE_DB="$f/fixture.db" ANDROID_SERIAL=emulator-5556 bash scripts/restore-db-safety.sh "$f/copy" >/dev/null)
  python3 - "$f/copy/readaloud.db.json" <<'PY'
import json,sys
assert json.load(open(sys.argv[1]))["verified"] is True
PY
  for mode in below-fold missing; do
    local sf="$TMP/release-$mode"; release_fixture "$sf"
    mkdir -p "$sf/ui-state"; printf home > "$sf/ui-state/page"; printf en > "$sf/ui-state/locale"; printf 0 > "$sf/ui-state/scroll"
    if [ "$mode" = below-fold ]; then
      (cd "$sf" && ADB="$sf/bin/adb" ADB_CALLS="$sf/adb.calls" ADB_STATE="$sf/ui-state" APKSIGNER="$sf/bin/apksigner" FAKE_CERT="$CERT" FAKE_UI_MODE=below-fold FAKE_CRASH= FAKE_FATAL= ANDROID_SERIAL=emulator-5556 BUILD_DIR="$sf/build" bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >/dev/null) || fail "below-fold About was falsely refused"
      grep -q 'input swipe 540 1700 540 800 300' "$sf/adb.calls" || fail "below-fold About was found without scrolling"
    else
      if (cd "$sf" && ADB="$sf/bin/adb" ADB_CALLS="$sf/adb.calls" ADB_STATE="$sf/ui-state" APKSIGNER="$sf/bin/apksigner" FAKE_CERT="$CERT" FAKE_UI_MODE=missing FAKE_CRASH= FAKE_FATAL= ANDROID_SERIAL=emulator-5556 BUILD_DIR="$sf/build" bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >"$sf/missing.log" 2>&1); then fail "permanently missing About was accepted"; fi
      grep -q 'Missing UI check: About' "$sf/missing.log" || fail "missing About refusal was not explicit"
      [ "$(grep -c 'input swipe 540 1700 540 800 300' "$sf/adb.calls")" -eq 6 ] || fail "missing About did not exhaust six scroll attempts"
    fi
  done
  echo "PASS trapRestoresDeviceState"
}
refuseWrongCertOrDirtyRelease() {
  local f="$TMP/refusal"; release_fixture "$f"
  if (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT=deadbeef ANDROID_SERIAL=emulator-5556 bash scripts/release-smoke.sh --apk app/build/outputs/apk/release/app-release.apk >/dev/null 2>&1); then fail "wrong certificate accepted"; fi
  if (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT="$CERT" ANDROID_SERIAL=emulator-5556 bash scripts/release-smoke.sh --verify-only --apk app/build/outputs/apk/release/app-release.apk >/dev/null); then :; else fail "correct certificate refused"; fi
  echo dirty >> "$f/tracked"
  if (cd "$f" && ADB="$f/bin/adb" ADB_CALLS="$f/adb.calls" APKSIGNER="$f/bin/apksigner" FAKE_CERT="$CERT" ANDROID_SERIAL=emulator-5556 bash scripts/release-smoke.sh --verify-only --apk app/build/outputs/apk/release/app-release.apk >/dev/null 2>&1); then fail "dirty release accepted"; fi
  [ ! -e "$f/adb.calls" ] || fail "device touched during refusal"
  echo "PASS refuseWrongCertOrDirtyRelease"
}
sequentialNoParallelDevice
failureSoloThenFullEvidence
trapRestoresDeviceState
refuseWrongCertOrDirtyRelease
bash "$ROOT/scripts/check-static.sh"
echo "All Phase 0 runner scenarios passed."
