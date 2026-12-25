#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${VISUAL_SERIAL:-}" ]]; then
    echo "VISUAL_SERIAL must name a disposable emulator" >&2
    exit 2
fi
if [[ "$VISUAL_SERIAL" == "emulator-5560" ]]; then
    echo "Refusing emulator-5560: visual geometry changes require a disposable AVD" >&2
    exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
REFERENCE_ROOT="/Users/jjb/Work/AI/readaloud-internal-docs/discover-v2/reference-lock"
APP_ID="${APP_ID:-org.readaloud.app.debug}"
RUN_ID="$(date +%Y%m%d-%H%M%S)"
RUN_ROOT="${VISUAL_OUTPUT_ROOT:-/Users/jjb/Work/AI/readaloud-internal-docs/discover-v2/visual-runs}/$RUN_ID"
APP_VISUAL="$RUN_ROOT/appVisual"
BOARDS="$RUN_ROOT/visual-boards"
mkdir -p "$APP_VISUAL" "$BOARDS"

if ! adb devices | awk -v serial="$VISUAL_SERIAL" 'NR > 1 && $1 == serial && $2 == "device" { found = 1 } END { exit !found }'; then
    echo "Disposable emulator $VISUAL_SERIAL is not online" >&2
    exit 2
fi

verify_reference() {
    local file="$1"
    local expected="$2"
    local actual
    actual="$(shasum -a 256 "$REFERENCE_ROOT/captures/$file" | awk '{ print $1 }')"
    if [[ "$actual" != "$expected" ]]; then
        echo "Reference integrity failure: $file" >&2
        exit 3
    fi
}

verify_reference M1.png 441350e1ebd185f3399f0ebc079bd3e1514b08602e0c40a91993b1686fd129ac
verify_reference M2.png f24009efea8f4a339fb24741145c8e842d357f72abf46d38efe1b1248156e787
verify_reference M3.png 3e8c4ed6bd9827306d936671e84a55cc52d3ed6648b5b5cde9325f195452211b
verify_reference M4.png f12ee18dc8c65e958c8d97bb6196aacf1b0b951bc753a4d54257d5951de2e0b4
verify_reference M5.png 640ca552e0b928b32a9867fc793b63753c10340d7d16d9da9236004c78c8b715
verify_reference M6.png 5d6ae299072da2d1d29eac04f3a1c3babe9b12036d89ce1f983572a496ba9523
verify_reference M7.png af16ca50139252ba1194a9e9cc1c27c6f40434fe01db413c6f34839b2a184fed
verify_reference M8.png 63a688fa5c0ec06e3fcad785176db2107bc6b5a55c2a25ff94f4b7beeba1fcd1
verify_reference M9.png fa10141fc4241d1685971b1f3ca0d442ceb51d154bd65fd898c015bba5071e32
verify_reference M10.png 2debff46f7edc524ead16b508b625c9ed86753a7fcabe92bfcf48a65e7d6f2ef

server_pid=""
cleanup() {
    local status=$?
    set +e
    adb -s "$VISUAL_SERIAL" shell wm size reset >/dev/null 2>&1
    adb -s "$VISUAL_SERIAL" shell wm density reset >/dev/null 2>&1
    adb -s "$VISUAL_SERIAL" shell settings put system font_scale 1.0 >/dev/null 2>&1
    adb -s "$VISUAL_SERIAL" reverse --remove tcp:8765 >/dev/null 2>&1
    if [[ -n "$server_pid" ]]; then
        kill "$server_pid" >/dev/null 2>&1
    fi
    exit "$status"
}
trap cleanup EXIT INT TERM

adb -s "$VISUAL_SERIAL" shell wm size 1170x2532
adb -s "$VISUAL_SERIAL" shell wm density 480
adb -s "$VISUAL_SERIAL" shell settings put system font_scale 1.0
adb -s "$VISUAL_SERIAL" shell cmd uimode night yes

