# D01 actual test discovery / result reconciliation

Bounded companion to the D01 acceptance inventory
(`app/src/test/fixtures/discovery-e2e/`, branch `t3/instrumented-test-foundation`,
inventory commit `9272d5f`) and its offline checker
(`DiscoveryInventoryChecker`). The offline checker validates the inventory
against the live test **trees**; this tool validates the inventory against
what the Android runner actually **discovered** and actually **reported** —
under one **coordinator-frozen run identity**. Purely host-side Python
(stdlib only); **no production code, no devices, no Gradle wiring** —
disjoint new scripts.

## Run identity (v2): tree + APK digests + common run ID

The run context freezes, once, the identity that BOTH captures must repeat:

```json
{
  "runId": "d01-r14-20261216",
  "activatedPackages": ["D01"],
  "frozenTreeDigest": "sha256:… or git:<revision>",
  "frozenApkDigests": {"app": "sha256:…", "androidTest": "sha256:…"},
  "testPackage": "org.readaloud.app.debug.test",
  "runner": "org.readaloud.app.testing.HiltTestRunner",
  "serials": [
    {"serial": "emulator-5558",
     "discovery": "captures/discovery-emulator-5558.txt",
     "resultsDir": "/path/to/androidTest-results/connected/debug"}
  ]
}
```

* **The discovery capture** is the raw `am instrument -w -r -e log true`
  listing stamped by the recorder with `run-id`, `serial`, `tree`,
  `apk-app`, `apk-test`, `test-package`, `runner`. Reconciliation rejects a
  capture whose header is incomplete (`CAPTURE_UNBOUND`) or disagrees with
  the context on any of those fields (`RUN_ID_MISMATCH`, `SERIAL_MISMATCH`,
  `STALE_DISCOVERY`, `APK_MISMATCH`, `PACKAGE_MISMATCH`, `RUNNER_MISMATCH`).
* **The listing must be complete and successful**, and strictly scanned:
  only the exact `INSTRUMENTATION_STATUS: key=value`,
  `INSTRUMENTATION_STATUS_CODE:`, `INSTRUMENTATION_RESULT:` and
  `INSTRUMENTATION_CODE:` line forms are recognised — any lookalike key
  (`*_BOGUS` et al.) is `MALFORMED_COMPLETION`, never silently ignored and
  never able to satisfy checks. The trailer must contain exactly one
  `INSTRUMENTATION_RESULT` summary with `OK (N tests)` and exactly one
  `INSTRUMENTATION_CODE` terminator whose value is a valid terminal code
  (`0` or `-1`); a duplicated terminal (e.g. a `137` kill followed by a
  fabricated `0`) is rejected structurally AND on the non-clean value, and
  any content or trailer after the terminal is rejected. The status blocks
  must advertise ONE uniform `numtests` total, and the parsed identities
  must equal both that total and the trailer's `OK` count
  (`INCOMPLETE_DISCOVERY`, `FAILED_DISCOVERY`, `INVALID_DISCOVERY_CODE`,
  `DISCOVERY_COUNT_MISMATCH`). A truncated stream proves nothing about the
  installed test APK and cannot pass.
* **The results manifest** (`results-manifest.json`, written by the
  coordinator inside `resultsDir` after the run) repeats the same
  runId/serial/tree/APKs/package/runner, carries `discoveryDigest` — the
  digest of the exact discovery capture bound in the context — plus
  `exitCode` (a required plain integer; `true`/strings/null excluded),
  `exitCodeFile` + `exitCodeFileDigest`, and a `results` map of every
  `TEST-*.xml` path → sha256. The exit receipt is parsed STRICTLY into a
  bounded ASCII decimal: either the whole file is one integer scalar, or
  exactly one well-formed `<serial> <int>` line matches the bound serial
  (`EXIT_CODE_UNPARSEABLE`, `EXIT_CODE_AMBIGUOUS`, `EXIT_CODE_NO_RECEIPT`
  otherwise); `exitCode` itself must be a plain integer
  (`true`/strings/null excluded). Result
  files are **bindable only through that manifest**: an on-disk file the
  manifest does not list is `UNMANIFESTED_RESULT`; a manifested file whose
  bytes drifted is `RESULT_DIGEST_MISMATCH`; a manifested file missing on
  disk is `MANIFEST_FILE_MISSING`; manifest paths may not escape the
  results directory. **Archived results cannot be stamped into a run after
  the fact by this tool** — a manifest binding a different runId, serial,
  tree, APK, package or runner is rejected, and without a manifest nothing
  on disk is treated as observed same-run evidence.

