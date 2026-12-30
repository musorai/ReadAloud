#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CERT=20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a
TAG=""; OUT="$ROOT/build/source-archive"; PUBLISH=0
while [ $# -gt 0 ]; do
  case "$1" in --publish) PUBLISH=1; shift;; --output-dir) OUT="$2"; shift 2;; -*) echo "Unknown option: $1" >&2; exit 2;; *) TAG="$1"; shift;; esac
done
[[ "$TAG" =~ ^v[0-9A-Za-z._-]+$ ]] || { echo "An exact v* tag is required" >&2; exit 2; }
cd "$ROOT"
COMMIT="$(git rev-parse "refs/tags/$TAG^{commit}")"
git fetch origin refs/heads/main
git merge-base --is-ancestor "$COMMIT" FETCH_HEAD || { echo "REFUSED: tag is not an ancestor of fetched main" >&2; exit 2; }
mkdir -p "$OUT"
OUT="$(cd "$OUT" && pwd)"
ARCHIVE="$OUT/readaloud-$TAG-source.tar.gz"
APK_OUT="$OUT/app-release.apk"
PROVENANCE="$OUT/source-archive-provenance.json"
SUMS="$OUT/SHA256SUMS"
COMPLETE=0
TMP="$(mktemp -d "${TMPDIR:-/tmp}/readaloud-source.XXXXXX")"
cleanup() {
  set +e
  git -C "$ROOT" worktree remove --force "$TMP/checkout" >/dev/null 2>&1
  rm -rf "$TMP"
  if [ "$COMPLETE" = 0 ]; then rm -f "$ARCHIVE" "$APK_OUT" "$PROVENANCE" "$SUMS"; fi
}
trap cleanup EXIT
git archive --format=tar.gz --prefix="readaloud-$TAG-source/" --output="$ARCHIVE" "$COMMIT"
python3 - "$ROOT" "$ARCHIVE" "$COMMIT" <<'PY'
import pathlib,re,subprocess,sys,tarfile
root,archive,commit=map(pathlib.Path,sys.argv[1:])
names=subprocess.check_output(["git","-C",str(root),"ls-tree","-r","--name-only",str(commit)],text=True).splitlines()
if any(pathlib.PurePosixPath(n).name in (".env","local.properties") or n.lower().endswith((".jks",".keystore",".p12")) for n in names):
    raise SystemExit("REFUSED: secret-bearing filename tracked at tag")
secrets=[]
for candidate in (root/".env",root/"local.properties",root.parent/".env"):
    try: lines=candidate.read_text(encoding="utf-8").splitlines()
    except (OSError,UnicodeError): continue
    for line in lines:
        match=re.match(r"\s*(?:export\s+)?([\w.-]*(password|secret|token|api.?key)[\w.-]*)\s*[=:]\s*(.+)",line,re.I)
        if match:
            value=match[3].strip().strip(" '\"")
            if len(value)>=4: secrets.append(value.encode())
with tarfile.open(archive,"r:gz") as source:
    members=[m for m in source.getmembers() if m.isfile()]
    required=("gradlew","app/build.gradle.kts","gradle/libs.versions.toml","VENDORED_SOURCES.md")
    suffixes=set(names)
    if any(r not in suffixes for r in required) or not any("/app/src/main/assets/" in m.name for m in members):
        raise SystemExit("REFUSED: archive lacks wrapper, assets, provenance or build inputs")
    for member in members:
        payload=source.extractfile(member).read()
        if any(value in payload for value in secrets): raise SystemExit("REFUSED: local secret value occurs in source archive")
PY
git worktree add --detach "$TMP/checkout" "$COMMIT"
[ ! -f "$ROOT/local.properties" ] || cp "$ROOT/local.properties" "$TMP/checkout/local.properties"
(cd "$TMP/checkout" && ./gradlew clean assembleRelease)
APK="$TMP/checkout/app/build/outputs/apk/release/app-release.apk"
[ -s "$APK" ] || { echo "Clean tagged build produced no release APK" >&2; exit 1; }
APKSIGNER="${APKSIGNER:-$(ls -1 "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)}"
"$APKSIGNER" verify --print-certs "$APK" > "$TMP/certificate.txt"
read -r COUNT BAD < <(awk -v want="$CERT" 'tolower($0) ~ /(certificate sha-256 digest|sha-256 digest of signing certificate)/ {n++; if (tolower($NF) != want) bad++} END {print n+0,bad+0}' "$TMP/certificate.txt")
[ "$COUNT" -gt 0 ] && [ "$BAD" -eq 0 ] || { echo "REFUSED: tagged APK has wrong signing certificate" >&2; exit 2; }
cp "$APK" "$APK_OUT"
ARCHIVE_SHA="$(shasum -a 256 "$ARCHIVE" | awk '{print $1}')"
APK_SHA="$(shasum -a 256 "$APK_OUT" | awk '{print $1}')"
python3 - "$PROVENANCE" "$TAG" "$COMMIT" "$ARCHIVE_SHA" "$APK_SHA" "$CERT" <<'PY'
import json,sys
path,tag,commit,archive,apk,cert=sys.argv[1:]
with open(path,"w",encoding="utf-8") as out: json.dump({"tag":tag,"commit":commit,"archive_sha256":archive,"apk_sha256":apk,"certificate_sha256":cert},out,indent=2,sort_keys=True)
PY
(cd "$OUT" && shasum -a 256 "$(basename "$ARCHIVE")" app-release.apk source-archive-provenance.json > SHA256SUMS)
[ "$PUBLISH" = 1 ] || { echo "Assets complete; upload skipped without --publish."; COMPLETE=1; exit 0; }
[ -s "$ARCHIVE" ] && [ -s "$APK_OUT" ] && [ -s "$PROVENANCE" ] && [ -s "$SUMS" ]
gh release upload "$TAG" "$ARCHIVE" "$APK_OUT" "$PROVENANCE" "$SUMS"
COMPLETE=1
