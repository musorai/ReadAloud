#!/usr/bin/env python3
# SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
# SPDX-License-Identifier: AGPL-3.0-only

"""D01 actual test discovery / result reconciliation.

Bounded companion to the committed D01 acceptance inventory and its offline
checker (app/src/test/fixtures/discovery-e2e + DiscoveryInventoryChecker,
branch t3/instrumented-test-foundation, inventory commit 9272d5f). The
offline checker validates the inventory against the live test TREES; this
tool validates the inventory against what the Android runner actually
discovered and actually reported — under a SHARED, coordinator-frozen run
identity:

  * the run context carries a common ``runId`` plus the coordinator-frozen
    candidate TREE digest and the frozen APP + ANDROIDTEST APK digests;
  * the recorded discovery listing (``adb shell am instrument -w -r -e log
    true <testPkg>/<runner>`` raw INSTRUMENTATION_STATUS output, stamped by
    the host-side recorder) must carry that same runId/tree/APKs and be a
    COMPLETE, SUCCESSFUL listing (``INSTRUMENTATION_RESULT`` summary with
    ``OK (N tests)`` and a terminator; parsed identities must equal the
    streamed ``numtests`` total);
  * the captured JUnit XML results (AGP ``TEST-*.xml`` format;
    evidence-format reference /tmp/readaloud-d01-checker-r13-integrated)
    are only bindable through a coordinator-written ``results-manifest.json``
    that repeats the runId/tree/APKs/package/runner and binds the exact
    file digests of every result file, the explicit execution exit file,
    and the digest of the discovery capture itself. Result files that are
    not manifested (or whose bytes drifted) are NEVER treated as observed
    same-run evidence — archived results cannot be stamped after the fact
    by this tool.

Rejection classes: undiscovered results, ignored/skipped results, missing
results, missing parameter variants, duplicate/stale reports, stale
tree/APK binding, run-identity mismatch, incomplete/failing listings, and
execution claims for open (future) or JVM-baseline targets. Manifested
file integrity is ATOMIC, validated through one explicit outcome before
binding: ANY parse or schema problem in a manifested file — malformed XML,
no device property at all, wrong or missing serial, invalid or mismatching
root and suite declared counts in EITHER direction — rejects the whole
manifest and zeroes every bound counter; there are no per-code omissions.
Honest failure/skip markers with consistent declared counts still bind, so
FAIL_RESULT/IGNORED_RESULT surface as actual test outcomes, and a genuine
verified nonzero exit stays bound and RED. A tainted result set (invalid
or inflated declared counts, ambiguous or missing device claims) is
rejected outright — never labelled bound with zero bindable files — and
every bound count (reported, bindable, unmapped) is computed from the
VERIFIED result set only: records inspected under a rejected manifest are
diagnostics, never counts. Every untrusted numeric receipt (declared XML
counts, streamed numtests and STATUS_CODE values, OK-summary totals,
terminal codes, exit receipts) is parsed as a bounded ASCII decimal;
oversized or non-ASCII tokens become controlled findings, never crashes.

Inventory source labels are honoured honestly:

  ``androidTest`` grounding  -> reconciled against device discovery + results
  ``jvm`` grounding          -> JVM baseline; optional JVM-results
                                reconciliation; a device claim for it is a
                                finding, never silently dropped
  status/result ``open``     -> future work; no expectation; open slots
                                with an inferable sibling entry point are
                                watched, and any claim of execution is a
                                finding; open slots WITHOUT an inferable
                                entry point are reported as unmappable and
                                are explicitly NOT claimed as watched

A grounded slot stays a required target across RESULT transitions
(``grounded`` -> ``pass`` -> ``fail`` …): the result value never removes a
grounding from the target set. Parameter-level ``firstRunnable`` overrides
the case-level activation when present (the inventory's route-activation
scheme, e.g. D02.6.c1).

Activation is bounded: the run context must activate ``D01`` (this tool's
only scope) and the activated target set must be non-empty — a context that
silently selects zero targets can never turn the gate green.

List-only is not execution: a slot present in the discovery list but absent
from the bound, manifested results is MISSING_RESULT. Case-level assertion
evidence (expectedOutcome/observedOutcome/capture digests) remains the
offline checker's artifact and is NOT read here; this tool reconciles at
case/parameter slot level only.

Host-side only: no device is required to validate. The recorder subcommand
can emit its argv without executing (--print-command) or execute a
substitutable adb binary (tests inject a fake), so nothing here ever needs
a connected device.
"""

import argparse
import difflib
import hashlib
import json
import re
import shlex
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

TOOL_ID = "d01-discovery-reconciliation/2.0.0"
CAPTURE_FORMAT = "readaloud-discovery-capture v2"
CAPTURE_HEADER_END = "---"
MANIFEST_NAME = "results-manifest.json"
DEFAULT_EXIT_FILE = "test-result-exit-code.txt"
BOUNDED_PACKAGE = "D01"

# Finding severities: "error" fails the gate (nonzero exit); "note" is
# recorded honestly without failing by itself.
SEV_ERROR = "error"
SEV_NOTE = "note"

# Finding codes. Prefixed/disjoint from the offline checker's FindingCodes.
CONTEXT_MALFORMED = "CONTEXT_MALFORMED"
UNRECORDED_DISCOVERY = "UNRECORDED_DISCOVERY"      # serial has no discovery capture
UNRECORDED_RESULTS = "UNRECORDED_RESULTS"          # serial has no TEST-*.xml on disk
UNRECORDED_MANIFEST = "UNRECORDED_MANIFEST"        # no coordinator results manifest
MANIFEST_MALFORMED = "MANIFEST_MALFORMED"
MANIFEST_PATH_ESCAPE = "MANIFEST_PATH_ESCAPE"
CAPTURE_MALFORMED = "CAPTURE_MALFORMED"
CAPTURE_UNBOUND = "CAPTURE_UNBOUND"                # capture lacks recorder identity header
DERIVED_DISCOVERY = "DERIVED_DISCOVERY"            # capture admits derived (not a real listing)
INCOMPLETE_DISCOVERY = "INCOMPLETE_DISCOVERY"      # listing lacks the completion trailer
FAILED_DISCOVERY = "FAILED_DISCOVERY"              # listing summary is not OK
DISCOVERY_COUNT_MISMATCH = "DISCOVERY_COUNT_MISMATCH"  # parsed identities != numtests/OK count
STALE_TREE = "STALE_TREE"                          # context carries no frozen tree digest
APK_UNFROZEN = "APK_UNFROZEN"                      # context carries no frozen APK digests
STALE_DISCOVERY = "STALE_DISCOVERY"                # capture/manifest tree != frozen digest
APK_MISMATCH = "APK_MISMATCH"                      # capture/manifest APK != frozen digest
RUN_ID_MISMATCH = "RUN_ID_MISMATCH"                # capture/manifest runId != context runId
PACKAGE_MISMATCH = "PACKAGE_MISMATCH"
RUNNER_MISMATCH = "RUNNER_MISMATCH"
SERIAL_MISMATCH = "SERIAL_MISMATCH"
SERIAL_UNBOUND = "SERIAL_UNBOUND"                  # a suite carries no device property
MIXED_DEVICE_REPORT = "MIXED_DEVICE_REPORT"
RUN_EXIT_NONZERO = "RUN_EXIT_NONZERO"
EXIT_CODE_MISMATCH = "EXIT_CODE_MISMATCH"
EXIT_CODE_FILE_MISSING = "EXIT_CODE_FILE_MISSING"
DISCOVERY_DIGEST_MISMATCH = "DISCOVERY_DIGEST_MISMATCH"   # manifest does not bind this launch
RESULT_DIGEST_MISMATCH = "RESULT_DIGEST_MISMATCH"  # manifested file drifted on disk
UNMANIFESTED_RESULT = "UNMANIFESTED_RESULT"        # on-disk result file the manifest does not bind
MANIFEST_FILE_MISSING = "MANIFEST_FILE_MISSING"    # manifested file absent on disk
DUPLICATE_REPORT = "DUPLICATE_REPORT"              # >1 report file for one serial (stale leftover)
DUPLICATE_RESULT = "DUPLICATE_RESULT"              # same class#method reported twice
MISSING_DISCOVERY = "MISSING_DISCOVERY"
MISSING_RESULT = "MISSING_RESULT"
MISSING_VARIANT_RESULT = "MISSING_VARIANT_RESULT"
UNDISCOVERED_RESULT = "UNDISCOVERED_RESULT"
IGNORED_RESULT = "IGNORED_RESULT"
FAIL_RESULT = "FAIL_RESULT"
JVM_BASELINE_ON_DEVICE = "JVM_BASELINE_ON_DEVICE"
JVM_BASELINE_NOT_RECONCILED = "JVM_BASELINE_NOT_RECONCILED"
OPEN_TARGET_LISTED = "OPEN_TARGET_LISTED"
OPEN_TARGET_EXECUTED = "OPEN_TARGET_EXECUTED"
GROUNDING_SPELLING_HINT = "GROUNDING_SPELLING_HINT"
INVENTORY_LABEL_CONFLICT = "INVENTORY_LABEL_CONFLICT"
D01_ACTIVATION_REQUIRED = "D01_ACTIVATION_REQUIRED"
NO_ACTIVATED_TARGETS = "NO_ACTIVATED_TARGETS"
XML_PARSE_FAILED = "XML_PARSE_FAILED"
SKIP_COUNT_MISMATCH = "SKIP_COUNT_MISMATCH"
XML_COUNT_MISMATCH = "XML_COUNT_MISMATCH"
XML_COUNT_INVALID = "XML_COUNT_INVALID"
AMBIGUOUS_DEVICE_PROPERTY = "AMBIGUOUS_DEVICE_PROPERTY"
DEVICE_CLAIM_VALUE_MISSING = "DEVICE_CLAIM_VALUE_MISSING"
INVALID_DISCOVERY_CODE = "INVALID_DISCOVERY_CODE"
MALFORMED_COMPLETION = "MALFORMED_COMPLETION"
EXIT_CODE_UNPARSEABLE = "EXIT_CODE_UNPARSEABLE"
EXIT_CODE_AMBIGUOUS = "EXIT_CODE_AMBIGUOUS"
EXIT_CODE_NO_RECEIPT = "EXIT_CODE_NO_RECEIPT"
DECLARED_WINDOWS_IGNORED = "DECLARED_WINDOWS_IGNORED"


