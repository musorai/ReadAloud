# AGENTS.md — notes for AI sessions working on ReadAloud

ReadAloud is an Android audiobook app (Kotlin, Jetpack Compose, Hilt, Room,
Media3/ExoPlayer, Retrofit/OkHttp, Coil). minSdk 29, JDK 17. Multiple
catalogue sources federate behind one router: LibriVox, Internet Archive,
akniga.org, Knigavuhe, Yandex Books, libro.fm, Litres, plus the user's own
Audiobookshelf server. `README.md` is the product overview; this file is the
working guide.

## Build / test / release

```bash
./gradlew assembleDebug              # debug APK (applicationId .debug suffix)
./gradlew testDebugUnitTest          # the full JVM suite - run before every commit
./gradlew lintDebug                  # zero lint errors; there is no lint baseline
./gradlew assembleRelease            # signed release (needs the release key, see below)
adb install -r app/build/outputs/apk/release/app-release.apk
```

- **Zero tolerance to test failures.** `testDebugUnitTest` and
  `connectedDebugAndroidTest` must be FULLY green before any commit outside
  the Discovery plan is considered done — including tests that failed BEFORE your change. A
  pre-existing failure is still a failure: fix it or get an explicit owner
  decision to skip it with a written reason. Never ship "the same failures as
  the baseline" and never record a failure as an acceptable baseline.
- **Discovery plan exception.** For the single-release Discovery work,
  run a build and focused tests for working commits. Before feature merge,
  run the full JVM suite and connected suite on one representative emulator,
  plus any platform-specific checks required by the change. Run full suites
  on API 29 and a current API for the release candidate. Resolve failures at
  the applicable gate. Follow
  `../readaloud-internal-docs/DISCOVERY_RECOMMENDATIONS_IMPLEMENTATION_PLAN.md`
  for evidence tied to data migration, privacy, workers, or playback.
- **Run instrumented suites SEQUENTIALLY per device.** Two AVDs
  (`emulator-5554/5556`) executing the full suite concurrently on one host
  produce one load-dependent UI timeout per full run — a DIFFERENT heavy
  network test each time (verified: per-device reruns pass 462/462 green).
  Before declaring an instrumented failure: (1) rerun the failing test solo,
  (2) rerun the full suite per device with `ANDROID_SERIAL=<device>`. A test
  that fails under parallel load but passes solo is a contention artifact —
  note it and keep the per-device green runs as the evidence. Always rerun the
  failing test solo first, then the full suite per device, sequentially:

  ```bash
  ANDROID_SERIAL=emulator-5556 ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=<failing.Class>
  ANDROID_SERIAL=emulator-5556 ./gradlew connectedDebugAndroidTest
  ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest
  ```

- **Future Phase 2.4 — not implemented:** when standard/neural flavors are
  added later, their `connectedDebugAndroidTest` wrapper must run
  `connectedStandardDebugAndroidTest` then `connectedNeuralDebugAndroidTest`
  sequentially. Those flavors and wrapper do not exist in the current build.

- Signing: the release key + its four properties live in `local.properties`
  (`release.storeFile/storePassword/keyAlias/keyPassword`, never committed;
  the keystore is backed up off-machine). The published certificate is pinned
  — releases must keep cert SHA-256 `20f75ba9…` or existing users cannot
  update. Never sign a release with the debug keystore (`~/.android` gets
  regenerated and has ALREADY changed cert once — the old cert is gone).
- Instrumented (E2E) tests need a device/emulator; two AVDs usually run
  (`emulator-5554/5556`). `docs/e2e-testing.md` is the test guide, control
  matrix and release checklist. The mandatory pre-publish step is a runtime
  smoke of the exact release APK: install → launch → `adb logcat -b crash -d`
  empty → walk Home/Settings.
- Emulator recipes: `adb shell cmd uimode night yes` (dark screenshots);
  UI drives via `uiautomator dump` + `input tap` on parsed bounds.
- Releases: merge all release changes, including the
  `versionCode`/`versionName` bump, into `main` and push `main` first.
  Build and smoke-test the signed APK from the exact release commit in a
  clean checkout. Before tagging or publishing, confirm that GitHub's
  `main` contains that commit:
  `git fetch origin refs/heads/main && git merge-base --is-ancestor HEAD FETCH_HEAD`.
  Tag that commit `vX.Y.Z` and publish the tested APK with release notes.

## Architecture and per-source contracts

MVVM + repository. Each catalogue source is a `BookSource` enum value with a
`BookRepository` delegate behind `BookRepositoryRouter`, a
`SourceCapabilityRegistry` entry (declared honestly — an unsupported filter
is never simulated), a `DiscoveryScope.OPT_IN_SOURCES` membership for
commercial/scraped sources (off by default), and per-source download/copy
behaviour. `DESIGN.md`-level provider contracts moved out of the repo (see
"Internal docs" below) — the authoritative contracts now live in the code's
KDoc: every class named below carries its provider's rules.

Adding or touching a source means ALL of these (the compiler catches the
first group, never the second):

