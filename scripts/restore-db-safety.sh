#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PACKAGE="${PACKAGE:-org.readaloud.app.debug}"
ADB="${ADB:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
OUT="${1:-$ROOT/build/db-safety/$(date -u +%Y%m%dT%H%M%SZ)}"
[ "$PACKAGE" = "org.readaloud.app.debug" ] || { echo "REFUSED: debug package only" >&2; exit 2; }
case "${ANDROID_SERIAL:-}" in emulator-*) ;; *) echo "REFUSED: set ANDROID_SERIAL to an emulator" >&2; exit 2;; esac
[ "$("$ADB" -s "$ANDROID_SERIAL" shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || { echo "REFUSED: emulator only" >&2; exit 2; }
mkdir -p "$OUT"
TMP="$(mktemp -d "$OUT/.copy.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
"$ADB" -s "$ANDROID_SERIAL" shell am force-stop "$PACKAGE"
"$ADB" -s "$ANDROID_SERIAL" exec-out run-as "$PACKAGE" cat databases/readaloud.db > "$TMP/readaloud.db"
for SIDE in wal shm; do
  "$ADB" -s "$ANDROID_SERIAL" exec-out run-as "$PACKAGE" cat "databases/readaloud.db-$SIDE" > "$TMP/readaloud.db-$SIDE" || rm -f "$TMP/readaloud.db-$SIDE"
done
[ -s "$TMP/readaloud.db" ] || { echo "No debug database to copy" >&2; exit 1; }
python3 - "$TMP/readaloud.db" "$OUT/readaloud.db" <<'PY'
import hashlib, json, os, sqlite3, sys
source, target = sys.argv[1:]
connection = sqlite3.connect("file:%s?mode=ro" % source, uri=True)
rows = connection.execute("PRAGMA integrity_check").fetchall()
if not rows or any(row[0].lower() != "ok" for row in rows): raise SystemExit("Integrity check failed")
restored = sqlite3.connect(target)
connection.backup(restored)
restored.close(); connection.close()
check = sqlite3.connect("file:%s?mode=ro" % target, uri=True)
if check.execute("PRAGMA integrity_check").fetchone()[0].lower() != "ok": raise SystemExit("Restored copy failed verification")
check.close()
digest = hashlib.sha256(open(target, "rb").read()).hexdigest()
with open(target + ".json", "w", encoding="utf-8") as marker:
    json.dump({"package": "org.readaloud.app.debug", "database": "readaloud.db", "sha256": digest, "verified": True}, marker, sort_keys=True)
os.chmod(target, 0o600)
print("Verified debug safety copy: " + target)
PY
