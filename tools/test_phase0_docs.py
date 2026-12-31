#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Stdlib checks for Phase 0 labels and truthful contributor/install docs."""
from contextlib import contextmanager
from pathlib import Path
import re
import shutil
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
DOC_PATHS = ("README.md", "AGENTS.md", "docs/e2e-testing.md")
SOURCE_PATHS = (
    "app/src/main/java/org/readaloud/app/ui/screens/discovery/DiscoveryBookViewModel.kt",
    "app/src/main/java/org/readaloud/app/ui/screens/discovery/DiscoveryBookScreen.kt",
)
LABELS = {
    "search_source_librivox", "search_source_akniga", "search_source_abs",
    "search_source_internet_archive", "search_source_knigavuhe",
    "search_source_yandex_books", "search_source_libro_fm",
    "search_source_litres", "search_source_youtube",
}


def _compact(text):
    return re.sub(r"\s+", " ", text).lower()


def audit(root):
    """Return concrete documentation/label violations; never mutates root."""
    root = Path(root)
    failures = []

    def require(path, snippets, content=None):
        text = _compact((root / path).read_text(encoding="utf-8") if content is None else content)
        for snippet in snippets:
            if _compact(snippet) not in text:
                failures.append(f"{path}: missing {snippet!r}")

    readme = (root / "README.md").read_text(encoding="utf-8")
    install = readme.split("## Install", 1)[-1].split("## Build from source", 1)[0]
    require("README.md", (
        "Advanced Flow", "Developer Mode", "one-time", "24-hour", "7 days or indefinitely",
        "installs and updates", "fail", "adb install", "permanently exempt",
        "certified Android 8+", "2027", "existing installations", "continue to run",
        "non-certified/AOSP", "GMS-free", "comprehensively sanctioned", "may change",
    ), install)
    if any(token in install for token in ("Android Developer Console", "Play Console", "adi-registration.properties")):
        failures.append("README.md: registration/account or asset instructions are out of scope")

    require("AGENTS.md", (
        "five label `when`s", "SearchDialogs", "FollowingScreen", "SavedSearchesScreen",
        "DiscoveryBookViewModel", "DiscoveryBookScreen", "SourcePrivacy", "SourceTarget",
        "ServerAuthRegistry", "SourcePage.fullPage", "RAW source page", "Saved",
        "reader.bookmark.toggle", "DISCOVERY_RECOMMENDATIONS_IMPLEMENTATION_PLAN.md",
        "zero lint errors", "no lint baseline", "rerun the failing test solo",
        "full suite per device",
    ))
    for path in ("AGENTS.md", "docs/e2e-testing.md"):
        require(path, (
            "Future Phase 2.4 — not implemented", "connectedStandardDebugAndroidTest",
            "connectedNeuralDebugAndroidTest", "sequentially",
        ))

    view_model = (root / SOURCE_PATHS[0]).read_text(encoding="utf-8")
    screen = (root / SOURCE_PATHS[1]).read_text(encoding="utf-8")
    if "providerLabelRes: Int = sourceLabelRes(recording.source)" not in view_model:
        failures.append("DiscoveryBookViewModel.kt: offers lack the shared localized label resource")
    if "private fun sourceLabel(" in view_model or "fun sourceLabel(" in screen:
        failures.append("discovery: hardcoded sourceLabel mapping remains")
    for snippet in ("stringResource(sourceLabelRes(book.source))", "stringResource(option.providerLabelRes)"):
        if snippet not in screen:
            failures.append(f"DiscoveryBookScreen.kt: missing {snippet}")

    for locale in ("values", "values-ru"):
        path = root / f"app/src/main/res/{locale}/strings.xml"
        strings = {node.attrib.get("name") for node in ET.parse(path).getroot().findall("string")}
        missing = LABELS - strings
        if missing:
            failures.append(f"{locale}: missing source labels {sorted(missing)}")
    if (root / "app/src/main/assets/adi-registration.properties").exists():
        failures.append("Google registration asset must remain absent")
    for path in DOC_PATHS:
        text = (root / path).read_text(encoding="utf-8")
        if re.search(r"(?i)(currently|now) (?:uses|supports|runs).*(?:standard|neural) (?:build )?flavors", text):
            failures.append(f"{path}: future flavors claimed as implemented")
    return failures


@contextmanager
def fixture():
    (ROOT / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="phase0-docs-", dir=ROOT / "build") as temporary:
        root = Path(temporary)
        for relative in DOC_PATHS + SOURCE_PATHS + (
            "app/src/main/res/values/strings.xml", "app/src/main/res/values-ru/strings.xml",
        ):
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, target)
        yield root


class Phase0DocsTest(unittest.TestCase):
    def test_repository_labels_and_documentation(self):
        self.assertEqual([], audit(ROOT))

    def test_normal_fixture_and_refusal_cases(self):
        with fixture() as root:
            self.assertEqual([], audit(root))
            cases = (
                ("README.md", "24-hour", "one-day", "24-hour"),
                (SOURCE_PATHS[0], "sourceLabelRes(recording.source)", "0", "localized label resource"),
                ("AGENTS.md", "Future Phase 2.4 — not implemented", "Current flavor support", "Future Phase 2.4"),
                ("docs/e2e-testing.md", "standard/neural product flavors do not\nexist in this build.",
                 "The app now supports standard build flavors.", "future flavors claimed"),
            )
            for relative, old, new, expected in cases:
                with self.subTest(relative=relative, expected=expected), fixture() as mutated:
                    path = mutated / relative
                    path.write_text(path.read_text(encoding="utf-8").replace(old, new), encoding="utf-8")
                    self.assertTrue(any(expected in finding for finding in audit(mutated)))
            (root / "app/src/main/assets").mkdir(parents=True)
            (root / "app/src/main/assets/adi-registration.properties").write_text("forbidden", encoding="utf-8")
            self.assertTrue(any("registration asset" in finding for finding in audit(root)))

    def test_temporary_fixture_cleanup(self):
        with fixture() as root:
            temporary = Path(root)
            self.assertTrue((root / "README.md").is_file())
        self.assertFalse(temporary.exists())


if __name__ == "__main__":
    unittest.main()
