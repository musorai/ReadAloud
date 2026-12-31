#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Offline behavior tests for the ABS live runner; no Docker, device or WAN."""
import http.server
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile
import threading
import time
import unittest

from tools import live_abs_probe as probe

ROOT = Path(__file__).resolve().parents[1]


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200 if self.path == "/healthcheck" else 404)
        self.end_headers()

    def do_PATCH(self):
        length = int(self.headers.get("Content-Length", "0"))
        payload = json.loads(self.rfile.read(length))
        wrapped = isinstance(payload, dict)
        body = b'{"error":"Missing request payload"}' if wrapped else b"OK"
        self.send_response(400 if wrapped else 200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *_args):
        pass


class LiveAbsProbeTest(unittest.TestCase):
    def setUp(self):
        (ROOT / "build").mkdir(exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.work = Path(self.temp.name)
        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.temp.cleanup()

    def sandbox(self):
        root = self.work / "repo"
        for relative in ("scripts/live-docker-tests.sh", "scripts/docker-versions.env",
                         "scripts/docker/abs-compose.yml", "tools/live_abs_probe.py"):
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)
        (root / "scripts/live-docker-tests.sh").chmod(0o755)
        fake = self.work / "bin"
        fake.mkdir()
        (fake / "docker").write_text("""#!/usr/bin/env python3
import json, os, sys
with open(os.environ['FAKE_DOCKER_LOG'], 'a') as f: f.write(json.dumps(sys.argv[1:])+'\\n')
if sys.argv[1:3] == ['image', 'inspect']:
    print(os.environ.get('FAKE_INSPECT', '["' + os.environ['ABS_IMAGE'] + '"]'))
elif sys.argv[1] == 'compose' and 'down' in sys.argv:
    if not os.environ.get('ABS_IMAGE') or not os.environ.get('ABS_FIXTURE_DIR'):
        sys.exit(91)
elif sys.argv[1] == 'compose' and 'port' in sys.argv:
    if sys.argv[-1] != '80':
        sys.exit(92)
    print('127.0.0.1:' + os.environ['FAKE_ABS_PORT'])
""")
        (fake / "adb").write_text("""#!/usr/bin/env python3
import os, sys
with open(os.environ['FAKE_ADB_LOG'], 'a') as f: f.write(' '.join(sys.argv[1:])+'\\n')
if '--remove' not in sys.argv: print('48123')
""")
        (fake / "ffmpeg").write_text("""#!/usr/bin/env python3
import pathlib, sys
pathlib.Path(sys.argv[-1]).write_bytes(b'fake-audio')
""")
        for path in fake.iterdir():
            path.chmod(0o755)
        env = dict(os.environ, PATH=str(fake) + os.pathsep + os.environ["PATH"],
                   FAKE_DOCKER_LOG=str(self.work / "docker.jsonl"), FAKE_ADB_LOG=str(self.work / "adb.log"),
                   FAKE_ABS_PORT=str(self.port), CONTEXT_CAPTURE=str(self.work / "context.json"),
                   CHILD_STARTED=str(self.work / "child-started"))
        return root, env

    def test_cleanupOnInterrupt(self):
        root, env = self.sandbox()
        process = subprocess.Popen(["bash", "scripts/live-docker-tests.sh", "--stack", "abs", "--",
            "python3", "-c", "import os,time;open(os.environ['CHILD_STARTED'],'w').close();time.sleep(30)"],
            cwd=root, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        deadline = time.monotonic() + 10
        while not Path(env["CHILD_STARTED"]).exists() and time.monotonic() < deadline:
            self.assertIsNone(process.poll())
            time.sleep(0.05)
        process.send_signal(signal.SIGINT)
        _, errors = process.communicate(timeout=15)
        self.assertEqual(130, process.returncode, errors)
        calls = (self.work / "docker.jsonl").read_text().splitlines()
        self.assertTrue(any("down" in call and "-v" in call for call in calls))
        self.assertTrue(all(call.startswith('["compose"') or call.startswith('["image"') for call in calls))

    def test_digestMustMatchAuditedCommit(self):
        root, env = self.sandbox()
        env["FAKE_INSPECT"] = '["ghcr.io/advplyr/audiobookshelf@sha256:bad"]'
        result = subprocess.run(["bash", "scripts/live-docker-tests.sh", "--stack", "abs", "--", "true"],
                                cwd=root, env=env, capture_output=True, text=True, timeout=15)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("digest", result.stderr)
        self.assertIn("down", (self.work / "docker.jsonl").read_text())
        versions = root / "scripts/docker-versions.env"
        versions.write_text(versions.read_text().replace("3.0.1", "latest"))
        with self.assertRaisesRegex(ValueError, "audited"):
            probe.load_versions(versions)

    def test_scrubbedFixtureMetadataIsDeterministic(self):
        body = b'{"token":"secret","email":"person@example.com","host":"nas.lan","password":"hidden"}'
        metadata = {"method": "GET", "path": "/api/me", "status": 200, "contentType": "application/json",
                    "recordedAt": "2026-12-29T00:00:00Z", "serverProduct": "Audiobookshelf",
                    "serverVersion": "3.0.1", "imageDigest": probe.IMAGE_DIGEST}
        outputs = []
        for name in ("one", "two"):
            path = self.work / name / "progress_get.json"
            probe.write_scrubbed_fixture(path, body, metadata, ("nas.lan",))
            outputs.append((path.read_bytes(), path.with_suffix(".meta.json").read_bytes()))
        self.assertEqual(outputs[0], outputs[1])
        self.assertNotIn(b"secret", outputs[0][0])
        self.assertNotIn(b"person@example.com", outputs[0][0])
        sidecar = json.loads(outputs[0][1])
        self.assertEqual(9, len(sidecar))
        self.assertEqual(probe.hashlib.sha256(outputs[0][0]).hexdigest(), sidecar["bodySha256"])

    def test_oldWrapper400Capture(self):
        output = self.work / "fixtures"
        result = probe.capture_old_wrapper_400(f"http://127.0.0.1:{self.port}", output,
                                               "synthetic-test-token", "2026-12-29T00:00:00Z")
        self.assertEqual(400, result["status"])
        self.assertIn("Missing request payload", (output / "batch_update_wrapper_400.json").read_text())
        self.assertNotIn("synthetic-test-token", (output / "batch_update_wrapper_400.meta.json").read_text())

    def test_nestedCommandGetsEphemeralContextAndReadOnlyFixtures(self):
        root, env = self.sandbox()
        code = "import json,os;json.dump({k:os.environ[k] for k in ('ABS_TEST_BASE_URL','ABS_FIXTURE_HOST_DIR')},open(os.environ['CONTEXT_CAPTURE'],'w'));assert os.environ['ABS_TEST_PASSWORD']"
        result = subprocess.run(["bash", "scripts/live-docker-tests.sh", "--stack", "abs", "--device", "emulator-test",
                                 "--", "python3", "-c", code], cwd=root, env=env, capture_output=True, text=True, timeout=20)
        self.assertEqual(0, result.returncode, result.stderr)
        context = json.loads((self.work / "context.json").read_text())
        self.assertEqual("http://127.0.0.1:48123", context["ABS_TEST_BASE_URL"])
        fixtures = Path(context["ABS_FIXTURE_HOST_DIR"])
        self.assertTrue((fixtures / "hybrid/known/known.epub").is_file())
        self.assertTrue((fixtures / "audiobook/two-chapters.m4b").is_file())
        compose = (root / "scripts/docker/abs-compose.yml").read_text()
        self.assertIn("127.0.0.1::80", compose)
        self.assertIn("http://127.0.0.1:80/healthcheck", compose)
        self.assertNotIn("::13378", compose)
        self.assertIn("--remove tcp:48123", (self.work / "adb.log").read_text())
        calls = [json.loads(line) for line in (self.work / "docker.jsonl").read_text().splitlines()]
        self.assertTrue(any(call[-2:] == ["abs", "80"] for call in calls if "port" in call))
        injected = probe._inject_live_context(["env", "./gradlew", "connectedDebugAndroidTest"], "http://127.0.0.1:49152")
        self.assertEqual("-Pandroid.testInstrumentationRunnerArguments.absLiveContext=http://127.0.0.1:49152", injected[2])
        self.assertNotIn("ABS_TEST_PASSWORD", " ".join(injected))
        self.assertNotIn("ABS_TEST_PASSWORD", (self.work / "docker.jsonl").read_text())

    def test_refusesMissingNestedCommandBeforeDocker(self):
        root, env = self.sandbox()
        result = subprocess.run(["bash", "scripts/live-docker-tests.sh", "--stack", "abs"],
                                cwd=root, env=env, capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(Path(env["FAKE_DOCKER_LOG"]).exists())


if __name__ == "__main__":
    unittest.main()
