# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Temporary-repository tests for the exact-tag source release runner."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest

CERT = "20f75ba9e023d95ccbe4b211a5b08945f47777b754db1e88604ba9dbcdf21f3a"
ROOT = Path(__file__).resolve().parents[1]


def run(*args, cwd, env=None):
    return subprocess.run(args, cwd=cwd, env=env, text=True, capture_output=True)


class SourceArchiveTest(unittest.TestCase):
    def repository(self, parent, name):
        repo = parent / name
        repo.mkdir()
        for relative, content in {
            "app/build.gradle.kts": "// release build input\n",
            "gradle/libs.versions.toml": "[versions]\n",
            "VENDORED_SOURCES.md": "# Provenance\n",
            "app/src/main/assets/licenses/notice.txt": "unminified asset\n",
        }.items():
            path = repo / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        gradlew = repo / "gradlew"
        gradlew.write_text("#!/bin/sh\nset -eu\nmkdir -p app/build/outputs/apk/release\nprintf signed-apk > app/build/outputs/apk/release/app-release.apk\n", encoding="utf-8")
        gradlew.chmod(0o755)
        scripts = repo / "scripts"
        scripts.mkdir()
        shutil.copy2(ROOT / "scripts/make-source-archive.sh", scripts)
        subprocess.check_call(["git", "init", "-q", "-b", "main"], cwd=repo)
        subprocess.check_call(["git", "config", "user.email", "fixture@example.invalid"], cwd=repo)
        subprocess.check_call(["git", "config", "user.name", "Fixture"], cwd=repo)
        subprocess.check_call(["git", "add", "."], cwd=repo)
        subprocess.check_call(["git", "commit", "-qm", "source"], cwd=repo)
        subprocess.check_call(["git", "tag", "v1.0.0"], cwd=repo)
        origin = parent / (name + "-origin.git")
        subprocess.check_call(["git", "clone", "-q", "--bare", str(repo), str(origin)])
        subprocess.check_call(["git", "remote", "add", "origin", str(origin)], cwd=repo)
        signer = parent / (name + "-apksigner")
        signer.write_text("#!/bin/sh\nprintf 'Signer #1 certificate SHA-256 digest: %s\\n' \"$FAKE_CERT\"\n", encoding="utf-8")
        signer.chmod(0o755)
        gh = parent / (name + "-gh")
        gh.write_text("#!/bin/sh\nprintf '%s\\n' \"$*\" >> \"$GH_LOG\"\n", encoding="utf-8")
        gh.chmod(0o755)
        env = os.environ.copy()
        env.update(APKSIGNER=str(signer), FAKE_CERT=CERT, GH_LOG=str(parent / (name + "-uploads")), PATH=str(parent) + os.pathsep + env["PATH"])
        # The fixture's publisher must be found as `gh`, without a network client.
        link = parent / "gh"
        if not link.exists():
            shutil.copy2(gh, link)
        return repo, env

    def invoke(self, repo, env, tag="v1.0.0", publish=False):
        command = ["bash", "scripts/make-source-archive.sh", tag, "--output-dir", "out"]
        if publish:
            command.append("--publish")
        return run(*command, cwd=repo, env=env)

    def test_exactTagArchiveNoSecretAndNoUploadWithoutFlag(self):
        with tempfile.TemporaryDirectory() as temporary:
            repo, env = self.repository(Path(temporary), "exact")
            result = self.invoke(repo, env)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertFalse(Path(env["GH_LOG"]).exists())
            archive = repo / "out/readaloud-v1.0.0-source.tar.gz"
            self.assertTrue(archive.is_file())
            with tarfile.open(archive, "r:gz") as source:
                names = source.getnames()
            self.assertIn("readaloud-v1.0.0-source/gradlew", names)
            self.assertIn("readaloud-v1.0.0-source/app/src/main/assets/licenses/notice.txt", names)
            provenance = json.loads((repo / "out/source-archive-provenance.json").read_text())
            self.assertEqual(provenance["archive_sha256"], hashlib.sha256(archive.read_bytes()).hexdigest())
            self.assertEqual(provenance["certificate_sha256"], CERT)
            published = self.invoke(repo, env, publish=True)
            self.assertEqual(published.returncode, 0, published.stderr)
            self.assertIn("readaloud-v1.0.0-source.tar.gz", Path(env["GH_LOG"]).read_text())
            self.assertEqual(run("git", "diff", "--exit-code", cwd=repo).returncode, 0)

    def test_secretsAndNonAncestorAreRejectedWithoutPublishing(self):
        with tempfile.TemporaryDirectory() as temporary:
            parent = Path(temporary)
            repo, env = self.repository(parent, "secret")
            value = "phase0-secret-value-never-print"
            (repo / "local.properties").write_text("release.storePassword=" + value + "\n")
            asset = repo / "app/src/main/assets/licenses/notice.txt"
            asset.write_text(value + "\n")
            subprocess.check_call(["git", "add", str(asset)], cwd=repo)
            subprocess.check_call(["git", "commit", "-qm", "asset"], cwd=repo)
            subprocess.check_call(["git", "push", "-q", "origin", "main"], cwd=repo)
            subprocess.check_call(["git", "tag", "-f", "v1.0.0"], cwd=repo, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            result = self.invoke(repo, env)
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn(value, result.stderr + result.stdout)
            self.assertFalse(Path(env["GH_LOG"]).exists())
            self.assertFalse((repo / "out/readaloud-v1.0.0-source.tar.gz").exists())
            other, other_env = self.repository(parent, "orphan")
            subprocess.check_call(["git", "checkout", "-q", "--orphan", "isolated"], cwd=other)
            subprocess.check_call(["git", "rm", "-q", "-rf", "."], cwd=other)
            (other / "orphan").write_text("not main\n")
            subprocess.check_call(["git", "add", "orphan"], cwd=other)
            subprocess.check_call(["git", "commit", "-qm", "orphan"], cwd=other)
            subprocess.check_call(["git", "tag", "v9.9.9"], cwd=other)
            subprocess.check_call(["git", "checkout", "-q", "main"], cwd=other)
            refused = self.invoke(other, other_env, tag="v9.9.9")
            self.assertNotEqual(refused.returncode, 0)
            self.assertFalse(Path(other_env["GH_LOG"]).exists())


if __name__ == "__main__":
    unittest.main()