@dataclass
class Finding:
    code: str
    location: str
    message: str
    severity: str = SEV_ERROR

    def render(self) -> str:
        return "%s:%s at %s: %s" % (self.severity, self.code, self.location, self.message)

    def as_json(self) -> List[str]:
        return [self.severity, self.code, self.location, self.message]


@dataclass
class Slot:
    """One activated inventory slot that claims a concrete test entry point."""
    case_id: str
    parameter_id: Optional[str]  # None = case-level grounding
    cls: str
    method: str
    source: str                  # "androidTest" | "jvm" (inventory label, verbatim)
    first_runnable: str

    @property
    def key(self) -> Tuple[str, str]:
        return (self.cls, self.method)

    @property
    def location(self) -> str:
        if self.parameter_id is None:
            return self.case_id
        return "%s/%s" % (self.case_id, self.parameter_id)

    @property
    def kind(self) -> str:
        return "android" if self.source == "androidTest" else "jvm-baseline"


@dataclass
class OpenTarget:
    """An open (future) slot: no test exists; nothing may claim its execution."""
    case_id: str
    parameter_id: Optional[str]
    method: str                  # inferred: parameter IDs are the method name
    inferred_classes: Set[str]   # sibling android classes of the same case

    @property
    def location(self) -> str:
        if self.parameter_id is None:
            return self.case_id
        return "%s/%s" % (self.case_id, self.parameter_id)

    @property
    def mappable(self) -> bool:
        """Only a UNIQUE sibling class makes the slot watchable at all."""
        return len(self.inferred_classes) == 1

    @property
    def key(self) -> Optional[Tuple[str, str]]:
        if not self.mappable:
            return None
        return (next(iter(self.inferred_classes)), self.method)


@dataclass
class Capture:
    """A recorded runner discovery listing with completion metadata."""
    header: Dict[str, str]
    entries: List[Tuple[str, str]]     # ordered unique (class, method)
    numtests: Optional[int]            # streamed numtests total (uniform across blocks)
    nonuniform_totals: bool            # blocks advertised disagreeing numtests values
    ok_count: Optional[int]            # "OK (N tests)" from the summary trailer
    has_result_trailer: bool           # INSTRUMENTATION_RESULT present
    has_code_line: bool                # INSTRUMENTATION_CODE terminator present
    code_value: Optional[str]          # the single terminal code, when exactly one
    terminal_values: List[str]         # every terminal code line's value (order kept)
    failed_summary: bool               # trailer summary reports failures
    completion_problems: List[str]     # structural violations (lookalike keys, duplicated/
    #                                      trailing terminals, post-terminal content)
    source_path: Optional[str] = None


@dataclass
class ResultRecord:
    suite: str
    device: Optional[str]
    cls: str
    method: str
    status: str  # "pass" | "fail" | "error" | "skipped"
    source_file: str = ""

    @property
    def key(self) -> Tuple[str, str]:
        return (self.cls, self.method)


@dataclass
class SuiteBlock:
    """One <testsuite> element: its own device identity and testcases."""
    name: str
    device: Optional[str]
    records: List[ResultRecord]
    declared_skipped: int
    device_property_count: int = 0
    count_mismatches: List[str] = field(default_factory=list)


@dataclass
class ParsedResults:
    suites: List[SuiteBlock]
    skip_mismatches: List[str]    # suite skip attribute vs actual testcase skip markers
    count_mismatches: List[str]   # declared tests/failures/errors vs actual testcase markers
    invalid_counts: List[str]     # PRESENT declared counts that are not valid non-negative ints
    device_ambiguities: List[str]  # suites carrying more than one device property
    device_value_problems: List[str]  # device property claims with missing/blank values
    unattributable: bool = False  # declared skips exceed markers: records unusable
    tainted: bool = False         # declared totals hide entries, or device identity ambiguous

    @property
    def records(self) -> List[ResultRecord]:
        out: List[ResultRecord] = []
        for suite in self.suites:
            out.extend(suite.records)
        return out


class CaptureError(Exception):
    pass


class ContextError(Exception):
    pass


# ---------------------------------------------------------------------------
# Digest helpers
# ---------------------------------------------------------------------------

def canonical_json(obj) -> str:
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    return sha256_bytes(path.read_bytes())


def reconciliation_digest(payload: dict) -> str:
    return "rsha256:" + sha256_bytes(canonical_json(payload).encode("utf-8"))


# ---------------------------------------------------------------------------
# Inventory loading (bounded to the requested family files)
# ---------------------------------------------------------------------------

def load_slots(inventory_root: Path, families: List[str]):
    """Extract candidate slots from the inventory.

    Returns (android_slots, jvm_slots, open_targets, open_case_ids,
    label_conflicts, inventory_files).

    Groundings survive RESULT transitions: a slot exists whenever a grounding
    exists and the owning case is not open — ``result`` moving grounded->pass
    never removes a required target. Parameter-level ``firstRunnable``
    overrides the case-level activation (the inventory's route-activation
    scheme). Open slots keep their sibling-class inference set so the summary
    can report mapped vs unmappable honestly.
    """
    android: List[Slot] = []
    jvm: List[Slot] = []
    opens: List[OpenTarget] = []
    open_case_ids: List[str] = []
    conflicts: List[Finding] = []
    files: Dict[str, str] = {}

    inv_path = inventory_root / "inventory.json"
    if not inv_path.is_file():
        raise ContextError("inventory root %s has no inventory.json" % inventory_root)
    files["inventory.json"] = sha256_file(inv_path)
    inv = json.loads(inv_path.read_text(encoding="utf-8"))

    for rel in families:
        fpath = inventory_root / rel
        if not fpath.is_file():
            raise ContextError("family file missing: %s" % fpath)
        files[rel] = sha256_file(fpath)
        data = json.loads(fpath.read_text(encoding="utf-8"))
        for fam in data.get("families", []):
            for case in fam.get("cases", []):
                case_id = case.get("id", "?")
                status = case.get("status")
                result = case.get("result")
                first = case.get("firstRunnable", "")
                grounding = case.get("grounding")
                if status == "open":
                    open_case_ids.append(case_id)
                case_status_open = status == "open"
                if status != "grounded" and grounding is not None:
                    conflicts.append(Finding(
                        INVENTORY_LABEL_CONFLICT, case_id,
                        "status '%s' carries a grounding; inventory label conflict "
                        "(the offline checker owns inventory validity)" % status,
                        severity=SEV_NOTE))
                # FIRST pass: collect every grounding this case claims
                # (case-level + all parameters, in declaration order) BEFORE
                # inferring open-slot sibling classes — an open parameter
                # declared before its grounded siblings must still see them.
                specs: List[Tuple[Optional[str], dict, str]] = []
                pending_opens: List[str] = []
                if case_status_open:
                    if isinstance(grounding, dict):
                        conflicts.append(Finding(
                            INVENTORY_LABEL_CONFLICT, case_id,
                            "open case carries a grounding; inventory label conflict "
                            "(the offline checker owns inventory validity)",
                            severity=SEV_NOTE))
                elif isinstance(grounding, dict):
                    # Case-level grounding: required across result transitions.
                    specs.append((None, grounding, first))
                for param in case.get("parameters", []):
                    pid = param.get("id", "?")
                    p_result = param.get("result")
                    p_grounding = param.get("grounding")
                    # Per-parameter firstRunnable overrides the case's.
                    p_first = param.get("firstRunnable") or first
                    if case_status_open:
                        # An OPEN case owns no expectations at all: its
                        # parameters are future work (groundings on an open
                        # case are a label conflict, never a target).
                        if isinstance(p_grounding, dict):
                            conflicts.append(Finding(
                                INVENTORY_LABEL_CONFLICT, "%s/%s" % (case_id, pid),
                                "open case carries a grounded parameter grounding; "
                                "inventory label conflict (the offline checker owns "
                                "inventory validity)", severity=SEV_NOTE))
                        if p_result == "open" or isinstance(p_grounding, dict):
                            pending_opens.append(pid)
                        continue
                    if isinstance(p_grounding, dict):
                        if p_result == "open":
                            conflicts.append(Finding(
                                INVENTORY_LABEL_CONFLICT, "%s/%s" % (case_id, pid),
                                "open parameter carries a grounding; inventory label "
                                "conflict (the offline checker owns inventory validity)",
                                severity=SEV_NOTE))
                            pending_opens.append(pid)
                        else:
                            # Grounded OR already-transitioned (pass/fail/...):
                            # the grounding stays a required target either way.
                            specs.append((pid, p_grounding, p_first))
                    elif p_result == "open":
                        pending_opens.append(pid)
                for pid, spec_grounding, spec_first in specs:
                    _add_slot(android, jvm, case_id, pid, spec_grounding, spec_first)
                # SECOND pass: sibling inference over the COMPLETE slot set.
                case_siblings = {s.cls for s in android if s.case_id == case_id}
                for pid in pending_opens:
                    opens.append(OpenTarget(case_id, pid, pid, set(case_siblings)))
    return android, jvm, opens, open_case_ids, conflicts, files


def _add_slot(android, jvm, case_id, parameter_id, grounding, first):
    source = grounding.get("source")
    cls = grounding.get("class")
    method = grounding.get("method")
    if not (isinstance(cls, str) and isinstance(method, str) and cls and method):
        return
    slot = Slot(case_id, parameter_id, cls, method,
                source if source in ("androidTest", "jvm") else str(source),
                first if isinstance(first, str) else "")
    (android if source == "androidTest" else jvm).append(slot)


def activated(slots: List[Slot], packages: Set[str]) -> List[Slot]:
    """Slots whose EFFECTIVE firstRunnable falls inside `packages`."""
    return [s for s in slots if s.first_runnable in packages]


