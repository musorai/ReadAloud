#!/usr/bin/env python3
"""Disposable, digest-pinned Audiobookshelf E1 runner and scrubbed capture tools."""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import subprocess
import time
import urllib.error
import urllib.request
import zipfile

AUDITED_COMMIT = "110933d2324691dd329308486a3d70d126d6b61b"
IMAGE_DIGEST = "sha256:75bb72d40f0bc36791f24c3a1aef95cd4ddab3e1e39ad5eab9ea4fca91a9ef69"
IMAGE = "ghcr.io/advplyr/audiobookshelf@" + IMAGE_DIGEST


def load_versions(path: Path) -> dict[str, str]:
    values = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            key, separator, value = line.partition("=")
            if not separator:
                raise ValueError("invalid docker-versions.env entry")
            values[key] = value
    expected = {"ABS_AUDITED_COMMIT": AUDITED_COMMIT, "ABS_IMAGE_TAG": "3.0.1",
                "ABS_IMAGE_DIGEST": IMAGE_DIGEST, "ABS_IMAGE": IMAGE}
    if values != expected or any(x in str(values).lower() for x in ("latest", "<pinned", "unresolved")):
        raise ValueError("ABS image does not match the audited commit/tag/digest")
    return values


def _run(argv: list[str], env: dict[str, str], cwd: Path) -> str:
    result = subprocess.run(argv, cwd=cwd, env=env, text=True, capture_output=True, timeout=180)
    if result.returncode:
        raise RuntimeError(scrub_text(result.stderr or result.stdout))
    return result.stdout.strip()


def generate_fixtures(root: Path) -> None:
    for name in ("audiobook", "ebook", "hybrid", "podcast"):
        (root / name).mkdir(parents=True, exist_ok=True)
    metadata = root / "chapters.ffmeta"
    metadata.write_text(";FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=180000\ntitle=Chapter 1\n"
                        "[CHAPTER]\nTIMEBASE=1/1000\nSTART=180000\nEND=360000\ntitle=Chapter 2\n", encoding="utf-8")
    audio = root / "audiobook" / "two-chapters.m4b"
    env = dict(os.environ)
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i",
                    "sine=frequency=440:duration=360", "-i", str(metadata), "-map_metadata", "1",
                    "-c:a", "aac", "-b:a", "16k", "-y", str(audio)], check=True, env=env, capture_output=True, timeout=180)
    epub = root / "ebook" / "known.epub"
    with zipfile.ZipFile(epub, "w") as archive:
        archive.writestr("mimetype", "application/epub+zip")
        archive.writestr("META-INF/container.xml", '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        archive.writestr("content.opf", '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">readaloud-e1</dc:identifier><dc:title>E1</dc:title><dc:language>en</dc:language></metadata><manifest><item id="id12" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="id12"/></spine></package>')
        archive.writestr("chapter.xhtml", '<html xmlns="http://www.w3.org/1999/xhtml"><body><p id="p5">Known scrubbed E1 text.</p></body></html>')
    shutil.copyfile(audio, root / "hybrid" / audio.name)
    shutil.copyfile(epub, root / "hybrid" / epub.name)
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i",
                    "sine=frequency=220:duration=30", "-c:a", "libmp3lame", "-y",
                    str(root / "podcast" / "episode.mp3")], check=True, env=env, capture_output=True, timeout=180)
    for path in root.rglob("*"):
        if path.is_file():
            path.chmod(0o444)


def scrub_text(value: str, hosts: tuple[str, ...] = ()) -> str:
    for host in sorted(hosts, key=len, reverse=True):
        value = value.replace(host, "redacted-host")
    patterns = [(r"(?i)(Authorization|Cookie):\s*[^\r\n]+", r"\1: redacted"),
                (r"(?i)Bearer\s+[A-Za-z0-9._~+/=-]+", "Bearer redacted"),
                (r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "redacted"),
                (r"bok_[A-Za-z0-9]{20,}", "redacted"),
                (r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}", "redacted-email"),
                (r'("(?:password|accessToken|refreshToken|token)"\s*:\s*")[^"]*', r'\1redacted')]
    for pattern, replacement in patterns:
        value = re.sub(pattern, replacement, value)
    return value