The binding summary never overclaims: `discoveryCapture` and
`resultsManifest` are marked `bound` only when every identity, receipt and
completeness check for that artifact passed — any failed stamp, digest or
receipt check flips it to `rejected`, and the XML `bindableFiles` count is
zero unless the manifest passed all of them. A wrong run stamp on either
side is rejected on that side alone (test-verified). Manifested file
integrity is **atomic**, validated through ONE explicit outcome before
anything binds (`_validated_result_file`): ANY parse or schema problem in
a manifested file — malformed XML, a missing entire `<properties>` block,
a wrong or missing serial, an invalid or MISMATCHING root or suite
declared count in EITHER direction — rejects the whole manifest and
zeroes every bound counter; there are no per-code omissions. Honest
failure/skip markers with consistent declared counts are outcomes, not
schema problems: they bind and surface as `FAIL_RESULT`/`IGNORED_RESULT`,
and a genuine verified nonzero exit keeps the result set bound and the
gate RED on exactly `RUN_EXIT_NONZERO`. A tainted result set (invalid or
inflated/unattributable declared counts, ambiguous or missing/blank
device claims) is rejected outright — never `bound` with zero bindable
files. All bound counts (`bindableFiles`, `reported`, `unmappedReported`)
and every record-driven finding are computed from the VERIFIED result set
only — records inspected under a rejected manifest are diagnostics, never
counts.

Every untrusted numeric receipt (declared XML counts, streamed `numtests`
AND every `INSTRUMENTATION_STATUS_CODE` value, OK-summary totals,
terminal `INSTRUMENTATION_CODE` values, exit receipts) is parsed as a
BOUNDED ASCII decimal (≤ 9 digits, optional sign, no underscores, no
Unicode digits): the check is the bounded parse itself, not merely an
ASCII syntax pass — Python ≥ 3.11 raises `ValueError` converting decimal
strings longer than ~4300 digits, so a malformed 4301-digit receipt
becomes a controlled finding, never a crash.

## What it enforces per activated slot