# ---------------------------------------------------------------------------
# Discovery capture parsing (raw `am instrument -w -r -e log true` output)
# ---------------------------------------------------------------------------

_STATUS_RE = re.compile(r"^INSTRUMENTATION_STATUS:\s*([^=]+)=(.*)$")
_STATUS_TERMINATOR_RE = re.compile(r"^INSTRUMENTATION_(STATUS_CODE|RESULT|CODE):")
_OK_SUMMARY_RE = re.compile(r"OK \(([0-9]+) tests?\)", re.IGNORECASE)
# The ONLY instrumentation line forms a genuine runner stream emits. Any
# other INSTRUMENTATION_-prefixed line (lookalike keys such as
# INSTRUMENTATION_STATUS_BOGUS:) marks the capture malformed — never
# silently ignored.
_INSTR_STRICT_RE = re.compile(
    r"^INSTRUMENTATION_(STATUS|STATUS_CODE|RESULT|CODE):(.*)$")


def _scan_instrumentation(body_lines: List[str]):
    """Strictly scan a runner listing body.

    Recognises exactly: INSTRUMENTATION_STATUS: key=value,
    INSTRUMENTATION_STATUS_CODE: <int>, INSTRUMENTATION_RESULT:, and
    INSTRUMENTATION_CODE: <int>. Anything else INSTRUMENTATION_-prefixed is
    a structural problem; the completion structure (one RESULT trailer, one
    terminal CODE, nothing after it) is enforced here.
    """
    entries: List[Tuple[str, str]] = []
    seen: Set[Tuple[str, str]] = set()
    current: Dict[str, str] = {}
    problems: List[str] = []
    numtests_values: Set[int] = set()
    unparseable_totals = False
    result_count = 0
    code_values: List[str] = []
    summary_lines: List[str] = []
    in_summary = False
    terminal_done = False

    def flush():
        cls = current.get("class")
        method = current.get("test")
        if cls and method:
            key = (cls, method)
            if key not in seen:
                seen.add(key)
                entries.append(key)

    for raw in body_lines:
        line = raw.strip()
        if line.startswith("INSTRUMENTATION_"):
            if terminal_done:
                problems.append("instrumentation line after the terminal code: %s"
                                % line[:80])
            m = _INSTR_STRICT_RE.match(line)
            if m is None:
                problems.append("lookalike instrumentation key is not one of the exact "
                                "STATUS/STATUS_CODE/RESULT/CODE forms: %s" % line[:80])
                continue
            kind, rest = m.group(1), m.group(2).strip()
            if kind == "STATUS":
                if in_summary:
                    problems.append("status line inside the result summary: %s" % line[:80])
                key, sep, value = rest.partition("=")
                key = key.strip()
                if not sep or not key:
                    problems.append("INSTRUMENTATION_STATUS without key=value: %s" % line[:80])
                    continue
                value = value.strip()
                if key == "numtests":
                    # Bounded ASCII decimals only: "46_7", Unicode digits
                    # and oversized literals must not become a trusted
                    # advertised total.
                    bounded = _bounded_ascii_int(value) \
                        if _ASCII_DECIMAL_RE.fullmatch(value) else None
                    if bounded is None:
                        unparseable_totals = True
                    else:
                        numtests_values.add(bounded)
                current[key] = value
            elif kind == "STATUS_CODE":
                flush()
                current = {}
                if not rest:
                    problems.append("INSTRUMENTATION_STATUS_CODE carries no value")
                elif _bounded_ascii_int(rest) is None:
                    # The bounded parse, not just the syntax: an oversized
                    # (e.g. 4301-digit) or non-ASCII token is a structural
                    # violation of the status stream, never a trusted code.
                    problems.append("INSTRUMENTATION_STATUS_CODE value '%s' is not a "
                                    "bounded ASCII decimal integer" % rest[:40])
            elif kind == "RESULT":
                flush()
                current = {}
                if result_count:
                    problems.append("more than one INSTRUMENTATION_RESULT trailer")
                result_count += 1
                in_summary = True
            else:  # CODE — the terminal
                flush()
                current = {}
                code_values.append(rest)
                in_summary = False
                terminal_done = True
        else:
            if terminal_done:
                if line:
                    problems.append("content follows the terminal code: %s" % line[:80])
            elif in_summary:
                summary_lines.append(line)
    flush()
    ok_match = _OK_SUMMARY_RE.search("\n".join(summary_lines))
    ok_count = None
    if ok_match is not None:
        ok_count = _bounded_ascii_int(ok_match.group(1))
        if ok_count is None:
            problems.append("OK summary total '%s' is not a bounded ASCII decimal"
                            % ok_match.group(1)[:80])
    failed = "FAILURES" in "\n".join(summary_lines)
    nonuniform = unparseable_totals or len(numtests_values) > 1
    numtests: Optional[int] = None
    if len(numtests_values) == 1 and not unparseable_totals:
        numtests = next(iter(numtests_values))
    has_result = result_count >= 1
    has_code = len(code_values) >= 1
    code_value = code_values[0] if len(code_values) == 1 else None
    return entries, numtests, nonuniform, ok_count, has_result, has_code, \
        code_value, list(code_values), failed, problems


def parse_capture_text(text: str, source: Optional[str] = None) -> Capture:
    """Parse a recorder-stamped capture file (header + raw runner stdout)."""
    header: Dict[str, str] = {}
    body: List[str] = []
    in_header = True
    for line in text.splitlines():
        if in_header:
            if line.strip() == CAPTURE_HEADER_END:
                in_header = False
                continue
            if line.startswith("#"):
                kv = line.lstrip("#").strip()
                if "=" in kv:
                    key, value = kv.split("=", 1)
                    header[key.strip()] = value.strip()
                continue
            in_header = False
            # No header: the line itself is body (fail-closed downstream).
        body.append(line)
    (entries, numtests, nonuniform, ok_count, has_result, has_code,
     code_value, terminal_values, failed, problems) = _scan_instrumentation(body)
    if not entries and numtests is None and not has_result:
        raise CaptureError(
            "no INSTRUMENTATION_STATUS class/test pairs found; log mode output "
            "must be recorded with: adb shell am instrument -w -r -e log true")
    return Capture(header=header, entries=entries, numtests=numtests,
                   nonuniform_totals=nonuniform, ok_count=ok_count,
                   has_result_trailer=has_result,
                   has_code_line=has_code, code_value=code_value,
                   terminal_values=terminal_values,
                   failed_summary=failed, completion_problems=problems,
                   source_path=source)


# The only terminal codes a clean `am instrument` run emits: -1 (log-only
# listings end without an explicit result code) and 0 (normal completion).
_VALID_TERMINAL_CODES = {0, -1}


def capture_completeness_findings(capture: Capture, location: str) -> List[Finding]:
    """A listing only counts when it is a COMPLETE, SUCCESSFUL instrumentation run."""
    findings: List[Finding] = []
    for problem in capture.completion_problems:
        findings.append(Finding(MALFORMED_COMPLETION, location, problem))
    if not capture.has_result_trailer or not capture.has_code_line:
        findings.append(Finding(
            INCOMPLETE_DISCOVERY, location,
            "listing lacks the completion trailer (INSTRUMENTATION_RESULT summary "
            "and INSTRUMENTATION_CODE terminator); a truncated stream cannot prove "
            "what the installed test APK contains"))
        return findings
    if capture.failed_summary:
        findings.append(Finding(FAILED_DISCOVERY, location,
                                "listing trailer reports failures, not 'OK (N tests)'"))
        return findings
    for value in capture.terminal_values:
        # Every terminal line's value must be a bounded ASCII decimal and a
        # clean completion: underscores, Unicode digits and oversized
        # literals are rejected before int(), and a kill code cannot be
        # laundered by a second, fabricated terminal.
        code = _bounded_ascii_int(value or "")
        if code is None:
            findings.append(Finding(INVALID_DISCOVERY_CODE, location,
                                    "terminal INSTRUMENTATION_CODE value '%s' is not an "
                                    "ASCII decimal integer within the accepted numeric "
                                    "bound" % (value,)))
            continue
        if code not in _VALID_TERMINAL_CODES:
            findings.append(Finding(INVALID_DISCOVERY_CODE, location,
                                    "terminal INSTRUMENTATION_CODE %d is not a clean "
                                    "completion (expected 0 or -1)" % code))
    if capture.nonuniform_totals:
        findings.append(Finding(
            DISCOVERY_COUNT_MISMATCH, location,
            "status blocks advertise non-uniform numtests totals; the listing cannot "
            "state one advertised total for the installed test APK"))
        return findings
    if capture.ok_count is None or capture.numtests is None:
        findings.append(Finding(INCOMPLETE_DISCOVERY, location,
                                "listing trailer carries no 'OK (N tests)' summary"))
        return findings
    if capture.numtests != len(capture.entries) or capture.ok_count != len(capture.entries):
        findings.append(Finding(
            DISCOVERY_COUNT_MISMATCH, location,
            "stream numtests=%d, trailer OK=%d, parsed identities=%d must agree"
            % (capture.numtests, capture.ok_count, len(capture.entries))))
    return findings


def load_capture(path: Path) -> Capture:
    return parse_capture_text(path.read_text(encoding="utf-8", errors="replace"), str(path))


# ---------------------------------------------------------------------------
# JUnit XML result parsing (AGP connected-test TEST-*.xml format)
# ---------------------------------------------------------------------------

# Numeric fields anywhere in the evidence chain are ASCII decimals only:
# Python's int() would silently accept underscores ("0_5" -> 5) and Unicode
# digits ("١" -> 1), so every numeric parse is guarded by a fullmatch.
_ASCII_DECIMAL_RE = re.compile(r"[0-9]+")
_SIGNED_ASCII_DECIMAL_RE = re.compile(r"-?[0-9]+")

# Every untrusted numeric receipt (declared XML counts, streamed numtests,
# OK-summary totals, terminal codes, exit receipts) is parsed as a BOUNDED
# ASCII decimal. Python >= 3.11 raises ValueError when converting a decimal
# string longer than ~4300 digits, so a malformed 4301-digit receipt must
# be bounded BEFORE int() — and no genuine count, total or exit code is
# anywhere near this many digits.
_MAX_NUMERIC_DIGITS = 9


