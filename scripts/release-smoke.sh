#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CERT=20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a
PACKAGE=org.readaloud.app
APK=""; VERIFY_ONLY=0
while [ $# -gt 0 ]; do
  case "$1" in --apk) APK="$2"; shift 2;; --verify-only) VERIFY_ONLY=1; shift;; *) echo "Usage: release-smoke.sh --apk APK [--verify-only]" >&2; exit 2;; esac
done
[ -n "$APK" ] && [ -s "$APK" ] || { echo "REFUSED: exact non-empty release APK required" >&2; exit 2; }
APK="$(cd "$(dirname "$APK")" && pwd)/$(basename "$APK")"
ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
APKSIGNER="${APKSIGNER:-$(ls -1 "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)}"
[ -n "$APKSIGNER" ] && [ -x "$APKSIGNER" ] || { echo "REFUSED: apksigner not found" >&2; exit 2; }
[ -z "$(git -C "$ROOT" status --porcelain --untracked-files=no)" ] || { echo "REFUSED: dirty tracked release tree" >&2; exit 2; }
TMP="$(mktemp -d "${TMPDIR:-/tmp}/readaloud-release-smoke.XXXXXX")"
EVIDENCE="${BUILD_DIR:-$ROOT/build}/release-smoke-evidence/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$EVIDENCE"
cleanup() { rm -rf "$TMP"; }
trap cleanup EXIT
"$APKSIGNER" verify --print-certs "$APK" > "$EVIDENCE/certificate.txt"
read -r COUNT BAD < <(awk -v want="$CERT" 'tolower($0) ~ /(certificate sha-256 digest|sha-256 digest of signing certificate)/ {n++; if (tolower($NF) != want) bad++} END {print n+0,bad+0}' "$EVIDENCE/certificate.txt")
[ "$COUNT" -gt 0 ] && [ "$BAD" -eq 0 ] || { echo "REFUSED: wrong or ambiguous signing certificate" >&2; exit 2; }
[ "$VERIFY_ONLY" = 0 ] || { echo "Release certificate verified."; exit 0; }
case "${ANDROID_SERIAL:-}" in emulator-*) ;; *) echo "REFUSED: name a disposable emulator with ANDROID_SERIAL" >&2; exit 2;; esac
ADB_CMD=("$ADB" -s "$ANDROID_SERIAL")
[ "$("${ADB_CMD[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || { echo "REFUSED: target is not an emulator" >&2; exit 2; }
LOCALE="$("${ADB_CMD[@]}" shell settings get system system_locales | tr -d '\r')"
FONT="$("${ADB_CMD[@]}" shell settings get system font_scale | tr -d '\r')"
WIFI="$("${ADB_CMD[@]}" shell settings get global wifi_on | tr -d '\r')"
DATA="$("${ADB_CMD[@]}" shell settings get global mobile_data | tr -d '\r')"
NIGHT="$("${ADB_CMD[@]}" shell cmd uimode night | grep -q yes && echo yes || echo no)"
restore() {
  set +e
  if [ -n "$LOCALE" ] && [ "$LOCALE" != null ]; then "${ADB_CMD[@]}" shell cmd locale set-app-locales "$PACKAGE" --locales "$LOCALE"; else "${ADB_CMD[@]}" shell cmd locale reset-app-locales "$PACKAGE"; fi
  "${ADB_CMD[@]}" shell settings put system font_scale "$FONT"
  "${ADB_CMD[@]}" shell cmd uimode night "$NIGHT"
  "${ADB_CMD[@]}" shell svc wifi "$([ "$WIFI" = 1 ] && echo enable || echo disable)"
  "${ADB_CMD[@]}" shell svc data "$([ "$DATA" = 1 ] && echo enable || echo disable)"
  "${ADB_CMD[@]}" shell rm -f /sdcard/phase0-smoke.xml
  rm -rf "$TMP"
}
trap restore EXIT
BEFORE="$(shasum -a 256 "$APK" | awk '{print $1}')"
mkdir -p "$TMP/scripts" "$TMP/app/build/outputs/apk/release"
ln -s "$APK" "$TMP/app/build/outputs/apk/release/app-release.apk"
ln -s "$ROOT/scripts/smoke-test-release.sh" "$TMP/scripts/smoke-test-release.sh"
(cd "$TMP" && ANDROID_SERIAL="$ANDROID_SERIAL" bash scripts/smoke-test-release.sh) | tee "$EVIDENCE/base-smoke.log"
ui_dump() { "${ADB_CMD[@]}" shell uiautomator dump /sdcard/phase0-smoke.xml >/dev/null; "${ADB_CMD[@]}" shell cat /sdcard/phase0-smoke.xml > "$EVIDENCE/$1.xml"; }
ui_need() {
  local attempt
  if [ ! -s "$EVIDENCE/$1.xml" ]; then
    echo "Missing UI dump: $1" >&2
    exit 1
  fi
  if grep -qF "$2" "$EVIDENCE/$1.xml"; then
    return 0
  fi
  for attempt in 1 2 3 4 5 6; do
    "${ADB_CMD[@]}" shell input swipe 540 1700 540 800 300
    sleep 1
    ui_dump "$1"
    if [ -s "$EVIDENCE/$1.xml" ] && grep -qF "$2" "$EVIDENCE/$1.xml"; then
      return 0
    fi
  done
  echo "Missing UI check: $2" >&2
  exit 1
}
tap_text() {
  local xy attempt
  for attempt in 0 1 2 3 4 5; do
    xy="$(python3 - "$EVIDENCE/$1.xml" "$2" <<'PY'
import re,sys
text=open(sys.argv[1],encoding="utf-8").read()
m=re.search(r'(?:text|content-desc)="'+re.escape(sys.argv[2])+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',text)
print("NOTFOUND" if not m else "%d %d"%((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2))
PY
)"
    if [ "$xy" != NOTFOUND ]; then
      "${ADB_CMD[@]}" shell input tap $xy
      sleep 1
      return 0
    fi
    "${ADB_CMD[@]}" shell input swipe 540 1700 540 800 300
    ui_dump "$1"
  done
  echo "Cannot tap: $2" >&2
  return 1
}
"${ADB_CMD[@]}" shell cmd uimode night yes
"${ADB_CMD[@]}" shell settings put system font_scale 1.3
"${ADB_CMD[@]}" shell am start -n "$PACKAGE/.MainActivity" >/dev/null
ui_dump home; ui_need home 'Home'; tap_text home Library; ui_dump saved; ui_need saved 'Saved'
tap_text saved Settings; ui_dump settings; ui_need settings 'About'; tap_text settings About; ui_dump about
"${ADB_CMD[@]}" shell svc wifi disable; "${ADB_CMD[@]}" shell svc data disable
tap_text about 'Open-source licenses'; ui_dump licenses-en; ui_need licenses-en 'Open-source licenses'; ui_need licenses-en 'AGPL'
"${ADB_CMD[@]}" shell cmd locale set-app-locales "$PACKAGE" --locales ru-RU
"${ADB_CMD[@]}" shell settings put system font_scale 2.0
"${ADB_CMD[@]}" shell am start --activity-clear-task -n "$PACKAGE/.MainActivity" >/dev/null
ui_dump home-ru; tap_text home-ru 'Настройки'; ui_dump settings-ru; ui_need settings-ru 'О приложении'; tap_text settings-ru 'О приложении'; ui_dump about-ru
tap_text about-ru 'Лицензии ПО'; ui_dump licenses-ru; ui_need licenses-ru 'Лицензии ПО'; ui_need licenses-ru 'AGPL'
"${ADB_CMD[@]}" shell dumpsys package "$PACKAGE" > "$EVIDENCE/package.txt"
"$(dirname "$APKSIGNER")/aapt" dump xmltree "$APK" AndroidManifest.xml >> "$EVIDENCE/package.txt"
grep -q SafeModeRecoveryActivity "$EVIDENCE/package.txt"
"${ADB_CMD[@]}" logcat -b crash -d > "$EVIDENCE/crash.log"
"${ADB_CMD[@]}" logcat -d > "$EVIDENCE/full.log"
if [ -s "$EVIDENCE/crash.log" ] || grep -q 'FATAL EXCEPTION' "$EVIDENCE/full.log"; then
  echo "REFUSED: crash buffer not empty or FATAL in full log" >&2
  exit 1
fi
AFTER="$(shasum -a 256 "$APK" | awk '{print $1}')"
[ "$BEFORE" = "$AFTER" ]
printf '%s  %s\n' "$AFTER" "$(basename "$APK")" > "$EVIDENCE/APK-SHA256"
echo "Phase 0 release smoke passed with restored device state."