Activation is **effective**: the target set is exactly the grounded slots
whose own `firstRunnable` (parameter-level override when present, else the
case's) resolves to `D01` — "D01 in the context" alone activates nothing,
windows declared beyond D01 are ignored with a note
(`DECLARED_WINDOWS_IGNORED`, targets counted as
`targetsRoutedOutsideD01Window`), and an empty effective target set fails
the gate (`NO_ACTIVATED_TARGETS`). Every activated slot must appear in the
bound discovery listing (`MISSING_DISCOVERY`, with a near-match spelling
hint) and have a **passing testcase in the bound, manifested results**
(`MISSING_RESULT` / `MISSING_VARIANT_RESULT`). Groundings survive result
transitions: a slot whose inventory `result` moved `grounded → pass` stays
a required target.

Other rejection classes:

| Code | Meaning |
|---|---|
| `UNDISCOVERED_RESULT` | result reported for a test the bound listing never listed (stale or mislabelled tree) |
| `IGNORED_RESULT` | testcase (device or JVM) reported skipped/ignored |
| `FAIL_RESULT` | testcase reported failure/error |
| `DUPLICATE_REPORT` | a second manifested report set bound to the same serial (stale leftover run ordinal) |
| `DUPLICATE_RESULT` | same `class#method` reported twice (device or JVM; a duplicate skipped JVM record cannot hide behind a pass) |
| `XML_PARSE_FAILED` | a manifested file is not parseable AGP JUnit XML — atomic rejection of the whole manifest |
| `SERIAL_UNBOUND` | **any single suite** without a `device` property (or a file with no suite/device claim at all) — atomic rejection of the whole manifest |
| `MIXED_DEVICE_REPORT` | one report claims two devices — atomic rejection of the whole manifest |
| `RUN_EXIT_NONZERO` / `EXIT_CODE_MISMATCH` / `EXIT_CODE_FILE_MISSING` | the explicit execution exit file vs the manifest |
| `OPEN_TARGET_LISTED` / `OPEN_TARGET_EXECUTED` | an open slot **with an inferable unique sibling entry point** appeared in the listing or results |
| `JVM_BASELINE_ON_DEVICE` | a `jvm`-grounded entry point appears on the device (mixed trees) |
| `SKIP_COUNT_MISMATCH` / `XML_COUNT_MISMATCH` | suite/root declared `tests`/`failures`/`errors`/`skipped` disagree with the testcase markers — in EITHER direction — atomic rejection of the whole manifest |
| `XML_COUNT_INVALID` | a declared count is PRESENT but not a valid bounded non-negative ASCII decimal (`"-1"`, `"0_5"`, `"-0_1"`, `"eight"`, `"8.5"`, a 4301-digit literal) — absent counts are legal, provided garbage is not |
| `AMBIGUOUS_DEVICE_PROPERTY` | a suite carries more than one `device` property claim across ANY of its `<properties>` containers — conflicting or duplicated, the serial identity is ambiguous |
| `DEVICE_CLAIM_VALUE_MISSING` | a `device` property claim has a missing or blank value — a controlled finding; the file never binds and the result set is rejected |
| `INVALID_DISCOVERY_CODE` | a terminal `INSTRUMENTATION_CODE` value is not an ASCII decimal clean completion (`0`/`-1` only; every terminal line is checked; underscores and Unicode digits rejected) |
| `MALFORMED_COMPLETION` | structural completion violation: lookalike instrumentation keys (`*_BOGUS`), empty, non-ASCII or oversized `STATUS_CODE` values, duplicated result trailers or terminal codes, instrumentation lines or content after the terminal |
| `EXIT_CODE_UNPARSEABLE` / `EXIT_CODE_AMBIGUOUS` / `EXIT_CODE_NO_RECEIPT` | the execution exit receipt is neither a strict scalar nor a uniquely matching serial receipt (every integer token must be a bounded ASCII decimal — Unicode digits, underscores and oversized literals are never receipts) |
| `UNRECORDED_DISCOVERY` / `UNRECORDED_RESULTS` | the serial recorded no discovery capture / no `TEST-*.xml` at all |
| `GROUNDING_SPELLING_HINT` (note) | near-match spelling hint alongside the rejection |
| `INVENTORY_LABEL_CONFLICT` (note) | open status carrying a grounding — inventory validity stays the offline checker's authority |
| `JVM_BASELINE_NOT_RECONCILED` (note) | no `--jvm-results-dir` given while jvm-baseline slots are activated |

## Inventory source labels are honoured honestly

* `grounding.source == "androidTest"` → reconciled against device discovery + results.
* `grounding.source == "jvm"` → **JVM baseline**: excluded from device
  reconciliation (a device claim for it is `JVM_BASELINE_ON_DEVICE`);
  optionally reconciled against `--jvm-results-dir` XML (Gradle unit-test
  results; no discovery list exists on that side, so only
  missing/ignored/failed/duplicate checks apply).
* `status/result == "open"` → **open future**: zero expectations; the
  summary splits them into `openSlotsMapped` (unique sibling entry point —
  watched, execution claims rejected) and
  `openSlotsUnmappableToEntryPoints` (no inferable entry point — reported
  and **NOT watched**; the tool claims no rejection power it does not
  have). All 13 open parameters in the committed D01 inventory are
  unmappable and are reported as such.

Case-level assertion artifacts (`requiredAssertions`,
`expectedOutcome`/`observedOutcome`, `capture.digest`, evidence records)
remain the offline checker's business and are **not** read here; this tool
reconciles at case/parameter slot level only.

## Usage

```bash
# Reconcile a recorded run (fixture example):
python3 d01_reconcile.py reconcile \
  --inventory fixtures/inventory \
  --run-context fixtures/run/run-context.json \
  --jvm-results-dir fixtures/run/captures/jvm-results

# Print the runner listing command without executing anything:
python3 d01_reconcile.py record-discovery \
  --run-context <ctx.json> --serial emulator-5558 \
  --out captures/discovery-emulator-5558.txt --print-command

# Record the actual discovery list (host-side; stamps the frozen identity):
python3 d01_reconcile.py record-discovery \
  --run-context <ctx.json> --serial emulator-5558 \
  --out captures/discovery-emulator-5558.txt

# Sanity-read a capture:
python3 d01_reconcile.py verify-capture captures/discovery-emulator-5558.txt
```

Exit code 0 = gate GREEN (no error-severity findings); 1 = RED; 2 = context
or capture error. The printed **reconciliation digest** is `sha256` over
canonical JSON of every reconciled input, each hashed under its own unique
key (`discovery:<serial>`, `results:<serial>:<relative path>` — one entry
per file, `manifest:<serial>`, the exit receipt the MANIFEST actually
selects (`exit-code:<serial>:<its path>` — a fixed-name file that the
manifest does not select is never hashed), `jvm-results:<path>`), plus the
inventory files, run context, findings, label counts and runId: an exact,
reproducible identity for the validation where changing ANY file changes
the digest.

The recorder captures carry a stamping header (`# run-id=`, `# serial=`,
`# tree=`, `# apk-app=`, `# apk-test=`, `# derived=`,
`# recorded-at=`); a capture claiming `derived=true` is itself rejected
(`DERIVED_DISCOVERY`) so a synthesized list can never pass as a genuine
runner listing. Tests never execute adb: they inject a fake adb script or
use `--print-command`.

## Worked examples against the real host artifacts

* `/tmp/readaloud-d01-bound.REfgoAfw` — the coordinator's completed same-run
  collection (v2 stamped captures, frozen tree `git:a1808514…`, real APK
  digests, manifests with launch digests and exit receipts). All three
  serials bind end-to-end (467 advertised = 467 OK = 467 parsed identities
  each, all 60 D01 entry points / 75 slots discovered and passing). The
  gate is honestly RED on exactly one finding: emulator-5556's timeout —
  its exit receipt records `1` (`RUN_EXIT_NONZERO`; the one failed testcase
  is a non-D01 slot, counted in `unmappedReported`). 5554 and 5558 are
  clean.* `/tmp/readaloud-d01-checker-r13-integrated` (three serials of archived
  results, 467 testcases each) reconciles against the real committed
  inventory **red, honestly**: no frozen tree/APK identity
  (`STALE_TREE`, `APK_UNFROZEN`), no contemporaneous discovery capture
  (`UNRECORDED_DISCOVERY` ×3), no results manifest
  (`UNRECORDED_MANIFEST` ×3) — archived results are not bindable evidence.
* `/tmp/readaloud-d01-real-discovery` (three genuine raw listings, each
  parsing to exactly the 467 identities of the corresponding r13 XML, with
  a complete `OK (467 tests)` trailer, plus the frozen APK digests and
  revisions of that listing run) is used as a **format regression through
  the fake-adb recorder path**: the parser reads all 467 identities back
  with an empty completeness check. Those listings are LATER than the r13
  results; because no coordinator manifest binds them to the same run, the
  gate still refuses the pairing — exactly the shared-identity property
  this tool exists to enforce.

## Capture schema compatibility

The parser is agnostic to the capture's declared format line and tolerates
extra header keys, so older captures parse — but identity is enforced
fail-closed: a capture without the full v2 stamp (`run-id`, `serial`,
`tree`, `apk-app`, `apk-test`, `test-package`, `runner`) is
`CAPTURE_UNBOUND` and binds nothing. That is the honest limit of
compatibility: an unstamped or v1-stamped capture cannot prove which run,
tree or APK it came from, and no code path treats it as same-run evidence.

## Limits (stated, not hidden)

* **Bounded to D01**: only `families/d01.json` (default `--families`) is
  loaded; other packages' results are counted as `unmappedReported`, never
  flagged. Non-D01 activation windows are rejected outright.
* Slot-level (class#method) reconciliation only; assertion×locale×parameter
  evidence stays with `DiscoveryInventoryChecker`.
* The discovery list proves runnability of the installed test APK, not
  execution; execution comes only from manifested `TEST-*.xml` results.
* The tool binds identity by coordinator assertion + digests, not by
  wall-clock: a TRUSTED coordinator could pair non-contemporaneous
  artifacts that it deliberately (falsely) manifests together. The
  manifests therefore must be produced by the same trusted driver that
  froze the candidate identity; this checker makes accidental or
  retroactive stamping impossible from its own side, and surfaces every
  binding it accepted in the digest.
* Open slots without an inferable entry point (all 13 in the committed
  inventory) cannot be watched and are reported as unmappable — the
  rejection claim covers only explicitly mappable open slots.
* The recorder runs the external `adb` command only when invoked for real;
  `--print-command` and the fake-adb tests are the device-free paths.
* Multi-serial contexts reconcile the full activated set **per serial**
  (matching the per-device rerun discipline in `AGENTS.md`).
