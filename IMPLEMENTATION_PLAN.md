# ReadAloud - Implementation Plan

Detailed execution plan derived from `DESIGN.md`. Tasks are grouped into phases. Each phase ends with a working, testable state of the app. Within a phase, tasks are listed in dependency order.

> **Superseded sections (2026-12-07):** the unified catalogue work
> (`UNIFIED_DISCOVER_PLAN.md`, phases U1-U7, branch `feat/unified-discover`)
> replaces the source-first assumptions in the phase records below: the
> default-source setting, the per-source search routing and the single-source
> Home discovery are retired. Where a phase below describes those, read the
> "Unified Catalogue & Discover" section of `DESIGN.md` instead. The phase
> records remain accurate history for everything else (providers, playback,
> downloads, library, updates).

## Review remediation progress (2026-12-08)

The review remediation program (`REVIEW_REMEDIATION_PLAN.md`, packages
F0-F10) ran in four parallel lanes and merged into `fix/review-remediation`.
Status of the packages:

- **F0 DONE** - lint green, instrumented test infrastructure (Hilt test
  graph, WorkManager test rule), `catching` helper, live ABS verification
  against a 2.38.0 server with recorded fixtures.
- **F1 DONE** - persistence integrity: the cache merge rule (INSERT OR
  IGNORE + targeted updates, user-owned flags preserved), position saves
  that preserve the removal mark, migration chain test.
- **F2 DONE** - playback: PLAY_BOOK/STOP session commands granted per
  controller, single load job with generation guard, error policy with the
  fresh-URL recovery gate, position persistence on exit/STOP, the
  `ProgressReporter` seam.
- **F3 DONE** (incl. F3.5, F3.7, F3.12) - credentials available in any
  process, host matching, base64+URL filter encoding, `?expanded=1` tracks
  with the `audioFiles` fallback, single-flight 401 re-login with session
  generations, encrypted credential storage with a copy-then-delete
  migration, book-absolute progress reporting and the resume merge rule,
  ABS register tests on recorded fixtures.
- **F4 part 1 DONE** - download units with `.part` files and atomic rename,
  per-book lock, eviction, the F4.6 start-up reconciler (D2). **F4 part 2
  (copy to server, library state) is in flight.**
- **F5 DONE** - the `SourcePage` result contract across all repositories and
  the federation, akniga series parsing and session recovery, Knigavuhe
  validation honesty and pagination, per-site cookie jars.
- **F6 DONE** - IA pagination and multi-valued fields, language override,
  Solr escaping, release logging, the HTTP client topology (one bare base
  client, four derived clients), typed rate-limit errors.
- **F7 DONE** (F7.0-F7.11) - the search session (per-source cursors, landed
  query, stale results dropped), expanded-discovery consent, focus and dedupe
  rules, saved-search mapper, load-more with the viewport trigger, route
  argument encoding, the cancellation sweep in the touched files, and the
  register tests for the shelf list and the routes.
- **F8 DONE except F8.5** - digest schedule with the delivery marker,
  SeriesMerge/SeriesGaps, notification settings with the permission flow,
  scanner rework (per-source baselines, `scan_seen`, tracked works), work
  identity. **F8.5 (Continue Your Series re-derivation) is in flight.**
- **F9 DONE** (F9.1-F9.3) - backup rules excluding downloads, staging and
  secrets; release signing reading the pinned key (`local.properties` or
  `RELEASE_*` environment variables, `assembleRelease` fails without it);
  search-cache pruning from the periodic scan (D8).
- **F10 IN PROGRESS** - the control matrix now points at existing tests or
  says uncovered/retired with reasons (F10.1); README offline playback,
  DESIGN updates and this status block (F10.2). Remaining: release work
  (version bump, signed release, release notes) and the live register.

## Multilingual catalogue progress (2026-12-06)

Branch `phase-10-multilingual`. The expansion is being built in the settled
order (v0.0.13 hotfix, Phase 10 foundation, Internet Archive track, then the
discovery phases). Status:

- **v0.0.13 RELEASED** - the two confirmed ABS defect fixes (search envelope,
  sort direction), smoke-tested on the release APK and published.
- **Phase 10: DONE** incl. 10.7 (ABS reuse surface: personalized shelves,
  series list, filterdata, items-in-progress, entity-grouped search parsed
  against recorded live fixtures; `AbsMetadata` carries series links, raw
  language code, narrators). Delivered: 10.1 defect fixes, 10.2 model fields,
  10.3 migration 2->3, 10.4 capabilities, 10.5 language setting + filtering,
  10.6 LibriVox multilingual surfacing.
- **Phase 14 Internet Archive track: DONE** (14.1 eligibility manifest, 14.2
  provider, 14.3 registration). 14.4 Wikimedia is the optional supplement,
  deferred.
- **Phase 11 Home shelves: CORE DONE** - lane-based Home, shared BookCard,
  mini-player on Home, hero removed, cold-start fallback, Continue Listening +
  Recently Available lanes. Deferred within the phase (they populate with later
  phases): Explore Genres lane, shelf show/hide/reorder preferences, See-all
  destinations.
- **Phase 12: DONE** - follows (detail toggles + management screen), saved
  searches (save from the search field, Library management: run/pin/rename/
  delete), entity search (grouped chips over the ABS envelope, per-source
  failure isolation, cancellable debounce job), entity pages (author/series/
  narrator/genre via the server's own filter vocabulary, provider-scoped
  follow). Migration 3->4 shipped with it. Remaining: pinned saved searches
  rendering as Home shelves (lands with the Phase 11 shelf-preferences
  increment).
- **Phase 13: DONE (core)** - migration 4->5 (series, series_books,
  work_states) plus 5->6 (books.series_id), RoomSeriesRepository, ABS series
  mapping, series entity pages with verbatim sequence labels, series detail
  page (order, per-recording completion, provider-scoped follow, reversible
  read-elsewhere mark, Find Book solely for whole-number-evidenced gaps via
  SeriesGaps), and the Continue Your Series shelf (ContinueSeriesPlanner:
  one eligible next instalment per followed series, current-book
  suppression, explicit reversible skip with snackbar undo). Deferred with
  reasons in docs/e2e-testing.md: preferred-language edition selection,
  offline shelf caching, progress-denominator labelling.
- **Phase 15: DONE (core)** - pure RecommendationEngine (grounded reasons
  from follows/languages, provider-scoped matching, suppression of
  current/completed/dismissed, workKey-vs-recording dedupe with no
  title/author merge, diversity caps) + the Recommended lane with
  "Not interested" dismiss and snackbar undo. Your Updates: migration 6->7
  (update_events, deterministic ids), UpdateScanner (first-scan flood
  suppression via baseline, post-baseline emission, idempotent rescans),
  12h WorkManager scan scheduled from Application, and the in-app feed
  (reasons, mark-all-seen, dismiss, tap-to-open). Deferred: digest opt-in
  and per-type notification controls; New From Your Favourites shelf.
- **Phase 16: Task 16.1 DONE** - opt-in enrichment (default off; no request
  while disabled), Open Library lookup with exact-match linking, ambiguous
  matches unlinked, provenance-cached results, query privacy (title/author
  only), migration 7->8. Tasks 16.2 (workKey linkage) and 16.3 (detail UI)
  remain, marked pending in the matrix.
- **Phase 11: COMPLETE** - shelf show/hide/reorder preferences (settings
  section, DEFAULT_SHELF_ORDER, hiding removes lanes but never data) and the
  See-all destination for the paginated Recently Available lane (non-
  paginated lanes deliberately offer none, stated by test).
- **Phase 15: COMPLETE** - notifications shipped as opt-in master switch +
  per-type mutes (notifications only; the feed keeps every event) + off/
  daily/weekly digest cadence with a single synced periodic job. Settled
  planner discretion (design doc section 10): the "New From Your Favourites"
  shelf is NOT a separate lane - the Recommended lane subsumes it, since its
  reason labels show exactly which follow produced each item and it reads the
  same new-releases pool. A near-duplicate lane would be redundant UI, not
  new signal.
- **Checkpoint 2026-12-06 (final):** full instrumented suite 146/146 green
  (the one playPauseAndSpeed failure traced to stuck emulator audio focus,
  cleared by reboot - not a code regression); unit suite green; branch
  pushed. Phases 10-16 cores and the Phase 11/15 completions are done.
  Optional remainder: 14.4 Wikimedia Commons provider.

Checkpoint 2026-12-06 (late): unit suite 104 green; full instrumented suite
112 tests with the single known load flake (playPauseAndSpeed, green in
isolation). Branch pushed to origin (`phase-10-multilingual`). ABS filter
syntax verified live: `filter=authors.<id>` / `series.<id>` /
`narrators.<name>` / `genres.<genre>` (bracket syntax crashes the server,
never send it).

Verification at this checkpoint: 89 unit tests green; instrumented suite green
across the affected classes (a full-suite run shows one load-related flake in
BookDaoTest that passes in isolation - the suite has known emulator-timing
flakiness under full load, e.g. the Media3 playback tests).

## Completion status (2026-12-05)

**Phases 0-5, 6.1, 6.2, 6.5, 7.1, 7.2: COMPLETE.** All committed; verified by:
- Unit tests (JVM): green, including LibriVox mapper + akniga crypto/scraper tests against recorded live fixtures
- Instrumented suite: **49/49 green** on emulator (13 DAO, 27 E2E UI, 4 playback integration against the real Media3 service)
- Release build: green incl. R8 + lintVital (APK unsigned; needs your keystore)

**Remaining (require a human or a device you control):**
- Task 6.3 performance pass: no profiling run yet (cold-start timing, scroll jank) - do on a real mid-range device
- Task 6.4 accessibility: content descriptions are in; TalkBack walkthrough not yet performed
- Task 6.5 signing: release keystore setup (keys must stay out of the repo)
- Manual-only register in docs/e2e-testing.md: real headset buttons, lock screen controls, notification tap-through, phone-call audio focus, download resume over flaky network
- Live akniga token-flow re-verification before each release (fixtures are historical; the site can rotate keys)

---

## Phase 8: Navigation Redesign (settled 2026-12-05, implemented - release verification in progress)

**Implementation status (2026-12-05):** Tasks 8.1-8.6 implemented. Debug-variant
suite green (the first run's single failure was a test-side text-duplication
issue, fixed with a mini-player title test tag). Both navigation regression tests
pass - the dead-tap and stale-screen bugs are gone.

Release-variant automated testing was investigated and abandoned: AGP minifies
the test APK when testBuildType=release, its R8 reads only dependency consumer
rules (no project hook for keep rules), and R8 full mode strips Hilt's
reflectively-loaded test infrastructure (HiltTestApplication loses its
GeneratedComponentManager interface; AutoValue references another instance).
The test APK is a harness - minifying it is risk without benefit. Release
safety is verified instead by: auto-signed release APK (guarded debug-keystore
signing config) + mandatory manual smoke test of the exact minified artifact
(procedure in docs/e2e-testing.md) + app keep rules + the debug suite for logic.

### Motivation - reproduced bugs in the current nav

1. **Search tab from book detail: dead tap.** The detail stays. Navigation Compose's
   `launchSingleTop` makes navigating to a route already on the stack a complete no-op;
   the `popUpTo` never executes. Library (not the start destination) works, Search
   (start destination) does not.
2. **Search tab from Settings: resurrects a stale screen.** Tapping Search from settings
   displayed a book detail opened steps earlier - the `saveState`/`restoreState`
   interactions resurrect wrong destinations.
3. **Root cause:** the bottom-bar pattern `popUpTo(start){saveState=true}` +
   `launchSingleTop` + `restoreState` is unreliable in Navigation Compose 2.10. Tab
   navigation must be rebuilt on reliable semantics, not patched.

### Settled design decisions (user-confirmed)

| Decision | Choice |
|---|---|
| Bottom bar | **Home / Search / Library** (3 tabs). Downloads management folds into Library |
| Home content | **Hero card + Continue listening list + New releases** |
| Mini-player | **Yes** - persistent slim bar above the bottom tabs |
| Bottom bar visibility | **Hidden on the full player only** (immersive, own back arrow); visible on Home/Search/Library/detail |
| Tab behavior | Tapping a tab **always lands on that tab's root**; tapping the current tab pops to its root |
| Settings | **Full-screen flow**: gear icon in every tab's top bar, back arrow, no bottom bar; not a peer of the tabs |
| Library "All" tab | **Everything touched**: bookmarks + partially played + downloaded, deduped, with badges |
| Library "Downloaded" tab | On-device books + storage bar + progress/cancel/delete/pin (old Downloads screen) |
| Continue-listening membership | Books with a saved position, **excluding near-the-end** (position within 30s of duration; unknown duration counts as unfinished); most recent first; auto-drop when finished |

### Screens

**Home (new tab, start destination):**
- Hero card for the current/last-played book (most recent PlaybackPosition): cover,
  title/author, chapter label, seek slider with times, skip back/forward (settings
  interval), large play/pause, speed chip, chapters button. Tapping the card body or
  chapters opens the full player. Empty state: "Nothing playing" prompt + browse shortcut.
- **Continue listening** list: rows with cover, title, chapter, progress bar, resume
  button. Membership per the table above.
- **New releases** section: preferred source's `getNewReleases` (settings AUTO resolves
  by locale); tap opens detail.

**Mini-player:**
- Slim bar above the bottom tabs. Visible when a book is loaded (active PlaybackState or
  recent position) AND the current screen is neither the player nor Home (Home's hero
  shows the same book; the player IS the expanded mini-player).
- Content: cover thumb, title + chapter, play/pause button, thin progress line along the
  bar's bottom edge. Tap anywhere but play/pause opens the full player.
- State source: the same PlaybackState flow the player screen uses (single source of truth).

**Player (changed):**
- Bottom bar and mini-player hidden. Explicit back arrow added to the player's top bar
  (currently only the system back gesture exists).