java "$REPO_ROOT/scripts/VisualFixtureServer.java" 8765 "$REFERENCE_ROOT" >"$RUN_ROOT/http.log" 2>&1 &
server_pid=$!
for attempt in 1 2 3 4 5 6 7 8 9 10; do
    if curl --noproxy '*' -fsS --max-time 3 "http://127.0.0.1:8765/fixture-seed.json" >/dev/null 2>&1; then
        break
    fi
    if [[ "$attempt" == "10" ]]; then
        echo "Local fixture server did not start (see $RUN_ROOT/http.log)" >&2
        exit 4
    fi
    sleep 1
done
adb -s "$VISUAL_SERIAL" reverse tcp:8765 tcp:8765

cd "$REPO_ROOT"
ANDROID_SERIAL="$VISUAL_SERIAL" ./gradlew :app:installDebug :app:installDebugAndroidTest
rm -rf app/build/outputs/androidTest-results/connected
RUNNER_COMPONENT=$(python3 - <<'PYEOF'
import xml.etree.ElementTree as ET
r = ET.parse('app/build/intermediates/merged_manifest/debugAndroidTest/mergeDebugAndroidTestManifest/AndroidManifest.xml').getroot()
pkg = r.attrib['package']
inst = r.find('instrumentation')
cls = inst.attrib['{http://schemas.android.com/apk/res/android}name']
print(f"{pkg}/{cls}")
PYEOF
)
set +e
adb -s "$VISUAL_SERIAL" shell am instrument -w \
    -e class org.readaloud.app.ui.DiscoverVisualLockE2ETest \
    -e visualLock 1 \
    "$RUNNER_COMPONENT" >"$RUN_ROOT/instrument.log" 2>&1
inst_exit=$?
set -e
cat "$RUN_ROOT/instrument.log"
conn_rc=$inst_exit
if grep -qE "FAILURES!!!|INSTRUMENTATION_FAILED|^Error in " "$RUN_ROOT/instrument.log" || ! grep -qE "OK \([0-9]+ tests?\)" "$RUN_ROOT/instrument.log"; then
    conn_rc=1
fi

set +e
adb -s "$VISUAL_SERIAL" exec-out run-as "$APP_ID" cat files/visual-lock/capture-index.txt >"$RUN_ROOT/capture-index.txt"
index_rc=$?
set -e
if [[ "$index_rc" -ne 0 ]]; then
    echo "capture-index.txt missing (connected test aborted early; conn_rc=$conn_rc)" >&2
    exit "$conn_rc"
fi
safe_index="$RUN_ROOT/capture-index-safe.txt"
grep -E '^[A-Za-z0-9._-]+\.png\r?$' "$RUN_ROOT/capture-index.txt" | tr -d '\r' >"$safe_index" || true
if [[ ! -s "$safe_index" ]]; then
    echo "capture-index.txt had no valid .png entries (connected_rc=$conn_rc); see $RUN_ROOT/instrument.log" >&2
    exit 5
fi
missing_files=0
while IFS= read -r name; do
    [[ -z "$name" ]] && continue
    adb -s "$VISUAL_SERIAL" exec-out run-as "$APP_ID" cat "files/visual-lock/$name" >"$APP_VISUAL/$name"
    if [[ ! -s "$APP_VISUAL/$name" ]]; then
        echo "Missing or empty pulled capture: $name" >&2
        missing_files=1
    fi
done <"$safe_index"
if [[ "$missing_files" -ne 0 ]]; then
    exit 7
fi

for required in M1.png M3.png M4.png M5.png M7.png M9.png; do
    if [[ ! -s "$APP_VISUAL/$required" ]]; then
        echo "Missing required Phase A capture: $required" >&2
        exit 6
    fi
done

thresholds="$REFERENCE_ROOT/diff-thresholds.properties"
mode=()
if [[ "${CALIBRATE:-0}" == "1" ]]; then
    mode=(calibrate)
fi
set +e
java -Djava.awt.headless=true "$REPO_ROOT/scripts/VisualDiff.java" \
    "$REFERENCE_ROOT" "$APP_VISUAL" "$BOARDS" "$thresholds" "${mode[@]}"
diff_rc=$?
set -e

echo "Visual lock artifacts: $RUN_ROOT"
if [[ "$conn_rc" -ne 0 || "$diff_rc" -ne 0 ]]; then
    echo "Visual lock failed: connected_rc=$conn_rc diff_rc=$diff_rc (boards at $BOARDS)" >&2
    exit 1
fi
