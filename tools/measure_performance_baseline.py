#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Measure the signed Phase 0 AVD baseline and verify later release candidates."""
import argparse
import hashlib
import json
import os
import platform
import re
import statistics
import subprocess
import sys
import time
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RELEASE_CERTIFICATE = "20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a"
PACKAGE = "org.readaloud.app"
ACTIVITY = PACKAGE + "/.MainActivity"


class BaselineError(RuntimeError):
    pass


def run(argv, cwd=ROOT, env=None):
    return subprocess.run(argv, cwd=cwd, env=env, check=True, text=True,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def existing_apk(path):
    path = Path(path)
    if not path.is_file() or path.stat().st_size == 0:
        raise BaselineError(f"missing or empty APK: {path}")
    return path


def find_tool(name):
    home = Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Library/Android/sdk")))
    tools = sorted((home / "build-tools").glob(f"*/{name}"), key=lambda p: p.parent.name)
    if not tools:
        raise BaselineError(f"Android SDK tool not found: {name}")
    return str(tools[-1])


def verify_certificate(apk, runner=run, signer=None):
    signer = signer or find_tool("apksigner")
    output = runner([signer, "verify", "--print-certs", str(existing_apk(apk))]).stdout
    digests = [line.split()[-1].lower() for line in output.splitlines()
               if "certificate sha-256 digest" in line.lower()]
    if len(digests) != 1 or digests[0] != RELEASE_CERTIFICATE:
        raise BaselineError("wrong, missing, or ambiguous release signing certificate")
    return RELEASE_CERTIFICATE


def apk_stats(path):
    apk = existing_apk(path)
    native = {}
    dex_count = 0
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        if "assets/adi-registration.properties" in names:
            raise BaselineError("forbidden Google registration asset is present")
        for info in archive.infolist():
            if re.fullmatch(r"classes\d*\.dex", info.filename):
                dex_count += 1
            match = re.fullmatch(r"lib/([^/]+)/[^/]+\.so", info.filename)
            if match:
                native.setdefault(match.group(1), []).append({
                    "path": info.filename, "compress_type": info.compress_type,
                    "file_size": info.file_size, "compress_size": info.compress_size})
    entries = [entry for group in native.values() for entry in group]
    return {"apk": {"size_bytes": apk.stat().st_size, "sha256": sha256(apk)},
            "native_libraries": {"per_abi": native, "total": {
                "count": len(entries), "file_size": sum(e["file_size"] for e in entries),
                "compress_size": sum(e["compress_size"] for e in entries)}},
            "dex_count": dex_count}


def parse_total_time(output):
    match = re.search(r"^TotalTime:\s*(\d+)\s*$", output, re.MULTILINE)
    if not match:
        raise BaselineError("am start -W returned no TotalTime")
    return int(match.group(1))


def parse_meminfo(output):
    match = re.search(r"^\s*TOTAL\s+(\d+)(?:\s|$)", output, re.MULTILINE)
    if not match:
        match = re.search(r"^\s*TOTAL PSS:\s*(\d+)", output, re.MULTILINE)
    if not match:
        raise BaselineError("dumpsys meminfo returned no TOTAL PSS")
    return int(match.group(1))


def median(samples):
    return statistics.median(samples)


def adb_path():
    return str(Path(os.environ.get("ANDROID_HOME", str(Path.home() / "Library/Android/sdk"))) /
               "platform-tools/adb")


def adb(device, *args, runner=run):
    return runner([adb_path(), "-s", device, *args]).stdout


def cold_starts(device, runner=run, count=10):
    samples = []
    for _ in range(count):
        adb(device, "shell", "am", "force-stop", PACKAGE, runner=runner)
        output = adb(device, "shell", "am", "start", "-W", "-n", ACTIVITY, runner=runner)
        samples.append(parse_total_time(output))
        time.sleep(1)
    if len(samples) != 10:  # also protects a changed count from silently weakening the baseline
        raise BaselineError("exactly ten valid cold starts are required")
    return samples


def clean_head(root, runner=run):
    status = runner(["git", "status", "--porcelain", "--untracked-files=no"], cwd=root).stdout
    if status.strip():
        raise BaselineError("dirty tracked release tree")
    return runner(["git", "rev-parse", "HEAD"], cwd=root).stdout.strip()


def utc_name():
    return datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")


def smoke_evidence(root, started):
    dirs = [p.parent for p in (root / "build/release-smoke-evidence").glob("*/crash.log")
            if (p.parent / "full.log").is_file() and p.stat().st_mtime >= started - 2]
    if not dirs:
        raise BaselineError("release smoke produced no crash/full logs")
    return max(dirs, key=lambda p: p.stat().st_mtime)


def verify_candidate(apk, device, root=ROOT, runner=run, signer=None):
    root = Path(root)
    apk = Path(apk)
    if not apk.is_absolute():
        apk = root / apk
    existing_apk(apk)
    before_head = clean_head(root, runner)
    certificate = verify_certificate(apk, runner, signer)
    before_hash = sha256(apk)
    started = time.time()
    env = os.environ.copy()
    env["ANDROID_SERIAL"] = device
    smoke_arg = str(apk.relative_to(root)) if apk.is_relative_to(root) else str(apk)
    runner(["./scripts/release-smoke.sh", "--apk", smoke_arg], cwd=root, env=env)
    evidence = smoke_evidence(root, started)
    if (evidence / "crash.log").stat().st_size or "FATAL EXCEPTION" in (evidence / "full.log").read_text():
        raise BaselineError("release smoke crash evidence is not clean")
    if sha256(apk) != before_hash or clean_head(root, runner) != before_head:
        raise BaselineError("APK hash or commit changed during smoke")
    output_dir = root / "build/release-smoke-evidence" / utc_name()
    output_dir.mkdir(parents=True)
    candidate = {"commit": before_head, "apk_sha256": before_hash,
                 "certificate_sha256": certificate, "apk_size": apk.stat().st_size,
                 "build_and_smoke_status": "passed", "timestamp_utc": utc_name(),
                 "smoke_evidence": str(evidence.relative_to(root))}
    output = output_dir / "candidate.json"
    output.write_text(json.dumps(candidate, indent=2) + "\n")
    return output


def validate_baseline(data):
    try:
        if data["schema_version"] != 1 or not data["recorded_at_utc"]:
            raise ValueError
        if not re.fullmatch(r"[0-9a-f]{40}", data["commit"]):
            raise ValueError
        apk = data["apk"]
        if not isinstance(apk["size_bytes"], int) or apk["size_bytes"] <= 0:
            raise ValueError
        if not re.fullmatch(r"[0-9a-f]{64}", apk["sha256"]):
            raise ValueError
        if not apk["version_name"] or not isinstance(apk["version_code"], int) or apk["version_code"] <= 0:
            raise ValueError
        if apk["certificate_sha256"] != RELEASE_CERTIFICATE:
            raise ValueError
        native = data["native_libraries"]
        entries = [e for group in native["per_abi"].values() for e in group]
        for entry in entries:
            if not entry["path"] or type(entry["compress_type"]) is not int:
                raise ValueError
            if min(entry["file_size"], entry["compress_size"]) < 0:
                raise ValueError
        total = native["total"]
        if total != {"count": len(entries), "file_size": sum(e["file_size"] for e in entries),
                     "compress_size": sum(e["compress_size"] for e in entries)}:
            raise ValueError
        if not isinstance(data["dex_count"], int) or data["dex_count"] <= 0:
            raise ValueError
        samples = data["cold_starts_ms"]["samples"]
        if len(samples) != 10 or any(type(v) is not int or v < 0 for v in samples):
            raise ValueError
        if data["cold_starts_ms"]["median_ms"] != median(samples):
            raise ValueError
        memory = data["memory"]
        if min(memory["idle_rss_kib"], memory["playback_rss_kib"]) <= 0 or not memory["measurement"]:
            raise ValueError
        hardware = data["hardware"]
        for key in ("serial", "model", "api", "android_release", "abis", "avd_name",
                    "host_platform", "build_variant"):
            if key not in hardware or hardware[key] in (None, "", []):
                raise ValueError
        settings = data["run_settings"]
        if settings["cold_start_count"] != 10 or not settings["playback_fixture"]:
            raise ValueError
        if "not a phone SLO claim" not in settings["scope"]:
            raise ValueError
    except (KeyError, TypeError, ValueError) as exc:
        raise BaselineError("invalid or incomplete historical baseline") from exc


def verify_recorded(baseline_path, candidate_path):
    baseline_path = Path(baseline_path)
    try:
        data = json.loads(baseline_path.read_text())
    except (OSError, json.JSONDecodeError) as exc:
        raise BaselineError("baseline is missing or not valid JSON") from exc
    validate_baseline(data)
    current = apk_stats(candidate_path)
    comparison = {
        "apk_size_delta_bytes": current["apk"]["size_bytes"] - data["apk"]["size_bytes"],
        "native_file_size_delta_bytes": (current["native_libraries"]["total"]["file_size"] -
                                           data["native_libraries"]["total"]["file_size"]),
        "native_compress_size_delta_bytes": (current["native_libraries"]["total"]["compress_size"] -
                                               data["native_libraries"]["total"]["compress_size"]),
        "dex_count_delta": current["dex_count"] - data["dex_count"],
        "baseline_commit": data["commit"], "baseline_apk_sha256": data["apk"]["sha256"],
        "candidate_apk_sha256": current["apk"]["sha256"],
    }
    print(json.dumps(comparison, indent=2))
    return comparison


def version_info(root, apk, signer, runner=run):
    gradle = (root / "app/build.gradle.kts").read_text()
    code = int(re.search(r"^\s*versionCode\s*=\s*(\d+)", gradle, re.MULTILINE).group(1))
    name = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', gradle, re.MULTILINE).group(1)
    aapt = str(Path(signer).parent / "aapt")
    badging = runner([aapt, "dump", "badging", str(apk)]).stdout
    match = re.search(r"versionCode='(\d+)' versionName='([^']+)'", badging)
    if not match or (int(match.group(1)), match.group(2)) != (code, name):
        raise BaselineError("APK version does not match app/build.gradle.kts")
    return code, name


def playing_session(device, runner=run):
    output = adb(device, "shell", "dumpsys", "media_session", runner=runner)
    index = output.find("package=" + PACKAGE)
    if index < 0 or not re.search(r"state=PLAYING\(3\)", output[index:index + 3000]):
        raise BaselineError("release smoke left no verified playing ReadAloud media session")
    return output


def measure_baseline(apk, device, output, root=ROOT):
    root = Path(root)
    candidate_path = verify_candidate(apk, device, root)
    evidence = candidate_path.parent
    candidate = json.loads(candidate_path.read_text())
    apk = root / apk if not Path(apk).is_absolute() else Path(apk)
    stats = apk_stats(apk)
    signer = find_tool("apksigner")
    code, name = version_info(root, apk, signer)
    session = playing_session(device)
    (evidence / "playback-media-session.txt").write_text(session)
    time.sleep(3)
    playback_mem = adb(device, "shell", "dumpsys", "meminfo", PACKAGE)
    playback_rss = parse_meminfo(playback_mem)
    (evidence / "meminfo-playback.txt").write_text(playback_mem)
    samples = cold_starts(device)
    time.sleep(5)
    idle_mem = adb(device, "shell", "dumpsys", "meminfo", PACKAGE)
    idle_rss = parse_meminfo(idle_mem)
    (evidence / "meminfo-idle.txt").write_text(idle_mem)
    (evidence / "cold-starts.json").write_text(json.dumps(samples, indent=2) + "\n")
    props = {key: adb(device, "shell", "getprop", prop).strip() for key, prop in {
        "model": "ro.product.model", "android_release": "ro.build.version.release",
        "abis": "ro.product.cpu.abilist", "avd_name": "ro.boot.qemu.avd_name"}.items()}
    avd = adb(device, "emu", "avd", "name").splitlines()
    if avd and avd[0].strip():
        props["avd_name"] = avd[0].strip()
    hardware = {"serial": device, "model": props["model"],
                "api": int(adb(device, "shell", "getprop", "ro.build.version.sdk").strip()),
                "android_release": props["android_release"], "abis": props["abis"].split(","),
                "avd_name": props["avd_name"], "host_platform": platform.platform(),
                "build_variant": "release-minified"}
    data = {"schema_version": 1, "recorded_at_utc": utc_name(), "commit": candidate["commit"],
            "apk": {**stats["apk"], "version_name": name, "version_code": code,
                    "certificate_sha256": candidate["certificate_sha256"]},
            "native_libraries": stats["native_libraries"], "dex_count": stats["dex_count"],
            "cold_starts_ms": {"samples": samples, "median_ms": median(samples)},
            "memory": {"idle_rss_kib": idle_rss, "playback_rss_kib": playback_rss,
                       "measurement": "dumpsys meminfo TOTAL (PSS; historical RSS field name)"},
            "hardware": hardware,
            "run_settings": {"cold_start_count": 10, "start_command": "am start -W -n " + ACTIVITY,
                             "playback_fixture": "release-smoke.sh LibriVox Count of Monte Cristo stream",
                             "playback_verification": "dumpsys media_session state=PLAYING(3)",
                             "scope": "Disposable AVD baseline; not a phone SLO claim"}}
    validate_baseline(data)
    output = root / output if not Path(output).is_absolute() else Path(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(data, indent=2) + "\n")
    print(f"Recorded measured baseline: {output}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--measure-baseline", action="store_true",
                       help="smoke the signed APK, measure ten cold starts/RSS, and write --output")
    modes.add_argument("--verify-candidate-and-smoke", action="store_true")
    modes.add_argument("--verify-recorded", action="store_true")
    parser.add_argument("--device")
    parser.add_argument("--apk")
    parser.add_argument("--baseline")
    parser.add_argument("--compare-candidate")
    parser.add_argument("--output", default="benchmarks/performance-baseline.json")
    args = parser.parse_args(argv)
    try:
        if args.verify_recorded:
            if not args.baseline or not args.compare_candidate:
                parser.error("--verify-recorded requires --baseline and --compare-candidate")
            verify_recorded(args.baseline, args.compare_candidate)
        else:
            if not args.device or not args.apk:
                parser.error("candidate/measurement modes require --device and --apk")
            if args.measure_baseline:
                measure_baseline(args.apk, args.device, args.output)
            else:
                print(verify_candidate(args.apk, args.device))
    except (BaselineError, OSError, subprocess.CalledProcessError, zipfile.BadZipFile) as exc:
        print(f"REFUSED: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