def _bounded_ascii_int(text: str) -> Optional[int]:
    """Parse a bounded ASCII decimal integer; None when unusable.

    Accepts only pure ASCII digits with an optional leading sign and at
    most _MAX_NUMERIC_DIGITS digits. Underscore forms ("0_5"), Unicode
    digits and oversized literals are rejected before int(), and the
    conversion itself is defensively guarded against ValueError.
    """
    if not isinstance(text, str) or not _SIGNED_ASCII_DECIMAL_RE.fullmatch(text):
        return None
    if len(text.lstrip("-")) > _MAX_NUMERIC_DIGITS:
        return None
    try:
        return int(text)
    except ValueError:
        return None


def _read_declared(element, key: str) -> Tuple[bool, Optional[int], Optional[str]]:
    """Distinguish an ABSENT declared count from a PRESENT-but-invalid one.

    Returns (present, value, raw). A present count must be a nonempty,
    bounded ASCII decimal (no signs, underscores, spaces or Unicode digits,
    and not thousands of digits long); `value` is None otherwise. `raw`
    carries the original string for messages.
    """
    raw = element.get(key) if element is not None else None
    if raw is None:
        return False, None, None
    bounded = _bounded_ascii_int(raw) if _ASCII_DECIMAL_RE.fullmatch(raw) else None
    if bounded is not None:
        return True, bounded, raw
    return True, None, raw


def _is_valid_count(value: Optional[int]) -> bool:
    return value is not None and value >= 0


def parse_junit_xml(path: Path) -> ParsedResults:
    try:
        root = ET.parse(str(path)).getroot()
    except (ET.ParseError, LookupError, ValueError) as exc:
        raise CaptureError("%s is not parseable XML: %s" % (path, exc)) from exc
    if root.tag not in ("testsuite", "testsuites"):
        raise CaptureError("%s has an unsupported JUnit XML root: %r" % (path, root.tag))
    suites: List[SuiteBlock] = []
    skip_mismatches: List[str] = []
    count_mismatches: List[str] = []
    invalid_counts: List[str] = []
    device_ambiguities: List[str] = []
    device_value_problems: List[str] = []
    unattributable = False
    tainted = False
    if root.tag == "testsuite":
        raw_suites = [root]
    else:
        raw_suites = list(root.iter("testsuite"))
    rel = str(path)
    for ts in raw_suites:
        # Device claims are collected across EVERY <properties> container in
        # the suite: one claim binds the serial; conflicting or duplicated
        # claims in any container leave the identity ambiguous. A claim with
        # a missing/blank value is a controlled finding and never binds —
        # it must not crash the summary rendering.
        device_values: List[str] = []
        container_count = 0
        for container in ts.iter("properties"):
            container_count += 1
            for prop in container.findall("property"):
                if prop.get("name") == "device":
                    value = prop.get("value")
                    if value is None or not value.strip():
                        device_value_problems.append(
                            "suite %s carries a device property with a missing or blank "
                            "value in one of its %d properties container(s)"
                            % (ts.get("name", "?"), container_count))
                        continue
                    device_values.append(value)
        if len(device_values) > 1:
            device = None
            device_ambiguities.append(
                "suite %s carries %d device property claims across %d properties "
                "container(s) (%s); the serial identity is ambiguous"
                % (ts.get("name", "?"), len(device_values), container_count,
                   ", ".join(device_values)))
        else:
            device = device_values[0] if device_values else None
        suite_name = ts.get("name", "?")
        suite_records: List[ResultRecord] = []
        for tc in ts.iter("testcase"):
            cls = tc.get("classname") or suite_name
            method = tc.get("name") or "?"
            tags = {child.tag for child in tc}
            if "skipped" in tags:
                status = "skipped"
            elif "failure" in tags:
                status = "fail"
            elif "error" in tags:
                status = "error"
            else:
                status = "pass"
            suite_records.append(ResultRecord(suite_name, device, cls, method, status, rel))
        declared: Dict[str, Optional[int]] = {}
        for key in ("tests", "failures", "errors", "skipped"):
            present, value, raw_value = _read_declared(ts, key)
            if present and not _is_valid_count(value):
                invalid_counts.append(
                    "suite %s declares %s=\"%s\": an absent count is legal, but a "
                    "provided count must be a non-negative integer"
                    % (suite_name, key, raw_value))
                tainted = True
            elif present:
                declared[key] = value
        actual = {
            "tests": len(suite_records),
            "failures": sum(1 for r in suite_records if r.status == "fail"),
            "errors": sum(1 for r in suite_records if r.status == "error"),
            "skipped": sum(1 for r in suite_records if r.status == "skipped"),
        }
        suite_mismatches: List[str] = []
        if "skipped" in declared and declared["skipped"] != actual["skipped"]:
            skip_mismatches.append(
                "suite %s declares skipped=%d but %d testcase(s) carry skip markers"
                % (suite_name, declared["skipped"], actual["skipped"]))
            suite_mismatches.append(
                "suite %s declares skipped=%d, actual %d"
                % (suite_name, declared["skipped"], actual["skipped"]))
            if declared["skipped"] > actual["skipped"]:
                # Declared skips with no testcase marker cannot be attributed.
                unattributable = True
        if "tests" in declared and declared["tests"] != actual["tests"]:
            suite_mismatches.append(
                "suite %s declares tests=%d, actual %d testcase(s)"
                % (suite_name, declared["tests"], actual["tests"]))
            if declared["tests"] > actual["tests"]:
                unattributable = True  # the declaration hides testcase entries
        if "failures" in declared and declared["failures"] != actual["failures"]:
            suite_mismatches.append(
                "suite %s declares failures=%d, actual %d"
                % (suite_name, declared["failures"], actual["failures"]))
        if "errors" in declared and declared["errors"] != actual["errors"]:
            suite_mismatches.append(
                "suite %s declares errors=%d, actual %d"
                % (suite_name, declared["errors"], actual["errors"]))
        count_mismatches.extend(suite_mismatches)
        suites.append(SuiteBlock(suite_name, device, suite_records,
                                 declared.get("skipped", 0),
                                 device_property_count=len(device_values),
                                 count_mismatches=suite_mismatches))
        if suite_mismatches:
            tainted = True
    # Root totals (AGP <testsuites> wrapper) must agree with their suites.
    if root.tag == "testsuites":
        total_records = sum(len(s.records) for s in suites)
        root_actual = {
            "tests": total_records,
            "failures": sum(1 for s in suites for r in s.records if r.status == "fail"),
            "errors": sum(1 for s in suites for r in s.records if r.status == "error"),
            "skipped": sum(1 for s in suites for r in s.records if r.status == "skipped"),
        }
        for key, actual_value in root_actual.items():
            present, declared_value, raw_value = _read_declared(root, key)
            if present and not _is_valid_count(declared_value):
                invalid_counts.append(
                    "testsuites root declares %s=\"%s\": an absent count is legal, "
                    "but a provided count must be a non-negative integer"
                    % (key, raw_value))
                tainted = True
            elif present and declared_value != actual_value:
                count_mismatches.append(
                    "testsuites root declares %s=%d, actual %d" % (key, declared_value, actual_value))
                # Either direction: the root's own declared total is not the
                # file's truth, so none of its records is trustworthy.
                tainted = True
    if device_ambiguities:
        tainted = True
    if device_value_problems:
        tainted = True
    return ParsedResults(suites=suites, skip_mismatches=skip_mismatches,
                         count_mismatches=count_mismatches,
                         invalid_counts=invalid_counts,
                         device_ambiguities=device_ambiguities,
                         device_value_problems=device_value_problems,
                         unattributable=unattributable, tainted=tainted)


def collect_result_files(results_dir: Path) -> List[Path]:
    if not results_dir.is_dir():
        return []
    return sorted(p for p in results_dir.rglob("TEST-*.xml") if p.is_file())


def _validated_result_file(f: Path, serial: str) -> Tuple[List[Finding], List[ResultRecord]]:
    """ONE explicit validation outcome for a manifested result file.

    Returns (findings, records). `records` is non-empty ONLY when the file
    is a clean result set bound to `serial`: it parses as AGP JUnit XML,
    carries a single unambiguous device claim equal to the bound serial on
    every suite, and every declared count (suite AND root, in EITHER
    direction) matches the actual testcase markers. Any parse or schema
    problem — malformed XML, no device property at all, wrong/missing
    serial, invalid or mismatching counts — yields findings and NO records,
    and the caller rejects the whole manifest and zeroes the bound
    counters. Honest failure/skip MARKERS with consistent declared counts
    are NOT schema problems: the records bind so FAIL_RESULT and
    IGNORED_RESULT surface as actual test outcomes.
    """
    findings: List[Finding] = []
    try:
        parsed = parse_junit_xml(f)
    except CaptureError as exc:
        findings.append(Finding(XML_PARSE_FAILED, str(f), str(exc)))
        return findings, []
    for msg in parsed.skip_mismatches:
        findings.append(Finding(SKIP_COUNT_MISMATCH, str(f), msg))
    for msg in parsed.invalid_counts:
        findings.append(Finding(XML_COUNT_INVALID, str(f), msg))
    for msg in parsed.count_mismatches:
        findings.append(Finding(XML_COUNT_MISMATCH, str(f), msg))
    for msg in parsed.device_ambiguities:
        findings.append(Finding(AMBIGUOUS_DEVICE_PROPERTY, str(f), msg))
    for msg in parsed.device_value_problems:
        findings.append(Finding(DEVICE_CLAIM_VALUE_MISSING, str(f), msg))
    if parsed.tainted or parsed.unattributable or findings:
        return findings, []
    # Serial binding is validated only for otherwise-clean files (as
    # before); a file with no suite or no device property anywhere cannot
    # prove its serial either.
    unbound = [s for s in parsed.suites if not s.device]
    mismatched = [s for s in parsed.suites
                  if s.device and s.device != serial]
    if not parsed.suites or unbound:
        findings.append(Finding(SERIAL_UNBOUND, str(f),
                                "suite(s) %s carry no device property; serial "
                                "binding unverifiable (fail closed)"
                                % ", ".join(s.name for s in unbound)
                                or "no testsuite element with a device property"))
        return findings, []
    file_devices = {s.device for s in parsed.suites}
    if len(file_devices) > 1:
        findings.append(Finding(MIXED_DEVICE_REPORT, str(f),
                                "report mixes devices %s" % sorted(d for d in file_devices if d)))
        return findings, []
    if mismatched:
        findings.append(Finding(SERIAL_MISMATCH, str(f),
                                "suite(s) %s claim device '%s', bound serial is '%s'"
                                % (", ".join(s.name for s in mismatched),
                                   mismatched[0].device, serial)))
        return findings, []
    return findings, parsed.records


