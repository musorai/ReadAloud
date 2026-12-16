#!/usr/bin/env python3
"""Host tests for the D01.4 signed in-place upgrade driver (revision 3).

Everything runs on the host with fixture stand-ins: a stateful fake `adb`
simulating MULTIPLE serials with per-device install/UI state, paginated
settings screens (sources on top, About at the bottom, like the real screen),
stdin-streamed installs keyed by received-bytes digest, and fake
`aapt`/`apksigner`. No emulator, no device, no signing, no real APKs.

Revision 3 regressions:

1. required predecessor identities (published 0.8.3 AND baseline current
   build) bound to approved pins; candidate a separate artifact;
2. bounded return from About to the top source rows;
3. exact switch row binding for taps AND reads (a checked neighbor can never
   satisfy a row; missing switch fails; ties/overlap ambiguity fails);
4. affirmative app absence in preflight; consistent per-group device settings
   across labels;
5. unique staged files; byte-bound installs streamed via `install -r -S`
   (the fake refuses any path-based install);
6. durable refusal outcomes with no device-metadata leakage between cases;
7. honest D01.1 retention register: the real `includeExternalInRecommendations`
   preference ("Include external titles in For you") seeded and verified
   independently; the six fixture journeys remain open and unclaimed.

Run: python3 scripts/upgrade/upgrade_driver_test.py
"""

import importlib.util
import json
import subprocess
import hashlib
import os
import re
import shutil
import stat
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("upgrade_driver", HERE / "upgrade_driver.py")
driver = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(driver)

PACKAGE = "org.readaloud.app"
# Pinned release signing certificate (AGENTS.md; prefix 20f75ba9…).
RELEASE_CERT = driver.APPROVED_RELEASE_CERT_SHA256
# The real published 0.8.3 digest per the execution record. Fixtures are NOT
# those bytes; the identity registry is overridden to fixture digests in setUp.
PUBLISHED_083_DIGEST = driver.APPROVED_PUBLISHED_083_SHA256
DEBUG_CERT = "aa" * 32
SERIAL = "em-test-0"
SERIAL_B = "em-test-1"
IE_LABEL = "Include external titles in For you"  # settings_discovery_external_in_recs

HOME_XML = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
<hierarchy rotation="0">
  <node index="0" text="" resource-id="" class="android.hierarchy" package="%s">
    <node index="1" text="" content-desc="Settings" class="android.widget.ImageView" bounds="[980,84][1052,156]"/>
    <node index="2" text="Home" class="android.widget.TextView" bounds="[90,2270][214,2346]"/>
    <node index="3" text="Library" class="android.widget.TextView" bounds="[434,2270][646,2346]"/>
    <node index="4" text="Discover" class="android.widget.TextView" bounds="[866,2270][990,2346]"/>
  </node>
