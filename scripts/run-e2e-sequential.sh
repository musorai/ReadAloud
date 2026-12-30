#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
GRADLEW="${GRADLEW:-$ROOT/gradlew}"
OUT="${E2E_EVIDENCE_DIR:-${BUILD_DIR:-$ROOT/build}/e2e-evidence/$(date -u +%Y%m%dT%H%M%SZ)}"
mkdir -p "$OUT"
: > "$OUT/attempts.jsonl"
run() { # run SERIAL LABEL KIND [gradle arguments]
  local serial="$1" label="$2" kind="$3" rc; shift 3
  mkdir -p "$OUT/$label"
  set +e
  ANDROID_SERIAL="$serial" "$GRADLEW" "$@" > "$OUT/$label/gradle.log" 2>&1
  rc=$?
  set -e
  python3 - "$ROOT" "$OUT" "$serial" "$label" "$kind" "$rc" <<'PY'
import json,pathlib,shutil,sys,xml.etree.ElementTree as ET
root,out,serial,label,kind,rc=sys.argv[1:]
root=pathlib.Path(root); out=pathlib.Path(out); target=out/label
total=failures=0; classes=set(); index=0
for base in (root/"app/build/outputs/androidTest-results",root/"app/build/reports/androidTests"):
    if not base.exists(): continue
    for path in sorted(base.rglob("*")):
        if path.suffix.lower() not in (".xml",".html") or not path.is_file(): continue
        index+=1; shutil.move(str(path),str(target/("%03d-%s"%(index,path.name))))
        if path.suffix.lower()==".xml" and "androidTest-results" in str(path):
            try: tree=ET.parse(target/("%03d-%s"%(index,path.name)))
            except ET.ParseError: failures+=1; continue
            for case in tree.iter("testcase"):
                total+=1
                if case.find("failure") is not None or case.find("error") is not None:
                    failures+=1; classes.add(case.get("classname","unknown"))
record={"serial":serial,"label":label,"kind":kind,"rc":int(rc),"total":total,"failures":failures}
if total==0: record["rc"]=1
(target/"result-rc").write_text(str(record["rc"]),encoding="ascii")
with (out/"attempts.jsonl").open("a",encoding="utf-8") as stream: stream.write(json.dumps(record,sort_keys=True)+"\n")
(target/"failed-classes").write_text("\n".join(sorted(classes))+("\n" if classes else ""),encoding="utf-8")
PY
  return "$(cat "$OUT/$label/result-rc")"
}
full() {
  local serial="$1" initial="$1-initial" classes=0 solo_ok=1
  if run "$serial" "$initial" full connectedDebugAndroidTest; then return 0; fi
  while IFS= read -r class; do
    [ -n "$class" ] || continue
    classes=$((classes+1))
    run "$serial" "$serial-solo-$classes" solo connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$class" || solo_ok=0
  done < "$OUT/$initial/failed-classes"
  if run "$serial" "$serial-final" full connectedDebugAndroidTest && [ "$classes" -gt 0 ] && [ "$solo_ok" = 1 ]; then
    echo "$classes" > "$OUT/$serial.contention"
    return 0
  fi
  return 1
}
FINAL=0
full emulator-5556 || FINAL=1
full emulator-5554 || FINAL=1
python3 - "$OUT" "$FINAL" <<'PY'
import json,pathlib,sys
out=pathlib.Path(sys.argv[1]); final=int(sys.argv[2])
attempts=[json.loads(line) for line in (out/"attempts.jsonl").read_text().splitlines()]
latest={}
for attempt in attempts:
    if attempt["kind"]=="full": latest[attempt["serial"]]=attempt
solo=sum(a["kind"]=="solo" for a in attempts)
contention=sum(int(path.read_text()) for path in out.glob("*.contention"))
summary={"total":sum(a["total"] for a in latest.values()),"failures":sum(a["failures"]+bool(a["rc"]) for a in latest.values()),"soloReruns":solo,"contentionArtifacts":contention,"finalStatus":"failed" if final else "passed"}
(out/"summary.json").write_text(json.dumps(summary,indent=2,sort_keys=True)+"\n",encoding="utf-8")
print(json.dumps(summary,sort_keys=True))
raise SystemExit(final)
PY