def read_exit_code(path: Path, serial: str) -> Tuple[Optional[int], Optional[str]]:
    """Strictly read the execution exit receipt bound to one serial.

    Accepted forms ONLY (every integer token is a BOUNDED ASCII decimal —
    underscores, Unicode digits and oversized literals are never receipts):
      * a strict scalar: the file's entire content is exactly one integer token;
      * a uniquely matching serial receipt: exactly ONE well-formed
        ``<serial> <int>`` line for this serial (well-formed receipts for
        other serials may coexist); any other non-blank line invalidates
        the receipt.

    Returns (exit_code, problem): problem is None on success, else
    "unparseable" | "ambiguous" | "no-receipt".
    """
    text = path.read_text(encoding="utf-8", errors="replace")
    stripped = text.strip()
    scalar = _bounded_ascii_int(stripped) if stripped else None
    if scalar is not None:
        return scalar, None
    matches: List[int] = []
    saw_any_line = False
    for raw in stripped.splitlines():
        line = raw.strip()
        if not line:
            continue
        saw_any_line = True
        parts = line.split()
        if len(parts) == 2:
            value = _bounded_ascii_int(parts[1])
            if value is None:
                return None, "unparseable"  # a non-receipt token poisons the file
            if parts[0] == serial:
                matches.append(value)
            continue
        return None, "unparseable"  # a non-receipt line poisons the whole file
    if not saw_any_line:
        return None, "unparseable"
    if len(matches) == 1:
        return matches[0], None
    if not matches:
        return None, "no-receipt"
    return None, "ambiguous"


# ---------------------------------------------------------------------------
# Spelling hints
# ---------------------------------------------------------------------------

def spelling_hint(key: Tuple[str, str], universe: List[Tuple[str, str]]) -> Optional[str]:
    cls, method = key
    same_class_methods = [m for (c, m) in universe if c == cls]
    matches = difflib.get_close_matches(method, same_class_methods, n=2, cutoff=0.72)
    if matches:
        return "same-class near match(es): %s" % ", ".join(matches)
    class_matches = difflib.get_close_matches(cls, {c for (c, _) in universe}, n=2, cutoff=0.84)
    if class_matches:
        return "near-matching class(es): %s" % ", ".join(sorted(set(class_matches)))
    return None


# ---------------------------------------------------------------------------
# Run context
# ---------------------------------------------------------------------------

def load_run_context(path: Path) -> dict:
    try:
        ctx = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        raise ContextError("run context %s unreadable: %s" % (path, exc))
    if not isinstance(ctx, dict):
        raise ContextError("run context must be a JSON object")
    if not isinstance(ctx.get("runId"), str) or not ctx["runId"].strip():
        raise ContextError("run context needs a non-empty runId: discovery and "
                           "results must share one coordinator-frozen run identity")
    serials = ctx.get("serials")
    if not isinstance(serials, list) or not serials:
        raise ContextError("run context must list at least one serial entry")
    seen = set()
    for entry in serials:
        if not isinstance(entry, dict) or not entry.get("serial"):
            raise ContextError("each serial entry needs a 'serial'")
        s = entry["serial"]
        if s in seen:
            raise ContextError("serial '%s' listed twice in the run context" % s)
        seen.add(s)
        if not entry.get("resultsDir"):
            raise ContextError("serial '%s' has no resultsDir" % s)
        if not ctx.get("testPackage") or not ctx.get("runner"):
            raise ContextError("run context needs testPackage and runner")
    return ctx


def resolve_from_context(context_path: Path, value: str) -> Path:
    p = Path(value)
    return p if p.is_absolute() else context_path.parent / p


def _safe_under(results_dir: Path, rel: str) -> Optional[Path]:
    """Resolve a manifest-relative path, refusing escapes outside results_dir."""
    if not isinstance(rel, str) or not rel or rel.startswith("/") or "\\" in rel:
        return None
    candidate = results_dir / rel
    try:
        candidate.resolve().relative_to(results_dir.resolve())
    except ValueError:
        return None
    return candidate


# ---------------------------------------------------------------------------
# Reconciliation
# ---------------------------------------------------------------------------

@dataclass
class Report:
    findings: List[Finding] = field(default_factory=list)
    summary: dict = field(default_factory=dict)
    digest: str = ""

    @property
    def errors(self) -> List[Finding]:
        return [f for f in self.findings if f.severity == SEV_ERROR]

    def render(self) -> str:
        lines = []
        for f in self.findings:
            lines.append(f.render())
        lines.append("")
        lines.append("activated android slots: %(androidSlots)d "
                     "(%(androidTargets)d distinct entry points); "
                     "jvm-baseline slots: %(jvmSlots)d; "
                     "open future slots: %(openSlots)d "
                     "(%(openSlotsUnmappable)d unmappable to any entry point, "
                     "NOT watched)"
                     % dict(self.summary["labels"],
                            openSlotsUnmappable=self.summary["labels"].get(
                                "openSlotsUnmappableToEntryPoints", 0)))
        for serial, info in sorted(self.summary["serials"].items()):
            lines.append(
                "serial %s: discovered=%s reported=%s resultsManifest=%s "
                "unmapped-reported=%s discoveryCapture=%s" % (
                    serial, info.get("discovered", "n/a"), info.get("reported", "n/a"),
                    info.get("resultsManifest", "missing"),
                    info.get("unmappedReported", "n/a"),
                    info.get("discoveryCapture", "absent")))
        lines.append("reconciliation digest: %s" % self.digest)
        return "\n".join(lines)


