# Discovery single-release E2E inventory (D01)

Machine-readable expansion of the 78-family acceptance register for the
discovery single-release work, per the implementation plan's coverage
enforcement rules. This slice owns the inventory, the offline checker and
their targeted JVM tests. **No app behavior changes and no execution are
claimed by this slice** — every case that has not run is recorded with
`result: "open"`.

## Sources (pinned)

| Source | SHA-256 |
|---|---|
| `DISCOVERY_SINGLE_RELEASE.md` (design) | `86c80854faeda78e19638560427daa62ae47280419d531c0773fbed6e693b873` |
| `wireframes/discovery-single-release.html` (walkthrough) | `1f478a67ae5c62d413813893fdedd70c26cb7b3209a4ba643fb12e972a9e9dad` |
| `DISCOVERY_SINGLE_RELEASE_PLAN.md` (plan) | `fd6a5364ec62d96b2d26d478ebf0c3d02ba2dc425c4b94f068094ee62627ccc4` (recorded, not pinned by the plan) |
| `DISCOVERY_SINGLE_RELEASE_E2E.md` (register) | `6b48fac9f66e753a9eb969d111bf6a2afadf40ee7c422bb084c40fdecf92b450` (recorded, not pinned by the plan) |

The design and walkthrough hashes match the pins in the plan. A design or
walkthrough change invalidates the anchors and forces a new inventory review.

## Files

- `inventory.json` — metadata (baseline revision, tree binding, status
  vocabulary) and the index of family files.
- `design-anchors.json` — stable anchor IDs for design paragraphs, plan
  obligations, release checkpoints and all 78 register rows.
- `obligations.json` — **source-derived coverage census**, deliberately kept
  outside the family files: required variant dimensions per family, required
  per-case parameter variants (e.g. every MigrationChainTest version for
  D01.1.c3), Cartesian products (D05.3 Kindle/Audible × ten regions = twenty
  parameter instances; D15.2 16 configurations × 3 targets = 48), per-variant
  activation from the register's activation schedule (e.g. D02.6.c1 routes
  activate at D02/D03/D05/D06/D07, per import adapter), required
  variant-specific offer oracles (D04.5.c3's unrestricted run must prove the
  primary offer CHANGES), **element and case ID floors** for all 78 families
  (deleting a control or its sole case fails `OBLIGATION_ELEMENT` /
  `OBLIGATION_CASE` even when remaining records stay reciprocal), and the
  families that must carry a walkthrough mapping.
- `walkthrough-manifest.json` — the 16 walkthrough screens, renderer
  functions, variant dimensions (8 templates, 5 import formats, 10 Amazon
  regions, providers, scores, languages, 9 data scenarios, …) and mock
  actions, extracted from the walkthrough HTML. Each illustrative `demo`
  occurrence is enumerated individually (`demo:book-play`, `demo:sync-export`,
  …) so one family's resolution of the shared handler cannot satisfy the
  checker while another occurrence has no mapping.
- `android-test-entry-points.json` — snapshot of the actual Android test
  entry points (class + `@Test` method) that grounded cases reference. The
  checker also re-scans the live `src/androidTest` and `src/test` trees and
  requires a runnable `@Test` method: removing the annotation or adding
  `@Ignore` fails the gate even when the `fun` declaration survives.
- `families/d01.json` … `families/d15.json` — one file per work package.
  `d01.json` is fully expanded (this slice); the others carry the register
  outcomes, elements, walkthrough mappings, open cases (explicitly not run)
  and baseline adjacency to existing entry points. Grounded cases claim only
  what their tests actually verify today — adapter-boundary and
  single-WorkManager-instance claims are labelled as such, and the stronger
  harness capabilities (transport-level request ledger, persistent
  scheduling, Media3-level wrong-recording detection, controlled-server
  failure observation) are separate open cases.

## Status and result vocabulary

- Case `status`: `open` (recorded, not runnable yet — owning package not
  implemented) or `grounded` (a real, currently existing Android test entry
  point exercises the required outcome's current scope, and only that scope:
  what the test actually asserts today is stated in the case title).
- Case/parameter `result`: `open | grounded | pass | fail | skipped |
  ignored | flaky`. A green case needs a *passing* evidence record for every
  required assertion × locale × parameter instance. Evidence uses a small
  strict typed schema — `expectedOutcome`, `observedOutcome`, `nodeId`,
  `nodeState`, `run`, `device`, `capture.digest` and `tree` must all be real
  JSON strings (null/number/blank rejected); **a pass requires
  `observedOutcome == expectedOutcome`**; the expected outcome must be the
  **whole trusted outcome** of the slot — exactly one of the bound variant's
  declared oracle values, or one of the case's declared expected outcomes
  (fragments and invented sentences rejected); the record must carry the
  **exact frozen candidate-tree digest**; a green case may not carry
  unresolved parameter instances; failed results need a defect record;
  `skipped/ignored/flaky` never close a case. The shipped inventory contains
  no `pass`/`fail` results at all.

## Checker

`org.readaloud.app.testing.discoverye2e.DiscoveryInventoryChecker` (JVM only,
no device). Loads the JSON, verifies referential integrity including
reciprocal element↔case mappings, grounding against the live test trees and
snapshot, variant coverage against the obligation census, evidence binding
and per-occurrence mock resolution. `DiscoveryInventoryCheckerTest` runs the
clean pass plus the required mutations — missing mapping, missing parameter
result, green result without evidence, one record removed from otherwise
complete evidence (fixture proven green first), failed evidence,
wrong-variant evidence, missing-locale evidence, unresolved parameter behind
green, green slot with an empty assertion set, unsupported pass comparison,
null/blank observations, missing tree binding, fragment expected outcome,
test-reference swap, shared-artifact run mismatch, duplicate ID, missing
variant, ignored-only result, unresolved grounding, annotation removal and
`@Ignore` above trivia / qualified and multiline `@Ignore` / commented-out
test / aliased `@Ignore` / ignored class (all sandboxed), stale evidence,
unresolved mock, orphan case, reciprocal-mapping break, complete-mapping
deletion, required-element plus sole-case deletion, required-parameter
deletion, walkthrough obligation and activation mismatch — each must produce
its finding code.

Run: `./gradlew testDebugUnitTest --tests "org.readaloud.app.testing.discoverye2e.*"`