**Search / detail:** unchanged flows, but pushed on top of reliable tab roots.

**Settings (changed):** full-screen flow, back arrow, no bottom bar, gear icon remains
in every tab's top bar.

### Tasks

#### Task 8.1 - Navigation core rebuild (2-3d)
- Rebuild bottom-level navigation: three tab destinations + pushed detail/player/settings
  flows. Tab switch semantics: pop to the target tab's root (nested per-tab graphs or an
  equivalent that preserves per-tab state - search query, scroll - without the
  saveState/restoreState flag games).
- **Regression tests first:** reproduce both reported bugs as failing E2E tests
  (Search-from-detail dead tap; Search-from-settings stale resurrection), then make them
  pass. Add a tab-state-preservation test (type a query, switch tabs, come back).
- Remove the Downloads route from the bottom bar; redirect old routes.

#### Task 8.2 - Home tab (2d)
- Hero card wired to PlaybackService (play/pause, seek, skip, speed via the same
  MediaController path the player uses).
- Continue-listening query: new DAO method joining books + positions + chapters,
  excluding near-end positions (duration - 30s threshold; unknown duration = include).
- New-releases section reusing BookRepository.getNewReleases.
- Empty states for all three sections.

#### Task 8.3 - Mini-player (1d)
- Slim bar composable above the bottom tabs in the app shell; visibility rules per
  settled design; progress line driven by the PlaybackState flow.

#### Task 8.4 - Player + settings flow changes (0.5d)
- Player: hide bar/mini-player, add back arrow. Settings: hide bar, add back arrow.

#### Task 8.5 - Library redesign (1d)
- All tab: merged everything-touched list (bookmarks + positions + downloads) with
  badges and progress. Downloaded tab: old Downloads screen content.

#### Task 8.6 - Tests, docs, release (1d)
- E2E for: nav regressions, Home hero/continue/new-releases, mini-player
  visibility + tap-to-expand, Library merge, Settings flow. Control matrix update.
- DESIGN.md navigation section rewrite. Release as 0.0.6.

**Phase 8 total: ~8 days.** Order: 8.1 first (everything builds on reliable nav),
then 8.2-8.5, then 8.6.

### Risks

1. **Nested-graph state preservation quirks** - Navigation Compose's state handling is
   what broke this time. Mitigation: regression tests written before the rebuild; prefer
   the simplest mechanism that passes them (nested graphs vs explicit pop semantics).
2. **Mini-player/player state drift** - both read the PlaybackState flow; single source
   of truth, no separate state copies.
3. **Hero card vs full player duplication** - hero is a compact summary (seek/skip/
   play/speed); the full player keeps chapters, download, and error states. No control
   exists in exactly one place that users would miss.