def reconcile(inventory_root: Path, context_path: Path,
              families: Optional[List[str]] = None,
              jvm_results_dir: Optional[Path] = None) -> Report:
    if families is None:
        families = ["families/d01.json"]
    report = Report()
    findings = report.findings

    ctx = load_run_context(context_path)
    activated_packages = set(ctx.get("activatedPackages") or [])
    frozen = ctx.get("frozenTreeDigest")
    if not frozen or not isinstance(frozen, str) or not frozen.strip():
        findings.append(Finding(STALE_TREE, "run-context",
                                "frozenTreeDigest is missing or empty: no candidate identity "
                                "was frozen, so every capture and result is stale (fail closed)"))
    frozen_apks = ctx.get("frozenApkDigests")
    if not isinstance(frozen_apks, dict) \
            or not str(frozen_apks.get("app") or "").strip() \
            or not str(frozen_apks.get("androidTest") or "").strip():
        findings.append(Finding(APK_UNFROZEN, "run-context",
                                "frozenApkDigests {app, androidTest} missing or empty: the "
                                "coordinator froze no APK identity, so no listing or result "
                                "can be bound to the candidate (fail closed)"))
        frozen_apks = {}
    # Bounded activation: the effective window is the slot's own firstRunnable
    # resolving to D01 — "D01 in the context" alone activates nothing.
    if BOUNDED_PACKAGE not in activated_packages:
        findings.append(Finding(D01_ACTIVATION_REQUIRED, "run-context",
                                "activatedPackages %s does not activate '%s': this bounded "
                                "checker reconciles the D01 activation window only"
                                % (sorted(activated_packages), BOUNDED_PACKAGE)))
    # Target reconciliation runs only under a valid bounded activation; a
    # context that does not activate D01 gets capture-level findings only.
    activation_ok = BOUNDED_PACKAGE in activated_packages

    android_slots, jvm_slots, opens, open_case_ids, conflicts, inv_files = \
        load_slots(inventory_root, families)
    findings.extend(conflicts)

    act_android = [s for s in android_slots if s.first_runnable == BOUNDED_PACKAGE]
    act_jvm = [s for s in jvm_slots if s.first_runnable == BOUNDED_PACKAGE]
    routed_outside = len(android_slots) + len(jvm_slots) \
        - len(act_android) - len(act_jvm)
    if not act_android:
        findings.append(Finding(NO_ACTIVATED_TARGETS, "run-context",
                                "the effective %s window resolves no android groundings "
                                "(slots whose firstRunnable is '%s'): an empty target set "
                                "must fail the gate, not pass it"
                                % (BOUNDED_PACKAGE, BOUNDED_PACKAGE)))
    extra_windows = sorted(activated_packages - {BOUNDED_PACKAGE})
    if extra_windows:
        findings.append(Finding(
            DECLARED_WINDOWS_IGNORED, "run-context",
            "declared windows %s are outside this checker's bounded scope and are NOT "
            "reconciled (%d grounded slot(s) route to other packages by their effective "
            "firstRunnable)" % (extra_windows, routed_outside), severity=SEV_NOTE))
    if not act_android:
        findings.append(Finding(NO_ACTIVATED_TARGETS, "run-context",
                                "no activated android groundings resolve from the inventory "
                                "for %s: an empty target set must fail the gate, not pass it"
                                % sorted(activated_packages)))
    # Open cases of the bounded family files carry no entry point; they are
    # counted for honesty (future work must show zero expectations).
    act_open_cases = open_case_ids
    # Open slots: only a UNIQUE sibling class makes a slot watchable; the
    # rest are reported as unmappable and are NOT claimed as watched.
    open_keys: Dict[Tuple[str, str], OpenTarget] = {}
    for o in opens:
        key = o.key
        if key is not None and key not in open_keys:
            open_keys[key] = o
    mapped_opens = sum(1 for o in opens if o.mappable)
    unmappable_opens = len(opens) - mapped_opens

    jvm_keys = {s.key for s in act_jvm}

    report.summary = {
        "tool": TOOL_ID,
        "mode": "reconcile",
        "inventoryRoot": str(inventory_root),
        "runContext": str(context_path),
        "runId": ctx.get("runId"),
        "activatedPackages": sorted(activated_packages),
        "frozenTreeDigest": frozen,
        "labels": {
            "androidSlots": len(act_android),
            "androidTargets": len({s.key for s in act_android}),
            "jvmSlots": len(act_jvm),
            "openSlots": len(opens),
            "openSlotsMapped": mapped_opens,
            "openSlotsUnmappableToEntryPoints": unmappable_opens,
            "openCases": len(act_open_cases),
            "targetsRoutedOutsideD01Window": routed_outside,
            "note": "android slots reconcile against device discovery+results; "
                    "jvm slots are the JVM baseline (testDebugUnitTest side); "
                    "open slots are future work: only slots with a unique sibling "
                    "entry point are watched, unmappable slots are reported and "
                    "cannot be watched",
        },
        "serials": {},
        "findings": [],
    }

    # ---------------- per-serial device reconciliation ----------------
    for entry in ctx["serials"]:
        serial = entry["serial"]
        sinfo: dict = {"discoveryCapture": "absent", "discoveryChecked": False,
                       "resultsManifest": "missing"}
        report.summary["serials"][serial] = sinfo

        # Discovery side
        discovery: Optional[List[Tuple[str, str]]] = None
        disc_path: Optional[Path] = None
        disc_rel = entry.get("discovery")
        if not disc_rel:
            findings.append(Finding(UNRECORDED_DISCOVERY, serial,
                                    "no runner discovery capture recorded for this serial; "
                                    "discovery agreement cannot be claimed"))
        else:
            disc_path = resolve_from_context(context_path, disc_rel)
            if not disc_path.is_file():
                findings.append(Finding(UNRECORDED_DISCOVERY, serial,
                                        "discovery capture %s is missing" % disc_path))
            else:
                sinfo["discoveryCapture"] = "bound"
                capture_findings_start = len(findings)
                try:
                    capture = load_capture(disc_path)
                except CaptureError as exc:
                    findings.append(Finding(CAPTURE_MALFORMED, serial, str(exc)))
                    sinfo["discoveryCapture"] = "malformed"
                else:
                    header = capture.header
                    identity_fields = ("run-id", "serial", "tree", "apk-app",
                                       "apk-test", "test-package", "runner")
                    if any(not header.get(f) for f in identity_fields):
                        findings.append(Finding(CAPTURE_UNBOUND, serial,
                                                "capture lacks the recorder identity header "
                                                "(run-id/serial/tree/apk-app/apk-test/"
                                                "test-package/runner); identity unverifiable"))
                        sinfo["discoveryCapture"] = "unbound"
                    else:
                        if header["serial"] != serial:
                            findings.append(Finding(SERIAL_MISMATCH, serial,
                                                    "capture header claims serial '%s'"
                                                    % header["serial"]))
                        if header["run-id"] != ctx["runId"]:
                            findings.append(Finding(RUN_ID_MISMATCH, serial,
                                                    "capture header claims run '%s', context "
                                                    "run is '%s'" % (header["run-id"], ctx["runId"])))
                        if frozen and header["tree"] != frozen:
                            findings.append(Finding(STALE_DISCOVERY, serial,
                                                    "capture tree '%s' != frozen candidate "
                                                    "digest '%s'" % (header["tree"], frozen)))
                        if frozen_apks:
                            if header["apk-app"] != frozen_apks.get("app"):
                                findings.append(Finding(APK_MISMATCH, serial,
                                                        "capture app APK '%s' != frozen '%s'"
                                                        % (header["apk-app"], frozen_apks.get("app"))))
                            if header["apk-test"] != frozen_apks.get("androidTest"):
                                findings.append(Finding(APK_MISMATCH, serial,
                                                        "capture androidTest APK '%s' != frozen '%s'"
                                                        % (header["apk-test"], frozen_apks.get("androidTest"))))
                        if header["test-package"] != ctx["testPackage"]:
                            findings.append(Finding(PACKAGE_MISMATCH, serial,
                                                    "capture lists package '%s', context is '%s'"
                                                    % (header["test-package"], ctx["testPackage"])))
                        if header["runner"] != ctx["runner"]:
                            findings.append(Finding(RUNNER_MISMATCH, serial,
                                                    "capture lists runner '%s', context is '%s'"
                                                    % (header["runner"], ctx["runner"])))
                        if header.get("derived", "").lower() in ("true", "1"):
                            findings.append(Finding(DERIVED_DISCOVERY, serial,
                                                    "capture admits it is derived, not a "
                                                    "genuine runner listing"))
                    findings.extend(capture_completeness_findings(capture, serial))
                    if len(findings) > capture_findings_start:
                        # Identity, derivativeness or completeness checks
                        # failed: the summary must not claim this capture as
                        # bound evidence.
                        sinfo["discoveryCapture"] = "rejected"
                    discovery = capture.entries
                    sinfo["discoveryChecked"] = True
                    sinfo["discovered"] = len(discovery)
                    sinfo["discoveryTrailer"] = {
                        "numtests": capture.numtests, "ok": capture.ok_count,
                        "code": capture.code_value}

        discovered_set: Optional[Set[Tuple[str, str]]] = set(discovery) if discovery is not None else None

        # Results side: bindable only through the coordinator's manifest.
        results_dir = resolve_from_context(context_path, entry["resultsDir"])
        disk_files = collect_result_files(results_dir)
        if not disk_files:
            findings.append(Finding(UNRECORDED_RESULTS, serial,
                                    "no TEST-*.xml under %s" % results_dir))

        manifest_path = results_dir / MANIFEST_NAME
        manifest: Optional[dict] = None
        if not manifest_path.is_file():
            findings.append(Finding(UNRECORDED_MANIFEST, serial,
                                    "no %s under %s: result files cannot be bound to run "
                                    "'%s' without the coordinator's manifest, so nothing on "
                                    "disk is treated as observed same-run evidence"
                                    % (MANIFEST_NAME, results_dir, ctx["runId"])))
        else:
            try:
                manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            except (OSError, ValueError) as exc:
                findings.append(Finding(MANIFEST_MALFORMED, str(manifest_path), str(exc)))
                sinfo["resultsManifest"] = "malformed"
                manifest = None
            else:
                manifest_identity = _check_manifest_identity(
                    manifest, manifest_path, ctx, serial,
                    frozen, frozen_apks, disc_path)
                findings.extend(manifest_identity)
                # "bound" is provisional until the receipt checks pass; the
                # final label is settled after the exit block below.
                sinfo["resultsManifest"] = "rejected" if manifest_identity else "bound"

        bound: List[Tuple[Path, List[ResultRecord]]] = []
        manifest_integrity_break = False
        if manifest is not None:
            manifested = manifest.get("results")
            if not isinstance(manifested, dict):
                findings.append(Finding(MANIFEST_MALFORMED, str(manifest_path),
                                        "manifest 'results' must be an object of path -> sha256"))
                manifested = {}
            # Every on-disk file must be manifested ("cannot stamp arbitrary
            # archived results"); every manifested file must exist and match.
            disk_rels = {f.relative_to(results_dir).as_posix(): f for f in disk_files}
            for rel in sorted(disk_rels):
                if rel not in manifested:
                    findings.append(Finding(UNMANIFESTED_RESULT, "%s/%s" % (serial, rel),
                                            "result file on disk is not bound by %s: it is "
                                            "not observed same-run evidence for run '%s'"
                                            % (MANIFEST_NAME, ctx["runId"])))
            for rel in sorted(manifested):
                f = _safe_under(results_dir, rel)
                if f is None:
                    findings.append(Finding(MANIFEST_PATH_ESCAPE, "%s/%s" % (serial, rel),
                                            "manifest path escapes the results directory"))
                    manifest_integrity_break = True
                    continue
                if not f.is_file():
                    findings.append(Finding(MANIFEST_FILE_MISSING, "%s/%s" % (serial, rel),
                                            "manifested result file is absent on disk"))
                    manifest_integrity_break = True
                    continue
                if sha256_file(f) != manifested[rel]:
                    findings.append(Finding(RESULT_DIGEST_MISMATCH, "%s/%s" % (serial, rel),
                                            "manifested digest does not match the bytes on "
                                            "disk (the file changed after the manifest froze it)"))
                    manifest_integrity_break = True
                    continue
                # ONE explicit validation outcome per manifested file: it
                # binds only when the atomic check above finds NO parse or
                # schema problem. Any problem — malformed XML, missing
                # entire device property, wrong/missing serial, invalid or
                # mismatching root/suite counts in either direction —
                # rejects the whole manifest; there are no per-code
                # omissions here.
                file_findings, records = _validated_result_file(f, serial)
                findings.extend(file_findings)
                if file_findings:
                    manifest_integrity_break = True
                    continue
                bound.append((f, records))

        # XML is bindable only when the manifest passed every identity AND
        # receipt check AND at least one verified file remains. The bound
        # set is PROVISIONAL until the receipt checks below settle it; all
        # counts and record-driven findings are computed afterwards, from
        # the verified set only.
        manifest_ok = manifest is not None and sinfo["resultsManifest"] == "bound" \
            and not manifest_integrity_break
        results_bindable = manifest_ok and bool(bound)

        # Explicit execution exit receipt, strictly parsed and cross-checked
        # with the manifest. Receipt problems other than a nonzero exit are
        # trust-breaking: the manifest did not honestly bind this run.
        receipt_breaks_trust = False
        if manifest is not None:
            manifest_receipt_start = len(findings)
            exit_file_rel = manifest.get("exitCodeFile")
            declared_exit = manifest.get("exitCode")
            declared_digest = manifest.get("exitCodeFileDigest")
            if declared_exit is None or isinstance(declared_exit, bool) \
                    or not isinstance(declared_exit, int):
                findings.append(Finding(MANIFEST_MALFORMED, str(manifest_path),
                                        "manifest exitCode must be a plain integer "
                                        "(missing, bool and non-int values excluded); "
                                        "found %r" % (declared_exit,)))
                declared_exit = None
            exit_file = _safe_under(results_dir, exit_file_rel) \
                if isinstance(exit_file_rel, str) else None
            if exit_file is None or not exit_file.is_file():
                findings.append(Finding(EXIT_CODE_FILE_MISSING, serial,
                                        "the manifest binds no readable explicit execution "
                                        "exit file (exitCodeFile=%r)" % exit_file_rel))
            else:
                parsed_exit, problem = read_exit_code(exit_file, serial)
                if not isinstance(declared_digest, str) or \
                        sha256_file(exit_file) != declared_digest:
                    findings.append(Finding(RESULT_DIGEST_MISMATCH, "%s/%s" % (serial, exit_file_rel),
                                            "exit file bytes do not match the manifest's "
                                            "exitCodeFileDigest"))
                if problem == "unparseable":
                    findings.append(Finding(EXIT_CODE_UNPARSEABLE, "%s/%s" % (serial, exit_file_rel),
                                            "exit receipt is neither a strict scalar nor "
                                            "well-formed '<serial> <int>' lines"))
                elif problem == "ambiguous":
                    findings.append(Finding(EXIT_CODE_AMBIGUOUS, "%s/%s" % (serial, exit_file_rel),
                                            "multiple receipt lines match serial '%s'; the "
                                            "executed exit code is ambiguous" % serial))
                elif problem == "no-receipt":
                    findings.append(Finding(EXIT_CODE_NO_RECEIPT, "%s/%s" % (serial, exit_file_rel),
                                            "no receipt line matches serial '%s'" % serial))
                elif declared_exit is not None and parsed_exit != declared_exit:
                    findings.append(Finding(EXIT_CODE_MISMATCH, serial,
                                            "exit file records %d but the manifest declares %d"
                                            % (parsed_exit, declared_exit)))
                if parsed_exit:
                    # A nonzero exit is the run's honest outcome — it fails
                    # the gate but does not break the binding's trust.
                    findings.append(Finding(RUN_EXIT_NONZERO, serial,
                                            "exit receipt records %d" % parsed_exit))
                sinfo["exitCode"] = parsed_exit
            receipt_findings = findings[manifest_receipt_start:]
            receipt_breaks_trust = any(f.code != RUN_EXIT_NONZERO
                                       for f in receipt_findings)
            if (receipt_breaks_trust or manifest_integrity_break) \
                    and sinfo["resultsManifest"] == "bound":
                sinfo["resultsManifest"] = "rejected"
            results_bindable = results_bindable and not receipt_breaks_trust

        # The settled VERIFIED result set: only files whose manifest passed
        # every identity, integrity and receipt check. Inspected-but-
        # rejected records are diagnostics — they never leak into counts.
        verified = bound if results_bindable else []
        sinfo["bindableFiles"] = len(verified)
        sinfo["reported"] = sum(len(recs) for _, recs in verified)
        if len(verified) > 1:
            for f, _ in sorted(verified[1:], key=lambda p: str(p[0])):
                findings.append(Finding(DUPLICATE_REPORT, str(f),
                                        "a second report set is bound to serial '%s' "
                                        "(stale leftover from another run ordinal)" % serial))

        records_by_key: Dict[Tuple[str, str], List[ResultRecord]] = {}
        for _, recs in verified:
            for r in recs:
                records_by_key.setdefault(r.key, []).append(r)
        for key, recs in sorted(records_by_key.items()):
            if len(recs) > 1:
                findings.append(Finding(DUPLICATE_RESULT, "%s#%s" % key,
                                        "reported %d times within serial '%s'"
                                        % (len(recs), serial)))

        # Activated android slots must be discovered and reported passing.
        # Suppressed only while results are not bindable at all: the
        # capture-level findings already carry that meaning without a flood.
        if activation_ok and discovered_set is not None:
            missing_discovery_keys: Set[Tuple[str, str]] = set()
            for slot in act_android:
                key = slot.key
                if key not in discovered_set and key not in missing_discovery_keys:
                    missing_discovery_keys.add(key)
                    msg = "activated %s entry point absent from the recorded discovery list" % slot.kind
                    hint = spelling_hint(key, discovery or [])
                    if hint:
                        msg += " (%s)" % hint
                        findings.append(Finding(GROUNDING_SPELLING_HINT, slot.location, hint,
                                                severity=SEV_NOTE))
                    findings.append(Finding(MISSING_DISCOVERY, slot.location, msg))
        if activation_ok and results_bindable:
            for slot in act_android:
                key = slot.key
                recs = records_by_key.get(key)
                if not recs:
                    code = MISSING_VARIANT_RESULT if slot.parameter_id is not None else MISSING_RESULT
                    findings.append(Finding(code, slot.location,
                                            "no result reported for %s#%s (list-only is not execution)"
                                            % (key[0], key[1])))
                else:
                    st = recs[0].status
                    if st == "skipped":
                        findings.append(Finding(IGNORED_RESULT, slot.location,
                                                "%s#%s reported skipped/ignored" % key))
                    elif st in ("fail", "error"):
                        findings.append(Finding(FAIL_RESULT, slot.location,
                                                "%s#%s reported %s" % (key[0], key[1], st)))

        # Result-side sweep: reject claims that must not exist.
        android_keys = {s.key for s in act_android}
        unmapped = 0
        for key, recs in sorted(records_by_key.items()):
            if activation_ok and discovered_set is not None and key not in discovered_set:
                msg = "result reported but absent from the recorded discovery list (stale or mislabelled tree)"
                hint = spelling_hint(key, discovery or [])
                if hint:
                    msg += " (%s)" % hint
                    findings.append(Finding(GROUNDING_SPELLING_HINT, "%s#%s" % key, hint,
                                            severity=SEV_NOTE))
                findings.append(Finding(UNDISCOVERED_RESULT, "%s#%s" % key, msg))
            if key in open_keys:
                tgt = open_keys[key]
                findings.append(Finding(OPEN_TARGET_EXECUTED, tgt.location,
                                        "open (future) slot '%s' has a reported result; "
                                        "open cases claim no execution" % tgt.method))
            if key in jvm_keys:
                findings.append(Finding(JVM_BASELINE_ON_DEVICE, "%s#%s" % key,
                                        "JVM-baseline entry point reported on device; the "
                                        "device run mixed trees"))
            if key not in open_keys and key not in jvm_keys and key not in android_keys:
                unmapped += 1
        sinfo["unmappedReported"] = unmapped
        if activation_ok and discovered_set is not None:
            for key in sorted(discovered_set):
                if key in open_keys:
                    tgt = open_keys[key]
                    findings.append(Finding(OPEN_TARGET_LISTED, tgt.location,
                                            "open (future) slot '%s' appears in the discovery "
                                            "list; open slots have no tree presence" % tgt.method))
                elif key in jvm_keys:
                    findings.append(Finding(JVM_BASELINE_ON_DEVICE, "%s#%s" % key,
                                            "JVM-baseline entry point in the device discovery list"))

    # ---------------- JVM baseline reconciliation (optional) ----------------
    if jvm_results_dir is not None:
        jvm_info: dict = {}
        report.summary["jvm"] = jvm_info
        jvm_records: Dict[Tuple[str, str], List[ResultRecord]] = {}
        for f in collect_result_files(jvm_results_dir):
            try:
                parsed = parse_junit_xml(f)
            except CaptureError as exc:
                findings.append(Finding(XML_PARSE_FAILED, str(f), str(exc)))
                continue
            if parsed.skip_mismatches:
                for msg in parsed.skip_mismatches:
                    findings.append(Finding(SKIP_COUNT_MISMATCH, str(f), msg))
            if parsed.invalid_counts:
                for msg in parsed.invalid_counts:
                    findings.append(Finding(XML_COUNT_INVALID, str(f), msg))
            if parsed.count_mismatches:
                for msg in parsed.count_mismatches:
                    findings.append(Finding(XML_COUNT_MISMATCH, str(f), msg))
            for msg in parsed.device_ambiguities:
                findings.append(Finding(AMBIGUOUS_DEVICE_PROPERTY, str(f), msg))
            for msg in parsed.device_value_problems:
                findings.append(Finding(DEVICE_CLAIM_VALUE_MISSING, str(f), msg))
            if parsed.tainted or parsed.unattributable:
                continue
            for r in parsed.records:
                jvm_records.setdefault(r.key, []).append(r)
        jvm_info["reported"] = sum(len(v) for v in jvm_records.values())
        jvm_info["files"] = len(collect_result_files(jvm_results_dir))
        for slot in act_jvm:
            recs = jvm_records.get(slot.key)
            if not recs:
                findings.append(Finding(MISSING_RESULT, slot.location,
                                        "JVM-baseline slot has no result in %s" % jvm_results_dir))
                continue
            if len(recs) > 1:
                findings.append(Finding(DUPLICATE_RESULT, "%s#%s" % slot.key,
                                        "JVM result reported %d times; duplicate outcomes "
                                        "cannot close a slot" % len(recs)))
            statuses = {r.status for r in recs}
            if "skipped" in statuses:
                findings.append(Finding(IGNORED_RESULT, slot.location,
                                        "JVM-baseline slot reported skipped/ignored"))
            elif statuses & {"fail", "error"}:
                findings.append(Finding(FAIL_RESULT, slot.location,
                                        "JVM-baseline slot reported %s"
                                        % sorted(statuses & {"fail", "error"})[0]))
    elif act_jvm:
        findings.append(Finding(JVM_BASELINE_NOT_RECONCILED, "jvm-baseline",
                                "no --jvm-results-dir supplied: the JVM baseline is labelled "
                                "and excluded from device reconciliation but not reconciled",
                                severity=SEV_NOTE))

    # ---------------- digest: every capture hashed uniquely ----------------
    payload_files: Dict[str, str] = dict(inv_files)
    payload_files["run-context"] = sha256_file(context_path)
    for entry in ctx["serials"]:
        serial = entry["serial"]
        disc_rel = entry.get("discovery")
        if disc_rel:
            p = resolve_from_context(context_path, disc_rel)
            if p.is_file():
                payload_files["discovery:%s" % serial] = sha256_file(p)
        results_dir = resolve_from_context(context_path, entry["resultsDir"])
        for f in collect_result_files(results_dir):
            rel = f.relative_to(results_dir).as_posix()
            payload_files["results:%s:%s" % (serial, rel)] = sha256_file(f)
        # Hash the receipt the MANIFEST actually selects (not a fixed name);
        # without a manifest there is no selected receipt to hash.
        manifest_file = results_dir / MANIFEST_NAME
        if manifest_file.is_file():
            payload_files["manifest:%s" % serial] = sha256_file(manifest_file)
            try:
                m = json.loads(manifest_file.read_text(encoding="utf-8"))
            except ValueError:
                m = None
            if isinstance(m, dict) and isinstance(m.get("exitCodeFile"), str):
                selected = _safe_under(results_dir, m["exitCodeFile"])
                if selected is not None and selected.is_file():
                    payload_files["exit-code:%s:%s" % (serial, m["exitCodeFile"])] = \
                        sha256_file(selected)
    if jvm_results_dir is not None:
        for f in collect_result_files(jvm_results_dir):
            rel = f.relative_to(jvm_results_dir).as_posix()
            payload_files["jvm-results:%s" % rel] = sha256_file(f)

    report.summary["files"] = payload_files
    report.summary["findings"] = [f.as_json() for f in findings]
    report.digest = reconciliation_digest({
        "tool": TOOL_ID,
        "files": payload_files,
        "findings": report.summary["findings"],
        "labels": report.summary["labels"],
        "serials": report.summary["serials"],
        "runId": ctx.get("runId"),
    })
    return report