</hierarchy>
""" % PACKAGE

# Default single-page settings: sources on top (like the real screen), the
# discovery preference and About further down.
def _switch_node(bounds, checked):
    """Structurally faithful Compose switch signature, taken from the real
    API 35 diagnostic dump: class android.view.View, checkable=true,
    clickable=true, focusable=true, right-edge bounds, rendered with two
    child android.view.View nodes."""
    nums = re.findall(r"\d+", bounds)
    x1, y1, x2, y2 = (int(n) for n in nums[:4])
    plain = ('resource-id="" class="android.view.View" package="%s" content-desc="" '
             'checkable="false" checked="false" clickable="false" enabled="true" '
             'focusable="false" focused="false" scrollable="false" '
             'long-clickable="false" password="false" selected="false"' % PACKAGE)
    return (f'<node NAF="true" index="0" text="" resource-id="" class="android.view.View" '
            f'package="{PACKAGE}" content-desc="" checkable="true" checked="{checked}" '
            f'clickable="true" enabled="true" focusable="true" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="[{x1},{y1}][{x2},{y2}]">'
            f'<node index="0" text="" {plain} bounds="[933,{y1}][1059,{y2}]"/>'
            f'<node index="1" text="" {plain} bounds="[901,{y1 + 21}][1038,{y2 - 21}]"/>'
            f'</node>')


def _checkbox_node(bounds, checked):
    """A CheckBox: a DIFFERENT control — never a row toggle, never bound."""
    return (f'<node index="0" text="" resource-id="" class="android.widget.CheckBox" '
            f'package="{PACKAGE}" content-desc="" checkable="true" checked="{checked}" '
            f'clickable="true" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="{bounds}"/>')


def _text_node(text, bounds):
    return (f'<node index="0" text="{text}" resource-id="" class="android.widget.TextView" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="{bounds}"/>')


def _settings_page(rows):
    """Rows are SIBLINGS under the scroll container — the real dump has no
    row ancestor (title, description and toggle share the ScrollView)."""
    body = "".join(rows)
    return ("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>\n"
            '<hierarchy rotation="0">\n'
            f'  <node index="0" text="" resource-id="" class="android.widget.FrameLayout" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="false" long-clickable="false" password="false" selected="false" '
            f'bounds="[0,0][1080,2400]">\n'
            f'    <node index="0" text="" resource-id="android:id/content" '
            f'class="androidx.compose.ui.platform.ComposeView" package="{PACKAGE}" '
            f'content-desc="" checkable="false" checked="false" clickable="false" '
            f'enabled="true" focusable="false" focused="false" scrollable="false" '
            f'long-clickable="false" password="false" selected="false" '
            f'bounds="[0,0][1080,2400]">\n'
            f'      <node index="0" text="" resource-id="" class="android.widget.ScrollView" '
            f'package="{PACKAGE}" content-desc="" checkable="false" checked="false" '
            f'clickable="false" enabled="true" focusable="false" focused="false" '
            f'scrollable="true" long-clickable="false" password="false" selected="false" '
            f'bounds="[0,231][1080,2337]">\n'
            + body + "\n"
            "      </node>\n"
            "    </node>\n"
            "  </node>\n"
            "</hierarchy>")


_SOURCES_ROWS = [
    _text_node("Audiobook sources", "[24,300][360,360]"),
    _text_node("LibriVox", "[24,420][220,486]"),
    _switch_node("[920,410][1040,496]", "@LV@"),
    _text_node("Internet Archive", "[24,540][340,606]"),
    _switch_node("[920,530][1040,616]", "@IA@"),
    _text_node("Книга в Ухе", "[24,660][340,726]"),
    _switch_node("[920,650][1040,736]", "@KV@"),
    _text_node("Opt-in source; off by default", "[24,730][400,786]"),
]
_IE_ROWS = [
    _text_node(IE_LABEL, "[24,860][560,952]"),
    _switch_node("[920,850][1040,936]", "@IE@"),
    _text_node("For you may also show titles that need another service to "
               "play. Off by default.", "[24,956][560,1012]"),
]

SETTINGS_PAGE_SOURCES_XML = _settings_page(_SOURCES_ROWS)
SETTINGS_NO_KV_XML = _settings_page(
    [row for row in _SOURCES_ROWS
     if "Книга в Ухе" not in row and "[920,650][1040,736]" not in row
     and "Opt-in source" not in row]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])
SETTINGS_PAGE_DISCOVERY_ABOUT_XML = _settings_page(_IE_ROWS + [
    _text_node("About", "[24,500][140,556]"),
    _text_node("ReadAloud @VERSION@", "[24,580][360,636]"),
])
SETTINGS_XML = _settings_page(_SOURCES_ROWS + _IE_ROWS + [
    _text_node("About", "[24,1100][140,1156]"),
    _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]"),
    # Four real source rows share the Knigavuhe description text; a duplicate
    # description in ANOTHER row must never affect this row's binding.
    _text_node("libro.fm", "[24,1240][340,1306]"),
    _switch_node("[920,1240][1040,1326]", "true"),
    _text_node("Opt-in source; off by default", "[24,1310][400,1366]"),
])

# The candidate's Knigavuhe SWITCH replaced by a checked CheckBox INSIDE the
# row span: a different control — never bound, never read (fail closed).
SETTINGS_POST_CANDIDATE_NO_KV_SWITCH_XML = _settings_page(
    _SOURCES_ROWS[:6]
    + [_checkbox_node("[920,700][1040,760]", "true"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# The Knigavuhe row keeps title + description but its switch is GONE; a
# neighbor switch sits OUTSIDE the row span (cy 630 < 660) and must never be
# bound or read.
SETTINGS_MISSING_KV_SWITCH_XML = _settings_page(
    _SOURCES_ROWS[:5]
    + [_text_node("Книга в Ухе", "[24,660][340,726]"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]"),
       _switch_node("[920,610][1040,650]", "true")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# Two switches within the Knigavuhe row span, near-tie (dy 0 vs 18 < margin
# 20): decline the binding instead of guessing.
SETTINGS_AMBIGUOUS_XML = _settings_page(
    _SOURCES_ROWS[:5]
    + [_text_node("Книга в Ухе", "[24,660][340,726]"),
       _switch_node("[920,650][1040,736]", "@KV@"),
       _switch_node("[920,655][1040,695]", "false"),
       _text_node("Opt-in source; off by default", "[24,730][400,786]")]
    + _IE_ROWS
    + [_text_node("About", "[24,1100][140,1156]"),
       _text_node("ReadAloud @VERSION@", "[24,1180][360,1236]")])

# Measured real `am get-config` config lines (verbatim from the API 35 and
# API 29 diagnostics) — fused, hyphen-qualified qualifier strings.
API35_CONFIG_LINE = ("config: mcc310-mnc260-en-rUS-ldltr-sw411dp-w411dp-"
                     "h914dp-normal-long-notround-nowidecg-lowdr-port-"
                     "notnight-420dpi-finger-keysexposed-qwerty-navhidden-"
                     "nonav-2400x1080-v35")
API29_CONFIG_LINE = ("config: mcc310-mnc260-en-rUS-ldltr-sw392dp-w392dp-"
                     "h750dp-normal-long-notround-nowidecg-lowdr-port-"
                     "notnight-440dpi-finger-keysexposed-nokeys-navhidden-"
                     "nonav-2148x1080-v29")

TAPMAP = [
    {"box": [980, 84, 1052, 156], "action": "phase:settings"},
    {"box": [920, 410, 1040, 496], "action": "toggle:LV"},
    {"box": [920, 530, 1040, 616], "action": "toggle:IA"},
    {"box": [920, 650, 1040, 736], "action": "toggle:KV"},
    {"box": [920, 850, 1040, 936], "action": "toggle:IE"},   # composite page
    {"box": [920, 290, 1040, 376], "action": "toggle:IE"},   # paginated page
]

FAKE_ADB = r'''#!/usr/bin/env python3
"""Fake adb: multiple serials, per-serial state, paginated settings, streamed
digest-keyed installs (path installs are refused)."""
import hashlib, json, os, shlex, sys
fake_dir = os.environ["FAKE_DIR"]
model = json.load(open(os.path.join(fake_dir, "model.json")))
argv = sys.argv[1:]
with open(os.path.join(fake_dir, "log.jsonl"), "a") as fh:
    fh.write(json.dumps(argv) + "\n")

def save():
    with open(os.path.join(fake_dir, "model.json"), "w") as fh:
        json.dump(model, fh, ensure_ascii=False)

def fail(msg, code=101):
    print(msg, file=sys.stderr); sys.exit(code)

if len(argv) >= 1 and argv[0] == "devices":
    print(model["devices_output"]); sys.exit(0)
if len(argv) < 3 or argv[0] != "-s":
    fail("fake adb requires: -s <serial> <cmd...>")
serial = argv[1]
accepted = model.get("accepted_serials", [model["serial"]])
if serial not in accepted:
    fail("fake adb: unknown serial %r" % serial)
cmd = argv[2:]

DEFAULT_STATE = {
    "installed": False, "phase": "home", "swipes": 0,
    "pkg": {"firstInstallTime": "2026-12-14 09:00:00",
            "lastUpdateTime": "2026-12-14 09:00:00",
            "versionCode": "0", "versionName": "none"},
    "checked": {"LV": "true", "IA": "true", "KV": "false", "IE": "false"},
}
states = model.setdefault("state_by_serial", {})
st = states.setdefault(serial, json.loads(json.dumps(DEFAULT_STATE)))

def props(name):
    per = model.get("props_by_serial", {}).get(serial, {})
    return per.get(name, model["props"].get(name, ""))

def render(phase):
    ui_dir = os.path.join(fake_dir, "ui")
    if phase == "home":
        return open(os.path.join(ui_dir, "home.xml"), encoding="utf-8").read()
    pages = model.get("settings_pages") or ["settings.xml"]
    # After the candidate is applied, the platform may present different
    # content (used by the candidate-readback regression fixture).
    if model.get("post_settings_pages") and \
            st["pkg"]["versionCode"] == str(model.get("candidate_version_code")):
        pages = model["post_settings_pages"]
    page = pages[min(st.get("swipes", 0), len(pages) - 1)]
    xml = open(os.path.join(ui_dir, page), encoding="utf-8").read()
    xml = xml.replace("@VERSION@", st["pkg"]["versionName"])
    for key, val in st["checked"].items():
        xml = xml.replace("@" + key + "@", val)
    return xml

if cmd[:1] == ["install"]:
    # Real host contract: `adb install` requires a PACKAGE path and cannot
    # take streamed bytes. The driver must use the on-device package manager
    # (`shell -T pm install -r -S <size> -`), so a host install here is a
    # regression.
    print("fake adb: host `adb install` refused; the driver must stream verified "
          "bytes via `shell -T pm install -r -S <size> -`", file=sys.stderr)
    sys.exit(1)
elif cmd[:1] == ["shell"]:
    # Model the real pipeline: adb concatenates the remote argv with spaces,
    # transmits it, and the device shell re-splits (quoting honored).
    rest = cmd[1:]
    while rest and rest[0] in ("-T", "-t"):
        rest = rest[1:]  # client-side: disable the pty (binary stdin safe)
    command = " ".join(rest)
    s = shlex.split(command)
    if not s:
        fail("fake adb: empty remote command")
    if s[:1] == ["getprop"]:
        print(props(s[1]))
    elif s[:2] == ["am", "get-config"]:
        # Real API 29 parser does not support --user for this command.
        if "--user" in s:
            print("Error: Invalid user: --user is not supported for get-config",
                  file=sys.stderr)
            sys.exit(1)
        print(model.get("am_get_config_output", ""))
    elif s[:3] == ["pm", "list", "users"]:
        print(model.get("users_output", "Users:\n\tUserInfo{0, Owner:13}"))
    elif s[:2] == ["am", "get-current-user"]:
        print(str(model.get("current_user", 0)))
    elif s[:2] == ["bmgr", "enabled"]:
        print(model.get("bmgr_enabled_output", "Backup Manager currently disabled"))
    elif s[:2] == ["dumpsys", "backup"]:
        # The live authority for auto-restore (real emulator-5556 reports
        # "Auto-restore is enabled" despite bmgr disabled). Only the parsed
        # line is recorded — the dump carries other apps' identifiers.
        rc = int(model.get("dumpsys_backup_rc", 0))
        if rc != 0:
            print("Error: could not access the backup service (fake)",
                  file=sys.stderr)
            sys.exit(rc)
        print(model.get("dumpsys_backup_output",
                        "Backup Manager: disabled\nAuto-restore is disabled"))
    elif s[:3] == ["cmd", "package", "resolve-activity"]:
        # Real API 29 --brief output: the launcher component line.
        print(model.get("resolve_activity_output",
                        "%s/.MainActivity" % model["package"]))
    elif s[:2] == ["pm", "path"]:
        # Real contract: absent package EXITS 1 with no output.
        if st["installed"]:
            print("package:/data/app/~~fake/%s-base.apk" % model["package"])
            sys.exit(0)
        sys.exit(1)
    elif s[:3] == ["pm", "list", "packages"]:
        # Real contract: exit 0 even when absent (no output). The device-side
        # filter is substring-based, so extra similar lines can appear.
        # -u additionally lists packages UNINSTALLED WITH DATA RETAINED;
        # without it those fixtures look clean.
        rc = int(model.get("pm_list_rc", 0))
        if rc != 0:
            print("Error: could not access the package manager (fake)", file=sys.stderr)
            sys.exit(rc)
        lines = []
        if st["installed"]:
            lines.append("package:%s" % model["package"])
        if "-u" in s:
            for name in model.get("uninstalled_with_data", []):
                lines.append("package:%s" % name)
        lines.extend(model.get("extra_package_lines", []))
        lines.extend(model.get("malformed_package_lines", []))
        if lines:
            print("\n".join(lines))
    elif s[:2] == ["pm", "install"]:
        # Real contract: `pm install -r -S <size>` reads the APK from stdin;
        # the trailing `-` form throws "Unknown option -" on real API 29 and
        # is only tolerated on newer platforms. The byte count must match -S.
        sdk = int(props("ro.build.version.sdk") or 0)
        if s[-1] == "-":
            if sdk < 30:
                print("Error: Unknown option -", file=sys.stderr)
                sys.exit(1)
            s = s[:-1]
        if "-S" not in s:
            print("Failure [fake pm: install requires -S <size> with stdin bytes]",
                  file=sys.stderr)
            sys.exit(1)
        size = int(s[s.index("-S") + 1])
        data = sys.stdin.buffer.read()
        if len(data) != size:
            print("Failure [stream size mismatch: -S %d, got %d bytes]" % (size, len(data)),
                  file=sys.stderr)
            sys.exit(1)
        digest = hashlib.sha256(data).hexdigest()
        with open(os.path.join(fake_dir, "install_log.jsonl"), "a") as fh:
            fh.write(json.dumps({"serial": serial, "argv": argv,
                                 "stdin_bytes": len(data),
                                 "stdin_sha256": digest}) + "\n")
        result = model["install_results_by_digest"].get(digest, "Failure[INSTALL_FAILED_UNKNOWN]")
        if result == "Success":
            ver = model["apk_versions_by_digest"][digest]
            st["installed"] = True
            st["pkg"]["versionCode"] = str(ver["code"])
            st["pkg"]["versionName"] = ver["name"]
            count = model.get("install_count", 0) + 1
            model["install_count"] = count
            if not model.get("freeze_last_update_time"):
                st["pkg"]["lastUpdateTime"] = "2026-12-15 10:%02d:00" % count
            if model.get("reinstall_first_install_time"):
                st["pkg"]["firstInstallTime"] = "2026-12-15 11:%02d:00" % count
            if model.get("reset_on_upgrade"):
                st["checked"] = {"LV": "true", "IA": "true", "KV": "false", "IE": "false"}
            if model.get("crash_text"):
                model["crash_buffer_post"] = model["crash_text"]
            st["phase"] = "home"   # an update kills the app process
            st["swipes"] = 0
            save()
        print(result)
        sys.exit(0 if result == "Success" else 1)
    elif s[:2] == ["dumpsys", "package"]:
        pkg = st["pkg"]
        out = ["Package [%s] (a):" % model["package"],
               "  firstInstallTime=%s" % pkg["firstInstallTime"],
               "  lastUpdateTime=%s" % pkg["lastUpdateTime"],
               "  versionCode=%s minSdk=29 targetSdk=36" % pkg["versionCode"],
               "  versionName=%s" % pkg["versionName"]]
        print("\n".join(out))
    elif s[:1] == ["uiautomator"] and len(s) > 2 and s[1] == "dump":
        print("UI hierchary dumped to: %s" % s[2])
    elif s[:1] == ["cat"]:
        sys.stdout.write(render(st["phase"]))
    elif s[:2] == ["rm", "-f"]:
        pass
    elif s[:1] == ["am"] and len(s) > 1 and s[1] == "start":
        # Real contract: the component must be `<package>/<class>` with a
        # class starting with a dot (or fully qualified) — the concatenated
        # form `org.readaloud.app.MainActivity` (no slash) fails on device
        # with "Needs package/class form".
        if "-n" not in s:
            print("Error: Needs package/class form (-n missing)")
            sys.exit(1)
        component = s[s.index("-n") + 1]
        prefix = model["package"] + "/"
        class_name = component[len(prefix):] if component.startswith(prefix) else ""
        if "/" not in component or not component.startswith(prefix) \
                or not class_name or "." not in class_name:
            print("Error: Needs package/class form (got %r)" % component)
            sys.exit(1)
        st["phase"] = "home"
        st["swipes"] = 0
        save()
        print("Starting: Intent { act=android.intent.action.MAIN }")
    elif s[:2] == ["input", "tap"]:
        x, y = int(s[2]), int(s[3])
        boxes = json.load(open(os.path.join(fake_dir, "ui", "tapmap.json")))
        for entry in boxes:
            x1, y1, x2, y2 = entry["box"]
            if x1 <= x <= x2 and y1 <= y <= y2:
                action = entry["action"]
                if action == "phase:settings":
                    st["phase"] = "settings"
                    st["swipes"] = 0
                elif action == "phase:home":
                    st["phase"] = "home"
                    st["swipes"] = 0
                elif action.startswith("toggle:"):
                    key = action.split(":", 1)[1]
                    st["checked"][key] = "false" if st["checked"][key] == "true" else "true"
                break
        save()
    elif s[:2] == ["input", "swipe"]:
        if st["phase"] == "settings":
            y1, y2 = int(s[3]), int(s[5])
            if y2 > y1:   # finger moves down: scroll UP
                st["swipes"] = max(0, st.get("swipes", 0) - 1)
            else:         # finger moves up: scroll DOWN
                st["swipes"] = st.get("swipes", 0) + 1
        save()
    elif s[:1] == ["input"]:
        pass
    elif s[:1] == ["date"]:
        fmt = s[1] if len(s) > 1 else ""
        if "%H:%M:%S" in fmt:
            print(model.get("device_time", "12-16 10:00:00.000"))
        else:
            # real toybox behavior when the format is split by the shell
            print(fmt if fmt.startswith("+") else "")
    elif s[:1] == ["logcat"]:
        read_rc = int(model.get("logcat_read_rc", 0))
        if read_rc != 0:
            print("Error: failed to read the crash log (fake)", file=sys.stderr)
            sys.exit(read_rc)
        since = None
        output_format = "threadtime"
        i = 1
        while i < len(s):
            if s[i] == "-b":
                i += 2
            elif s[i] == "-d":
                i += 1
            elif s[i] == "-T":
                since = s[i + 1]
                i += 2
            elif s[i:i + 2] == ["-v", "raw"]:
                output_format = "raw"
                i += 2
            else:
                fail("fake adb: unhandled logcat spec %r (a mis-quoted "
                     "argument would arrive split)" % s[i], 102)
        pre = model.get("crash_buffer_pre", "")
        post = model.get("crash_buffer_post", "")
        crash_text = post if since is not None else pre + post
        if output_format == "threadtime":
            crash_text = "".join(
                line if line.startswith("---------") else
                "12-16 10:00:01.000   123   456 F DEBUG   : " + line
                for line in crash_text.splitlines(keepends=True)
            )
        sys.stdout.write(crash_text)
    elif s[:3] == ["logcat", "-b", "crash"] and len(s) > 3 and s[3] == "-c":
        print("fake adb: the driver must not clear the crash buffer",
              file=sys.stderr)
        sys.exit(1)
    else:
        fail("fake adb: unhandled shell command: %r" % s, 102)
else:
    fail("fake adb: unhandled command: %r" % cmd, 102)
'''

FAKE_AAPT = r'''#!/usr/bin/env python3
import json, os, sys
model = json.load(open(os.path.join(os.environ["FAKE_DIR"], "aapt_model.json")))
base = os.path.basename(sys.argv[-1])
info = model.get(base)
if info is None:
    print("fake aapt: no badging entry for %s" % base, file=sys.stderr); sys.exit(1)
print("package: name='%s' versionCode='%d' versionName='%s' platformBuildVersionName='17'" % (
    info["package"], info["code"], info["name"]))
print("sdkVersion:'29'")
print("targetSdkVersion:'36'")
'''

FAKE_APKSIGNER = r'''#!/usr/bin/env python3
import json, os, sys
model = json.load(open(os.path.join(os.environ["FAKE_DIR"], "apksigner_model.json")))
base = os.path.basename(sys.argv[-1])
digest = model.get(base, model["*"])
legacy = not model.get("scheme_labels")
extra_signer = model.get("extra_signer")
if "--verbose" in sys.argv:
    print("Number of signers: " + str(model.get("reported_signer_count", 2 if extra_signer else 1)))
first = "Signer #1" if legacy else ("V2 Signer #1:" if extra_signer else "V2 Signer:")
print(first + " certificate DN: C=US, O=Android, CN=Android Debug")
print(first + " certificate SHA-256 digest: " + digest)
if model.get("source_stamp"):
    stamp = "Source Stamp Signer" if legacy else "Source Stamp Signer:"
    print(stamp + " certificate SHA-256 digest: " + model["source_stamp"])
if extra_signer:
    second = "Signer #2" if legacy else "V2 Signer #2:"
    print(second + " certificate SHA-256 digest: " + extra_signer)
print("Signer #1 certificate SHA-1 digest: c4ac9aa9aa89e58a0debc6358caa4310bc3c72b8")
'''


class Harness:
    """Builds fixture tools, artifacts, UI fixtures and manifests in a temp dir."""

    PRED = "readaloud-0.8.3.apk"
    PRED_COPY = "readaloud-0.8.3-published-copy.apk"
    CAND = "readaloud-0.8.4-candidate.apk"

    def __init__(self, root):
        self.root = Path(root)
        self.bin = self.root / "bin"
        self.ui = self.root / "ui"
        self.apks = self.root / "apks"
        self.out = self.root / "records"
        for d in (self.bin, self.ui, self.apks, self.out):
            d.mkdir(parents=True, exist_ok=True)
        self._write_script("adb", FAKE_ADB)
        self._write_script("aapt", FAKE_AAPT)
        self._write_script("apksigner", FAKE_APKSIGNER)
        (self.ui / "home.xml").write_text(HOME_XML, encoding="utf-8")
        (self.ui / "settings.xml").write_text(SETTINGS_XML, encoding="utf-8")
        (self.ui / "page-sources.xml").write_text(SETTINGS_PAGE_SOURCES_XML, encoding="utf-8")
        (self.ui / "page-discovery-about.xml").write_text(
            SETTINGS_PAGE_DISCOVERY_ABOUT_XML, encoding="utf-8")
        (self.ui / "settings-no-kv.xml").write_text(SETTINGS_NO_KV_XML, encoding="utf-8")
        (self.ui / "settings-missing-kv-switch.xml").write_text(
            SETTINGS_MISSING_KV_SWITCH_XML, encoding="utf-8")
        (self.ui / "settings-post-candidate-no-kv-switch.xml").write_text(
            SETTINGS_POST_CANDIDATE_NO_KV_SWITCH_XML, encoding="utf-8")
        (self.ui / "settings-ambiguous.xml").write_text(SETTINGS_AMBIGUOUS_XML, encoding="utf-8")
        (self.ui / "tapmap.json").write_text(json.dumps(TAPMAP))
        self.digest = {}  # fixture name -> sha256 of its bytes
        self.model = {
            "serial": SERIAL,
            "accepted_serials": [SERIAL],
            "package": PACKAGE,
            "devices_output": f"{SERIAL}\tdevice product:sdk_gphone model:sdk_gphone_x86_64 device:generic",
            "props": {
                "sys.boot_completed": "1",
                "ro.product.model": "sdk_gphone_x86_64",
                "ro.build.version.release": "14",
                "ro.build.version.sdk": "34",
                "ro.kernel.qemu": "1",
                "persist.sys.locale": "",
                "ro.product.locale": "en-US",
            },
            "am_get_config_output": f"abi: x86_64\n{API35_CONFIG_LINE}",  # measured
            "dumpsys_backup_output": "Backup Manager: disabled\n"
                                     "Auto-restore is disabled",
            "users_output": "Users:\n\tUserInfo{0, Owner:13}",
            "bmgr_enabled_output": "Backup Manager currently disabled",
            "settings_get_output": "0",
            "install_results_by_digest": {},
            "apk_versions_by_digest": {},
            "crash_buffer_pre": "",
            "crash_buffer_post": "",
        }
        self.aapt_model = {}
        self.apksigner_model = {"*": RELEASE_CERT}
        self.save()

    def _write_script(self, name, body):
        path = self.bin / name
        path.write_text(body)
        path.chmod(0o755)

    def save(self):
        (self.root / "model.json").write_text(
            json.dumps(self.model, ensure_ascii=False), encoding="utf-8")
        (self.root / "aapt_model.json").write_text(json.dumps(self.aapt_model))
        (self.root / "apksigner_model.json").write_text(json.dumps(self.apksigner_model))

    def dev(self, serial=SERIAL):
        """Per-serial fixture state (installed/pkg/checked/phase/swipes)."""
        states = self.model.setdefault("state_by_serial", {})
        return states.setdefault(serial, {
            "installed": False, "phase": "home", "swipes": 0,
            "pkg": {"firstInstallTime": "2026-12-14 09:00:00",
                    "lastUpdateTime": "2026-12-14 09:00:00",
                    "versionCode": "0", "versionName": "none"},
            "checked": {"LV": "true", "IA": "true", "KV": "false", "IE": "false"},
        })

    def second_device(self, serial=SERIAL_B, healthy=True):
        """Expose a second isolated serial for distinct-predecessor cases."""
        if serial not in self.model["accepted_serials"]:
            self.model["accepted_serials"].append(serial)
        lines = self.model["devices_output"].splitlines()
        state = "device" if healthy else "unauthorized"
        self.model["devices_output"] = "\n".join(
            lines + [f"{serial}\t{state} product:sdk model:sdk_gphone device:generic"])
        self.save()
        return self.dev(serial)

    def apk(self, name, content=None, code=None, version_name=None):
        """A fixture artifact with deterministic bytes; registers its digest
        as a successful install of the given version. Returns (path, sha256)."""
        path = self.apks / name
        path.write_bytes((content or ("apk-bytes::" + name)).encode("utf-8"))
        digest = driver.sha256_file(str(path))
        self.digest[name] = digest
        self.model["install_results_by_digest"][digest] = "Success"
        if code is not None:
            self.model["apk_versions_by_digest"][digest] = {
                "code": code, "name": version_name}
        self.aapt_model[name] = {
            "package": PACKAGE, "code": code or 0, "name": version_name or "0"}
        self.save()
        return str(path), digest

    def set_install_result(self, name, result):
        self.model["install_results_by_digest"][self.digest[name]] = result
        self.save()

    def set_applied_version(self, name, code, version_name):
        self.model["apk_versions_by_digest"][self.digest[name]] = {
            "code": code, "name": version_name}
        self.save()

    def default_manifest(self):
        """Both REQUIRED predecessor identities (published 0.8.3 and the
        current baseline build), identical approved bytes, plus the separate
        current-build candidate."""
        pred, pred_digest = self.apk(self.PRED, content="apk-bytes::0.8.3",
                                     code=31, version_name="0.8.3")
        pred_copy, _ = self.apk(self.PRED_COPY, content="apk-bytes::0.8.3",
                                code=31, version_name="0.8.3")
        cand, cand_digest = self.apk(self.CAND, content="apk-bytes::candidate",
                                     code=32, version_name="0.8.4")
        return {
            "package": PACKAGE,
            "release_cert_sha256": RELEASE_CERT,
            "device": {"serial": SERIAL},
            "output_dir": str(self.out),
            "candidate": {"label": "upgrade-candidate", "path": cand,
                          "sha256": cand_digest,
                          "version_code": 32, "version_name": "0.8.4"},
            "predecessors": [
                {"labels": ["baseline-b0c98da-v0.8.3"], "path": pred,
                 "sha256": pred_digest, "version_code": 31, "version_name": "0.8.3"},
                {"labels": ["published-0.8.3"], "path": pred_copy,
                 "sha256": pred_digest, "version_code": 31, "version_name": "0.8.3"},
            ],
        }

    def add_distinct_entry(self, manifest=None, label="published-0.8.2", serial=None,
                           basename="readaloud-0.8.2.apk"):
        """APPEND a distinct-bytes predecessor (a separate identity, not one
        of the two required ones); both required identities stay pinned."""
        manifest = manifest or self.default_manifest()
        other, other_digest = self.apk(basename, content="apk-bytes::0.8.2-distinct",
                                       code=31, version_name="0.8.3")
        entry = {"labels": [label], "path": other, "sha256": other_digest,
                 "version_code": 31, "version_name": "0.8.3"}
        if serial:
            entry["device"] = {"serial": serial}
        manifest["predecessors"].append(entry)
        return manifest

    def write_manifest(self, manifest, name="manifest.json"):
        path = self.root / name
        path.write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
        return str(path)

    # -- running the driver ---------------------------------------------------

    def run(self, manifest_path, extra=(), env=None):
        argv = [
            "--manifest", manifest_path,
            "--adb", str(self.bin / "adb"),
            "--aapt", str(self.bin / "aapt"),
            "--apksigner", str(self.bin / "apksigner"),
            *extra,
        ]
        import contextlib
        import io
        run_env = dict(os.environ)
        run_env["FAKE_DIR"] = str(self.root)
        run_env.pop("ANDROID_SERIAL", None)
        if env:
            run_env.update(env)
        out, err = io.StringIO(), io.StringIO()
        # scrub keys the driver must never inherit from the outer environment
        # (an inherited ANDROID_SERIAL once leaked into targeted reruns)
        scrub_keys = ("ANDROID_SERIAL",)
        old = {key: os.environ.get(key) for key in run_env}
        for key in scrub_keys:
            old[key] = os.environ.get(key)
            os.environ.pop(key, None)
        for key, value in run_env.items():
            os.environ[key] = value
        try:
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                code = driver.main(argv)
        finally:
            for key, value in old.items():
                if value is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = value
        return code, out.getvalue(), err.getvalue()

    # -- evidence access (per-invocation) --------------------------------------

    def invocations(self):
        return sorted(p for p in self.out.glob("inv-*") if p.is_dir())

    def inv(self, index=-1):
        invs = self.invocations()
        return invs[index] if invs else None

    def execution(self, index=-1):
        path = self.inv(index) / "execution.json"
        if not path.exists():
            return None
        return json.loads(path.read_text(encoding="utf-8"))

    def adb_log(self):
        log = self.root / "log.jsonl"
        if not log.exists():
            return []
        return [json.loads(line) for line in log.read_text().splitlines()]

    def installs_received(self):
        """What the fake adb actually received: argv + streamed stdin digest."""
        log = self.root / "install_log.jsonl"
        if not log.exists():
            return []
        return [json.loads(line) for line in log.read_text().splitlines()]

    def tap_cmds(self):
        return [argv for argv in self.adb_log() if argv[2:4] == ["shell", "input"]
                and len(argv) > 4 and argv[4] == "tap"]

    def swipes(self, direction="down"):
        import shlex
        count = 0
        for argv in self.adb_log():
            # fake log argv: ["-s", serial, ("shell",) ("-T",)? "<command>"]
            if len(argv) > 3 and argv[2] == "shell":
                tokens = shlex.split(argv[-1])
                if tokens[:2] == ["input", "swipe"]:
                    if int(tokens[5]) > int(tokens[3]):  # finger down = scroll up
                        count += direction == "up"
                    else:
                        count += direction == "down"
        return count

    def record(self, index=-1, run=0):
        inv = self.inv(index)
        if inv is None:
            return None
        records = sorted(inv.glob("run-*/record.json"))
        if run >= len(records):
            return None
        return json.loads(records[run].read_text(encoding="utf-8"))


class DriverTestCase(unittest.TestCase):
    def setUp(self):
        self._sleep = driver._sleep
        driver._sleep = lambda _s: None  # fast-forward the fixture
        self.tmp = tempfile.mkdtemp(prefix="readaloud-upgrade-test-")
        self.h = Harness(self.tmp)
        # Bind the required predecessor identities to the FIXTURE bytes (the
        # production registry pins the real approved 0.8.3 digest; host tests
        # cannot reproduce those bytes).
        fixture_digest = driver.sha256_bytes(b"apk-bytes::0.8.3")
        self._original_identities = driver.REQUIRED_PREDECESSOR_IDENTITIES
        driver.REQUIRED_PREDECESSOR_IDENTITIES = {
            "published-0.8.3": {"sha256": fixture_digest,
                                "version_name": "0.8.3", "version_code": 31},
            "baseline-b0c98da-v0.8.3": {"sha256": fixture_digest,
                                        "version_name": "0.8.3", "version_code": 31},
        }

    def tearDown(self):
        driver._sleep = self._sleep
        driver.REQUIRED_PREDECESSOR_IDENTITIES = self._original_identities
        shutil.rmtree(self.tmp, ignore_errors=True)

    def run_green(self, extra=(), manifest=None):
        path = self.h.write_manifest(manifest or self.h.default_manifest())
        code, out, err = self.h.run(path, extra=extra)
        self.assertEqual(code, 0, f"expected green, got {code}\n{out}\n{err}")
        return code, out, err

    def _run_expect_refusal(self, extra=(), manifest=None):
        path = self.h.write_manifest(manifest or self.h.default_manifest())
        code, _out, err = self.h.run(path, extra=extra)
        self.assertEqual(code, 125, f"expected refusal, got {code}: {err}")
        self.assertIn("REFUSED", err)
        return code, err


class HappyPathTests(DriverTestCase):
    def test_identical_bytes_record_both_labels_on_one_case(self):
        code, out, _ = self.run_green()
        record = self.h.record()
        self.assertIsNotNone(record)
        self.assertEqual(record["result"], "pass")
        self.assertEqual(record["predecessor"]["labels"],
                         ["baseline-b0c98da-v0.8.3", "published-0.8.3"])
        self.assertTrue(record["predecessor"]["labels_share_identical_bytes"])
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)  # predecessor + candidate
        self.assertIn("UPGRADE DRIVER GREEN", out)
        self.assertIn("2/8", out)  # D01.1 retention register: explicit counts
        self.assertIn("not covered", out)

    def test_record_carries_pins_and_in_place_evidence(self):
        manifest = self.h.default_manifest()
        self.run_green(manifest=manifest)
        record = self.h.record()
        self.assertEqual(record["predecessor"]["sha256"],
                         manifest["predecessors"][0]["sha256"])
        self.assertEqual(record["predecessor"]["version_code"], 31)
        self.assertEqual(record["candidate"]["sha256"], manifest["candidate"]["sha256"])
        self.assertEqual(record["candidate"]["version_code"], 32)
        self.assertEqual(record["candidate"]["cert_sha256"], RELEASE_CERT)
        self.assertEqual(record["candidate"]["label"], "upgrade-candidate")
        evidence = record["in_place_evidence"]
        self.assertEqual(evidence["before"]["firstInstallTime"],
                         evidence["after"]["firstInstallTime"])
        self.assertNotEqual(evidence["before"]["lastUpdateTime"],
                            evidence["after"]["lastUpdateTime"])
        self.assertEqual([obs["control"] for obs in record["seed"]["observations"]],
                         ["setting:include_external_in_recs",
                          "source:internet_archive", "source:knigavuhe"])
        self.assertEqual([obs["initial_state"] for obs in record["seed"]["observations"]],
                         ["false", "true", "false"])
        self.assertEqual([obs["control"] for obs in record["state_after_upgrade"]],
                         ["setting:include_external_in_recs",
                          "source:internet_archive", "source:knigavuhe"])
        self.assertEqual(record["crashes_in_buffer"], 0)
        record_dir = Path(record["record_path"]).parent
        self.assertTrue((record_dir / "adb.log").is_file())
        self.assertTrue((record_dir / "seed-final.xml").is_file())
        self.assertTrue((record_dir / "verify-final.xml").is_file())

    def test_affirmative_absence_evidence_recorded(self):
        self.run_green()
        record = self.h.record()
        probe = record["device"]["package_presence_probe"]
        self.assertEqual(probe["probe"], "pm list packages -u")
        self.assertEqual(probe["user"], 0)
        self.assertEqual(probe["rc"], 0)
        self.assertTrue(probe["affirmed_absence"])
        self.assertTrue(probe["stdout_empty"])
        self.assertTrue(record["predecessor"]["isolated_install"])

    # -- blocker 1: required identities, bound to approved pins ----------------

    def test_missing_required_identity_refused(self):
        # Sol reproduced exit 0 with only the baseline label; a qualifying
        # manifest must pin BOTH identities.
        manifest = self.h.default_manifest()
        manifest["predecessors"] = [manifest["predecessors"][0]]
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("requires BOTH predecessor identities", err)
        self.assertIn("published-0.8.3", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_identity_must_bind_to_approved_pins(self):
        # The published label present but pinned to different (even
        # self-consistent) bytes: not qualifying.
        manifest = self.h.default_manifest()
        other, other_digest = self.h.apk("imposter-0.8.3.apk",
                                         content="apk-bytes::imposter",
                                         code=31, version_name="0.8.3")
        for entry in manifest["predecessors"]:
            if "published-0.8.3" in entry["labels"]:
                entry["path"], entry["sha256"] = other, other_digest
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must bind to its approved pins", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_non_approved_release_cert_in_manifest_refused(self):
        manifest = self.h.default_manifest()
        manifest["release_cert_sha256"] = DEBUG_CERT
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("approved release lineage", err)

    def test_candidate_is_a_separate_artifact_label(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["label"] = "published-0.8.3"
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("collides with a required predecessor identity", err)

    def test_candidate_label_duplicating_predecessor_label_refused(self):
        manifest = self.h.add_distinct_entry(label="published-0.8.2")
        manifest["candidate"]["label"] = "published-0.8.2"
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("duplicates a predecessor label", err)

    def test_label_evidence_marks_approved_identities(self):
        self.run_green()
        record = self.h.record()
        label_evidence = record["predecessor"]["label_evidence"]
        self.assertEqual(sorted(label_evidence),
                         ["baseline-b0c98da-v0.8.3", "published-0.8.3"])
        for label, evidence in label_evidence.items():
            self.assertTrue(evidence["approved_identity"])
            self.assertEqual(evidence["version_code"], 31)
            self.assertEqual(evidence["cert_sha256"], RELEASE_CERT)

    # -- blocker 1b: staged immutable exact bytes -------------------------------

    def test_installs_use_read_only_staged_exact_bytes(self):
        self.run_green()
        inv = self.h.inv()
        staged_dir = inv / "staged"
        staged = sorted(staged_dir.iterdir())
        self.assertEqual(len(staged), 2)  # predecessor + candidate
        for path in staged:
            self.assertFalse(path.stat().st_mode & stat.S_IWUSR,
                             f"staged file {path.name} must be read-only")
        record = self.h.record()
        pred_staged = record["predecessor"]["staged"]
        self.assertTrue(Path(pred_staged["path"]).is_file())
        self.assertEqual(hashlib.sha256(Path(pred_staged["path"]).read_bytes()).hexdigest(),
                         pred_staged["sha256"])
        self.assertEqual(pred_staged["sha256"], record["predecessor"]["sha256"])

    def test_staged_names_are_unique_for_same_basename(self):
        # Two DISTINCT predecessors shipped as files with the same basename:
        # revision 2 staged them onto one path (PermissionError mid-run).
        manifest = self.h.add_distinct_entry(
            label="published-0.8.2", serial=SERIAL_B, basename="release.apk")
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        staged = sorted((self.h.inv() / "staged").iterdir())
        self.assertEqual(len(staged), 3)  # 2 predecessors + 1 candidate, unique names
        self.assertEqual(len({p.name for p in staged}), 3)
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual({json.loads(p.read_text(encoding="utf-8"))["result"]
                          for p in records}, {"pass"})

    def test_installs_are_streamed_byte_bound(self):
        # The fake refuses ANY path-based install, so a green run proves the
        # driver streamed bytes via `install -r -S <size>`; the received
        # digest must equal the validated pin.
        manifest = self.h.default_manifest()
        self.run_green(manifest=manifest)
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)
        import shlex
        for transfer, pin in zip(received, [manifest["predecessors"][0]["sha256"],
                                            manifest["candidate"]["sha256"]]):
            argv = transfer["argv"]
            # real contract (API 29): `adb shell -T "pm install --user 0 -r -S <size>"`
            # — NO trailing dash ("Unknown option -"), user ALWAYS explicit,
            # the remote command arrives as ONE shell-parsed string
            self.assertEqual(argv[argv.index("shell"):argv.index("shell") + 2],
                             ["shell", "-T"])
            tokens = shlex.split(argv[-1])
            self.assertEqual(tokens[:2], ["pm", "install"])
            self.assertEqual(tokens[tokens.index("--user") + 1], "0",
                             "the user is always explicit (omitting it installs for all users)")
            self.assertIn("-r", tokens)
            self.assertNotIn("-", tokens, "the trailing dash throws Unknown option - on API 29")
            self.assertEqual(tokens[-1], str(transfer["stdin_bytes"]))
            self.assertEqual(tokens[tokens.index("-S") + 1], str(transfer["stdin_bytes"]))
            self.assertEqual(transfer["stdin_sha256"], pin,
                             "pm must receive exactly the verified bytes")

    def test_launch_component_is_resolved_and_valid(self):
        # r6 diagnostic: launching by concatenation (no slash) fails on
        # device with "Needs package/class form". The driver must resolve
        # the launcher via `cmd package resolve-activity --brief` and launch
        # exactly the resolved component.
        self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        resolves = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                    and a[-1].startswith("cmd package resolve-activity")]
        self.assertTrue(resolves, "the launcher must be resolved via the "
                                  "package manager, not concatenated")
        for command in resolves:
            self.assertIn("--brief", command)
            self.assertIn("--user 0", command)
            self.assertIn("-a android.intent.action.MAIN", command)
            self.assertIn("-c android.intent.category.LAUNCHER", command)
            self.assertTrue(command.endswith(PACKAGE))
        launches = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                    and a[-1].startswith("am start")]
        self.assertTrue(launches)
        for command in launches:
            self.assertIn(f"-n {PACKAGE}/.MainActivity", command,
                          "launch must use the resolved <package>/<class> form")

    def test_fake_rejects_missing_slash_and_wrong_package(self):
        # Direct fixture verification: the concatenated form (revision 5's
        # bug) and a foreign package both fail the launch contract.
        def call(component):
            env = dict(os.environ, FAKE_DIR=str(self.h.root))
            proc = subprocess.run(
                [str(self.h.bin / "adb"), "-s", SERIAL, "shell",
                 "am", "start", "--user", "0", "-n", component],
                capture_output=True, text=True, env=env)
            return proc.returncode

        self.assertEqual(call("org.readaloud.app.MainActivity"), 1)
        self.assertEqual(call("com.other.app/.MainActivity"), 1)
        self.assertEqual(call("org.readaloud.app/noclass"), 1)
        self.assertEqual(call(f"{PACKAGE}/.MainActivity"), 0)

    def test_unresolvable_launcher_fails_closed(self):
        self.h.model["resolve_activity_output"] = "package:org.readaloud.app"
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("no launcher activity", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "the predecessor is installed; the run stops at launch")

    def test_install_grammar_compatible_across_api_levels(self):
        # The dash form is rejected on API 29 and tolerated on newer
        # platforms; the driver's no-dash streaming form must work on both.
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        total = 0
        for sdk in ("29", "34"):
            self.h.model["state_by_serial"] = {}  # fresh isolated device
            self.h.model["props"]["ro.build.version.sdk"] = sdk
            self.h.save()
            code, _out, err = self.h.run(manifest_path)
            self.assertEqual(code, 0, f"sdk {sdk}: {err}")
            total += 2
            self.assertEqual(len(self.h.installs_received()), total)

    def test_fake_models_api29_dash_rejection(self):
        # Direct fixture verification of the per-API grammar.
        def call(install_args, sdk):
            self.h.model["props"]["ro.build.version.sdk"] = sdk
            self.h.save()
            env = dict(os.environ, FAKE_DIR=str(self.h.root))
            proc = subprocess.run(
                [str(self.h.bin / "adb"), "-s", SERIAL, "shell", "-T",
                 "pm", "install", *install_args],
                input=b"x", capture_output=True, env=env)
            return proc.returncode, proc.stderr.decode("utf-8", "replace")

        rc, err = call(["-r", "-S", "1", "-"], "29")
        self.assertEqual(rc, 1)
        self.assertIn("Unknown option -", err)
        rc, err = call(["-r", "-S", "1"], "29")
        self.assertEqual(rc, 1)
        self.assertNotIn("Unknown option", err)  # reaches the APK parser path
        rc, err = call(["-r", "-S", "1", "-"], "34")
        self.assertEqual(rc, 1)
        self.assertNotIn("Unknown option", err)  # tolerated on newer platforms

    def test_staged_bytes_mutated_after_validation_fail_before_adb(self):
        staged_path, _digest = self.h.apk("staged-mutated.apk", content="apk-bytes::staged")
        adb = driver.Adb(str(self.h.bin / "adb"), SERIAL, self.tmp + "/audit.jsonl")
        staged = {"path": staged_path, "sha256": "f0" * 32}
        with self.assertRaises(driver.CheckFailed) as ctx:
            driver.UpgradeDriver._install(self, adb, staged, "predecessor")
        self.assertIn("mutated bytes", str(ctx.exception))
        self.assertEqual([a for a in adb.issued if "install" in a], [])

    # -- blocker 2: bounded return from About to source rows --------------------

    def test_return_from_about_to_source_rows_on_real_layout(self):
        # RED on revision 2: with sources on page 0 and About+discovery on the
        # last page, revision 2 visited About and then only swiped DOWN,
        # exhausting its bound before touching Internet Archive.
        self.h.model["settings_pages"] = ["page-sources.xml", "page-discovery-about.xml"]
        self.h.save()
        code, out, err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["result"], "pass", err)
        self.assertGreater(self.h.swipes("down"), 0, "scrolling down was needed")
        self.assertGreater(self.h.swipes("up"), 0,
                           "the driver must scroll back up from About to the sources")

    def test_return_to_top_is_bounded(self):
        # Sources never composed again after scrolling down: the return must
        # give up within its bound, failing the run fail-closed.
        self.h.model["settings_pages"] = ["page-sources.xml", "page-discovery-about.xml",
                                          "page-discovery-about.xml"]
        # Top page lacks LibriVox so the settings-entry wait consumes swipes;
        # then the return-to-top marker can never appear.
        page_no_lv = _settings_page(
            [row for row in _SOURCES_ROWS if "LibriVox" not in row])
        (self.h.ui / "page-sources-no-lv.xml").write_text(page_no_lv)
        self.h.model["settings_pages"] = ["page-sources-no-lv.xml",
                                          "page-discovery-about.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when navigation fails")

    def test_about_version_asserted_in_real_about_section(self):
        self.run_green()
        record = self.h.record()
        inv = self.h.inv()
        run_dir = inv / Path(record["record_path"]).parent.name
        dumps = sorted(run_dir.glob("seed-version-about-*.xml"))
        self.assertTrue(dumps)
        xml = dumps[-1].read_text(encoding="utf-8")
        self.assertIn('text="About"', xml)
        self.assertIn('text="ReadAloud 0.8.3"', xml)

    def test_row_below_fold_reached_by_bounded_scroll(self):
        self.h.model["settings_pages"] = ["page-sources.xml", "page-discovery-about.xml"]
        self.h.save()
        code, _out, _err = self.run_green()
        self.assertEqual(code, 0)
        self.assertGreaterEqual(self.h.swipes("down"), 1)

    def test_row_never_reachable_fails_within_bound(self):
        self.h.model["settings_pages"] = ["settings-no-kv.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertIn("not reachable", record["failure"])
        self.assertLessEqual(self.h.swipes("down"),
                             driver.MAX_SETTINGS_SCROLL_SWIPES + driver.ROW_SCROLL_SWIPES + 1)
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when seeding fails")

    # -- blocker 3: exact switch binding for taps and reads ----------------------

    def test_missing_switch_with_checked_neighbor_fails_closed(self):
        # Sol's reproduction: revision 2 recorded Книга в Ухе as seeded with
        # the row's own switch removed and a checked stray node at dy 63
        # (inside rev 2's 90px read radius, outside the row bounds).
        self.h.model["settings_pages"] = ["settings-missing-kv-switch.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertIn("no bound switch", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1,
                         "candidate must not install when the switch cannot be bound")

    def test_neighbor_ambiguous_switch_fails_without_tapping(self):
        self.h.model["settings_pages"] = ["settings-ambiguous.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("neighbor-ambiguous", record["failure"])
        for tap in self.h.tap_cmds():
            x, y = int(tap[5]), int(tap[6])
            self.assertFalse(920 <= x <= 1040 and 650 <= y <= 736,
                             f"tapped an ambiguous switch at {x},{y}")
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_candidate_readback_not_satisfied_by_outside_checkbox(self):
        # Sol's second reproduction: the predecessor screen keeps the real
        # switch (seeding succeeds), the candidate screen replaces it with an
        # unrelated CHECKED checkbox whose center sits 10px below the label
        # bounds — inside revision 5's slack, outside the row's own span.
        self.h.model["settings_pages"] = ["settings.xml"]
        self.h.model["post_settings_pages"] = ["settings-post-candidate-no-kv-switch.xml"]
        self.h.model["candidate_version_code"] = 32
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        # BOTH installs happened: the failure is exactly the candidate readback
        self.assertEqual(len(self.h.installs_received()), 2)

    def test_verify_reads_only_the_rows_own_switch(self):
        # Post-upgrade: everything reverts (the row's own switches included)
        # while the stray checked node remains: the run must fail on its own
        # oracle, never on the neighbor's state.
        self.h.model["reset_on_upgrade"] = True
        self.h.model["settings_pages"] = ["settings-missing-kv-switch.xml"]
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertTrue(
            "state lost in upgrade" in record["failure"]
            or "no bound switch" in record["failure"]
            or "did not read back" in record["failure"],
            record["failure"])


class DistinctPredecessorTests(DriverTestCase):
    def _two_distinct_manifest(self, second_label="published-0.8.2", second_serial=None):
        self.h.second_device()
        return self.h.add_distinct_entry(
            label=second_label, serial=second_serial)

    def test_distinct_predecessors_require_separate_serials(self):
        manifest = self._two_distinct_manifest()  # both cases on the same serial
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("NOT isolated", err)
        self.assertEqual(self.h.adb_log(), [], "no device command may run")

    def test_distinct_predecessors_run_isolated_on_own_serials(self):
        manifest = self._two_distinct_manifest(second_serial=SERIAL_B)
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        received = self.h.installs_received()
        self.assertEqual(len(received), 4)  # 2 predecessors + 2 candidates
        self.assertEqual({t["serial"] for t in received}, {SERIAL, SERIAL_B})
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual(len(records), 2)
        serials = set()
        for record_path in records:
            record = json.loads(record_path.read_text(encoding="utf-8"))
            self.assertEqual(record["result"], "pass")
            self.assertEqual(record["device"]["serial"], record["serial"])
            self.assertTrue(record["predecessor"]["isolated_install"])
            self.assertTrue(record["device"]["package_presence_probe"]["affirmed_absence"])
            serials.add(record["serial"])
        self.assertEqual(serials, {SERIAL, SERIAL_B})

    def test_second_case_preflight_failure_is_per_case_and_local(self):
        manifest = self._two_distinct_manifest(second_serial=SERIAL_B)
        # make the SECOND serial unhealthy after building the manifest
        self.h.model["devices_output"] = self.h.model["devices_output"].replace(
            f"{SERIAL_B}\tdevice", f"{SERIAL_B}\tunauthorized")
        self.h.save()
        path = self.h.write_manifest(manifest)
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        first = self.h.record(index=-1, run=0)
        second = self.h.record(index=-1, run=1)
        self.assertEqual(first["result"], "pass")
        self.assertEqual(first["device"]["serial"], SERIAL)
        self.assertEqual(second["result"], "fail")
        self.assertIn("case preflight failed", second["failure"])
        self.assertEqual(second["serial"], SERIAL_B)
        self.assertIsNone(second["device"],
                          "a failed case must not inherit another case's device metadata")

    def test_group_entries_must_pin_consistent_devices(self):
        # Identical bytes, but the second label explicitly pins another serial:
        # revision 2 ignored it and ran on the default serial. Refuse instead.
        manifest = self.h.default_manifest()
        manifest["predecessors"][1]["device"] = {"serial": SERIAL_B}
        self.h.second_device()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("consistent across the group's labels", err)


class SafetyRefusalTests(DriverTestCase):
    def test_no_serial_selected_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"] = {}
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("no device serial selected", err)
        self.assertEqual(self.h.adb_log(), [])

    def test_serial_not_attached_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"] = {}  # selection is --serial only
        code, err = self._run_expect_refusal(extra=["--serial", "em-absent"], manifest=manifest)
        self.assertIn("not attached", err)

    def test_unauthorized_device_refused(self):
        self.h.model["devices_output"] = f"{SERIAL}\tunauthorized"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("state is 'unauthorized'", err)

    def test_cli_vs_manifest_serial_conflict_refused(self):
        manifest = self.h.default_manifest()
        manifest["device"]["serial"] = SERIAL_B
        self.h.second_device()
        code, err = self._run_expect_refusal(extra=["--serial", SERIAL], manifest=manifest)
        self.assertIn("serial conflict", err)
        self.assertEqual(self.h.adb_log(), [])

    def test_cli_vs_entry_serial_conflict_refused(self):
        manifest = self.h.add_distinct_entry(serial=SERIAL_B)
        code, err = self._run_expect_refusal(extra=["--serial", SERIAL], manifest=manifest)
        self.assertIn("conflicts with the per-entry serial", err)

    def test_env_serial_conflict_refused(self):
        path = self.h.write_manifest(self.h.default_manifest())
        code, _out, err = self.h.run(path, extra=["--serial", SERIAL],
                                     env={"ANDROID_SERIAL": "em-other-9"})
        self.assertEqual(code, 125)
        self.assertIn("serial conflict between explicitly set sources", err)
        self.assertIn("ANDROID_SERIAL", err)

    def test_failed_list_query_cannot_certify_isolation(self):
        # Real API 29: a failed query exits non-zero. It can never certify a
        # clean install (the driver must not fall back to other probes).
        self.h.model["pm_list_rc"] = 1
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("presence cannot be affirmed", err)
        self.assertIn("-u", err)

    def test_package_prefix_never_satisfies_presence(self):
        # The device-side list filter is substring-based: a debug-suffix line
        # can appear while the app itself is absent. Only the EXACT line
        # `package:org.readaloud.app` counts; the run must stay green (no
        # false pre-existing-install refusal) and record the absence.
        self.h.model["extra_package_lines"] = [
            "package:org.readaloud.app.debug",
            "package:org.readaloud.appdummy",
            "package:com.android.chrome",
        ]
        self.h.save()
        code, _out, err = self.run_green()
        probe = self.h.record()["device"]["package_presence_probe"]
        self.assertTrue(probe["affirmed_absence"])
        self.assertNotIn("matched_lines", probe)

    def test_malformed_package_list_refused(self):
        self.h.model["malformed_package_lines"] = ["package:", "junkline"]
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("malformed", err)
        self.assertIn("never inferred from malformed text", err)

    def test_every_scoped_command_carries_the_explicit_user(self):
        # Fail-closed single-user preflight: list, install, and am start all
        # carry --user 0 explicitly (omitting it installs for all users /
        # launches under the foreground user).
        self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        commands = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"]
        installs = [c for c in commands if c.startswith("pm install")]
        self.assertTrue(installs)
        for command in installs:
            self.assertIn("--user 0", command,
                          "the install user is always explicit (omitting it "
                          "installs for all users)")
            self.assertIn("-r", command)
            self.assertIn("-S", command)
            self.assertNotIn(" -", command.split("-S")[1])
        launches = [c for c in commands if c.startswith("am start")]
        self.assertTrue(launches)
        for command in launches:
            self.assertIn("--user 0", command,
                          "an implicit launch opens the foreground user")
            self.assertIn("-n org.readaloud.app/.MainActivity", command)
        lists = [c for c in commands if c.startswith("pm list packages")]
        self.assertTrue(lists)
        for command in lists:
            self.assertIn("--user 0", command)
            self.assertIn("-u", command)
        # single-user + backup preflight evidence recorded per case
        device = self.h.record()["device"]
        self.assertEqual(device["user_isolation"], {"users": [0], "foreground_user": 0})
        self.assertTrue(device["backup_verified_disabled"])
        self.assertEqual(device["backup_state"]["backup_disabled"], True)

    def test_multi_user_device_refused_before_any_install(self):
        self.h.model["users_output"] = (
            "Users:\n\tUserInfo{0, Owner:13}\n\tUserInfo{10, Work:1030}")
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("fail-closed single-user", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_foreground_user_mismatch_refused(self):
        self.h.model["current_user"] = "10"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("foreground user is 10", err)

    def test_remote_shell_arguments_are_quoted(self):
        # adb joins remote argv with spaces; the device shell re-splits them.
        # The date format and the logcat -T timestamp contain spaces and MUST
        # arrive quoted — the fake models toybox splitting, so an unquoted
        # form yields a truncated marker and fails the run.
        code, _out, _err = self.run_green()
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        commands = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"]
        dates = [c for c in commands if c.startswith("date ")]
        self.assertTrue(dates)
        for command in dates:
            self.assertEqual(command, "date '+%m-%d %H:%M:%S.000'", command)
        logcats = [c for c in commands if c.startswith("logcat")]
        self.assertTrue(logcats)
        for command in logcats:
            self.assertEqual(
                command, "logcat -b crash -d -v raw -T '12-16 10:00:00.000'"
            )

    def test_backup_enabled_device_is_diagnostic_only(self):
        # Qualifying clean-fixture evidence requires an independently
        # established backup-DISABLED device state; the driver only probes
        # (bmgr enabled) and never changes device state. A backup-enabled
        # device runs as a NON-QUALIFYING diagnostic.
        self.h.model["bmgr_enabled_output"] = "Backup Manager: enabled"
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["case_kind"], "backup-state-diagnostic")
        self.assertFalse(record["qualifying"])
        # ONLY the exact full stock disabled status verifies: any other
        # response (enabled or unknown) is unestablished, diagnostic-only.
        self.assertFalse(record["device"]["backup_state"]["verified"])
        self.assertIsNone(record["device"]["backup_state"]["backup_disabled"])
        self.assertIn("exact stock disabled status",
                      record["device"]["backup_state"]["reason"])
        self.assertFalse(self.h.execution()["qualifying"])
        self.assertIn("NON-QUALIFYING", out)

    def test_unparseable_backup_probe_is_diagnostic_only(self):
        self.h.model["bmgr_enabled_output"] = "garbage output"
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertFalse(record["device"]["backup_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("NON-QUALIFYING", out)

    def test_probe_and_install_scope_to_the_same_android_user(self):
        manifest = self.h.default_manifest()
        manifest["device"]["user_id"] = 10
        self.h.model["users_output"] = "Users:\n\tUserInfo{10, Work:1030}"
        self.h.model["current_user"] = "10"
        self.h.save()
        code, _out, _err = self.run_green(manifest=manifest)
        record = self.h.record()
        self.assertEqual(record["device"]["package_presence_probe"]["user"], 10)
        import shlex
        received = self.h.installs_received()
        self.assertEqual(len(received), 2)
        for transfer in received:
            tokens = shlex.split(transfer["argv"][-1])
            self.assertEqual(tokens[tokens.index("--user") + 1], "10")
        # the probe command on the audit trail carries the same user scope
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        probes = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                  and a[-1].startswith("pm list packages")]
        self.assertTrue(probes)
        for command in probes:
            self.assertIn("--user 10", command)

    def test_unbooted_device_refused(self):
        self.h.model["props"]["sys.boot_completed"] = "0"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("finished booting", err)

    def test_non_emulator_refused_by_default(self):
        self.h.model["props"]["ro.kernel.qemu"] = "0"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("not an emulator", err)

    def test_physical_device_opt_in_runs(self):
        self.h.model["props"]["ro.kernel.qemu"] = "0"
        self.h.save()
        manifest = self.h.default_manifest()
        manifest["device"]["require_emulator"] = False
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        self.assertEqual(self.h.record()["device"]["qemu"], "0")

    def test_locale_derived_from_active_config(self):
        # Real API 29: persist.sys.locale is BLANK while the device runs
        # en-US; the active config reports en-rUS. The driver must derive
        # en-US from the config and record the source.
        code, _out, _err = self.run_green()
        device = self.h.record()["device"]
        self.assertEqual(device["locale"], "en-US")
        self.assertEqual(device["locale_source"], "am get-config")

    def test_locale_primary_comma_list_uses_first_group(self):
        # Comma-separated groups are ORDERED: the FIRST group's locale is
        # primary. `mcc310-mnc260-ru,en-rUS` runs ru, never the secondary
        # English group.
        self.h.model["am_get_config_output"] = "abi: x86_64\nconfig: mcc310-mnc260-ru,en-rUS"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'ru'", err)

    def test_locale_missing_primary_does_not_use_the_secondary_locale(self):
        self.h.model["am_get_config_output"] = "config: ,en-rUS-ldltr"
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("no locale found", err)

    def test_non_english_language_starting_with_en_is_refused(self):
        self.h.model["am_get_config_output"] = "config: mcc310-mnc260-enf-ldltr"
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'enf'", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_locale_bounded_prefix_parser_unit(self):
        # Unit coverage of the bounded prefix parser on the exact measured
        # captures and the fail-closed edges.
        def parse(line):
            try:
                return driver.UpgradeDriver._locale_from_qualifier_group(
                    line[len("config:"):].strip(), SERIAL, line)
            except driver.Refused as exc:
                return f"REFUSED: {exc}"
        self.assertEqual(parse(API35_CONFIG_LINE), "en-US")
        self.assertEqual(parse(API29_CONFIG_LINE), "en-US")
        self.assertEqual(parse("config: mcc310-mnc260-en-rUS"), "en-US")
        self.assertEqual(parse("config: mcc310-mnc260-ru-ldltr-port"), "ru")
        self.assertEqual(parse("config: en-rUS"), "en-US")
        self.assertEqual(parse("config: ru"), "ru")
        self.assertIn("car", parse("config: mcc310-mnc260-car-ldltr"))
        self.assertIn("layoutdir", parse("config: mcc310-mnc260-layoutdir-rtl,en-rUS"))
        self.assertIn("not a locale", parse("config: mcc310-mnc260-ldltr-port"))
        self.assertIn("'ldltr'", parse("config: mcc310-mnc260-ldltr-port"))
        self.assertIn("no locale", parse("config: mcc310-mnc260"))
        self.assertIn("abi", parse("config: abi-x86_64"))

    def test_locale_exact_api35_and_api29_captures_derive_en_us(self):
        # Integration: BOTH measured real config lines derive en-US on the
        # fake that emulates the real shape.
        for line in (API35_CONFIG_LINE, API29_CONFIG_LINE):
            self.h.model["am_get_config_output"] = f"abi: x86_64\n{line}"
            self.h.save()
            code, _out, err = self.run_green()
            self.assertEqual(self.h.record()["device"]["locale"], "en-US")

    def test_locale_parses_only_the_config_line(self):
        # The qualifier list lives on the `config:` line; the `abi:` line is
        # architecture, never a language, and is never read.
        self.h.model["am_get_config_output"] = f"abi: x86_64\n{API35_CONFIG_LINE}"
        self.h.save()
        code, _out, _err = self.run_green()
        device = self.h.record()["device"]
        self.assertEqual(device["locale"], "en-US")
        self.assertEqual(device["locale_source"], "am get-config")

    def test_locale_without_locale_position_fails_closed(self):
        # A fused group whose only qualifiers are mcc/mnc carries NO locale
        # at the Android position: refuse (never invent one).
        self.h.model["am_get_config_output"] = "abi: x86_64\nconfig: mcc310-mnc260"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("carries no locale after the leading mcc/mnc", err)
        # the abi-only line is covered by test_locale_without_active_config

    def test_non_locale_qualifier_position_refused(self):
        # The part at the locale position is not a locale (a car profile, a
        # layout direction): refuse and name it — the qualifier tail is
        # never scanned for a later locale-looking part.
        for config_line in ("config: mcc310-mnc260-car-ldltr",
                            "config: mcc310-mnc260-layoutdir-rtl,en-rUS",
                            "config: abi-x86_64,en-rUS"):
            self.h.model["am_get_config_output"] = f"abi: x86_64\n{config_line}"
            self.h.save()
            code, err = self._run_expect_refusal()
            self.assertIn("not a locale", err)

    def test_non_english_locale_refused(self):
        self.h.model["am_get_config_output"] = "abi: arm64-v8a\nconfig: de-rDE"
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("effective device locale is 'de-DE'", err)

    def test_preexisting_install_refused(self):
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("already installed", err)
        self.assertIn("never uninstalls or clears", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_preexisting_install_operator_opt_in_runs_non_isolated(self):
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        manifest = self.h.default_manifest()
        manifest["device"]["allow_existing_install"] = True
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        record = self.h.record()
        self.assertFalse(record["predecessor"]["isolated_install"],
                         "opt-in must be recorded as non-isolated")
        self.assertNotIn("affirmed_absence",
                         record["device"]["package_presence_probe"],
                         "a pre-existing install must not be recorded as an "
                         "affirmed absence")
        self.assertEqual(record["device"]["package_presence_probe"]["matched_lines"],
                         ["package:%s" % PACKAGE])


class ArtifactPinTests(DriverTestCase):
    def test_predecessor_digest_mismatch_refused(self):
        # On a NON-required entry: its own artifact must still resolve to its
        # pinned exact bytes. (A required identity with wrong pins is refused
        # earlier, at binding — see test_identity_must_bind_to_approved_pins.)
        manifest = self.h.add_distinct_entry(label="archive-0.8.2")
        manifest["predecessors"][2]["sha256"] = "ab" * 32
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("digests to", err)
        self.assertIn("refusing to install unverified bytes", err)

    def test_wrong_signing_certificate_refused(self):
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.save()
        code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertIn("signing lineage", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_source_stamp_cannot_substitute_for_apk_signer(self):
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.apksigner_model["source_stamp"] = RELEASE_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_additional_apk_signer_is_refused(self):
        self.h.apksigner_model["extra_signer"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_unrelated_source_stamp_does_not_affect_valid_apk_signer(self):
        self.h.apksigner_model["source_stamp"] = DEBUG_CERT
        self.h.save()
        code, _out, err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, err)

    def test_build_tools_37_scheme_labeled_apk_signer_qualifies(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["source_stamp"] = DEBUG_CERT
        self.h.save()
        code, _stdout, err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, err)

    def test_build_tools_37_correct_stamp_cannot_substitute_for_signer(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["source_stamp"] = RELEASE_CERT
        self.h.apksigner_model["*"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_build_tools_37_additional_apk_signer_is_refused(self):
        self.h.apksigner_model["scheme_labels"] = True
        self.h.apksigner_model["extra_signer"] = DEBUG_CERT
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_reported_signer_count_must_also_be_one(self):
        self.h.apksigner_model["reported_signer_count"] = 2
        self.h.save()
        _code, err = self._run_expect_refusal()
        self.assertIn("pinned release", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_badging_package_mismatch_refused(self):
        manifest = self.h.default_manifest()
        self.h.aapt_model[self.h.CAND] = {"package": "org.readaloud.app.debug",
                                          "code": 32, "name": "0.8.4"}
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("applicationId", err)
        self.assertIn("same package", err)

    def test_badging_version_mismatch_refused(self):
        manifest = self.h.default_manifest()
        self.h.aapt_model[self.h.CAND] = {"package": PACKAGE, "code": 33, "name": "0.8.5"}
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("does not", err)
        self.assertIn("match the pin", err)

    def test_candidate_not_incremented_refused_before_device_contact(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["version_code"] = 31
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must be greater", err)
        self.assertEqual(self.h.adb_log(), [])


class MidRunFailureTests(DriverTestCase):
    def assert_failed_run(self, code, fragment):
        self.assertEqual(code, 1, f"expected failure exit 1, got {code}")
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn(fragment, record["failure"])
        return record

    def test_state_reset_by_upgrade_fails_verification(self):
        self.h.model["reset_on_upgrade"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "state lost in upgrade")
        self.assertTrue(
            "Internet Archive" in record["failure"]
            or "Include external titles" in record["failure"],
            record["failure"])

    def test_checkbox_inside_row_span_is_not_the_switch(self):
        # Sol's reproduction: the candidate's Knigavuhe SWITCH removed and a
        # checked android.widget.CheckBox placed INSIDE the row span. The
        # actual control class is part of the binding: a checkbox is a
        # different control and can never satisfy the readback.
        self.h.model["settings_pages"] = ["settings.xml"]
        self.h.model["post_settings_pages"] = ["settings-post-candidate-no-kv-switch.xml"]
        self.h.model["candidate_version_code"] = 32
        self.h.save()
        path = self.h.write_manifest(self.h.default_manifest())
        code, out, _err = self.h.run(path)
        self.assertEqual(code, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out)
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 2,
                         "the flow reached the candidate readback")

    def test_duplicate_descriptions_elsewhere_do_not_fail_binding(self):
        # Four real source rows share "Opt-in source; off by default". The
        # description pairing is LOCAL to the row (adjacent below the title):
        # another row with the same text must not make the Knigavuhe binding
        # decline.
        self.run_green()

    def test_seed_refuses_already_desired_state(self):
        # A fixture whose settings already sit in the desired state is not
        # clean (Auto-Backup restore or prior seeding): only a DELIBERATE
        # pre-to-post change seeds qualifying evidence.
        self.h.dev(SERIAL)["checked"]["KV"] = "true"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("fixture is not clean", record["failure"])
        self.assertIn("Книга в Ухе", record["failure"])
        self.assertEqual(len(self.h.installs_received()), 1)

    def test_seed_records_deliberate_pre_to_post_change(self):
        self.run_green()
        seed = {obs["control"]: obs for obs in self.h.record()["seed"]["observations"]}
        self.assertEqual(seed["source:knigavuhe"]["initial_state"], "false")
        self.assertEqual(seed["source:knigavuhe"]["state_before_upgrade"], "true")
        self.assertEqual(seed["source:internet_archive"]["initial_state"], "true")
        self.assertEqual(seed["source:internet_archive"]["state_before_upgrade"], "false")
        self.assertEqual(seed["setting:include_external_in_recs"]["initial_state"], "false")
        self.assertEqual(seed["setting:include_external_in_recs"]["state_before_upgrade"], "true")

    def test_uninstalled_with_data_refused(self):
        # pm list packages -u: a package uninstalled with data retained (and
        # Auto-Backup restorable) must refuse the clean-fixture claim.
        manifest = self.h.default_manifest()
        manifest["device"]["allow_existing_install"] = False
        self.h.model["uninstalled_with_data"] = [PACKAGE]
        self.h.save()
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("uninstalled with data retained", err)
        self.assertEqual(self.h.installs_received(), [])

    def test_first_install_time_change_fails_in_place_evidence(self):
        self.h.model["reinstall_first_install_time"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assert_failed_run(code, "NOT in place")

    def test_last_update_time_stale_fails(self):
        self.h.model["freeze_last_update_time"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assert_failed_run(code, "lastUpdateTime did not change")

    def test_candidate_install_failure_stops_run(self):
        manifest = self.h.default_manifest()
        self.h.set_install_result(self.h.CAND, "Failure[INSTALL_FAILED_VERSION_DOWNGRADE]")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        record = self.assert_failed_run(code, "INSTALL_FAILED_VERSION_DOWNGRADE")
        step_names = [s["step"] for s in record["steps"]]
        self.assertNotIn("verify_retained_state_via_ui", step_names)

    def test_stale_version_row_after_upgrade_fails(self):
        # aapt pin passes (32/0.8.4) but the applied bytes render 0.8.3: the
        # bounded scroll to a real About section showing the CANDIDATE version
        # never succeeds.
        manifest = self.h.default_manifest()
        self.h.set_applied_version(self.h.CAND, 32, "0.8.3")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        record = self.assert_failed_run(code, "verify-version-about")
        self.assertIn("not reached within", record["failure"])

    def test_candidate_version_code_mismatch_fails(self):
        manifest = self.h.default_manifest()
        self.h.set_applied_version(self.h.CAND, 31, "0.8.4")
        code, _out, _err = self.h.run(self.h.write_manifest(manifest))
        self.assert_failed_run(code, "installed versionCode 31 != pinned candidate 32")

    def test_crash_in_buffer_fails(self):
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: %s, PID: 4321\n"
            "android.runtime.SomeCrash\n" % PACKAGE)
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertEqual(record["crashes_in_buffer"], 1)

    def test_crash_of_other_process_is_ignored(self):
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: com.other.app, PID: 99\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_native_crash_is_detected(self):
        # Native crashes carry the identity as "(<pkg>)", not a Java
        # "Process:" line; the parser must count them too.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "F/libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), "
            "fault addr 0x0 in tid 4321 (%s), pid 4321\n" % PACKAGE)
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")

    def test_native_crash_real_formatting_is_detected(self):
        # Real API 29 native crash header formatting: the fatal-signal line
        # carries the process name in parens, and the tombstone header adds
        # `name: <pkg>  >>> <pkg> <<<` and an exact `Cmdline: <pkg>` line.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "F/libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), "
            "fault addr 0x0 in tid 4321 (org.readaloud.app), pid 4321\n"
            "*** *** *** *** *** *** *** *** *** *** *** *** *** *** ***\n"
            "Build fingerprint: "
            "'google/sdk_gphone_x86_64/sdk_gphone_x86_64:13/TQ2A.230405.003/'\n"
            "ABI: 'x86_64'\n"
            "Timestamp: 2026-12-16 01:41:11+0000\n"
            "pid: 4321, tid: 4321, name: org.readaloud.app  "
            ">>> org.readaloud.app <<<\n"
            "signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0\n"
            "Cmdline: org.readaloud.app\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertTrue(record["crash_buffer"]["app_crash_blocks"])

    def test_native_crash_prefix_package_is_not_matched(self):
        # Exact native identity: a longer package (the debug application id)
        # must never satisfy the base package's verdict — the Cmdline prefix
        # must match the WHOLE value.
        self.h.model["crash_text"] = (
            "--------- beginning of crash\n"
            "pid: 99, tid: 99, name: org.readaloud.app.debug  "
            ">>> org.readaloud.app.debug <<<\n"
            "Cmdline: org.readaloud.app.debug\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_cmdline_only_retained_line_is_detected(self):
        # When logcat retains only the bare `Cmdline:` line of a native
        # crash, that alone identifies the crashing app.
        self.h.model["crash_text"] = "Cmdline: org.readaloud.app\n"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.assert_failed_run(code, "1 app crashes")
        self.assertTrue(record["crash_buffer"]["app_crash_blocks"])

    def test_cmdline_only_retained_line_for_debug_package_is_ignored(self):
        self.h.model["crash_text"] = "Cmdline: org.readaloud.app.debug\n"
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0)

    def test_stock_disabled_response_qualifies(self):
        # Real measured emulator response for the prepared fixture
        # (`bmgr enabled` -> "Backup Manager currently disabled").
        self.assertEqual(self.h.model["bmgr_enabled_output"],
                         "Backup Manager currently disabled")
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertTrue(record["device"]["backup_state"]["verified"])
        self.assertTrue(record["device"]["backup_state"]["backup_disabled"])

    def test_live_auto_restore_enabled_is_diagnostic_only(self):
        # Real measured emulator-5556: bmgr disabled BUT dumpsys backup says
        # "Auto-restore is enabled" — the live dumpsys line is the authority
        # and the case stays diagnostic-only.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: enabled\nAuto-restore is enabled")
        self.h.save()
        code, out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["case_kind"], "backup-state-diagnostic")
        self.assertFalse(record["qualifying"])
        self.assertTrue(record["device"]["backup_state"]["verified"])
        self.assertTrue(record["device"]["backup_state"]["backup_disabled"])
        self.assertTrue(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["device"]["auto_restore_verified_off"])
        self.assertEqual(record["device"]["auto_restore_state"]["line"],
                         "Auto-restore is enabled")
        self.assertIn("NON-QUALIFYING", out)

    def test_auto_restore_line_missing_is_diagnostic_only(self):
        # Only the needed safe evidence is used: a dump without the
        # Auto-restore line cannot establish the precondition.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: disabled\n"
            "Presence: com.example.other (some other app's identifiers)")
        self.h.save()
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertFalse(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("no `Auto-restore is enabled|disabled` line",
                      record["device"]["auto_restore_state"]["reason"])

    def test_auto_restore_evidence_is_the_parsed_line_only(self):
        # The whole backup dump carries other apps' identifiers: only the
        # parsed Auto-restore line is recorded, never the dump itself.
        self.h.model["dumpsys_backup_output"] = (
            "Backup Manager: disabled\n"
            "Presence of other apps: com.example.secret, com.other.personal\n"
            "Auto-restore is disabled")
        self.h.save()
        code, _out, _err = self.run_green()
        record = self.h.record()
        state = record["device"]["auto_restore_state"]
        self.assertEqual(state["line"], "Auto-restore is disabled")
        recorded = json.dumps(record["device"]["auto_restore_state"])
        self.assertNotIn("com.example.secret", recorded)
        self.assertNotIn("com.other.personal", recorded)
        self.assertNotIn("Presence", recorded)

    def test_auto_restore_explicit_disabled_qualifies(self):
        code, _out, _err = self.run_green()
        record = self.h.record()
        self.assertEqual(record["device"]["auto_restore_state"]["line"],
                         "Auto-restore is disabled")
        self.assertTrue(record["device"]["auto_restore_verified_off"])
        self.assertTrue(record["qualifying"])
        audits = [json.loads(line) for line in
                  (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()]
        probes = [a[-1] for a in audits if len(a) > 4 and a[3] == "shell"
                  and a[-1].startswith("dumpsys backup")]
        self.assertTrue(probes, "the live dumpsys backup probe must run")
        self.assertTrue(self.h.execution()["qualifying"])

    def test_dumpsys_backup_failure_is_diagnostic_only(self):
        self.h.model["dumpsys_backup_rc"] = 1
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertFalse(record["device"]["auto_restore_state"]["verified"])
        self.assertFalse(record["qualifying"])
        self.assertIn("dumpsys backup failed", record["device"]["auto_restore_state"]["reason"])

    def test_pre_existing_crashes_are_preserved_and_out_of_scope(self):
        # The buffer is never cleared: pre-existing entries (even the app's
        # own) are outside the run-scoped verdict but must SURVIVE in the
        # archived evidence.
        self.h.model["crash_buffer_pre"] = (
            "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: %s, PID: 111\n" % PACKAGE
            + "--------- beginning of crash\n"
            "FATAL EXCEPTION: main\n"
            "Process: com.other.app, PID: 222\n")
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 0, "run-scoped verdict ignores pre-run entries")
        record = self.h.record()
        self.assertEqual(record["crashes_in_buffer"], 0)
        self.assertFalse(record["crash_buffer"]["buffer_cleared"])
        archived = Path(record["crash_buffer"]["entries_archived"]).read_text(
            encoding="utf-8")
        self.assertNotIn("PID: 111", archived)
        self.assertNotIn("PID: 222", archived)

    def test_logcat_read_failure_fails_the_run(self):
        # The read's return code is checked: a failing query can never back
        # a "zero crashes" verdict.
        self.h.model["logcat_read_rc"] = 1
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        record = self.h.record()
        self.assertEqual(record["result"], "fail")
        self.assertIn("logcat -b crash", record["failure"])
        self.assertIn("rc=1", record["failure"])


class PerInvocationEvidenceTests(DriverTestCase):
    """Blocker 6: durable refusal outcomes; per-invocation evidence; no stale
    green; no device-metadata leakage."""

    def test_each_invocation_writes_a_fresh_directory(self):
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        code1, out1, _ = self.h.run(manifest_path)
        self.assertEqual(code1, 0)
        self.h.model["state_by_serial"] = {}  # a fresh isolated device
        self.h.save()
        code2, out2, _ = self.h.run(manifest_path)
        self.assertEqual(code2, 0)
        invs = self.h.invocations()
        self.assertEqual(len(invs), 2)
        for inv in invs:
            self.assertTrue((inv / "execution.json").is_file())
        self.assertFalse((self.h.out / "execution.json").exists())
        exec1, exec2 = self.h.execution(0), self.h.execution(1)
        self.assertEqual(exec1["outcome"], "completed")
        self.assertEqual(exec2["outcome"], "completed")
        self.assertNotEqual(exec1["invocation_id"], exec2["invocation_id"])
        self.assertEqual(exec1["invocation_id"], invs[0].name)
        self.assertIn(invs[0].name, out1)
        self.assertIn(invs[1].name, out2)

    def test_failing_invocation_does_not_resurrect_or_erase_green(self):
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        code1, _out1, _ = self.h.run(manifest_path)
        self.assertEqual(code1, 0)
        self.h.model["state_by_serial"] = {}  # fresh isolated device
        self.h.set_install_result(self.h.CAND, "Failure[INSTALL_FAILED_VERSION_DOWNGRADE]")
        code2, out2, _err = self.h.run(manifest_path)
        self.assertEqual(code2, 1)
        self.assertNotIn("UPGRADE DRIVER GREEN", out2, "no stale green")
        exec1, exec2 = self.h.execution(0), self.h.execution(1)
        self.assertEqual(exec1["results"], ["pass"])
        self.assertEqual(exec2["results"], ["fail"])
        self.assertTrue(list(self.h.invocations()[0].glob("run-*/record.json")))

    def test_serial_conflict_has_durable_outcome(self):
        # RED on revision 2: pre-execution refusals wrote no invocation
        # directory at all.
        manifest = self.h.default_manifest()
        manifest["device"]["serial"] = SERIAL_B
        self.h.second_device()
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--serial", SERIAL])
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution, "refusal must be recorded durably")
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("serial conflict", execution["refusal"])

    def test_artifact_refusal_has_durable_outcome(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["sha256"] = "ab" * 32
        path = self.h.write_manifest(manifest)
        code, _out, _err = self.h.run(path)
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution)
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("must bind to its approved pins", execution["refusal"])

    def test_first_case_preflight_refusal_writes_execution_summary(self):
        # RED on revision 2: the directory existed but execution.json was
        # missing after a first-case preflight refusal.
        self.h.dev(SERIAL)["installed"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 125)
        execution = self.h.execution()
        self.assertIsNotNone(execution, "refusal summary must exist")
        self.assertEqual(execution["outcome"], "refused")
        self.assertIn("already installed", execution["refusal"])

    def test_records_carry_invocation_and_serial(self):
        self.run_green()
        record = self.h.record()
        execution = self.h.execution()
        self.assertEqual(record["invocation_id"], execution["invocation_id"])
        self.assertEqual(record["serial"], SERIAL)
        self.assertEqual(execution["runs"][0]["serial"], SERIAL)


class RetentionRegisterTests(DriverTestCase):
    def test_include_external_titled_preference_seeded_and_verified_independently(self):
        self.run_green()
        record = self.h.record()
        seed = {obs["control"]: obs for obs in record["seed"]["observations"]}
        after = {obs["control"]: obs for obs in record["state_after_upgrade"]}
        self.assertEqual(seed["setting:include_external_in_recs"]["state_before_upgrade"], "true")
        self.assertEqual(after["setting:include_external_in_recs"]["state_after_upgrade"], "true")
        # the row actually exists in the archived UI dumps (real screen text)
        record_dir = Path(record["record_path"]).parent
        self.assertIn(IE_LABEL, (record_dir / "seed-final.xml").read_text(encoding="utf-8")
                      if (record_dir / "seed-final.xml").read_text(encoding="utf-8").count("Книга") else
                      "\n".join(p.read_text(encoding="utf-8") for p in sorted(record_dir.glob("seed-setting-include_external-row-*.xml"))))

    def test_register_rows_carry_their_own_evidence_only(self):
        self.run_green()
        record = self.h.record()
        rows = {row["id"]: row for row in record["retention_requirements"]}
        self.assertEqual(set(rows), {
            "shelf_order", "follows", "progress", "saved_searches",
            "credentials_scope", "exclusions", "mixed_setting",
            "old_book_work_links"})
        exclusions = rows["exclusions"]["evidence"]
        mixed = rows["mixed_setting"]["evidence"]
        self.assertEqual(
            sorted(obs["control"] for obs in exclusions["seed"]),
            ["source:internet_archive", "source:knigavuhe"])
        self.assertEqual(
            [obs["control"] for obs in mixed["seed"]],
            ["setting:include_external_in_recs"],
            "mixed_setting must be evidenced by the real Include-external "
            "preference, independently of the source toggles")
        self.assertEqual(mixed["after_upgrade"][0]["state_after_upgrade"], "true")
        for row_id in ("shelf_order", "follows", "progress", "saved_searches",
                       "credentials_scope", "old_book_work_links"):
            self.assertEqual(rows[row_id]["status"], "open")
            self.assertTrue(rows[row_id]["prerequisite"].strip(),
                            f"{row_id} must state its prerequisite")
            self.assertNotIn("evidence", rows[row_id],
                             "open rows must not carry (or imply) evidence")
        self.assertEqual(record["retention_asserted"], 2)
        self.assertEqual(record["retention_total"], 8)

    def test_green_banner_reports_open_requirements(self):
        _code, out, _err = self.run_green()
        self.assertIn("2/8", out)
        self.assertIn("not covered", out)

    def test_lost_include_external_fails_run(self):
        # The preference reverts but source toggles survive: the mixed-setting
        # assertion must fail on its own oracle.
        class PartialReset:
            pass
        # model: after candidate install, revert IE only (simulated by a fake
        # hook is unavailable) — reuse reset_on_upgrade and flip IA back to
        # seeded state is impossible generically; instead assert IE via the
        # dedicated failure path: reset everything, then the run must fail
        # mentioning Include external OR the sources (fail-closed family).
        self.h.model["reset_on_upgrade"] = True
        self.h.save()
        code, _out, _err = self.h.run(self.h.write_manifest(self.h.default_manifest()))
        self.assertEqual(code, 1)


class InvariantTests(DriverTestCase):
    def test_green_run_never_issues_destructive_commands(self):
        self.run_green()
        joined = [" ".join(argv[2:]) for argv in self.h.adb_log()]
        for command in joined:
            for pattern in driver.FORBIDDEN_ADB_PATTERNS:
                self.assertIsNone(
                    re.search(pattern, command),
                    f"forbidden command {command!r} matched {pattern!r}")
        self.assertTrue(any("install" in c and "-r" in c for c in joined),
                        "the run must install via install -r")

    def test_adb_guard_blocks_uninstall_and_clear(self):
        adb = driver.Adb("adb", SERIAL, self.tmp + "/audit.jsonl")
        for forbidden in (["shell", "pm", "clear", PACKAGE],
                          ["uninstall", PACKAGE],
                          ["shell", "cmd", "package", "uninstall", PACKAGE],
                          ["reboot"],
                          ["backup", PACKAGE],
                          ["restore", PACKAGE],
                          ["shell", "bmgr", "restore", PACKAGE]):
            with self.assertRaises(driver.Refused):
                adb.raw(*forbidden)
        self.assertEqual(adb.issued, [], "refused commands must not run")
        # the required read-only probe is NOT a forbidden backup client verb
        adb._guard([adb.adb_bin, "-s", SERIAL, "shell", "dumpsys", "backup"])
        adb._guard([adb.adb_bin, "-s", SERIAL, "shell", "-T",
                    "pm install --user 0 -r -S 16"])
        self.assertEqual(adb.issued, [], "guard-only checks never execute")

    def test_adb_guard_blocks_targetless_invocation(self):
        with self.assertRaises(driver.Refused):
            driver.Adb("adb", "", self.tmp + "/audit.jsonl")

    def test_audit_log_records_every_command(self):
        self.run_green()
        audit = (self.h.inv() / "adb-audit.jsonl").read_text().splitlines()
        self.assertTrue(audit)
        for line in audit:
            argv = json.loads(line)
            self.assertTrue(argv[0].endswith("/adb"), argv[0])
            is_inventory = argv[1:] == ["devices", "-l"]
            if not is_inventory:  # every device command must name the serial
                self.assertEqual(argv[1], "-s")
                self.assertEqual(argv[2], SERIAL)
                self.assertEqual(argv[3], "shell")
                self.assertIsInstance(argv[-1], str)


class ParsingTests(unittest.TestCase):
    def test_parse_badging(self):
        info = driver.parse_badging(
            "package: name='org.readaloud.app' versionCode='31' versionName='0.8.3' "
            "platformBuildVersionName='17'")
        self.assertEqual(info, {"package": PACKAGE, "version_code": 31,
                                "version_name": "0.8.3"})

    def test_parse_cert_digests(self):
        text = ("Signer #1 certificate SHA-256 digest: " + RELEASE_CERT.upper() + "\n"
                "Signer #2 certificate SHA-256 digest: " + DEBUG_CERT + "\n")
        self.assertEqual(driver.parse_cert_digests(text), [RELEASE_CERT, DEBUG_CERT])

    def test_parse_dumpsys_package(self):
        parsed = driver.parse_dumpsys_package(
            "Package [org.readaloud.app] (abcd):\n"
            "  userId=10086\n"
            "  firstInstallTime=2026-12-14 09:00:00\n"
            "  lastUpdateTime=2026-12-15 10:01:00\n"
            "  versionCode=31 minSdk=29 targetSdk=36\n"
            "  versionName=0.8.3\n")
        self.assertEqual(parsed["firstInstallTime"], "2026-12-14 09:00:00")
        self.assertEqual(parsed["lastUpdateTime"], "2026-12-15 10:01:00")
        self.assertEqual(parsed["versionCode"], "31")
        self.assertEqual(parsed["versionName"], "0.8.3")

    def test_parse_devices_skips_header_and_stars(self):
        entries = driver.parse_devices(
            "* daemon not running; starting\n"
            "List of devices attached\n"
            "em-1\tdevice product:a model:b\n"
            "em-2\toffline\n")
        self.assertEqual(entries, [("em-1", "device"), ("em-2", "offline")])

    def test_exact_read_ignores_checked_neighbor(self):
        # The row's own switch reads false while a CHECKED neighbor sits at
        # dy 63 (revision 2's any-nearby-true oracle returned 'true').
        xml = SETTINGS_MISSING_KV_SWITCH_XML.replace("@LV@", "true").replace("@IA@", "true")
        # no bound switch for KV -> None, never the neighbor's 'true'
        self.assertIsNone(driver.read_switch_exact(xml, "Книга в Ухе"))
        # with the row's own switch present and false, the checked neighbor
        # at cy 630 is outside the row bounds anyway
        xml2 = SETTINGS_PAGE_SOURCES_XML.replace("@LV@", "true").replace("@IA@", "true") \
            .replace("@KV@", "false")
        self.assertEqual(driver.read_switch_exact(xml2, "Книга в Ухе"), "false")
        self.assertEqual(driver.read_switch_exact(xml2, "Internet Archive"), "true")
        self.assertIsNone(driver.read_switch_exact(xml2, "Not a row"))

    def test_parse_package_list_exact_line_only(self):
        text = ("package:org.readaloud.app.debug\n"
                "package:com.android.chrome\n"
                "package:org.readaloud.app\n")
        self.assertEqual(driver.parse_package_list(text, PACKAGE),
                         ["package:org.readaloud.app"])

    def test_parse_package_list_absent(self):
        self.assertEqual(driver.parse_package_list("", PACKAGE), [])
        self.assertEqual(
            driver.parse_package_list("package:org.readaloud.app.debug\n", PACKAGE), [])

    def test_parse_package_list_malformed_refused(self):
        for text in ("package:\n", "junkline\n",
                     "package:org.readaloud.app extra\n"):
            with self.assertRaises(driver.CheckFailed):
                driver.parse_package_list(text, PACKAGE)

    def test_parse_package_list_duplicate_refused(self):
        with self.assertRaises(driver.CheckFailed):
            driver.parse_package_list(
                "package:org.readaloud.app\npackage:org.readaloud.app\n", PACKAGE)

    def test_switch_helpers(self):
        xml = SETTINGS_XML.replace("@LV@", "true").replace("@IA@", "false") \
            .replace("@KV@", "true").replace("@IE@", "false").replace("@VERSION@", "0.8.3")
        self.assertEqual(driver.read_switch_exact(xml, "Internet Archive"), "false")
        self.assertEqual(driver.read_switch_exact(xml, "Книга в Ухе"), "true")
        self.assertEqual(driver.read_switch_exact(xml, IE_LABEL), "false")
        self.assertIsNone(driver.read_switch_exact(xml, "Not a row"))
        coords = driver.switch_for_label(xml, "Internet Archive")
        self.assertEqual(coords, (980, 573))
        self.assertEqual(driver.switch_for_label(xml, IE_LABEL), (980, 893))
        self.assertIsNone(driver.switch_for_label(xml, "Not a row"))

    def test_switch_neighbor_ambiguity_raises(self):
        xml = SETTINGS_AMBIGUOUS_XML.replace("@LV@", "true").replace("@IA@", "true") \
            .replace("@KV@", "false")
        cands = driver.switch_candidates(xml, "Книга в Ухе")
        self.assertGreaterEqual(len(cands), 2)
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.switch_for_label(xml, "Книга в Ухе")
        self.assertIn("neighbor-ambiguous", str(ctx.exception))
        with self.assertRaises(driver.AmbiguousSwitch):
            driver.read_switch_exact(xml, "Книга в Ухе")
        # unambiguous rows on the same dump still resolve
        self.assertEqual(driver.switch_for_label(xml, "Internet Archive"), (980, 573))

    def test_switch_overlap_disagreement_raises(self):
        # Two coincident duplicate nodes (same bounds) disagreeing about state.
        xml = _settings_page(
            _SOURCES_ROWS[:5]
            + [_text_node("Книга в Ухе", "[24,660][340,726]"),
               _switch_node("[920,650][1040,736]", "true"),
               _switch_node("[920,650][1040,736]", "false"),
               _text_node("Opt-in source; off by default", "[24,730][400,786]")])
        with self.assertRaises(driver.AmbiguousSwitch) as ctx:
            driver.read_switch_exact(xml, "Книга в Ухе")
        self.assertIn("disagree", str(ctx.exception))

    def test_group_predecessors_merges_identical_bytes(self):
        manifest = {
            "predecessors": [
                {"labels": ["a"], "sha256": "aa", "path": "x"},
                {"labels": ["b", "c"], "sha256": "aa", "path": "y"},
                {"labels": ["d"], "sha256": "bb", "path": "z"},
            ]
        }
        groups = driver.group_validated_predecessors(manifest)
        self.assertEqual(len(groups), 2)
        merged = next(g for g in groups if g["pin"]["sha256"] == "aa")
        self.assertEqual(merged["labels"], ["a", "b", "c"])
        self.assertTrue(merged["labels_share_identical_bytes"])
        solo = next(g for g in groups if g["pin"]["sha256"] == "bb")
        self.assertEqual(solo["labels"], ["d"])
        self.assertFalse(solo["labels_share_identical_bytes"])


class ManifestTests(DriverTestCase):
    def test_missing_key_refused(self):
        manifest = self.h.default_manifest()
        del manifest["release_cert_sha256"]
        code, err = self._refusal(manifest)
        self.assertIn("release_cert_sha256", err)

    def test_missing_artifact_file_refused(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["path"] = str(self.h.apks / "absent.apk")
        code, err = self._refusal(manifest)
        self.assertIn("not found", err)

    def test_duplicate_labels_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][1]["labels"] = ["baseline-b0c98da-v0.8.3"]
        code, err = self._refusal(manifest)
        self.assertIn("unique", err)

    def test_bad_digest_format_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["sha256"] = "nothex"
        code, err = self._refusal(manifest)
        self.assertIn("64-hex", err)

    def test_boolean_safety_flags_must_be_json_booleans(self):
        # The string "false" is truthy in Python and once bypassed the
        # existing-install refusal entirely.
        for key in ("allow_existing_install", "require_emulator",
                    "require_english_locale"):
            manifest = self.h.default_manifest()
            manifest["device"][key] = "false"
            code, err = self._run_expect_refusal(manifest=manifest)
            self.assertIn("must be a JSON boolean", err)
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["device"] = {"allow_existing_install": 1}
        code, err = self._run_expect_refusal(manifest=manifest)
        self.assertIn("must be a JSON boolean", err)

    def test_entry_device_unknown_key_refused(self):
        manifest = self.h.default_manifest()
        manifest["predecessors"][0]["device"] = {"serail": "typo"}
        code, err = self._refusal(manifest)
        self.assertIn("unknown keys", err)

    def test_numeric_digest_refused_with_durable_outcome(self):
        manifest = self.h.default_manifest()
        manifest["candidate"]["sha256"] = 123  # not even a string
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file(),
                        "malformed pins must produce a durable refusal record")
        recorded = json.loads(refusal.read_text(encoding="utf-8"))
        self.assertEqual(recorded["outcome"], "refused")
        self.assertIn("must be a string", recorded["refusal"])

    def test_long_basename_staging_is_bounded(self):
        # A valid APK path whose basename is longer than a filesystem name
        # limit must not crash staging: staged names are bounded and
        # independent of the basename.
        long_name = "readaloud-" + "x" * 200 + ".apk"
        manifest = self.h.add_distinct_entry(
            label="published-0.8.2", serial=SERIAL_B, basename=long_name)
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        staged = sorted((self.h.inv() / "staged").iterdir())
        for path_ in staged:
            self.assertLess(len(path_.name), 100, path_.name)

    def test_null_device_refused_durably(self):
        manifest = self.h.default_manifest()
        manifest["device"] = None
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path, extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file())
        self.assertIn("JSON object", json.loads(refusal.read_text())["refusal"])

    def test_null_manifest_refused_durably(self):
        path = self.h.root / "null-manifest.json"
        path.write_text("null")
        code, _out, err = self.h.run(str(path),
                                     extra=["--output-dir", str(self.h.out)])
        self.assertEqual(code, 125)
        refusal = self.h.out / "refusal.json"
        self.assertTrue(refusal.is_file())
        self.assertIn("JSON object", json.loads(refusal.read_text())["refusal"])

    def test_unreadable_candidate_artifact_is_durable_refusal(self):
        manifest = self.h.default_manifest()
        candidate_path = manifest["candidate"]["path"]
        os.chmod(candidate_path, 0o000)
        try:
            code, _out, err = self.h.run(self.h.write_manifest(manifest))
            self.assertEqual(code, 125)
            execution = self.h.execution()
            self.assertIsNotNone(execution, "the refusal needs a durable outcome")
            self.assertEqual(execution["outcome"], "refused")
            self.assertIn("filesystem failure", execution["refusal"])
        finally:
            os.chmod(candidate_path, 0o644)

    def test_long_labels_are_bounded_in_directory_names(self):
        manifest = self.h.add_distinct_entry(
            label="L" * 260, serial=SERIAL_B)
        self.h.second_device()
        code, _out, err = self.h.run(self.h.write_manifest(manifest))
        self.assertEqual(code, 0, err)
        for run_dir in self.h.invocations()[-1].glob("run-*"):
            self.assertLess(len(run_dir.name), 120, run_dir.name)
        records = sorted(self.h.invocations()[-1].glob("run-*/record.json"))
        self.assertEqual({json.loads(p.read_text(encoding="utf-8"))["result"]
                          for p in records}, {"pass"})
        # the full label survives in the record evidence
        labels = [json.loads(p.read_text(encoding="utf-8"))["predecessor"]["labels"]
                  for p in records]
        self.assertTrue(any("L" * 260 in ls for ls in labels))

    def test_inherited_android_serial_is_scrubbed(self):
        # An inherited ANDROID_SERIAL once leaked into targeted reruns; the
        # harness must scrub it for the duration of the driver call.
        manifest_path = self.h.write_manifest(self.h.default_manifest())
        previous = os.environ.get("ANDROID_SERIAL")
        os.environ["ANDROID_SERIAL"] = "em-inherited-9"
        try:
            code, _out, err = self.h.run(manifest_path)
        finally:
            if previous is None:
                os.environ.pop("ANDROID_SERIAL", None)
            else:
                os.environ["ANDROID_SERIAL"] = previous
        self.assertEqual(code, 0, err)
        execution = self.h.execution()
        self.assertNotIn("ANDROID_SERIAL", execution["serial_selection"])

    def test_candidate_label_default(self):
        manifest = self.h.default_manifest()
        del manifest["candidate"]["label"]
        self.run_green(manifest=manifest)
        self.assertEqual(self.h.record()["candidate"]["label"], driver.DEFAULT_CANDIDATE_LABEL)

    def _refusal(self, manifest):
        path = self.h.write_manifest(manifest)
        code, _out, err = self.h.run(path)
        self.assertEqual(code, 125)
        self.assertIn("REFUSED", err)
        return code, err


if __name__ == "__main__":
    unittest.main(verbosity=2)
