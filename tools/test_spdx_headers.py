# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only
"""Sandbox behavior tests for the mechanical original-source SPDX batch."""
import hashlib, importlib, json, tempfile, unittest
from pathlib import Path
HOLDER = "Yury Yudin"
YEARS = "2026"
def spdx_tool():
    return importlib.import_module("tools.spdx_headers")
def verifier_tool():
    return importlib.import_module("tools.verify_spdx")
class SpdxHeadersTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / "tools").mkdir()
    def write(self, relative, payload):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(payload)
        return path
    def generate(self):
        return spdx_tool().main(["--dry-run", "--holder", HOLDER, "--years", YEARS], root=self.root)
    def apply(self):
        return spdx_tool().main(["--holder", HOLDER, "--years", YEARS], root=self.root)
    def manifest(self):
        return json.loads((self.root / "tools/spdx-original-files.json").read_text())
    def test_headerIdempotence(self):
        files = {
            "app/Sample.kt": b"// Existing mixed comment\n\npackage sample\n\nclass Sample\n",
            "app/Sample.java": b"package sample;\n\nclass Sample { String s = \"SPDX-License-Identifier: GPL-3.0-or-later\"; }\n",
            "build.gradle.kts": b"plugins { kotlin(\"android\") }\n",
        }
        for relative, payload in files.items(): self.write(relative, payload)
        self.assertEqual(0, self.generate()); self.assertEqual(0, self.apply())
        first = {relative: (self.root / relative).read_bytes() for relative in files}
        self.assertEqual(0, self.apply())
        self.assertEqual(first, {r: (self.root / r).read_bytes() for r in files})
        for relative, payload in first.items():
            self.assertEqual(1, payload.count(b"SPDX-License-Identifier: AGPL-3.0-only"), relative)
        self.assertTrue(first["app/Sample.kt"].startswith(b"// SPDX-FileCopyrightText:"))
        self.assertIn(b"// Existing mixed comment\n\npackage sample", first["app/Sample.kt"])
    def test_shebangAndXmlOrder(self):
        python = self.write("tools/example.py", b"#!/usr/bin/env python3\n# existing comment\nprint('ok')\n")
        xml = self.write("app/src/main/res/values/strings.xml",
            b"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!-- existing -->\n<resources/>\n")
        self.assertEqual(0, self.generate()); self.assertEqual(0, self.apply())
        self.assertTrue(python.read_bytes().startswith(
            b"#!/usr/bin/env python3\n# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin\n"
        ))
        self.assertIn(b"# existing comment\nprint('ok')", python.read_bytes())
        self.assertTrue(xml.read_bytes().startswith(
            b"<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            b"<!-- SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin -->\n"
        ))
        self.assertIn(b"<!-- existing -->\n<resources/>", xml.read_bytes())
        snapshot = python.read_bytes(), xml.read_bytes()
        self.assertEqual(0, self.apply())
        self.assertEqual(snapshot, (python.read_bytes(), xml.read_bytes()))
    def test_upstreamGplIsNeverStripped(self):
        upstream = {
            "app/GplPort.kt": b"// Copyright Upstream\n// SPDX-License-Identifier: GPL-3.0-or-later\n// Modified 2026-12-30: ported reader policy\npackage port\n",
            "app/Mit.java": b"/* MIT License\n * Permission is hereby granted, free of charge\n */\nclass Mit {}\n",
            "app/Bsd.kt": b"// Redistribution and use in source and binary forms\npackage bsd\n",
            "build/Generated.kt": b"package generated\n",
            "app/Binary.kt": b"\x00\x01\xff",
        }
        for relative, payload in upstream.items(): self.write(relative, payload)
        self.assertEqual(0, self.generate()); self.assertEqual(0, self.apply())
        self.assertEqual([], self.manifest()["files"])
        for relative, payload in upstream.items():
            self.assertEqual(payload, (self.root / relative).read_bytes(), relative); self.assertNotIn(b"AGPL-3.0-only", payload)
    def test_manifestPreservesOriginalBytes(self):
        relative = "app/src/main/java/sample/Sample.kt"
        original = b"package sample\r\n\r\nclass Sample {\r\n    fun value() = 1\r\n}\r\n"
        path = self.write(relative, original)
        self.assertEqual(0, self.generate())
        entry = self.manifest()["files"][0]
        self.assertEqual(relative, entry["path"])
        self.assertEqual(hashlib.sha256(original).hexdigest(), entry["before_sha256"])
        self.assertEqual(entry["before_sha256"], entry["after_sha256"])
        self.assertEqual(0, self.apply())
        tool = spdx_tool()
        self.assertEqual(entry["after_sha256"],
            tool.content_hash(path.read_bytes(), relative, HOLDER, YEARS))
        self.assertTrue(path.read_bytes().endswith(original))
        self.assertEqual([], verifier_tool().verify_repository(self.root))
        self.assertEqual(0, verifier_tool().main([], root=self.root))
        path.write_bytes(path.read_bytes() + b"// non-header drift\r\n")
        self.assertTrue(verifier_tool().verify_repository(self.root))
    def test_refusalLeavesTreeUntouched(self):
        clean = self.write("app/Clean.kt", b"package clean\n")
        drifted = self.write("app/Drifted.kt", b"package drifted\n")
        self.assertEqual(0, self.generate())
        drifted.write_bytes(b"package drifted\n// unexpected edit\n")
        self.assertEqual(1, self.apply())
        self.assertEqual(b"package clean\n", clean.read_bytes())
        self.assertEqual(b"package drifted\n// unexpected edit\n", drifted.read_bytes())
    def test_checkToolRejectsUnsafeManifest(self):
        self.write("app/Sample.kt", b"package sample\n")
        self.assertEqual(0, self.generate())
        manifest_path = self.root / "tools/spdx-original-files.json"
        document = self.manifest()
        document["files"][0]["path"] = "../escape.kt"
        manifest_path.write_text(json.dumps(document))
        self.assertTrue(verifier_tool().check_tool(self.root))
        self.assertFalse((self.root.parent / "escape.kt").exists())
if __name__ == "__main__":
    unittest.main()