def _check_manifest_identity(manifest: dict, manifest_path: Path, ctx: dict,
                             serial: str, frozen: Optional[str],
                             frozen_apks: dict,
                             disc_path: Optional[Path]) -> List[Finding]:
    """The manifest must repeat the frozen run identity and bind THIS launch."""
    findings: List[Finding] = []
    location = str(manifest_path)
    if manifest.get("runId") != ctx["runId"]:
        findings.append(Finding(RUN_ID_MISMATCH, location,
                                "manifest binds run '%s', context run is '%s': archived "
                                "results cannot be stamped into a different run"
                                % (manifest.get("runId"), ctx["runId"])))
    if manifest.get("serial") != serial:
        findings.append(Finding(SERIAL_MISMATCH, location,
                                "manifest binds serial '%s', expected '%s'"
                                % (manifest.get("serial"), serial)))
    if frozen and manifest.get("treeDigest") != frozen:
        findings.append(Finding(STALE_DISCOVERY, location,
                                "manifest tree '%s' != frozen candidate digest '%s'"
                                % (manifest.get("treeDigest"), frozen)))
    if frozen_apks:
        if manifest.get("apkAppDigest") != frozen_apks.get("app"):
            findings.append(Finding(APK_MISMATCH, location,
                                    "manifest app APK '%s' != frozen '%s'"
                                    % (manifest.get("apkAppDigest"), frozen_apks.get("app"))))
        if manifest.get("apkTestDigest") != frozen_apks.get("androidTest"):
            findings.append(Finding(APK_MISMATCH, location,
                                    "manifest androidTest APK '%s' != frozen '%s'"
                                    % (manifest.get("apkTestDigest"), frozen_apks.get("androidTest"))))
    if manifest.get("testPackage") != ctx["testPackage"]:
        findings.append(Finding(PACKAGE_MISMATCH, location,
                                "manifest package '%s' != context '%s'"
                                % (manifest.get("testPackage"), ctx["testPackage"])))
    if manifest.get("runner") != ctx["runner"]:
        findings.append(Finding(RUNNER_MISMATCH, location,
                                "manifest runner '%s' != context '%s'"
                                % (manifest.get("runner"), ctx["runner"])))
    # The launch->result binding: the manifest must carry the digest of the
    # discovery capture bound in the context for this serial.
    if not manifest.get("discoveryDigest"):
        findings.append(Finding(DISCOVERY_DIGEST_MISMATCH, location,
                                "manifest binds no discoveryDigest: results without the "
                                "launch listing digest are not a complete same-run capture"))
    elif disc_path is not None and disc_path.is_file():
        actual = sha256_file(disc_path)
        if manifest["discoveryDigest"] != actual:
            findings.append(Finding(DISCOVERY_DIGEST_MISMATCH, location,
                                    "manifest discoveryDigest '%s' != the context-bound "
                                    "capture digest '%s'" % (manifest["discoveryDigest"], actual)))
    return findings