**Revision history:**
- v5 (2026-12-05): Phase 5 implemented. akniga.org flow fully reverse-engineered and verified live; full documentation in docs/akniga-token-flow.md. Key corrections vs the original research: (1) ajax endpoints require a `security_ls_key` form parameter (from the page's LIVESTREET_SECURITY_KEY) plus Origin/Sec-Fetch headers - without them: "Hacking attemp!" or nginx 403; (2) `/ajax/b/{id}` with `hls=false` returns the MP3 transport in a `res` field; (3) audio is ONE MP3 per book with chapters as time offsets (`time_from_start`/`time_finish` in items), not per-file URLs; (4) the `res` blob is AES-256-CBC encrypted (CryptoJS EvpKDF/MD5 chain over a passphrase from the obfuscated player JS) - decrypted URLs verified streaming via HTTP 206; (5) search result cards DO contain plain book hrefs (the earlier "JS-driven only" claim was wrong).
- v4 (2026-12-05): LibriVox API facts corrected from direct live probes during Phase 2 implementation. The v2 claim that `any=` is the working search parameter was wrong - `any=` does not exist and is silently ignored (returns the default book list). The real search mechanism is `title=^{prefix}` anchored prefix search (works, case-insensitive, requires %5E URL encoding). `genre=` is partially broken (some values 500, some work). Empty results return HTTP 404 with an error JSON body. Full corrected facts in the Phase 2 section.
- v3 (2026-12-05): Added end-to-end test coverage. New Task 1.5 (E2E test infrastructure) and Phase 7 (control-by-control E2E matrix). The previous "no UI automation for MVP" decision is reversed - every user-facing control now has an automated test.
- v2 (2026-12-05): Revised after adversarial review. Live API probes against LibriVox and akniga.org changed the search parameter strategy (Task 2.1/2.6), foreground service permissions were missing entirely (Task 3.1), WorkManager's 10-minute cap forced a per-chapter download design (Task 4.1), and a settings screen task was added (Task 4.5). LibriVox API behavior documented from live probes on 2026-12-05.

## Guiding Decisions

- **LibriVox first.** It has an official API, so we get an end-to-end vertical slice (search, play, download) before touching the harder akniga.org integration.
- **Vertical slices over horizontal layers.** Each phase produces something runnable on a device. No phase is "build all the data layer, then all the UI" - we build thin slices through every layer.
- **akniga.org last.** Its token-gated audio flow is the riskiest part. Everything before it is stable ground.
- **Test as we go.** Unit tests accompany each data-layer component. UI smoke tests at phase boundaries.
- **Estimates** are per-task, assuming one developer working part-time.

---

## Phase 0: Project Scaffolding

Goal: a compilable, installable app with an empty home screen, DI wired, and build conventions in place.

### Task 0.1 - Create the Android project (0.5d)
- New project in Android Studio, Empty Compose Activity template
- Kotlin DSL for Gradle (`build.gradle.kts`)
- `minSdk = 29`, `compileSdk = 36`, `targetSdk = 36`
  - Rationale: latest Media3 (1.11.x) requires compileSdk 36; targetSdk 34 is below current Google Play submission requirements, so target 36 now even if distribution is sideload-only
- Version catalog (`gradle/libs.versions.toml`) for all dependency versions
- Package name: decide and fix (e.g. `org.readaloud.app` or personal namespace)

**Acceptance:** app builds, installs, shows default template screen.

### Task 0.2 - Module and package structure (0.25d)
- Single-module app initially (multi-module is premature for this size)
- Create packages: `data/local`, `data/remote`, `data/repository`, `domain/model`, `domain/repository`, `domain/usecase`, `ui/theme`, `ui/navigation`, `ui/screens`, `ui/components`, `ui/settings`, `service`, `di`
- Add ProGuard/R8 rules file skeleton

**Acceptance:** structure committed, project still builds.

### Task 0.3 - Dependency setup (0.5d)
Add to version catalog and app module (versions per DESIGN.md, resolved against current stable at setup time):
- Compose BOM, Material 3, navigation-compose, activity-compose, lifecycle
- Hilt (with KSP instead of kapt - faster builds)
- Retrofit, OkHttp (+ logging interceptor, + kotlinx-serialization converter)
- Room (+ KSP)
- Media3 1.11.x (exoplayer, session, ui, media)
- Coil-compose
- WorkManager
- DataStore preferences
- Jsoup (for akniga.org HTML parsing)
- kotlinx-coroutines, kotlinx-serialization

**Acceptance:** project builds with all dependencies resolved.

### Task 0.4 - Hilt wiring (0.25d)
- `ReadAloudApplication : Application` annotated `@HiltAndroidApp`
- `di/AppModule` with placeholder bindings (OkHttp, Retrofit, Room database)
- Main activity annotated `@AndroidEntryPoint`

**Acceptance:** app launches with Hilt graph validated at startup.

### Task 0.5 - Material 3 theme foundation (0.5d)
- `ui/theme/` with Color, Type, Theme composables (Material 3)
- Dynamic color enabled (Android 12+), fallback static palette for older devices
- Light and dark themes, following system setting
- Typography scale with Cyrillic-safe font defaults

**Acceptance:** app renders themed placeholder screen in both light and dark mode.

### Task 0.6 - Navigation skeleton (0.5d)
- `Screen` sealed class per DESIGN.md
- NavHost with bottom navigation bar: Search / Library / Downloads
- Settings screen reachable via toolbar icon on every top-level screen (built in Task 4.5; placeholder route now)
- Three placeholder screens with correct top-level routes
- Edge-to-edge display setup

**Acceptance:** bottom nav switches between three empty screens, settings route opens, back button works.

**Phase 0 milestone: installable app shell with navigation, DI, theme. (~2.5d)**

---

## Phase 1: Domain Model and Local Storage

Goal: the unified book model, Room database, and DataStore settings, all with unit tests.

### Task 1.1 - Domain models (0.25d)
In `domain/model`:
- `Book` (sealed or open class with `source` discriminator): id, title, author, genre, coverUrl, description, source, duration
- `Chapter`: id, title, audioUrl, durationMs
- `BookSource` enum: `LIBRIVOX`, `AKNINGA`
- `BookDetails` = Book + chapters + description
- `SearchQuery`, `PlaybackState` data classes
- Mapper functions live next to each remote source's models (Phase 2/5), not here

**Acceptance:** models compile; no Android dependencies in `domain`.

### Task 1.2 - Room database (1d)
Entities per DESIGN.md:
- `BookEntity` (with `isBookmarked`, `lastPlayedAt`, `cachedAt`)
- `ChapterEntity` (FK to book, `isDownloaded`, local file path, `urlResolvedAt` for staleness tracking)
- `PlaybackPositionEntity` (bookId, positionMs, chapterId, updatedAt)
- `SearchCacheEntity` (query, source, resultsJson, cachedAt - for search result caching)
- `BookDao`, `ChapterDao`, `PlaybackPositionDao`, `SearchCacheDao` with coroutine + Flow queries
- `ReadAloudDatabase` with proper migration scaffolding from v1
- Converters for enums and timestamps

**Acceptance:** DAO unit tests pass against in-memory database (books CRUD, bookmark toggle, position save/load, search cache TTL).

### Task 1.3 - Repository interfaces (0.25d)
In `domain/repository`:
- `BookRepository` (search, details, bookmarks)
- `PlaybackRepository` (positions)
- `DownloadRepository` (enqueue download, delete, list, cache stats)
- `SettingsRepository` (preferred source, speed, skip interval, cache limit, auto-cleanup)

**Acceptance:** interfaces compile, consumed by placeholder fakes in tests.

### Task 1.4 - Settings with DataStore (0.5d)
- `SettingsRepository` implementation over DataStore preferences
- Settings: preferred source (default: derived from device language - ru device gets AKNINGA), playback speed, default skip interval, download cache limit (default 2 GB), auto-cleanup toggle
- Exposed as Flow for UI observation

**Acceptance:** settings persist across app restarts; unit tests pass.

### Task 1.5 - E2E test infrastructure (1d)
Foundation for Phase 7. Built once, used by every E2E test:
- **Test harness:** `AndroidJUnit4` + Hilt test modules + `createComposeRule`. Two injection levels:
  - **Fake repositories** (in-memory implementations of all `domain/repository` interfaces) for pure UI tests - fast, deterministic, no network
  - **MockWebServer** serving recorded API fixtures behind the real repositories - for full-stack tests that exercise parsing, caching, and mappers
- **Test tags convention:** every interactive control gets a `Modifier.testTag` (naming scheme `screen.control`, e.g. `search.sourceChip`, `player.playPause`, `player.speedSelector`). Enforced by review; the Phase 7 matrix lists the expected tags per control
- **Test audio assets:** short generated MP3 files (2-second tones, committed under `src/androidTest/assets/`) served by MockWebServer, so playback tests exercise the real ExoPlayer pipeline without network and without live-source dependencies
- **Media key helper:** `scripts/send-media-keys.sh` wrapper around `adb shell input keyevent` for KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_MEDIA_NEXT, KEYCODE_MEDIA_PREVIOUS, KEYCODE_MEDIA_FAST_FORWARD, KEYCODE_MEDIA_REWIND - used by notification/headset control tests
- **Emulator setup:** documented Gradle managed-device configuration so E2E runs are reproducible locally and in CI (API 34 image recommended)
- **CI wiring:** E2E suite runs on emulator in CI; live-API suites stay tagged and manual (see Testing Strategy)

**Acceptance:** one proof-of-concept E2E test per level passes on emulator (fake-repo UI test + MockWebServer full-stack test); a media keyevent script test toggles playback state.

**Phase 1 milestone: storage layer done and tested, E2E harness ready; app still runs with placeholders. (~3d)**

---

## Phase 2: LibriVox Integration

Goal: search LibriVox, see real results, open a book detail with chapters.

### API behavior verified by live probe (2026-12-05, corrected in v4)

These facts come from live requests to the LibriVox API and its documentation page (`librivox.org/api/info`, last updated 2026-09-26). They override older documentation AND the v2 review findings:

- **Top-level JSON key is `books`**, not `audiobooks` as older docs show
- **There is NO `any=` parameter.** Unknown parameters are silently ignored and the default book list is returned - this is what made `any=sherlock` "look like" it worked in the v2 review. Do not use it.
- **`title=^{prefix}` anchored prefix search is the real search mechanism.** Verified: `title=^Count` returns Count of Monte Cristo, Country of the Pointed Firs, Counterpane Fairy. Case-insensitive (`^count` behaves identically). Must be URL-encoded as `%5E`; a literal `^` in the URL yields an HTML error page.
- **`title={exact}` exact-match works** (e.g. `title=Count of Monte Cristo`).
- **`author={name}` works** (`author=Dumas` returns Dumas books; `author=^Dumas` too).
- **Search strategy:** merge `title=^{q}` and `author=^{q}` results, dedupe by id. Limitation: books with the keyword mid-title ("The Adventures of Sherlock Holmes" for "sherlock") are not found by prefix search. Full contains-search would require scraping the website's AJAX search - out of MVP scope, noted as a possible later enhancement.
- **`genre=` is partially broken:** HTTP 500 for Mystery, Adventure, Children, Thriller; works for Drama, Romance, Science, Poetry, History, Comedy, Literary Fiction, Biography (verified 2026-12-05). Browse chips must use only the verified-working set.
- **Empty results return HTTP 404** with body `{"error":"Audiobooks could not be found"}` - not HTTP 200. Retrofit must treat 404-with-this-body as empty result.
- **`since=` is silently ignored.** `sort_order=desc` works (newest project IDs first) and serves the "new releases" list.
- **Response shape:** `authors` is an array of objects `{id, first_name, last_name, dob, dod}`; `genres` is an array of `{id, name}`; sections carry `{id, section_number, title, listen_url, language, playtime, file_name, readers}` where `playtime` is a string of seconds, `file_name` is the STRING "None" when absent (not JSON null), `listen_url` can be the string "None" with `playtime` "0" for placeholder sections (filter these out), and `readers` is a stringified Python list with single quotes (unparseable as JSON - ignore the field).
- **There is no total-count field.** Pagination termination requires a short-page rule: stop when a page returns fewer items than the requested limit.

### Task 2.1 - API models and Retrofit service (1d)
- **First action: record fixtures from the live API** (search via `any=`, single book by id, empty-result case) and commit them under `src/test/fixtures/`. All mapper tests run against these fixtures, never against the live site.
- kotlinx-serialization models matching the verified response shape (`books` key, `playtime` string, nullable `file_name`)
- `LibriVoxApi` Retrofit interface:
  - `search(query, limit, offset, format=json, extended=1, coverart=1)` using `any=` parameter
  - `byAuthor(author, ...)`
  - `byId(id, extended=1, coverart=1)`
  - `newest(limit, sort_order=desc, ...)`
- Base URL `https://librivox.org/api/feed/`
- Mappers: `playtime` string seconds to `durationMs`; null `file_name` handled

**Acceptance:** unit tests hitting recorded fixtures parse correctly, including the empty-result error shape.

### Task 2.2 - OkHttp configuration (0.5d)
- Logging interceptor (debug builds only, no URL/body logging in release)
- Retry interceptor: max 3 attempts, exponential backoff (1s, 2s, 4s), retry only on IOException and 5xx
- Timeouts: 30s connect/read
- User-Agent header set to a descriptive app identifier (good citizen toward LibriVox)
- Note: no OkHttp disk cache. The LibriVox API sends no Cache-Control/ETag headers, so an HTTP cache would store nothing. The Room search cache in Task 2.3 is the real caching layer.

**Acceptance:** interceptor unit tests cover retry and backoff behavior.

### Task 2.3 - LibriVox repository (1d)
- `LibriVoxBookRepository` implementing domain interfaces for source LIBRIVOX
- Mappers: API model to domain `Book`/`BookDetails`; chapters map from `sections[].listen_url` (already 64kb MP3)
- Search result caching: store serialized results in Room with 1-hour TTL; serve cache when offline or within TTL
- Rate-limit awareness: on HTTP 429, back off and surface a user-facing "slow down" message
- Error shape handling: the API returns `{"error": "..."}` with HTTP 200 in some cases - treat as empty result, not crash

**Acceptance:** repository unit tests with MockWebServer cover search, detail, caching, offline fallback, and the error-shape case.

### Task 2.4 - Search screen (LibriVox) (1.5d)
- Source selector (chip or dropdown) - akniga option present but disabled with "coming soon" until Phase 5
- Search field with IME search action
- `LazyColumn` results: cover thumbnail (Coil), title, author, genre, bookmark icon toggle
- Loading state (shimmer or spinner), empty state, error state with retry button
- Infinite scroll pagination (API `limit`/`offset`, page size 20) with **short-page termination rule**: stop paginating when a page returns fewer than 20 items (no total-count field exists)
- `SearchViewModel` with `UiState` sealed class (Loading/Success/Error/Empty), debounce search input (300ms)
- Tap result navigates to book detail

**Acceptance:** real LibriVox search works on device with a one-word query like "sherlock"; results paginate to termination; bookmark toggle persists; offline shows cached results with stale indicator.

### Task 2.5 - Book detail screen (LibriVox) (1d)
- Hero cover art, title, author, genre, description (description from API can be HTML - sanitize or render minimally)
- Chapter list: index, title, duration, downloaded indicator
- Actions: Play (from top or resume point), Bookmark toggle, Download all
- `BookDetailViewModel` loads details, caches chapters to Room
- Play tap routes to Player screen (wired in Phase 3; for now show a snackbar)

**Acceptance:** book detail shows real chapters with durations; bookmark and download buttons update state durably.

### Task 2.6 - Browse categories (0.5d)
The API's `genre=` parameter is partially broken (500s for Mystery, Adventure, Children, Thriller) and `since=` is ignored, so browse is built differently than originally designed:
- Idle state (before first search) shows: "New releases" (API call with `sort_order=desc`) and genre chips using ONLY the verified-working genres: Drama, Romance, Science, Poetry, History, Comedy, Literary Fiction, Biography
- New releases are curated (0.0.8 fix): the newest-first feed is dominated by in-progress uploads without cover art (live probe 2026-12-05: 13 of the newest 100 have covers). Scan the newest 300 with `extended=0` (light payload), keep books with cover art, dedupe by title, cap at 50. Missing covers render a designed placeholder (BookCover) everywhere.
- Idle browse paginates (0.0.9): LibriVox browse pages are newest-first windows of 500 (the API caps `limit` at 500 - 1000 returns nothing), each window curated; akniga browse pages are `/updated/pageN/` (41 pages of 12 verified 2026-12-05). The idle list appends pages while the result is non-empty.
- Tapping a chip runs a `genre=` query with the verified name
- If genre browse matters later, revisit scraping the LibriVox website's genre pages; do not build it now

**Acceptance:** user can discover books without typing a query; newest-first list renders.

### Task 2.7 - Network state detection (0.5d)
- `NetworkMonitor` wrapping `ConnectivityManager`/`ConnectivityManager.NetworkCallback`, exposed as Flow
- Used by: search offline fallback banner, download pause/resume decisions, player connectivity errors
- Note: `ACCESS_NETWORK_STATE` permission required

**Acceptance:** toggling airplane mode on device flips the monitor state; UI reacts.

**Phase 2 milestone: full LibriVox browse/search/detail flow working against the live API. (~5.5d)**

---

## Phase 3: Playback

Goal: stream and play LibriVox books with full player, background playback, notification and lock screen controls.

### Task 3.1 - Manifest permissions and foreground service config (0.5d)
Required before any background playback works on modern Android:
- Manifest permissions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`, `WAKE_LOCK`, `ACCESS_NETWORK_STATE`
- Service declaration with `android:foregroundServiceType="mediaPlayback"`
  - Without this declaration, starting the service on targetSdk 34+ throws `MissingForegroundServiceTypeException`
- Runtime permission request flow for `POST_NOTIFICATIONS` (Android 13+), triggered before first playback starts, with a graceful degrade path if denied (playback continues, no notification controls)

**Acceptance:** manifest verified; service can start in background on an Android 14+ device/emulator without crash; notification permission prompt appears on first play on API 33+.

### Task 3.2 - ExoPlayer setup (1d)
- Single `ExoPlayer` instance owned by the playback service
- `MediaSource` construction from URL; progressive MP3 source
- Playback speed via `setPlaybackSpeed` (0.5x-3x, persisted as default in settings)
- Skip forward/backward by configured interval (default 30s, user-selectable 10/30/60)
- Audio focus handling: `AudioAttributes` CONTENT_TYPE_SPEECH (verify ducking behavior), handle audio focus loss (pause on phone call)

**Acceptance:** player plays a URL in a debug harness; speed and skip work.

### Task 3.3 - Playback service (Media3) (1.5d)
- `MediaSessionService` subclass declared per Task 3.1
- MediaNotification with: title, chapter, cover art, prev/next chapter, play/pause, seek
- Lock screen controls (system-provided via MediaSession)
- Headset/media button intent handling (MediaSession handles this by default; verify with a real headset or button-send test)
- Service lifecycle: `START_ACTIVE` when playing, release after 30s idle

**Acceptance:** playback survives app backgrounding and screen-off on an Android 14+ device; notification controls work (with permission granted); lock screen shows track info.

### Task 3.4 - Queue, auto-advance, and error recovery (1.5d)
- Build `MediaItem` list from the book's chapters
- Auto-advance to next chapter on completion; notify UI via `PlaybackState` flow
- Chapter jump from player's chapter list
- **Error recovery** (DESIGN.md error handling, now concrete):
  - Handle `Player.Listener.onPlayerError`: retry current chapter once with backoff, then advance to next chapter; surface a persistent error state in the player UI after 2 consecutive failed chapters
  - On repeated failure for a chapter, re-run the book-detail fetch to re-resolve chapter URLs before declaring the chapter dead (handles moved archive.org files), and invalidate cached `ChapterEntity` URLs on that path
  - User-visible failure message when a book cannot continue

**Acceptance:** multi-chapter book plays through chapters unattended; a deliberately broken chapter URL causes retry, then advance, with correct UI state.

### Task 3.5 - Position persistence (0.5d)
- Save position every 5 seconds during playback and on pause/service destroy
- `PlaybackRepository` implementation over Room
- "Play from resume": on player open, load `PlaybackPositionEntity`, seek to saved position if same chapter, else start at saved chapter position 0

**Acceptance:** resume accuracy test: kill app mid-playback, reopen, verify position within 5s.

### Task 3.6 - Player screen (2d)
- Cover art, book title, chapter title and index ("Chapter 3 of 12")
- Seek bar with elapsed/remaining time; remaining time for current chapter and (stretch) whole book
- Controls row: skip back, play/pause, skip forward (intervals per settings)
- Speed selector (bottom sheet with 0.5x-1x-1.25x-1.5x-2x-3x options)
- Chapter list as bottom sheet, current chapter highlighted, tap to jump
- Download button per current chapter and "download all"
- Error state display (from Task 3.4)
- State observed from service via `PlaybackState` flow; UI is a pure function of playback state
- Handle service not running (cold open: restore last book and show paused state)

**Acceptance:** all player controls verified on device, including while screen is off.

**Phase 3 milestone: complete listening experience for LibriVox books - search, open, play, background, resume. (~7d)**

---

## Phase 4: Downloads and Library

Goal: offline books, managed cache, bookmarks library, settings screen.

### Task 4.1 - Download workers (1.5d)
**Constraint: WorkManager workers are capped at ~10 minutes of runtime.** One worker per book downloading all chapters sequentially will be killed by the system for any real audiobook. Design accordingly:
- One work item **per chapter** (unique work name = `{bookId}:{chapterId}`, `ExistingWorkPolicy.KEEP`)
- Chapter jobs chained so a book downloads in order: each chapter worker enqueues the next on success
- Per-chapter progress via `setProgress` and a `Flow<DownloadState>` observed by UI; per-book aggregate progress computed from chapter rows
- Resume support: OkHttp `Range` requests against already-partial files; validate Content-Length before writing
- Write to app-private files dir: `downloads/{source}/{bookId}/{chapterId}.mp3`
- Mark `ChapterEntity.isDownloaded` and file path on success
- Cancel: cancel one chapter job or cascade to all jobs of a book

**Acceptance:** unit tests for progress math and resume logic; a real 12-chapter book downloads end to end with correct files, with no worker exceeding the time cap.

### Task 4.2 - Download UI (1d)
- Per-chapter download button on book detail; "Download all" enqueues the chapter chain
- Progress: linear indicator with percentage per chapter and per book aggregate
- Downloads screen: list of books with downloads, per-book progress, storage usage total, delete action (removes files + DB rows)
- Cancel in-progress download

**Acceptance:** user can download a book, watch progress, play it offline (airplane mode), delete it and see storage freed.

### Task 4.3 - Cache manager (1d)
- On app start and after each download: check total cache size against limit (default 2 GB, from settings)
- Eviction policy: oldest `lastPlayedAt` (or `downloadedAt` if never played), never evict pinned books
- Pinned books: long-press menu on Downloads screen "Keep on device"
- Auto-cleanup toggle from settings (off = no eviction, warn when near limit)

**Acceptance:** simulated over-limit state evicts the right book and leaves pinned books untouched; unit tested.

### Task 4.4 - Library screen (bookmarks) (1d)
- Bookmarked books list from Room (BookEntity where isBookmarked)
- Filter tabs: All / Downloaded
- Each row: cover, title, author, resume info ("Chapter 3, 12:40 left" if position exists), download badge
- Swipe-to-delete removes bookmark with undo snackbar
- Tap navigates to book detail (fetch fresh details if cache expired, else serve cache)
- Empty state

**Acceptance:** bookmark lifecycle verified; resume info accurate; offline library browsing works.

### Task 4.5 - Settings screen (0.5d)
All settings built in Task 1.4 get a UI (this closes the gap between DESIGN.md's settings surface and the tasks):
- Preferred source (LibriVox / akniga.org / auto by device language)
- Default playback speed
- Default skip interval (10/30/60s)
- Download cache limit (slider or presets: 1/2/5/10 GB)
- Auto-cleanup toggle
- About section: app version, source attribution (LibriVox, akniga.org)
- Reachable via toolbar icon from every top-level screen (route reserved in Task 0.6)

**Acceptance:** every setting persists and affects behavior (verify each one end to end).

**Phase 4 milestone: full offline story - download, cache management, bookmarks, settings, offline playback. (~5d)**

---

## Phase 5: akniga.org Integration (IMPLEMENTED - see docs/akniga-token-flow.md)

Goal: Russian catalog search, book details, and playback through the token-gated player flow.

Implementation notes (v5): Tasks 5.1-5.6 are implemented. `AknigaScraper` (Jsoup listing
parser), `AknigaHttpClient` (session, security key, token, book data), `AknigaCrypto`
(res decryption), `AknigaBookRepository`, `BookRepositoryRouter` (source routing),
browser fallback wired into the detail screen error state. Chapters carry `startOffsetMs`;
`PlaybackService` clips MediaItems to chapter ranges. Unit tests run against recorded
fixtures (`app/src/test/fixtures/akniga/`). The live token-flow integration script from
Task 5.4's acceptance criteria is represented by the capture documentation in
docs/akniga-token-flow.md plus the Node verification harness used during capture.

Order inside this phase is deliberate: metadata first (public, stable), audio last (gated, fragile).

**Policy note:** akniga.org's robots.txt disallows `/ajax/` for all user-agents. The token flow depends on those endpoints. This plan proceeds because the app is for personal use, request volume stays minimal (2s throttle, single-threaded queue), and no fetched content is redistributed. If the site objects or blocks, Phase 5 can be dropped entirely - Phases 0-4 ship a complete English app without it.

### Task 5.1 - Search scraping (1.5d)
- **First action: live-capture the search page HTML** (commit as fixture) and verify the result-card selectors before writing the parser. Probe results show navigation is data-attribute/JS driven: `data-bid` is present in the listing (confirming the bookId source), but there are no plain book hrefs to parse.
- Jsoup-based scraper for `https://akniga.org/search/books/?q={query}` (+ `/pageN/`, `&sort=new|top`)
- Parse result cards: title, author, cover image, `data-bid` attribute
- Rate limiting: minimum 2s between sequential requests; single-threaded fetch queue
- Map to domain `Book` with source `AKNINGA`
- Reuse the search cache infrastructure from Task 2.3

**Acceptance:** scraper unit tests against saved HTML fixtures; live search returns results on device.

### Task 5.2 - Book metadata via JSON-LD (1d)
- Fetch book page HTML, extract `<script type="application/ld+json">` blocks
- Parse `Book` type: name, author, genre, image, description; breadcrumb for section
- Combine with search-listing data into `BookDetails`
- Chapter list is NOT available here (needs Task 5.4) - show placeholder state until token flow lands

**Acceptance:** metadata renders on book detail screen for a real akniga book.

### Task 5.3 - Token flow: live capture and documentation (0.5d)
Build the fragile part as an isolated, well-instrumented component, in two steps. This is step 1:
- Capture the full flow with curl against the live site and document exact headers, cookie names, token response shape, and `bookData` JSON shape in `docs/akniga-token-flow.md`. The JS player on a book page is the reference implementation.
- Steps to capture: (1) book page GET for `PHPSESSID` and `data-bid`, (2) `/ajax/player/token?bid={bid}&ts={now}`, (3) `/ajax/b/{bid}` with token + cookie + `Referer`, (4) audio URL construction `{srv}b/{bid}/{mfileIdConv}. {title}.mp3` (+ `&v={version}` when version > 1)
- **This step cannot be verified by CI.** It produces documentation and a repeatable capture script, not automated tests.

**Acceptance:** `docs/akniga-token-flow.md` committed with real captured responses; capture script re-runnable.

### Task 5.4 - Token flow: implementation (2d)
Step 2 from Task 5.3's documentation:
- `AknigaTokenManager`:
  1. GET book page - collect `PHPSESSID` cookie, extract `data-bid`
  2. GET player token endpoint - capture `playerToken`
  3. GET `/ajax/b/{bid}` with token, cookie, and `Referer: https://akniga.org/{slug}` header - parse `bookData` JSON: `srv` host, `items` (chapter list with file ids and titles), `preview_url`
  4. Build audio URLs per the documented construction
- In-memory token cache, TTL 15 min, refresh on 403/401
- Shared OkHttp cookie jar scoped to akniga.org
- DDoS-Guard challenge detection: HTML response where JSON/parse expected triggers a distinct error state (see Task 6.2)
- **Failure ladder** (documented deviation from DESIGN.md, which said "fallback to WebView"; revised):
  1. Token flow fails → error on book page with "Open on akniga.org" (opens book page in browser, where the site's own player works)
  2. If DDoS-Guard fingerprint blocking (JA3/TLS) is detected as chronic → optional WebView-based fetch as last resort (not in MVP scope; revisit only if blocking becomes persistent)
- Integration test script (runnable from JVM tests, tagged, skipped in CI) completes the flow for one live book and returns playable URLs; URLs verified to stream audio

**Acceptance:** integration script passes against the live site when run manually; browser fallback works when token flow is stubbed to fail.

### Task 5.5 - Chapter list and playback wiring (1.5d)
- Map `bookData.items` to `Chapter` entities with the constructed URLs
- Book detail chapter list works identically to LibriVox
- Player: akniga URLs go through the same ExoPlayer path; if a URL 403s mid-playback (token expiry), refresh token, rebuild the URL, resume from current position
- On repeated failure, re-resolve URLs via the token flow before declaring a chapter dead (same path as Task 3.4)
- Downloads for akniga books reuse the per-chapter workers from Task 4.1, with token refresh inside the download task if needed

**Acceptance:** search a Russian book, open it, see chapters, play it in background, download it - full parity with the LibriVox flow.

### Task 5.6 - Source selector activation (0.5d)
- Enable the akniga.org chip in the source selector
- Default source on ru-locale devices switches to AKNINGA (settings from Task 4.5)
- Search cache and results keyed per source

**Acceptance:** both sources selectable; switching sources resets query state cleanly.

**Phase 5 milestone: both catalogs fully functional. (~7d, highly dependent on token flow cooperativity)**

---

## Phase 6: Localization, Polish, Hardening

### Task 6.1 - Localization (1d)
- Extract all user-facing strings to resources; audit for hardcoded strings
- `values-ru/strings.xml` with complete Russian translations
- Russian strings for: all screens, error messages, settings, download states
- Date/number formatting via `Locale` aware formatters
- Cyrillic font check on every text style (default system fonts cover it; verify no hardcoded font assets break it)

**Acceptance:** app fully usable in Russian; no untranslated strings (lint check with `MissingTranslation`).

### Task 6.2 - Error handling sweep (1d)
- Every network call path has: loading state, error state with retry, offline fallback where cache exists
- `NetworkMonitor` (Task 2.7) drives offline banners and download pause behavior across all screens
- Global uncaught exception handler that logs and shows a recoverable error (no silent crashes)
- akniga-specific: DDoS-Guard challenge detection (HTML response where JSON/parse expected) triggers a friendly "site is busy, retry later" instead of a parse error
- LibriVox 429 handling verified end to end

**Acceptance:** fault-injection test pass - airplane mode mid-search, token expiry mid-playback, 429 during browse - all show correct recovery UX.

### Task 6.3 - Performance pass (0.5d)
- Baseline profile with Macrobenchmark or manual: cold start, search-to-results time, scroll jank on 100-item lists
- Coil: correct thumbnail sizes (don't load full covers into lists)
- Room: verify main-thread IO is off (strict mode in debug)
- Compose: remember/derivedStateOf audit on hot paths

**Acceptance:** cold start under 2s on a mid-range device; no jank scrolling search results.

### Task 6.4 - Accessibility (0.5d)
- Content descriptions on all interactive elements and images (Russian and English)
- TalkBack pass on search, detail, player, library, settings
- Minimum touch target 48dp; focus order sanity check
- Theme contrast check (Material Theme Builder or manual)

**Acceptance:** TalkBack walkthrough of the core flow completes without unreachable controls.

### Task 6.5 - Release configuration (0.5d)
- Release signing setup (keep keys out of the repo)
- R8 full mode with keep rules verified (Media3, serialization, Room)
- `isDebuggable=false`, logging stripped from release builds
- Version name/code scheme
- Network security config: cleartext disabled entirely (both sources are HTTPS)

**Acceptance:** release APK builds, installs, and passes a smoke test of the full flow.

**Phase 6 milestone: shippable 1.0. (~3.5d)**

---

## Phase 7: End-to-End Test Coverage

Goal: every user-facing control has an automated end-to-end test. E2E tests run against fake repositories or MockWebServer fixtures (Task 1.5), never against live sources, so the suite is deterministic and CI-safe.

### How controls are verified (automation levels)

- **L1 - Compose UI test:** tap/type on the control, assert resulting UI state. Covers in-app controls.
- **L2 - MediaSession/MediaController test:** assert player state, position, speed, and queue through the MediaController API. Covers playback behavior the UI cannot show directly.
- **L3 - adb keyevent / UiAutomator:** media keys, notification panel interactions. Proxy for hardware buttons and lock screen.
- **Manual-only:** things no automation can honestly cover (real headset hardware, actual phone-call audio focus). Listed explicitly at the end - never silently skipped.

### Control matrix

Every control below maps to at least one test. Test class names are the deliverable; each screen gets one test class per surface.

**Global navigation (SearchE2ETest):**
| Control | Level | Test |
|---|---|---|
| Bottom nav: Search / Library / Downloads tabs | L1 | Switching tabs shows correct screen; back button returns to Search |
| Settings toolbar icon (all top-level screens) | L1 | Opens settings screen from each tab |

**Search screen (SearchScreenE2ETest):**
| Control | Level | Test |
|---|---|---|
| Source selector chip (LibriVox / akniga) | L1 | Tapping switches source; results reload; akniga chip disabled before Phase 5 |
| Search field + IME search action | L1 | Typed query triggers search; debounce verified (single request for fast typing) |
| Empty query state | L1 | Browse content shows: new releases list + keyword chips |
| Keyword chip / new releases row | L1 | Tapping populates results list |
| Result row tap | L1 | Navigates to book detail with correct book |
| Result row bookmark icon | L1 | Toggle persists; icon state changes; appears in Library |
| Pagination (scroll to bottom) | L1 | Second page appends; stops at short page (no infinite loop) |
| Error state retry button | L1 | MockWebServer failure shows error; retry recovers |
| Offline cached results | L1 | Airplane-mode fake shows cache with stale indicator |

**Book detail screen (BookDetailE2ETest):**
| Control | Level | Test |
|---|---|---|
| Play button (fresh book) | L1+L2 | Starts playback from position 0; player screen shows book |
| Play button (book with saved position) | L1+L2 | Resumes at saved position |
| Bookmark toggle | L1 | Persists; appears in Library |
| Chapter row tap | L1+L2 | Jumps queue to that chapter and plays |
| Download all | L1 | Enqueues per-chapter workers; progress indicators appear |
| Per-chapter download button | L1 | Single chapter downloads; indicator updates |

**Player screen (PlayerScreenE2ETest):**
| Control | Level | Test |
|---|---|---|
| Play/pause button | L1+L2 | State flips in UI and MediaController; icon reflects state |
| Skip backward / forward | L1+L2 | Position changes by configured interval (30s default; verify with 10/60 too) |
| Seek bar drag | L1+L2 | Position jumps to touched location; playback continues from there |
| Speed selector (bottom sheet) | L1+L2 | Each speed option applies via MediaController; persists as default |
| Chapter bottom sheet: open | L1 | Shows all chapters, current highlighted |
| Chapter bottom sheet: tap chapter | L1+L2 | Queue jumps; UI chapter index updates |
| Download current chapter button | L1 | Download starts for current chapter only |
| Error state (dead URL fixture) | L1+L2 | Retry shown, then auto-advance to next chapter; error message after 2 failures |
| Cold open with no active service | L1 | Restores last book in paused state |

**Library screen (LibraryE2ETest):**
| Control | Level | Test |
|---|---|---|
| All / Downloaded filter tabs | L1 | Filtering works; counts correct |
| Swipe-to-delete row | L1 | Bookmark removed; undo snackbar appears |
| Undo snackbar | L1 | Tapping undo restores bookmark |
| Row tap | L1 | Navigates to detail; resume info line matches saved position |
| Empty state | L1 | Shown with zero bookmarks; CTA navigates to Search |

**Downloads screen (DownloadsE2ETest):**
| Control | Level | Test |
|---|---|---|
| In-progress book row | L1 | Progress percentage advances with MockWebServer chunked responses |
| Cancel download | L1 | Worker cancelled; partial file handled; state returns to idle |
| Delete downloaded book | L1 | Files and DB rows removed; storage total decreases |
| Long-press → Keep on device (pin) | L1 | Pinned book survives cache eviction simulation |

**Settings screen (SettingsE2ETest):**
| Control | Level | Test |
|---|---|---|
| Preferred source selector | L1 | Persists; search screen default source follows |
| Default playback speed | L1 | Persists; player opens at that speed |
| Default skip interval (10/30/60) | L1 | Persists; player skip buttons use it |
| Cache limit presets | L1 | Persists; eviction respects new limit |
| Auto-cleanup toggle | L1 | Persists; off state disables eviction |

**Notification and system controls (PlaybackSystemE2ETest):**
| Control | Level | Test |
|---|---|---|
| Notification play/pause | L3 | Start playback, send KEYCODE_MEDIA_PLAY_PAUSE via adb, assert paused via MediaController; also verify notification action button exists via UiAutomator |
| Notification prev/next chapter | L3 | KEYCODE_MEDIA_NEXT/PREVIOUS changes MediaController current window |
| Lock screen / headset buttons | L3 | Same keyevent path (lock screen routes media keys to the same session); real hardware verified manually |
| Notification permission denied | L1 | Playback works, no notification, app shows graceful state |
| Audio focus loss (phone call) | Manual | Emulate with `adb shell` audio focus simulation or manual test; documented as manual |

**Download and playback durability (DurabilityE2ETest):**
| Control | Level | Test |
|---|---|---|
| Process death mid-playback | L2+L3 | Kill process, restart, resume position within 5s |
| Playback continues when app backgrounded | L3 | Start playback, `adb shell input keyevent KEYCODE_HOME`, assert still playing via MediaController after 10s |
| Offline book plays in airplane mode | L1+L2 | Downloaded book plays with network disabled |

### Task 7.1 - E2E suite implementation (4d)
Implement the matrix above in this order (each step lands with its tests green):
1. Navigation + settings (smallest surface, proves harness)
2. Search + book detail (fake repos)
3. Player (fake repos + MockWebServer audio)
4. Library + downloads
5. System-level tests (notification, keyevents, durability)

**Acceptance:** every row in the control matrix has a passing test or is listed in the manual-only register with a reason. `./gradlew connectedAndroidTest` green on emulator.

### Task 7.2 - Regression gate and documentation (1d)
- E2E suite wired into CI as a required check (emulator via Gradle managed devices)
- `docs/e2e-testing.md`: how to run locally, how to add a control test, the manual-only register
- Control matrix kept in sync: adding a UI control without a matrix row fails review (checklist item in PR template)

**Acceptance:** CI runs the full suite on push; a deliberately broken control test fails the build.

**Phase 7 milestone: complete automated E2E coverage of every control. (~5d)**

---

## Phase 9: Audiobookshelf Support

Adds a user-owned server as a third source and as a copy destination. The
settled UX decisions and the reviewed additions live in DESIGN.md ("Audiobookshelf
Integration"); this phase turns them into tasks, each landing with the tests that
cover it. Every new control gets a matrix row below before its task closes.

**Phase test substrate: MockWebServer ABS fixtures** (a locally-built
`AbsClient`/`AbsBookRepository`; there is no separate `FakeAbsServer` class). A MockWebServer fixture serving canned
Audiobookshelf JSON (login, libraries with folders, paginated items, item detail
with tracks/chapters, cover bytes, progress endpoints, and an upload endpoint with
success plus 403/404/500 paths and request capture). JVM unit tests and the
instrumented suite both use it; instrumented E2E points the app at it by seeding
the server URL in settings, so the real Retrofit client runs against a local,
deterministic server - no live network in CI.

### Substrate and groundwork

Landed inside Task 9.1, before any feature code:

- `androidTestImplementation(libs.okhttp.mockwebserver)` - MockWebServer is
  currently JVM-only; the instrumented suite needs it too.
- `FakeSettingsRepository` and `FakeHolder.reset()` gain the ABS keys
  (absUrl, absToken, absLibraryId, absFolderId, absWifiOnly,
  downloadDestination, rememberDownloadDestination, encrypted server password),
  so instrumented tests seed a connection deterministically.
- The ABS client module stays real under `FakeRepositoryModule`; the L2 player
  rows use a hybrid graph: fake repos for UI books, real PlaybackService and
  real AbsClient for server books.
- `AbsClient` takes its base URL from settings at runtime: a client factory
  keyed by URL (rebuilt on change), not the constant-bundle singleton Retrofit
  in `NetworkModule`.
- Network security: the release config permits cleartext (settled decision,
  DESIGN.md "Network Security"); the debug config also permits cleartext to
  127.0.0.1 / localhost / 10.0.2.2 for MockWebServer.

### Phase 9 Control Matrix

The authoritative, synced matrix lives in `docs/e2e-testing.md` (Phase 9
section). Summary of what is automated vs manual:

| Screen | Control | Test | Level |
|---|---|---|---|
| Settings | ABS section renders (unconfigured) | SettingsAbsE2ETest.unconfiguredSectionRendersConnectControls | L1 |
| Settings | Bad credentials surface on status | SettingsAbsE2ETest.badCredentialsSurfaceOnStatus | L1 |
| Settings | Configured section shows connected state | SettingsAbsE2ETest.configuredSectionRendersConnectedState | L1 |
| Settings | Destination chip persists; Wi-Fi control renders | SettingsAbsE2ETest.wifiAndDestinationPersistToSettings | L1 |
| Search | Dropdown hides server when unconfigured | SearchAbsE2ETest.dropdownHidesServerWhenUnconfigured | L1 |
| Search | Configured source browses server, chips hidden | SearchAbsE2ETest.configuredSourceBrowsesServerAndHidesChips | L1 |
| Search | Dead server surfaces error + retry | SearchAbsE2ETest.deadServerSurfacesErrorState | L1 |
| Detail | Sheet opens for public book when unremembered | DestinationSheetE2ETest.sheetOpensForPublicBookWhenUnremembered | L1 |
| Detail | Picking server enqueues a copy | DestinationSheetE2ETest.pickingServerEnqueuesCopy | L1 |
| Detail | Remembered destination skips the sheet | DestinationSheetE2ETest.rememberedDestinationSkipsSheet | L1 |
| Library | Copied book shows server badge | LibraryAbsE2ETest.copiedBookShowsServerBadge | L1 |
| Library > Downloaded | Queue lists jobs; cancel removes row | LibraryAbsE2ETest.copyQueueListsJobsAndCancelRemovesRow | L1 |
| Unit | Auth: login, one silent re-login, repeated 401, host-scoped bearer | AbsClientAuthTest | unit |
| Unit | Upload multipart identity + files; 403/500 surface | AbsUploadTest | unit |
| Unit | Progress merge rule | AbsProgressMergeTest | unit |
| Unit | Destination resolution | DestinationDefaultTest | unit |
| Manual | Multi-library picker and folder selection | manual register (needs >1 library on a live server) | manual |
| Manual | Disconnect side effects (badge loss, rows kept) | manual register | manual |
| Manual | Home server feed when ABS preferred | manual register (live server) | manual |
| Manual | Live server round trip: browse, play, copy, cache | manual register | manual |
| Manual | Wi-Fi gating on real mobile data | manual register | manual |
| Manual | Notification Cancel action on a real device | manual register | manual |
| Manual | Offline playback of cached server book, server stopped | manual register | manual |
| Manual | Sheet dismissal via scrim/swipe | manual register | manual |
| Manual | Badge tap retry, copy-failure messages, already-on-server outcome, waiting-for-Wi-Fi label | manual register | manual |
| Manual | Server chapter download with auth (401 re-login) | manual register (live server) | manual |

### Substrate and groundwork

Landed inside Task 9.1, before any feature code:

- `androidTestImplementation(libs.okhttp.mockwebserver)` - MockWebServer is
  currently JVM-only; the instrumented suite needs it too.
- `FakeSettingsRepository` and `FakeHolder.reset()` gain the ABS keys
  (absUrl, absToken, absLibraryId, absFolderId, absWifiOnly,
  downloadDestination, rememberDownloadDestination, encrypted server password),
  so instrumented tests seed a connection deterministically.
- The ABS client module stays real under `FakeRepositoryModule`; the L2 player
  rows use a hybrid graph: fake repos for UI books, real PlaybackService and
  real AbsClient for server books.
- `AbsClient` takes its base URL from settings at runtime: a client factory
  keyed by URL (rebuilt on change), not the constant-bundle singleton Retrofit
  in `NetworkModule`.
- Network security: the release config permits cleartext (settled decision,
  DESIGN.md "Network Security"); the debug config also permits cleartext to
  127.0.0.1 / localhost / 10.0.2.2 for MockWebServer.

### Phase 9 Control Matrix

| Screen | Control | Test | Level |
|---|---|---|---|
| Settings | ABS section renders; connect / disconnect | SettingsAbsE2ETest.connectAndDisconnect | L1 |
| Settings | Connect failure (bad credentials) shows error | SettingsAbsE2ETest.connectFailureShowsError | L1 |
| Settings | Library picker when >1 library; selection persists | SettingsAbsE2ETest.libraryPickerPersistsSelection | L1 |
| Settings | Folder picker defaults to first folder; persists | SettingsAbsE2ETest.folderPickerPersists | L1 |
| Settings | Wi-Fi only toggle persists | SettingsAbsE2ETest.wifiOnlyTogglePersists | L1 |
| Settings | Default destination select; "Ask every time" clears remembered | SettingsAbsE2ETest.defaultDestinationPersistsAndClears | L1 |
| Global | Re-auth prompt links to ABS section after repeated 401 | AbsAuthE2ETest.reauthPromptLinksToSettings | L1 |
| Search | Dropdown lists ABS only when configured | SearchE2ETest.absSourceShownOnlyWhenConfigured | L1 |
| Search | ABS browse renders items with covers | SearchAbsE2ETest.browseRendersServerItems | L1 |
| Search | Sort menu maps to server sort params | SearchAbsE2ETest.sortMenuMapsToServerSort | L1 |
| Search | Query hits server search endpoint | SearchAbsE2ETest.searchQueriesServer | L1 |
| Search | Unreachable banner + retry recovers | SearchAbsE2ETest.unreachableBannerAndRetry | L1 |
| Search | Empty states: no libraries / no results | SearchAbsE2ETest.emptyStates | L1 |
| Detail | Sheet opens on whole-book download (public source, server connected) | DestinationSheetE2ETest.sheetOpensOnWholeBookDownload | L1 |
| Detail | Sheet does not open for chapter downloads | DestinationSheetE2ETest.sheetNotOpenedForChapters | L1 |
| Detail | Sheet does not open for server-source books | DestinationSheetE2ETest.sheetNotForServerBooks | L1 |
| Detail | Copy to server action on downloaded books | DestinationSheetE2ETest.copyActionOnDownloadedBook | L1 |
| Detail | Server-source detail shows cache Download only | BookDetailE2ETest.serverBookShowsCacheDownloadOnly | L1 |
| Sheet | Device / server / both outcomes enqueue the right jobs | DestinationSheetE2ETest.eachDestinationEnqueuesCorrectly | L1 |
| Sheet | Remember checkbox sets default; next download skips the sheet | DestinationSheetE2ETest.rememberChoiceSkipsSheet | L1 |
| Library | Badge states copying / copied / failed | LibraryAbsE2ETest.badgeStates | L1 |
| Library | Copy failure shows the distinct message (403 / 404 / network) | LibraryAbsE2ETest.copyFailureMessages | L1 |
| Detail | Server book chapter list | BookDetailE2ETest.serverBookShowsChapters | L1 |
| Library | Played server book carries badge (derived) | LibraryAbsE2ETest.playedServerBookBadged | L1 |
| Library | Badge contentDescriptions present (TalkBack) | LibraryAbsE2ETest.badgeContentDescriptions | L1 |
| Library > Downloaded | Copy queue rows with cancel + retry; cancel removes the row | DownloadQueueE2ETest.cancelAndRetryCopyJobs | L1 |
| Library > Downloaded | Cached server book labelled "Your server" | LibraryE2ETest.serverCachedBookLabelledYourServer | L1 |
| Library > Downloaded | "Waiting for Wi-Fi" label on gated jobs | DownloadQueueE2ETest.waitingForWifiLabel | L1 |
| Detail | Sheet dismissal (scrim tap / swipe) cancels the download | DestinationSheetE2ETest.sheetDismissCancelsDownload | L1 |
| Detail | Copy success snackbar points at server browse | DestinationSheetE2ETest.copySuccessSnackbar | L1 |
| Detail | "Already on your server" outcome shown in UI | DestinationSheetE2ETest.alreadyOnServerOutcome | L1 |
| Library | Badge tap retries a failed copy | LibraryAbsE2ETest.badgeTapRetries | L1 |
| Settings | Preferred source includes Audiobookshelf; persists | SettingsE2ETest.absPreferredSourceOption | L1 |
| Home | Preferred ABS feeds new releases from recently added | HomeE2ETest.absPreferredSourceFeedsHome | L1 |
| Home | Unreachable-server state on the server feed | HomeE2ETest.absPreferredSourceFeedFailure | L1 |
| Settings | Disconnect side effects: badges lost, rows kept, device copies stay | SettingsAbsE2ETest.disconnectSideEffects | L1 |
| Player | Offline error state for uncached server book + Retry | PlaybackServiceIntegrationTest.absOfflineErrorState | L2 |
| Unit | Staging never counts against the limit; eviction keeps the server copy | CacheAccountingTest | unit |
| Unit | Server chapter downloads carry auth and re-login on 401 | AbsDownloadAuthTest | unit |
| Unit | DB migration 1->2 preserves bookmarks and positions | AbsMigrationTest | unit |
| Player | Streams from server with Bearer header | PlaybackServiceIntegrationTest.absStreamsWithAuthToken | L2 |
| Player | Progress seeded from server on open | PlaybackServiceIntegrationTest.absSeedsProgressFromServer | L2 |
| Player | Progress reported on pause / exit | PlaybackServiceIntegrationTest.absReportsProgress | L2 |
| Unit | Auth interceptor: one silent re-login, second 401 surfaces | AbsClientAuthTest | unit |
| Unit | Multipart upload body: fields, files, staging cleanup | AbsUploadWorkerTest | unit |
| Unit | Already-on-server normalized title+author match | AbsUploadWorkerTest | unit |
| Unit | Progress merge: larger timestamp wins, ties to server | AbsProgressMergeTest | unit |
| Unit | Destination default resolution | DestinationDefaultTest | unit |
| Unit | Server-cached books pinned by default; accounting | CacheAccountingTest | unit |
| Manual | Live server round trip: browse, play, copy, cache | manual register | manual |
| Manual | Wi-Fi gating on real mobile data | manual register | manual |
| Manual | Notification Cancel action on a real device | manual register | manual |
| Manual | Offline playback of a cached server book with the server stopped | manual register | manual |

### Conventions

Matrix rows and manual-register entries land in docs/e2e-testing.md as each
task closes (Task 7.2 rule); the manual rows get register entries with reasons.
The ru pass in Task 9.7 is recorded as manual: the instrumented harness has no
locale-override capability. Queue rows live in the Library > Downloaded tab
(there is no standalone Downloads route).

### Task 9.1 - Connection, settings, AbsClient (3d)

- Settings section: URL / user / password, Connect / Disconnect, status, library
  picker, folder picker, Wi-Fi only, default download destination
- `AbsClient` (Retrofit) with auth interceptor (token header, one silent re-login
  on 401), DataStore keys, MockWebServer ABS fixtures
- Network security configs: release permits cleartext; debug also permits
  loopback cleartext for the test substrate
- Server password Keystore-encrypted at rest; in-memory token holder fed by a
  collector (no synchronous DataStore reads on OkHttp threads)
- **Acceptance:** AbsClientAuthTest green; SettingsAbsE2ETest green; matrix rows
  for Settings pass or are registered in the manual register with a reason.

### Task 9.2 - Source model, browse, states (2d)

- `BookSource.ABS_SERVER` (user-facing "Audiobookshelf"); dropdown entry shown only when configured
- `SourcePreference.AUDIOLIBSHELF` joins preferred source; Home new releases
  resolve to the server's recently-added items when preferred (AUTO unchanged)
- Lenient stored-source parsing: `BookSource.fromStored` falls back instead of
  throwing on unknown values, and the search-cache deserialize is wrapped with
  cache invalidation on parse failure (downgrade safety)
- `AudiobookshelfRepository`: paginated items (limit/page), search, detail,
  covers; server-ordered browse - `sortedBrowse` is bypassed for this source and
  the genre/section chip bar is hidden; `SortedBrowseTest` updated
- Unreachable banner + Retry, empty states, re-auth link; the Home server feed
  shows the same unreachable state (banner + Retry) when the preferred source is
  the server and it cannot be reached
- **Acceptance:** SearchAbsE2ETest green; the ABS Home rows green.

### Task 9.3 - Playback and progress sync (1.5d)

- Stream URI with an ExoPlayer RequestTransformer carrying the Bearer header
- Playback prefers the local cache file when present, matching the design
  ("cache file first, otherwise stream")
- Chapter list from the item; progress seeded from the server on open, reported
  on pause/exit; merge rule (larger position by timestamp, ties to server)
- **Acceptance:** the three Abs PlaybackServiceIntegrationTest rows green;
  AbsProgressMergeTest green.

### Task 9.4 - Destination sheet (1d)

- Modal bottom sheet with explicit subtext, "Remember this choice", scope rules
  (whole-book Download only; never for chapter downloads or server books)
- Settings default destination editing and clearing
- **Acceptance:** DestinationSheetE2ETest green.

### Task 9.5 - Copy-to-server worker, queue, badges (3d)

- Staging dir + WorkManager multipart worker; queue rows in the Downloaded tab
  with cancel/retry; `server_copies` Room table; badge rendering
  (copying/copied/failed) with contentDescriptions; already-on-server normalized
  lookup; 403/404/500 surfaces; Wi-Fi gating; storage accounting (staging never
  counts; eviction keeps the server copy)
- DB version 2 with `Migration(1, 2)` creating `server_copies`; acceptance adds
  a `MigrationTestHelper` test (the schema assets are already wired)
- Upload mirrors the per-chapter chaining pattern (per-file workers) or accepts
  long runtimes with a specified process-death resume; the design's 500
  re-lookup keeps retries idempotent - retries always restart from byte 0
- Cancel cleanup runs outside `doWork` (NonCancellable) so staging is not
  deleted under an in-flight writer; the queue UI is backed by `server_copies`
- The Cancel action on the notification requires a foreground worker
  (`dataSync` FGS type + permission); if it drops from scope, the manual
  register row stays and the notification carries no action
- Upload uses a dedicated OkHttp client (auth interceptor only, no
  RetryInterceptor) with file-backed streaming multipart parts
- **Acceptance:** AbsUploadWorkerTest and AbsMigrationTest green;
  LibraryAbsE2ETest and DownloadQueueE2ETest green.

### Task 9.6 - Server-book caching and library integration (2d)

- Download action on server books caches audio locally, pinned by default;
  offline playback of cached books; Downloaded tab source label; badge derivation
  for played server books
- Authenticated download path for server chapters: the download worker gets an
  auth-aware data source (or an AbsClient-backed fetch) with 401 re-login,
  because the shared unauthenticated client would 401 permanently
- ABS items are often m4a/flac/opus; staging names carry the real extension
  instead of the worker's hardcoded .mp3
- **Acceptance:** serverCachedBookLabelledYourServer and playedServerBookBadged
  green; CacheAccountingTest and AbsDownloadAuthTest green.

### Task 9.7 - Localization and accessibility (0.5d)

- en/ru strings for every new control, badge contentDescription, and failure
  message; TalkBack announce order on rows (title/author then badge)
- **Acceptance:** ru-locale pass over the new screens recorded in the manual
  register (locale-override instrumented runs if the harness gains one).

### Task 9.8 - Release verification (0.5d)

- Manual live-server round trip (browse, play, copy, cache) before the release
  that ships it; smoke script gains ABS checks guarded by "server configured"
- **Acceptance:** manual register entries completed; smoke green.

**Phase 9 milestone: server as source and copy destination, with every control
covered by the matrix above. (~13d)**

---

## Phase 10: Foundation, ABS Defect Fixes, Language Support

Goal: fix the two confirmed shipped defects, lay the data/model foundation every
later phase builds on, and make language a first-class facet.

**This phase splits into two releases.** Task 10.1 (the two ABS defect fixes) is a
small, self-contained hotfix that ships on its own as **v0.0.13**; it touches no
schema and no other task. Tasks 10.2-10.7 are the foundation and ship together in
the next release. The split keeps the safe hotfix decoupled from the riskiest
change (the schema migration).

**Baseline captured 2026-12-06 before any change: 41 unit tests green, 0 failures;
instrumented suite 82 green at the last release verification. Every phase boundary
re-runs both and requires them green.**

### Task 10.1 - ABS defect fixes (0.5d) [ships as standalone v0.0.13]

Two functional defects in shipped Phase 9 code, confirmed against the live test
server (DESIGN.md "Confirmed defects"). This task contains only these fixes and
their tests; it does not include the schema migration or any foundation work:

- **Search shape:** `AbsClient.search` parses `/api/libraries/:id/search` as
  `AbsItemsResponse` (`results`), but the endpoint returns `{book: [{libraryItem}],
  narrators, genres, series, authors, tags}`. Server-source text search returns
  zero books. Add an `AbsSearchResponse` DTO, unwrap `book[].libraryItem`, map to
  `Book`. The grouped shape is retained for entity search (Phase 12).
- **Sort direction:** `AbsClient.items` sends `sortDesc=true/false`; the server
  reads `desc=1/0`, so "Newest" returns ascending. Send `desc=1`/`desc=0`.
- **Fixtures:** correct `SearchAbsE2ETest.seedCannedItems` (it used the items
  `{results}` shape for a browse call and never exercised search) and add a
  search-query test that types a query against the server source and asserts
  results render, using the real `{book: [...]}` shape recorded from the live
  server. Add `AbsSearchResponseTest` (unit, recorded fixture) and a unit test
  asserting the `desc` param and the search envelope parse.
- **Acceptance:** `AbsSearchResponseTest`, `AbsClientSortParamTest`, and the
  instrumented search-query test green against the real shape; existing ABS tests
  stay green. Release v0.0.13 with the mandatory release smoke test.

### Task 10.2 - Domain model extensions (1.5d)

- `Book` gains defaulted fields: `language`, `narrator`, `narrationType`,
  `seriesName`, `seriesPosition`, `publishedYear`, `releaseDate`, `addedAt`,
  `firstSeenAt`, `workKey` (DESIGN.md "Domain model extensions"). `firstSeenAt` is
  the stable personal-library/first-observed date (the fourth date kind; distinct
  from `cached_at`, which is refreshed on re-cache). Defaults keep old cached
  search JSON parseable.
- **Genres become a list.** `Book.genre` (single `String?`) is insufficient for
  genre following and the "New in Your Favourite Genres" shelf; the ABS mapper
  currently keeps only `genres.firstOrNull()`. Add `genres: List<String>` (keeping
  `genre` as the primary for backward compatibility) and populate it from every
  source's full genre list.
- **Language identity carries the source-native value.** `LanguageTag` holds the
  normalised tag (e.g. "de") AND the per-source raw/native value (e.g. IA ISO
  639-2 "deu", LibriVox display name "German", ABS filterdata value). The alias
  table maps three-letter codes AND common English display names (German, French,
  Russian, Japanese, Spanish, Italian, Portuguese, ...) to the normalised tag;
  unknown returns null. Server-side filters always use the source-native value,
  never the normalised tag.
- **Edition identity is explicit, not inferred.** The recording's `language` is the
  text-edition proxy; equivalence between recordings is never inferred from
  title/author (product doc section 7.2). A dedicated `editionKey` is out of scope
  until a trusted identifier exists; until then `language` plus `workKey` (when
  enrichment supplies one) is the only edition signal.
- **`BookEntity` and the Book<->BookEntity mappers carry every new field**, so
  bookmarked and offline books persist language/narrator/series/genres/workKey, not
  just the search-cache JSON path.
- New domain types: `Follow`, `SavedSearch`, `Series`, `SeriesBook`, `UpdateEvent`,
  `SourceCapabilities`, `Shelf`/`ShelfItem`, `EntityType`, `NarrationType`,
  `LanguageTag`.
- **Acceptance:** `LanguageTagsTest` covers "German"/"deu"/"de" and display names;
  `Book` serialization round-trips old and new JSON; a mapper test proves all
  genres and the source-native language value survive `Book` -> `BookEntity` ->
  `Book`.

### Task 10.3 - Room migration 2 to 3 (DONE) (1.5d)

- **Implemented as additive on `books` only:** new nullable columns (language,
  language_native, narrator, narration_type, genres, series_name, series_position,
  published_year, release_date, added_at, first_seen_at, work_key). Hand-written
  `MIGRATION_2_3`, schema export (3.json), `BookEntity` + mapper updates.
- **Genres are a JSON list column** on `books`, not a join table: persists the full
  list (fixing single-genre loss) without touching the BookDao hot path. Phase 12
  genre following reads it from there or promotes to a join table if a query pattern
  demands it (its own migration).
- **Feature tables are deferred to their consuming phase's migration** (the risk-D5
  option), not all in 2 to 3: `follows`/`saved_searches` in Phase 12, `series`/
  `series_books` in Phase 13, `update_events` in Phase 15, `enrichment`/`work_states`/
  `rec_feedback` in Phase 16. Each carries the indexes/foreign keys its queries need.
  This keeps Phase 10 from carrying unused entities for features that land later.
- `publishedYear` maps from the ABS `String?` with a safe parse that ignores bad values.
- `MigrationTestHelper` test seeds a **v1** database, runs the full **1->2->3** path
  (real installs may be at v1), and asserts bookmarks, positions, and `server_copies`
  (created by 1->2) survive and the new columns read and write. First migration test.
- **Acceptance (met):** `Migration2To3Test` (1->2->3) green; existing DAO tests green;
  no destructive SQL.

### Task 10.4 - Source capabilities (0.5d)

- `SourceCapabilities` + `SourceCapabilityRegistry` (per `BookSource`); wire the
  destination sheet and search filters to query capabilities instead of the
  hardcoded `serverConfigured`. `DestinationSheet` renders the SERVER/BOTH options
  conditionally on `supportsCopyToServer` rather than always showing them.
  `serverConfigured` stays as a compatibility delegate so Phase 9 tests pass
  unchanged.
- **Acceptance:** the current `DestinationSheetE2ETest` rows still pass for the
  three existing sources; registry unit test green; capability-gated options
  verified.

### Task 10.5 - Language settings and filtering (1d)

- `AppSettings.preferredLanguages: List<String>` (normalised tags; empty = all) +
  `narrationPreference`. `HUMAN_ONLY` hides SYNTHETIC but keeps UNKNOWN with its
  label (UNKNOWN is never silently treated as human); `ANY` shows all with labels.
  SettingsRepository/DataStore setters; Settings UI (multi-select, "All languages"
  default). `SearchQuery` gains `language`/`narrationType`. Each source builds its
  filter from the **source-native** value (IA 639-2, ABS filterdata value, LibriVox
  raw display name), per Task 10.2; LibriVox filters client-side now, ABS/IA
  server-side in their phases.
- en/ru strings.
- **Acceptance:** `SettingsLanguageE2ETest` (persist, default all-languages); a unit
  test proves each source's filter parameter is built from the native value, not the
  normalised tag.

### Task 10.6 - LibriVox adapter enrichment (1d)

- Map book-level `language` (an English display name such as "German") through the
  Task 10.2 alias table to the normalised tag while retaining the raw value for
  client-side filtering; map narrators from `sections[].readers`, `copyright_year`,
  and the full `genres[]`. No server-side language filter exists (verified), so
  language browsing leans on Internet Archive (Phase 14); this task only surfaces
  and client-filters language on existing flows.
- Re-record fixtures if the live shape changed; `LibriVoxMapperTest` updated.
- **Acceptance:** mapper tests green on recorded fixtures; a German search surfaces
  `language` normalised to "de" with the native "German" retained; an **L1** test
  (fake repo seeded with a language-bearing book) asserts the surfaced label and
  the client-side language filter operate in the UI.

### Task 10.7 - ABS reuse surface and shared test harness (1.5d)

- Extend `AbsApi` with the endpoints the discovery phases reuse but that do not
  exist yet: `GET /api/libraries/:id/personalized`, `GET /api/libraries/:id/series`
  and `/series/:seriesId?include=progress`, `GET /api/libraries/:id/filterdata`,
  `GET /api/me/items-in-progress`, and a typed `/search`. Extend `AbsMetadata`
  with `series: List<{id, name, sequence}>` (the real shape, not just the
  `seriesName` string), `language`, and `narrator(s)`.
- **Probe ABS `/filterdata` before implementation** to learn its language value
  format (the live test server's library has no language data yet, so this is a
  recorded-shape task, not guesswork).
- **Extract a shared ABS test harness** (MockWebServer + locally-built
  `AbsClient`/`AbsBookRepository`, the pattern currently duplicated as
  `SearchAbsE2ETest.configuredRepo()`). There is no `FakeAbsServer` class in the
  repo; earlier references to it are corrected to this harness so Phases 12-15 do
  not re-copy the wiring and every ABS feature tests against the real response
  shape from one corrected fixture source.
- **Acceptance:** `AbsApi` extension compiles; harness unit test parses recorded
  personalized/series/filterdata/search fixtures; existing ABS tests green on the
  harness.

**Phase 10 milestone: v0.0.13 ships the two defect fixes; the foundation release
adds the extended model, migration, capabilities, language, and ABS reuse surface.
(~7d total; ~0.5d of that is the standalone v0.0.13.)**

---

## Phase 11: Home Shelves

Goal: replace the hero card plus two sections with the lane-based shelf Home from
the product doc, using one shared book card and per-lane state. The hero removal
is approved by the maintainer: the mini-player becomes the persistent Home control
surface (it is currently hidden on Home and must be shown there), and full controls
remain on the player screen.

### Task 11.1 - Shelf model and shared book card (1.5d)

- `Shelf`/`ShelfItem` models; one `BookCard` composable (cover-first, progress
  indicator, explicit resume action, optional reason/series label) used by every
  lane. Original neutral placeholder for missing artwork.
- Lane renderer: horizontal `LazyRow` inside the vertical Home `LazyColumn`,
  independent scroll per lane, adaptive card count, partial next card hint.
- **Acceptance:** `BookCard` renders personal and public content identically; a
  Compose screenshot/unit check that all lanes share one card; a rendering test
  passes a CJK + diacritic + long-title fixture (product-doc candidates: a Japanese
  title and Don Quijote) through `BookCard` and a Home lane at large-text, RTL,
  and landscape configurations, asserting diacritics/Unicode render intact, no
  essential action is truncated, and focus is not trapped.

### Task 11.2 - Shelf assembly (2d)

- `HomeShelvesProvider` builds the shelf list: Continue Listening (local positions
  plus ABS progress merge), Recently Available (enabled sources' `getNewReleases`
  plus ABS recently-added via `/personalized`), Explore Genres, cold-start shelves.
  Per-lane independent loaders with loading/empty/error/retry; a failed remote lane
  never hides personal lanes. Cached content retained during refresh.
- **Shelves delivered in this phase are a subset** (Continue Listening, Recently
  Available, Explore Genres, cold-start). Continue Your Series needs Phase 13, New
  From Your Favourites / Recommended / New in Your Favourite Genres need Phases 12
  and 15, and pinned saved-search shelves need Phase 12; the full default order is
  complete only at Phase 15. This incremental delivery is intentional, not a gap.
- Continue Listening merge precedence follows the existing ABS rule (larger
  timestamp wins, ties to server; see `AbsProgressMerge`), stated for the
  cross-source lane. Each shelf's offline source is stated (Follows and positions
  are Room-backed; series membership and recommendation candidates render from
  cache when offline).
- **Acceptance:** `HomeShelvesE2ETest` (lane rendering, per-lane error isolation,
  resume from card, See-all, cold start omits personal lanes, offline usable, and
  multiple unfinished titles render in last-played order with correct progress).

### Task 11.3 - HomeViewModel refactor (1d)

- Produce `List<Shelf>`; refresh membership/order after pause, exit, completion,
  reset, and sync without manual refresh; no network per card render; bounded
  pages. Fold the current book into the first Continue Listening lane. **Remove the
  hero card** (approved) and **show the mini-player on Home** so it replaces the
  hero as the always-available control surface; full controls remain on the player
  screen.
- Each lane keys its load on the resolved source, so a Settings preferred-source
  change reloads only the affected lanes (closes risk 7, which the current
  `lastNewReleasesSource` guard causes).
- **Invert the shipped mini-player test:** `HomeE2ETest.miniPlayerHiddenOnHome`
  currently asserts the bar does NOT exist on Home; it must be updated to assert
  the mini-player IS present and functional on Home, and the related
  `MiniPlayerE2ETest` rows and the `ReadAloudApp` `currentRoute != Screen.Home`
  gate updated. Without this the settled decision contradicts a green test.
- **Acceptance:** `HomeE2ETest` updated and green (including the inverted
  mini-player row and a play/pause + tap-to-open row on Home); completion updates
  shelf membership; a source-switch test proves only affected lanes reload and a
  discovery language/source filter change does not hide personal lanes.

### Task 11.4 - Shelf preferences (0.5d)

- Show/hide/reorder optional shelves, restore defaults (DataStore). Saved-search
  shelves (Phase 12) reuse the same renderer.
- **Acceptance:** preferences persist and restore; `HomeShelfPrefsE2ETest`.

### Task 11.5 - Localization and accessibility (0.5d)

- en/ru strings for shelf titles, See-all, empty/error states; contentDescriptions
  on cards and progress (not colour-alone); TalkBack announce order.
- **Acceptance:** no untranslated strings; ru pass recorded in the manual register.

**Phase 11 milestone: shelf-based Home shipping with consistent cards. (~5.5d)**

---

## Phase 12: Following, Entity Search, Saved Searches

Goal: the discovery entities (authors, series, narrators, genres), follow state,
grouped entity search, and saved queries.

### Task 12.1 - Follow repository and UI (1.5d)

- `FollowRepository` over Room `follows`; provider-scoped identity
  (`source + externalId`) to avoid false merges. Follow/Unfollow on book detail
  (author, genre) and entity pages; consolidated management view in Library.
  Unfollow deletes no books/history/downloads.
- **Acceptance:** `FollowingE2ETest` (follow/unfollow persists, management view,
  same-name entities stay distinct, unfollow keeps history).

### Task 12.2 - Entity search (2d)

- `SearchQuery.entityType`; `EntitySearchRepository` fans out per source, merges
  grouped results, isolates per-source failures, respects pagination/cancellation
  (stale requests never overwrite a newer search). ABS reuses `/search` (grouped)
  plus `/filterdata`; LibriVox uses the `authors` feed; IA uses faceted search.
- **Acceptance:** `EntitySearchE2ETest` (grouped All view, focused types, partial
  results on one source failing, stale-query cancellation).

### Task 12.3 - Entity pages (1.5d)

- Author/Series/Narrator/Genre pages listing works/recordings with Follow; local
  aliases do not merge identities. New screens plus routes in `Screen`.
- **Acceptance:** `EntityPageE2ETest` (author page lists works, narrator page lists
  recordings not same-name authors, genre page filters, Follow present).

### Task 12.4 - Saved searches (1d)

- `SavedSearchRepository` over Room `saved_searches`; save the current query plus
  entity type, filters, sort, source scope from Search; rerun from Library;
  edit/delete; optional pin as a Home shelf. Unsupported filters reported
  accurately, never silently broadened. No notifications implied.
- **Acceptance:** `SavedSearchesE2ETest` (save, rerun, edit, delete, pin to Home,
  unsupported-filter reporting).

**Phase 12 milestone: entity discovery and following. (~6d)**

---

## Phase 13: Series

Goal: series as first-class entities with ordered membership, cross-source
identity, a series detail page, and the Continue Your Series shelf.

### Task 13.1 - Series repository (1.5d)

- `SeriesRepository` over Room `series`/`series_books`; map ABS series identity
  (series id plus sequence) for follows and cross-source shelves; derive from
  cached book metadata where a provider exposes it. Position labels preserved
  (fractional/unknown orders supported); never coerce to integers.
- **Acceptance:** `SeriesRepositoryTest` (membership order, fractional/unknown
  positions, multi-series membership, no invented completeness).

### Task 13.2 - ABS series reuse (1d)

- Series detail plus next-book from `/series/:id?include=progress` and the
  continue-series shelf; map to the local model. Server-calculated recommendations
  stay compatible with local cross-provider reasoning without duplicating cards or
  overwriting server history.
- **Acceptance:** unit test mapping the ABS series response to the local model;
  instrumented test against the shared ABS harness series fixture (Task 10.7).

### Task 13.3 - Series detail page (1.5d)

- Ordered books, completion status, playable editions, follow/unfollow, Find Book
  for missing instalments (explicit, labelled), mark-as-read-elsewhere via
  `work_states` (work-level, reversible, never fabricating playback progress).
  Distinguish work-level completion from per-recording position.
- **Acceptance:** `SeriesDetailE2ETest` (order, completion, missing-instalment Find
  Book, reversible mark-read, no progress fabrication).

### Task 13.4 - Continue Your Series shelf (1.5d)

- One eligible next instalment per active series (from follows or reliable
  history); suppressed while an instalment is actively playing; "missing" (known but
  unavailable, with Find Book) distinct from "next available"; explicit reversible
  skip; preferred-language edition selection without transferring offsets.
- **Acceptance:** `ContinueSeriesE2ETest` with fixtures: missing fourth instalment,
  partial series knowledge, multiple narrations/translations, active series
  listening, same-name series.

**Phase 13 milestone: series continuity across sources. (~5.5d)**

---

## Phase 14: New Public Providers (Internet Archive, Wikimedia Commons)

Goal: the multilingual catalogue backbone and a supplementary open source, behind
a reviewable eligibility manifest.

**Settled execution order (2026-12-06):** the Internet Archive track (Tasks 14.1
manifest, 14.2 provider, 14.3 source registration) runs directly after Phase 10,
ahead of the Home shelves, because the LibriVox API has no language filter and IA
is the multilingual backbone. Task 14.4 (Wikimedia Commons) is a niche supplement
and runs after the Series phase or is deferred. Phases 11-13 have no dependency on
the Internet Archive track. The provider track also validates extensibility: a new
source reuses the catalogue, shelf, and player contracts without duplicating core
features.

### Task 14.1 - Eligibility manifest (1d)

- Committed collection-level JSON: approved collections with quoted evidence (IA
  `librivoxaudio` public-domain statement), credits, licence, per-action
  eligibility (play/download/copy), verification date. Loader plus validation.
  Runtime per-file filtering excludes non-audio/derivatives and detects LibriVox
  mirrors. Unknown rights never imply permission. A means to remove/correct an
  entry without corrupting progress. Source and licence information is surfaced on
  book details for every new provider (not only Wikimedia).
- **Acceptance:** `EligibilityManifestTest` (valid entries load, unverified entries
  excluded, action eligibility per provider, mirror detection).

### Task 14.2 - Internet Archive provider (2.5d)

- `InternetArchiveBookRepository` (`BookSource.INTERNET_ARCHIVE`): advancedsearch
  (`collection:librivoxaudio AND mediatype:audio AND language:<iso639-2>`), metadata
  API (audio `format` filter, mirror detection, three quality tiers plus m4b),
  download via the 302-redirect with range support. Language filter uses the
  source-native 639-2 value from `LanguageTag` (Task 10.2), never the normalised
  tag. Descriptive User-Agent, honour 429/Retry-After, caching.
- **Acceptance:** `InternetArchiveE2ETest` (MockWebServer fixtures: search, details,
  chapters, language filter, derivative exclusion, mirror dedup); mapper unit tests;
  **multi-file chapter resolution** is exercised against a fixture, and real IA
  playback (302 redirect, range, tier selection) is either an L2 media-session test
  or an explicit manual-register row with a reason (it is not claimed from unit
  tests alone).

### Task 14.3 - Source registration (0.5d)

- `BookSource` plus `SourcePreference` enum additions (compile-check the toolchain
  enum bug; keep lenient `fromStored`). **`BookRepositoryRouter.repo()` is an
  exhaustive `when` with no `else`, so adding a source breaks compilation until the
  router is edited; this is the required safety-net edit.** Source dropdown entries;
  capabilities; destination-sheet copy eligibility per provider (only when the
  recording and user/server permission allow it; never bypass the existing
  queue/upload path).
- **Acceptance:** dropdown lists new sources; capability-gated copy; enum
  serialization round-trips; router compiles and routes the new source.

### Task 14.4 - Wikimedia Commons provider (1.5d) [runs after Series or deferred]

- `WikimediaBookRepository` (`BookSource.WIKIMEDIA_COMMONS`): MediaWiki
  categorymembers (`cmcontinue`, cmlimit 500) plus imageinfo (url/mime/
  extmetadata); ogg/opus handling by extension; per-file CC BY-SA attribution UI;
  continuation and licence/credit fields maintained.
- **Acceptance:** `WikimediaE2ETest` (category paging, audio-only filter, attribution
  shown, continuation); mapper unit tests.

### Task 14.5 - Live smoke (0.5d, manual)

- Tagged manual smoke: browse and play an approved IA item and a Wikimedia item
  with correct chapters and metadata; confirm unapproved entries and derivative
  files are excluded. The manual register gains IA/Wikimedia playback rows.
- **Acceptance:** manual register entries completed before the release that ships it.

**Phase 14 milestone: Internet Archive (multilingual backbone) live behind the
manifest; Wikimedia supplement optional. (~6d)**

---

## Phase 15: Recommendations and Your Updates

Goal: explainable local recommendations and a consolidated updates feed. Depends
on following (Phase 12) and benefits from series (Phase 13) and the new providers
(Phase 14, since Your Updates scans enabled sources).

### Task 15.1 - Recommendation engine (2d)

- Pure `RecommendationEngine` (no network inside): signals from follows, preferred
  genres/languages, series relationships, completed/saved books, narrator
  preferences; candidates from accessible catalogues plus cached metadata; bounded,
  cancellable fetches. Reasons grounded in real signals. Suppression of unavailable
  items, the current book, completed works, alternate recordings of completed
  works; diversity; dedupe. Feedback (dismiss/Not interested) suppresses and
  persists with undo/reset, without losing playback history.
- **Work-level suppression and cross-source dedup are best-effort without
  `workKey`** (which only opt-in enrichment supplies). The safe fallback suppresses
  by recording id only and never merges on title/author (product doc section 7.2
  forbids title/author identity). The engine must not claim cross-source dedup it
  cannot deliver; this degradation is stated, not hidden.
- **Acceptance:** `RecommendationEngineTest` (reasons match fixture signals, no
  repeat of current/completed, language eligibility, feedback suppression, no
  invented popularity, and no title/author merge when `workKey` is null).

### Task 15.2 - Recommendation shelves (1d)

- Wire "Recommended for You" and "New From Your Favourites" shelves to the engine;
  refresh on relevant progress/preference/availability change with stable ordering
  and bounded work.
- **Acceptance:** `RecommendationShelfE2ETest` (shelves render with reasons,
  diversity, cold-start labelling).

### Task 15.3 - Your Updates (2d)

- `UpdateRepository` over Room `update_events`; periodic WorkManager scan of enabled
  sources (including ABS `addedAt`/`filterdata`) for new items matching follows;
  idempotent events (dedupe by bookKey plus reason), seen/dismissed, combined
  reasons, first-catalogue-scan flood suppression, in-app feed. Opt-in notifications
  with daily/weekly digest and **per-update-type controls**; the in-app feed stays
  useful when notification permission is denied. A disconnected private source is
  never fetched through public services. **Prerequisite:** the ABS `filterdata`
  endpoint lands in Task 10.7; this task depends on it.
- **Acceptance:** `UpdatesE2ETest` (first-scan no flood, idempotent refresh, combined
  reasons, dismiss/mark-read, digest opt-in, per-type notification controls, in-app
  feed with permission denied, private-data isolation).

**Phase 15 milestone: personalised discovery and updates. (~5d)**

---

## Phase 16: Metadata Enrichment (opt-in)

Goal: optional work/edition identity and authority identifiers, privacy-bounded.
Lowest priority; can ship independently or be deferred.

### Task 16.1 - Enrichment repository (1.5d)

- `EnrichmentRepository`: Open Library (work/edition identity, first-publish-year)
  and Wikidata (author QID, VIAF/GND/LoC), CC0-equivalent data. Opt-in, default
  off. Private titles, server identifiers, follows, history never sent without an
  explicit scoped choice. Cached with provenance (source, confidence, verifiedAt);
  never overwrites reliable original metadata or stable IDs. Polite requests
  (User-Agent, 429 backoff, caching).
- **Acceptance:** `EnrichmentRepositoryTest` (opt-in gating, no private data to
  public endpoints by default, provenance recorded, ambiguous matches unlinked).

### Task 16.2 - Work identity and corrections (1d)

- `workKey` linkage from enrichment; ambiguous matches stay unlinked; user
  corrections take local precedence unless the user explicitly writes supported
  changes to their own server.
- **Acceptance:** `WorkIdentityTest` (linkage, no false merges, correction precedence).

### Task 16.3 - Enrichment UI (1d)

- Enrichment info on book detail (work, original language, publication date with
  provenance); correction management; source and licence information accessible on
  details.
- **Acceptance:** `EnrichmentE2ETest` (detail enrichment renders with provenance,
  correction flow, missing enrichment never blocks playback/discovery).

### Task 16.4 - Localization and accessibility (0.5d)

- en/ru strings; contentDescriptions; TalkBack.
- **Acceptance:** no untranslated strings; ru pass in the manual register.

**Phase 16 milestone: opt-in enrichment. (~4d)**

### Deferred and optional (documented, not scheduled)

Audiocité, Liber Liber, Project Gutenberg Open Audiobooks, Open Audiobooks,
StoryWeaver, and Wolne Lektury (deferred regional provider) are evaluated
individually per the product doc, not integrated by scraping. Local imports, OPDS,
RSS, Audiobookshelf enhancements, multiple servers, SSO, and server administration
are separate opportunities and not blockers.

---

## Phase Summary and Ordering

| Phase | Content | Depends on | Risk | Estimate |
|-------|---------|-----------|------|----------|
| 0 | Scaffolding, DI, theme, nav | - | Low | ~2.5d |
| 1 | Domain model, Room, DataStore, E2E harness | 0 | Low | ~3d |
| 2 | LibriVox search + detail + browse | 1 | Medium (API degraded in places) | ~5.5d |
| 3 | Playback service + player + resume | 2 | Medium | ~7d |
| 4 | Downloads + cache + library + settings | 3 | Medium | ~5d |
| 5 | akniga.org scraping + token flow | 2, 3, 4 | High | ~7d |
| 6 | Localization, polish, release | all | Low | ~3.5d |
| 7 | E2E control coverage | 4, 5, 6 | Low | ~5d |
| 8 | Navigation redesign (Home tab, mini-player, tab semantics) | 7 | Low | ~2d, done |
| 9 | Audiobookshelf source + copy-to-server | 7 | Medium (server API churn, uploads over real networks) | ~13d, done |
| 10 | Foundation: ABS defect fixes, model/storage extensions, capabilities, language | 9 | Low (additive migration) | ~5.5d |
| 11 | Home shelves (lane UI, shared book card, shelf prefs) | 10 | Medium (hero-removal UX needs confirmation) | ~5.5d |
| 12 | Following, entity search, saved searches | 10 | Medium | ~6d |
| 13 | Series (cross-source, ABS reuse, Continue Your Series) | 10, 12 | Medium | ~5.5d |
| 14 | New providers: Internet Archive, Wikimedia Commons + eligibility | 10 | Medium (licences, API churn) | ~6d |
| 15 | Recommendations + Your Updates | 12, 13, 14 | Medium | ~5d |
| 16 | Metadata enrichment (opt-in) | 10 | Low | ~4d |

Phases 2-3 give a usable app (English only). That is a natural checkpoint: use it daily, then decide whether Phase 5's akniga work proceeds as planned.

Phase 7 runs after Phase 6 so the suite covers the finished, localized app. If an earlier feedback loop is preferred, Tasks 7.1 steps 1-2 (navigation + search E2E) can be pulled forward into Phase 2 using the Task 1.5 harness.

Phases 10-16 implement the multilingual catalogue and discovery expansion (DESIGN.md
"Multilingual Catalogue and Discovery").

**Settled execution order (maintainer, 2026-12-06):**

1. **v0.0.13** - Task 10.1 alone (the two ABS defect fixes), standalone.
2. **Phase 10** remainder (10.2-10.7) - the additive foundation.
3. **Phase 14 Internet Archive track** (14.1 manifest, 14.2 provider, 14.3
   registration) - pulled forward directly after Phase 10 because the LibriVox API
   has no language filter and IA is the multilingual backbone.
4. **Phase 11** (Home shelves) -> **Phase 12** (following/entity/saved) ->
   **Phase 13** (series) - the personalised-discovery direction, source-agnostic.
5. **Phase 15** (recommendations, updates) - depends on following, benefits from
   series and the new sources.
6. **Phase 16** (enrichment) - optional, lowest priority.
7. **Phase 14 Wikimedia track** (14.4) - niche supplement, after series or deferred.

Phase numbers stay stable as identifiers; the execution order above is what matters.
Each phase ends with a working, testable state and a green suite.

## Testing Strategy Summary

Four layers, each with a defined scope:

- **Unit (every phase):** DAOs, repositories (MockWebServer), scrapers (HTML fixtures), token manager logic, cache eviction, position math. Runs on JVM, fast, always in CI.
- **E2E (Task 1.5 harness + Phase 7):** every user-facing control, verified at three automation levels - Compose UI (L1), MediaController (L2), adb keyevent/UiAutomator (L3). Runs against fake repositories and recorded fixtures only, so it is deterministic and CI-safe. Full matrix in Phase 7.
- **Integration (tagged, manual):** live LibriVox API, live akniga token flow (Task 5.4 script - explicitly not CI-verifiable). Run before each release.
- **Manual register:** a small, explicit list of things automation cannot honestly cover (real headset hardware, phone-call audio focus). Documented in `docs/e2e-testing.md`, never silently skipped.

Per-task acceptance criteria in Phases 0-6 remain manual on-device checklists during development; Phase 7 converts the player-critical ones into automated tests.

## Key Risks and Mitigations

1. **akniga.org token flow breaks or changes.** Isolated in `AknigaTokenManager` with a browser fallback path. Phase 5 is last, so a failure does not block shipping the LibriVox app.
2. **DDoS-Guard blocking the app's requests.** Challenges are commonly fingerprint-based (TLS/JA3), and OkHttp's default handshake differs from a browser's - realistic headers and cookie persistence alone may not survive a challenge. Mitigations: rate limiting, realistic headers, cookie persistence, challenge detection with friendly error. If blocking becomes chronic, the escape hatch is a WebView-based fetch (documented in Task 5.4, out of MVP scope) or abandoning Phase 5.
3. **LibriVox API instability - partially degraded.** Live probes on 2026-12-05 (v4) show `genre=` 500ing for several values, `since=` ignored, and no full-text search parameter at all (prefix search only). The API is a community-run CodeIgniter app and is not contractual. Fixtures-based tests make further breakage visible immediately; `title=^` prefix search is the load-bearing one - if it breaks, search degrades to exact-title and browse only.
4. **Archive.org availability for audio.** LibriVox audio lives on Archive.org, which occasionally rate-limits or has slow edges, and individual files can move or disappear. The 64kb MP3 variant is smaller and faster; it is the streaming default. URL re-resolution on repeated failure (Tasks 3.4, 5.5) handles moved files.
5. **akniga.org robots.txt conflict.** The `/ajax/` endpoints are disallowed for all user-agents. Accepted for personal use with minimal volume and no redistribution (see Phase 5 policy note). Phase 5 is droppable without affecting the rest of the app.
6. **Scope creep.** Sleep timer, widgets, sharing, and playlists are explicitly out of scope (DESIGN.md "Future Enhancements"). Revisit only after 1.0 ships.
7. **Default-source refresh after a Settings change.** During Phase 9 smoke
   testing, Home's new-releases feed kept showing the previous source's items
   after the preferred source was switched to Audiobookshelf within the same
   session (the search VM resolves its default once per creation by design).
   Verify in the next iteration whether the Home VM's settings collection
   re-loads in a live session; if not, key the load on the resolved source.
8. **Fixtures that match the client instead of the live server hid a shipped bug.**
   The ABS search-shape defect (Task 10.1) survived because the test fixture used
   the items `{results}` shape rather than the real `/search` `{book: [...]}`
   envelope, and no test typed a query against the server source. Mitigation:
   record fixtures from live responses, and for any endpoint the app parses, add at
   least one test that exercises the real response shape end to end.
9. **LibriVox has no server-side language filter (verified 2026-12-06).** Multilingual
   browsing cannot rest on the LibriVox adapter; it leans on Internet Archive
   (`language:` filter). The LibriVox adapter only surfaces language on existing
   flows (Task 10.6). If Internet Archive integration is deferred, multilingual
   browse is limited to the ABS source (`languages.<l>` filter) until Phase 14.
10. **New-provider licences and terms vary per item and jurisdiction.** IA/LibriVox
    rights are US-public-domain per the collection description but vary outside the
    US; Wikimedia audio is mostly CC BY-SA (attribution required). The eligibility
    manifest (Task 14.1) records evidence and per-action eligibility; unknown rights
    never imply permission. Re-verify terms before each release that ships a provider.
11. **Schema migration rollback.** Migration 2 to 3 is additive, but a v2 app cannot
    open a v3 database (Room schema-version check); downgrade means reinstall. The
    `MigrationTestHelper` test proves v2 data survives; the limitation is documented.
12. **ABS server API churn.** The reuse surface (`/personalized`, series, search
    envelope, filterdata, progress fields) was verified against v2.38.0. Re-probe
    before a release that depends on any of it; the corrected shared-harness fixtures
    make breakage visible.
13. **Home hero removal is approved (settled 2026-12-06).** Phase 11 replaces the
    hero card (seek/skip/speed) with lanes; the mini-player becomes the persistent
    Home control surface (shown on Home, where it is currently hidden) and full
    controls remain on the player screen. The shipped `HomeE2ETest.miniPlayerHiddenOnHome`
    test must be inverted so the decision is verified rather than contradicting a
    green test (Task 11.3).
14. **Enrichment privacy.** Open Library/Wikidata enrichment is opt-in and default
    off; private titles, server identifiers, follows, and history must never reach a
    public enrichment endpoint without an explicit scoped choice. `EnrichmentRepositoryTest`
    asserts no private data leaks by default.

## Estimated Effort

Per-task estimates are listed in each task heading. Phase totals:

- Phase 0: ~2.5 days
- Phase 1: ~3 days (includes E2E harness, Task 1.5)
- Phase 2: ~5.5 days
- Phase 3: ~7 days (Media3 service quirks and foreground service config eat time)
- Phase 4: ~5 days
- Phase 5: ~7 days (range 5-10 depending on token flow cooperativity)
- Phase 6: ~3.5 days
- Phase 7: ~5 days (E2E suite + CI gate)
- Phase 9: ~13 days (each task lands with its matrix tests green)
- Phase 10: ~7 days (Task 10.1 defect fixes ship standalone as v0.0.13 in ~0.5 day;
  the 10.2-10.7 foundation is the remaining ~6.5 days)
- Phase 11: ~5.5 days (shelf Home; hero removal approved, mini-player on Home)
- Phase 12: ~6 days (following, entity search, saved searches)
- Phase 13: ~5.5 days (series)
- Phase 14: ~6 days (Internet Archive track pulled forward; Wikimedia optional)
- Phase 15: ~5 days (recommendations, Your Updates)
- Phase 16: ~4 days (opt-in enrichment)

Phases 0-9 total roughly 7-8 weeks part-time (~37-38 working days), with a usable
English-only app after Phase 3. Phases 10-16 add roughly 39 working days for the
full multilingual catalogue and discovery expansion. The first shipped increment is
v0.0.13 (Task 10.1 defect fixes, ~0.5 day), then the Phase 10 foundation plus the
Internet Archive track, then the discovery phases. The maintainer can descope:
Phase 16 is optional, Wikimedia (Task 14.4) is niche, and Phases 11-13 can ship
incrementally as separate releases.