- `BookSource` enum (appended last — entry order drives fan-out),
  `BookRepositoryRouter` (when + constructor), `SourceCapabilityRegistry`,
  `DiscoveryScope`, the five label `when`s in
  SearchDialogs/FollowingScreen/SavedSearchesScreen/DiscoveryBookViewModel/
  DiscoveryBookScreen (the discovery sites resolve the shared `sourceLabelRes`),
  `UpdateScanner.addedAtPrecision`, `EntitySearchRepositoryImpl` (+ its
  uncovered `genreSuggestions` fallback), `DetailErrorKind` **and the
  explicit screen mapping** (the screen has an `else` arm — new kinds are
  silently misc labelled without it), Settings toggle row + account
  accordion, strings in BOTH locales, `BookRepositoryRouterTest` (a stub per
  constructor slot), R8 keeps for new DTOs in `app/proguard-rules.pro`.
- **Future instance/privacy checklist (Phase 1A, not yet implemented):**
  replace `isPrivateSource`/ABS-only branches with `SourcePrivacy` in offline
  partitions, enrichment, ratings, My Books, saved searches and portability;
  key cursors, caches, outcomes and update baselines by `SourceTarget`; gate
  remote sources on an enabled instance rather than `absUrl`; and scope every
  API/media/download credential through `ServerAuthRegistry`, stripping it on
  authority changes. Never infer `SourcePage.fullPage` from a filtered list.
- Entitlement-bearing sources (Litres/libro.fm/Yandex): the tier is
  recomputed on EVERY detail load and never persisted; a per-source
  playability predicate gates play/download/copy (see `LitresPlayback`,
  `LibroFmPlayback`); download entry points re-verify; copy runs a
  marker-first ordering (UPLOAD_SENT/FAILED_PENDING_SCAN rows poll-only,
  never overwritten); failures carry failure KINDS, not generic errors.
- Cache rules: anonymous/pre-entitlement loads write metadata only
  (`BookCache.cacheMetadataOnly`) and never return the read-back verbatim;
  rating/review fields are not Room-persisted — overlay the fresh values
  after every cache read (the Yandex overlay precedent).
- Search pagination: `SourcePage.fullPage` is the RAW source page's own
  verdict (never `books.size >= pageSize`); text-edition contamination and
  over-fetch budgets are per-source contracts (Litres: 4 raw pages/call,
  offset = the numeric continuation verbatim).
- Saved vs position bookmark: the Library **Saved** filter reads the
  `books.is_bookmarked` column and keeps backup kind `bookmark`; the reader position
  ribbon's `reader.bookmark.toggle` writes an `annotations` row of kind
  `BOOKMARK`. They are separate behaviors and storage contracts.
- Privacy: the anonymous HTTP client is structurally cookie-free; session
  credentials are scoped to their own host family and stripped on
  cross-authority redirects; failures from protection edges degrade to the
  per-source unavailability ladder — never a crash, never bypassed.

## Licensing and source offers

- Original ReadAloud client/S1/S2 files are `AGPL-3.0-only`, copyright
  `2026 Yury Yudin`. The sole-holder consent and D1 lock are recorded in
  `LICENSING_DECISION.md`; never substitute an `-or-later` or split-client
  grant. New original files carry their own SPDX header. The reviewed T23
  batch applies legacy headers only at C-final, without changing other bytes.
- Never relicense or strip an upstream header. Lirelle and Absorb ports stay
  `GPL-3.0-or-later` with their copyright and dated modification notices.
  Preserve `LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt` verbatim and extend the
  same section 7 permission project-wide to recipients of ReadAloud
  modifications. Keep MIT/BSD/OFL/Apache/PDFium notices and font RFNs intact.
  BookOrbit code and `ADDITIONAL_TERMS.md` are never copied: integrations are
  clean-room and non-affiliated. Record every actual vendored pin/hash and port
  in `VENDORED_SOURCES.md`; planned entries are not bundled-component claims.
- About and every future network-service page (including login/pair) link the
  exact release archive
  `https://github.com/musorai/ReadAloud/releases/download/<tag>/readaloud-<tag>-source.tar.gz`,
  where `<tag>` = `v<versionName>` exactly once per path component. Never use a
  mutable branch/repository URL. Dirty/non-tag server builds must mark
  `sourceIsExactRelease = false` and publish their modified source. Release
  archives contain no secrets or signing keys.
- Run `python3 tools/license_texts.py --check` after changing the grant,
  provenance registry, or cached license texts. It is offline and hash-pinned;
  never “fix” a mismatch by editing an official text.

## Internal docs are NOT in this repo

Provider designs, investigations and implementation plans live outside the
repo at `../readaloud-internal-docs/` (this machine). Do not re-commit them;
do not block work on reading them — the code KDocs + this file carry the
load-bearing contracts. `docs/` keeps only: `akniga-token-flow.md`
(akniga playback flow), `e2e-testing.md` (test guide + release checklist),
`logo.png`, `screenshots/`.

## Secrets and accounts

- `.env` one level above the repo holds test-account credentials
  (LIBROFM_*, LITRES_*). Read at runtime; never print, never commit, never
  put in argv. The Litres edge rejects scripted logins — use the real
  WebView (the harvest flow in `LitresAuthManager`), not HTTP.
- Release keystore: `~/.readaloud/readaloud-release.keystore`, passwords in
  `local.properties`. Never print them; never copy the keystore into the repo.