def write_scrubbed_fixture(body_path: Path, body: bytes, metadata: dict[str, object], hosts: tuple[str, ...] = ()) -> dict[str, object]:
    body_path.parent.mkdir(parents=True, exist_ok=True)
    clean = scrub_text(body.decode("utf-8"), hosts).encode("utf-8")
    body_path.write_bytes(clean)
    required = ("method", "path", "status", "contentType", "recordedAt", "serverProduct", "serverVersion", "imageDigest")
    result = {key: metadata[key] for key in required}
    result["bodySha256"] = hashlib.sha256(clean).hexdigest()
    body_path.with_suffix(".meta.json").write_text(json.dumps(result, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    return result


def _patch(base_url: str, payload: object, token: str) -> tuple[int, bytes, str]:
    request = urllib.request.Request(base_url + "/api/me/progress/batch/update", method="PATCH",
        data=json.dumps(payload).encode(), headers={"Content-Type": "application/json", "Authorization": "Bearer " + token})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, response.read(), response.headers.get("Content-Type", "")
    except urllib.error.HTTPError as error:
        return error.code, error.read(), error.headers.get("Content-Type", "")


def capture_old_wrapper_400(base_url: str, output: Path, token: str, recorded_at: str) -> dict[str, object]:
    status, body, content_type = _patch(base_url, {"mediaProgress": [{"libraryItemId": "e1", "currentTime": 1.0}]}, token)
    if status != 400 or b"Missing request payload" not in body:
        raise AssertionError("old wrapper did not reproduce ABS 400 Missing request payload")
    raw_status, raw_body, _ = _patch(base_url, [{"libraryItemId": "e1", "currentTime": 1.0}], token)
    if raw_status != 200 or raw_body.strip() != b"OK":
        raise AssertionError("raw array did not return ABS 200 OK")
    host = urllib.request.urlsplit(base_url).hostname or ""
    return write_scrubbed_fixture(output / "batch_update_wrapper_400.json", body, {
        "method": "PATCH", "path": "/api/me/progress/batch/update", "status": status,
        "contentType": content_type, "recordedAt": recorded_at, "serverProduct": "Audiobookshelf",
        "serverVersion": "3.0.1", "imageDigest": IMAGE_DIGEST}, (host,))


def _compose(root: Path, project: str, env: dict[str, str], *args: str) -> str:
    return _run(["docker", "compose", "-p", project, "-f", str(root / "scripts/docker/abs-compose.yml"), *args], env, root)


def _verify_loaded_image(root: Path, env: dict[str, str]) -> None:
    output = _run(["docker", "image", "inspect", IMAGE, "--format", "{{json .RepoDigests}}"], env, root)
    if IMAGE not in json.loads(output):
        raise ValueError("loaded image digest does not match the audited ABS release")


def _health(base_url: str, timeout: int) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(base_url + "/healthcheck", timeout=2) as response:
                if response.status == 200:
                    return
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(0.25)
    raise TimeoutError("ABS healthcheck deadline exceeded")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--stack", required=True, choices=["abs"])
    parser.add_argument("--device")
    parser.add_argument("--timeout-seconds", type=int, default=120)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command:
        parser.error("a nested command is required after --")
    root = args.root.resolve()
    project = f"ra-test-abs-{os.getpid()}"
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    evidence = root / "build/e2e-evidence" / f"{stamp}-{os.getpid()}"
    fixtures = evidence / "fixtures"
    started = False
    child = None
    reverse_port = None
    status = 1

    def interrupt(signum, _frame):
        if child is not None and child.poll() is None:
            try:
                os.killpg(child.pid, signum)
            except ProcessLookupError:
                pass
        raise InterruptedError(signum)

    previous = {number: signal.signal(number, interrupt) for number in (signal.SIGINT, signal.SIGTERM)}
    try:
        versions = load_versions(root / "scripts/docker-versions.env")
        generate_fixtures(fixtures)
        env = dict(os.environ, ABS_IMAGE=versions["ABS_IMAGE"], ABS_FIXTURE_DIR=str(fixtures))
        print(f"ABS E1: commit={AUDITED_COMMIT} tag={versions['ABS_IMAGE_TAG']} digest={IMAGE_DIGEST}")
        started = True
        _compose(root, project, env, "up", "-d", "--wait", "--wait-timeout", str(args.timeout_seconds))
        _verify_loaded_image(root, env)
        port_text = _compose(root, project, env, "port", "abs", "13378").splitlines()[-1]
        host, port_text = port_text.rsplit(":", 1)
        port = int(port_text)
        if host not in ("127.0.0.1", "localhost", "::1") or port == 13378:
            raise ValueError("refusing non-loopback or developer ABS port")
        host_url = f"http://127.0.0.1:{port}"
        _health(host_url, args.timeout_seconds)
        device_url = host_url
        if args.device:
            reverse_port = int(_run(["adb", "-s", args.device, "reverse", "tcp:0", f"tcp:{port}"], env, root))
            device_url = f"http://127.0.0.1:{reverse_port}"
        child_env = dict(env, ABS_TEST_HOST_URL=host_url, ABS_TEST_BASE_URL=device_url,
            ABS_TEST_USERNAME=f"ra-e1-{os.getpid()}", ABS_TEST_PASSWORD=secrets.token_urlsafe(24),
            ABS_TEST_SERVER_VERSION=versions["ABS_IMAGE_TAG"], ABS_TEST_AUDITED_COMMIT=AUDITED_COMMIT,
            ABS_TEST_IMAGE_DIGEST=IMAGE_DIGEST, ABS_FIXTURE_HOST_DIR=str(fixtures), ABS_TEST_EVIDENCE_DIR=str(evidence))
        child = subprocess.Popen(command, cwd=root, env=child_env, start_new_session=True)
        status = child.wait()
    except InterruptedError as error:
        status = 128 + int(error.args[0])
    except Exception as error:
        print("E1 runner refused/failed: " + scrub_text(str(error)), file=os.sys.stderr)
        if started:
            try:
                evidence.mkdir(parents=True, exist_ok=True)
                (evidence / "docker.log").write_text(scrub_text(_compose(root, project, env, "logs", "--no-color")), encoding="utf-8")
            except Exception:
                pass
        status = 1
    finally:
        if reverse_port is not None:
            try:
                subprocess.run(["adb", "-s", args.device, "reverse", "--remove", f"tcp:{reverse_port}"], cwd=root, capture_output=True, timeout=30)
            except (OSError, subprocess.TimeoutExpired):
                status = 1
        if child is not None and child.poll() is None:
            try:
                child.wait(timeout=10)
            except subprocess.TimeoutExpired:
                os.killpg(child.pid, signal.SIGKILL)
                child.wait()
        if started:
            try:
                result = subprocess.run(["docker", "compose", "-p", project, "-f", str(root / "scripts/docker/abs-compose.yml"),
                                         "down", "-v", "--remove-orphans"], cwd=root, capture_output=True, timeout=60)
                if result.returncode and status == 0:
                    status = 1
            except (OSError, subprocess.TimeoutExpired):
                status = 1
        for number, handler in previous.items():
            signal.signal(number, handler)
    return status


if __name__ == "__main__":
    raise SystemExit(main())
