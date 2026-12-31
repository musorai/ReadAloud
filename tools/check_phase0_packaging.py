# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""Offline Phase 0 dependency, license, vendor-asset and registration checks."""

import argparse
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parents[1]
DENIED_ARTIFACTS = ("junrar", "mupdf", "play-services-cast-framework", "media3-cast")
FORBIDDEN_FILENAMES = {"pdf.js", "search.js", "tts.js", "reader.html"}
ALLOWED_LICENSES = {
    "apache20": "Apache-2.0", "apachelicenseversion20": "Apache-2.0",
    "theapachesoftwarelicenseversion20": "Apache-2.0",
    "httpwwwapacheorglicenseslicense20txt": "Apache-2.0",
    "httpswwwapacheorglicenseslicense20txt": "Apache-2.0",
    "bsd2clause": "BSD-2-Clause", "the2clausebsdlicense": "BSD-2-Clause",
    "bsd3clause": "BSD-3-Clause", "thebsd3clauselicense": "BSD-3-Clause",
    "newbsdlicense": "BSD-3-Clause", "mit": "MIT", "mitlicense": "MIT",
    "themitlicense": "MIT", "ofl11": "OFL-1.1",
    "silopenfontlicense11": "OFL-1.1",
}
# Exact reviewed exceptions for existing runtime artifacts. nanojson's upstream
# license is MIT and Guava's two small artifacts are Apache-2.0, but these POMs
# omit declarations; NewPipe is GPL-3.0-or-later and Rhino is MPL-2.0. None-values
# accept only an absent declaration, never a changed proprietary declaration.
LICENSE_EXCEPTIONS = {
    "com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996": None,
    "com.google.guava:failureaccess:1.0.2": None,
    "com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava": None,
    "com.github.teamnewpipe:NewPipeExtractor:v0.27.2": "GNU General Public License v3.0 or later",
    "org.mozilla:rhino:1.8.1": "Mozilla Public License, Version 2.0",
    "org.mozilla:rhino-engine:1.8.1": "Mozilla Public License, Version 2.0",
}
ABS_BOOKMARK_KEEP = (
    "-keep,includedescriptorclasses class "
    "org.readaloud.app.data.remote.abs.AbsBookmark { *; }"
)


def denied_artifact(candidate):
    artifact = candidate.strip().strip("'\"").split(":")[1 if ":" in candidate else 0]
    artifact = artifact.lower()
    return next((name for name in DENIED_ARTIFACTS
                 if artifact == name or artifact.startswith(name + "-")), None)


def dependency_errors(candidates):
    errors = []
    for candidate in candidates:
        denied = denied_artifact(candidate)
        if denied:
            errors.append("Forbidden dependency %s in %s" % (denied, candidate.strip()))
    return errors


def vendor_name_error(relative):
    relative = str(relative)
    parts = Path(relative.lower()).parts
    if Path(relative).name.lower() in FORBIDDEN_FILENAMES or "pdfjs" in parts:
        return "Forbidden reader vendor file: " + relative
    return None


def vendor_errors(root):
    assets = Path(root) / "app/src/main/assets"
    if not assets.exists():
        return []
    errors = []
    for path in assets.rglob("*"):
        if path.is_file():
            error = vendor_name_error(path.relative_to(assets))
            if error:
                errors.append(error)
    return errors


def registration_errors(root):
    source = Path(root) / "app/src"
    if not source.exists():
        return []
    return ["Forbidden registration asset: " + str(path.relative_to(root))
            for path in source.rglob("adi-registration.properties")]


def apk_errors(apk):
    errors = []
    try:
        with zipfile.ZipFile(apk) as archive:
            for name in archive.namelist():
                lower = name.lower()
                if lower == "assets/adi-registration.properties":
                    errors.append("Forbidden registration asset in APK: " + name)
                if lower.startswith("assets/"):
                    error = vendor_name_error(name[len("assets/"):])
                    if error:
                        errors.append(error.replace("file:", "APK entry:"))
    except (OSError, zipfile.BadZipFile) as error:
        errors.append("Cannot inspect APK %s: %s" % (apk, error))
    return errors