# ---------------------------------------------------------------------------
# Discovery recorder (host-side; the only external command is the runner list)
# ---------------------------------------------------------------------------

def discovery_argv(adb: str, serial: str, test_package: str, runner: str) -> List[str]:
    """The documented Android runner log-mode listing command (no test runs)."""
    return [adb, "-s", serial, "shell", "am", "instrument", "-w", "-r",
            "-e", "log", "true", "%s/%s" % (test_package, runner)]


def record_discovery(context_path: Path, serial: str, out_path: Path,
                     adb: str = "adb", print_command: bool = False,
                     recorded_at: Optional[str] = None) -> Tuple[List[str], Optional[Path]]:
    """Record the actual runner discovery list for one serial.

    Builds the external runner command, optionally executes it (never in
    tests: inject a fake adb), and writes the raw stdout under a stamping
    header binding the coordinator-frozen run identity (runId, tree, both
    APK digests, package, runner). --print-command only prints the argv and
    touches nothing.
    """
    ctx = load_run_context(context_path)
    if serial not in {e["serial"] for e in ctx["serials"]}:
        raise ContextError("serial '%s' is not in the run context" % serial)
    apks = ctx.get("frozenApkDigests")
    if not isinstance(apks, dict) or not apks.get("app") or not apks.get("androidTest"):
        raise ContextError("run context carries no frozenApkDigests {app, androidTest}; "
                           "a listing cannot be stamped without the frozen APK identity")
    argv = discovery_argv(adb, serial, ctx["testPackage"], ctx["runner"])
    if print_command:
        return argv, None
    proc = subprocess.run(argv, capture_output=True, text=True, timeout=600)
    if proc.returncode != 0:
        sys.stderr.write(proc.stderr[-2000:])
        raise ContextError("discovery command failed with exit code %d" % proc.returncode)
    stamp = recorded_at or _utc_now()
    header = "\n".join([
        "# %s" % CAPTURE_FORMAT,
        "# run-id=%s" % ctx["runId"],
        "# serial=%s" % serial,
        "# tree=%s" % ctx.get("frozenTreeDigest"),
        "# apk-app=%s" % apks["app"],
        "# apk-test=%s" % apks["androidTest"],
        "# test-package=%s" % ctx["testPackage"],
        "# runner=%s" % ctx["runner"],
        "# derived=false",
        "# recorded-at=%s" % stamp,
        CAPTURE_HEADER_END,
    ])
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(header + "\n" + proc.stdout, encoding="utf-8")
    return argv, out_path


def _utc_now() -> str:
    import datetime
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(prog="d01_reconcile.py", description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_rec = sub.add_parser("reconcile", help="reconcile recorded discovery + results with the inventory")
    p_rec.add_argument("--inventory", required=True, type=Path)
    p_rec.add_argument("--run-context", required=True, type=Path)
    p_rec.add_argument("--families", default="families/d01.json",
                       help="comma-separated family files relative to the inventory root (default: families/d01.json)")
    p_rec.add_argument("--jvm-results-dir", type=Path, default=None,
                       help="optional JVM (testDebugUnitTest) XML results dir for the jvm-baseline slots")
    p_rec.add_argument("--json", action="store_true", help="print the full machine-readable summary")

    p_cap = sub.add_parser("record-discovery", help="record the runner discovery list for one serial")
    p_cap.add_argument("--run-context", required=True, type=Path)
    p_cap.add_argument("--serial", required=True)
    p_cap.add_argument("--out", required=True, type=Path)
    p_cap.add_argument("--adb", default="adb", help="adb executable (tests inject a fake)")
    p_cap.add_argument("--print-command", action="store_true",
                       help="print the argv without executing anything")
    p_cap.add_argument("--recorded-at", default=None, help="override the recorded-at stamp (ISO-8601)")

    p_ver = sub.add_parser("verify-capture", help="parse a discovery capture and list its entries")
    p_ver.add_argument("capture", type=Path)

    args = parser.parse_args(argv)

    if args.cmd == "reconcile":
        families = [f.strip() for f in args.families.split(",") if f.strip()]
        try:
            report = reconcile(args.inventory, args.run_context, families, args.jvm_results_dir)
        except (ContextError, CaptureError) as exc:
            sys.stderr.write("error: %s\n" % exc)
            return 2
        if args.json:
            print(canonical_json(report.summary))
            print("reconciliation digest: %s" % report.digest)
        else:
            print(report.render())
        if report.errors:
            sys.stderr.write("gate RED: %d error finding(s)\n" % len(report.errors))
            return 1
        sys.stderr.write("gate GREEN: no error findings\n")
        return 0

    if args.cmd == "record-discovery":
        try:
            argv_list, written = record_discovery(
                args.run_context, args.serial, args.out, adb=args.adb,
                print_command=args.print_command, recorded_at=args.recorded_at)
        except (ContextError, subprocess.SubprocessError) as exc:
            sys.stderr.write("error: %s\n" % exc)
            return 2
        print(shlex.join(argv_list))
        if written is not None:
            print("capture written: %s" % written)
        return 0

    if args.cmd == "verify-capture":
        try:
            capture = load_capture(args.capture)
        except CaptureError as exc:
            sys.stderr.write("error: %s\n" % exc)
            return 2
        for key, value in capture.header.items():
            print("# %s=%s" % (key, value))
        for cls, method in capture.entries:
            print("%s#%s" % (cls, method))
        return 0
    return 2


if __name__ == "__main__":
    sys.exit(main())