def license_family(value):
    return ALLOWED_LICENSES.get(re.sub(r"[^a-z0-9]", "", value.lower()))


def pom_declared_licenses(path, seen=()):
    path = Path(path)
    if path in seen:
        return []
    root = ET.parse(path).getroot()
    namespace = root.tag.split("}")[0] + "}" if "}" in root.tag else ""
    declared = []
    for node in root.findall(namespace + "licenses/" + namespace + "license"):
        declared.extend(filter(None, (node.findtext(namespace + "name", default="").strip(),
                                      node.findtext(namespace + "url", default="").strip())))
    parent = root.find(namespace + "parent")
    if declared or parent is None or len(path.parents) < 5:
        return declared
    coordinates = [parent.findtext(namespace + key, default="").strip()
                   for key in ("groupId", "artifactId", "version")]
    if not all(coordinates):
        return declared
    cache = path.parents[3].parent
    parents = sorted(cache.glob("%s/%s/%s/*/*.pom" % tuple(coordinates)))
    return pom_declared_licenses(parents[0], seen + (path,)) if parents else declared


def pom_errors(records):
    errors = []
    missing = object()
    for coordinate, path in records:
        try:
            declared = pom_declared_licenses(path)
            accepted = {license_family(value) for value in declared}
            accepted.discard(None)
            exception = LICENSE_EXCEPTIONS.get(coordinate, missing)
            excepted = exception is not missing and (
                (exception is None and not declared) or exception in declared
            )
            if not accepted and not excepted:
                errors.append("Unknown or missing POM license for %s (%s): %s" %
                              (coordinate, path, ", ".join(declared) or "none"))
        except (OSError, ET.ParseError) as error:
            errors.append("Cannot inspect POM for %s: %s" % (coordinate, error))
    return errors


def source_errors(root):
    root = Path(root)
    candidates = []
    for relative in ("app/build.gradle.kts", "gradle/libs.versions.toml"):
        path = root / relative
        if path.exists():
            candidates.extend(re.findall(r"[\"']([^\"'\n]+)[\"']", path.read_text(encoding="utf-8")))
    errors = dependency_errors(candidates) + vendor_errors(root) + registration_errors(root)
    rules_path = root / "app/proguard-rules.pro"
    rules = rules_path.read_text(encoding="utf-8") if rules_path.exists() else ""
    for required in ("-keepattributes *Annotation*", ABS_BOOKMARK_KEEP):
        if required not in rules:
            errors.append("Missing R8 rule: " + required)
    if "org.readaloud.app.data.remote.abs.**" in rules:
        errors.append("Speculative broad ABS DTO keep is forbidden")
    return errors


def read_pom_listing(path):
    records = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            coordinate, pom = line.split("\t", 1)
            records.append((coordinate, Path(pom)))
    return records


def main(argv=None, root=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", action="store_true")
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--dependency-file", type=Path)
    parser.add_argument("--pom-listing", type=Path)
    args = parser.parse_args(argv)
    if not (args.source or args.apk or args.dependency_file or args.pom_listing):
        parser.error("select --source, --apk, --dependency-file or --pom-listing")
    root = Path(root) if root is not None else ROOT
    errors = source_errors(root) if args.source else []
    if args.apk:
        errors += apk_errors(args.apk)
    if args.dependency_file:
        text = args.dependency_file.read_text(encoding="utf-8")
        errors += dependency_errors(re.findall(r"[\w.-]+:[\w.-]+:[\w.+-]+", text))
    if args.pom_listing:
        errors += pom_errors(read_pom_listing(args.pom_listing))
    for error in errors:
        print("ERROR: " + error)
    if not errors:
        print("Phase 0 packaging checks passed.")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
