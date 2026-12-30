# E2E Testing Guide

## How to run

```bash
# Unit tests (JVM, fast)
./gradlew testDebugUnitTest

# Instrumented tests (DAO + E2E + playback integration; needs a device/emulator)
./gradlew connectedDebugAndroidTest

# A single test class
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.readaloud.app.ui.SearchE2ETest
```

The instrumented suite runs under `HiltTestRunner`, which swaps in
`HiltTestApplication` so `@TestInstallIn` fake modules are active. It installs
as `org.readaloud.app.debug` (debug builds carry the `.debug` application id
suffix and the launcher label "ReadAloud Debug"), so a test run never shares
data with an installed release app. `adb` commands that name the package must
use `org.readaloud.app.debug` for debug builds.

## Production-wired suite (D01.3)

A second instrumentation route runs against the REAL application graph - the
file Room database, file-backed DataStore stores, production provider bindings
and the real persistent WorkManager - with NO fake module replaced. It lives
in the same androidTest APK sources (AGP builds one androidTest variant per
module), and the route selects a DIFFERENT runner for that APK at build time:

- Classes: `app/src/androidTest/java/org/readaloud/app/prodwire/`.
- Graph seam: `org.readaloud.app.di.InstrumentationGraph` - the singleton
  graph's `@EntryPoint`, declared in the MAIN source set because entry points
  are woven into the generated component of their own compilation and the
  androidTest APK never repackages the app's classes. Nothing in the app
  calls it; it exists for this route and the follow-on D01.3 slices.
- Runner: `org.readaloud.app.testing.ProdWiredRunner`, made the manifest
  instrumentation of the androidTest APK by the `-Pprodwired` build switch
  (`testInstrumentationRunner` in app/build.gradle.kts). The switch is
  build-time on purpose: the framework creates the application from the
  manifest's runner before any `am instrument` argument is readable, and AGP
  keeps exactly one instrumentation per test APK.
- Fixture package: the `-Pprodwired` app APK installs as the DEDICATED,
  test-only application `org.readaloud.app.prodwire` (launcher label
  "ReadAloud Prodwire"), which exists solely as this route's fixture - it
  never holds real user data, and it coexists on one device with a debug
  install (`org.readaloud.app.debug`, unchanged) and the release app
  (`org.readaloud.app`, unchanged). The runner HARD-REFUSES any other
  package before deleting anything, so it can never wipe a debug or release
  install even if misrouted.
- Reset boundary: the fixture data directories are wiped exactly ONCE per
  fixture lifetime - the first instrumented start whose data dir carries no
  `.prodwired-fixture` marker (normally right after `pm clear` or a fresh
  install). Afterwards nothing resets again: in-run restarts keep their
  state, `am start` relaunches run the real uninstrumented app (no runner,
  no reset), and follow-up instrumented runs keep the previous run's
  persisted state - which is what the persistence-across-death/relaunch
  slices will assert against. A FRESH fixture is explicit:
  `adb shell pm clear org.readaloud.app.prodwire` (or reinstall) before the
  run.

  **Fresh vs reused - which evidence comes from which:** a FRESH fixture
  (marker absent, right after `pm clear`) is where Application-onCreate
  startup evidence is verified from scratch - the first periodic schedule,
  the first store creation, the runner's logged `Fixture reset`. Clear the
  dedicated fixture before a run when fresh-startup evidence is required. A
  REUSED fixture (marker present) instead exercises persistence across runs
  - exactly the state the later process-death/relaunch slices assert
  against. The production-wired cases pass under BOTH: every write case uses
  a per-run identity (Room UUID row; DataStore value picked to differ from
  the actual prior) with its own cleanup, so neither path can pass as a
  no-op. `ProductionStartupTest` logs `Fixture is FRESH/REUSED` (logcat tag
  `ProdwireStartup`) as per-run evidence of which path produced its result -
  the label is the runner's CAPTURED PRE-RESET state, so a fresh launch is
  labeled FRESH even though the runner then writes the marker (a marker
  re-check at test time would always see it and mislabel fresh launches);
  the runner's own `Fixture reset once` / `already reset; keeping existing
  state` lines remain the low-level authority.

Build and run the route explicitly (NOT a gradle connected task - the
package filter keeps every fake suite out of this route):

```bash
./gradlew -Pprodwired assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk   # installs as org.readaloud.app.prodwire
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# optional fresh fixture:
adb shell pm clear org.readaloud.app.prodwire
adb shell am instrument -w \
  org.readaloud.app.prodwire.test/org.readaloud.app.testing.ProdWiredRunner
```

No `-e package` argument is needed: the APK's manifest runner args already
carry a positive `package` filter for `org.readaloud.app.prodwire`, so the
route enumerates EXACTLY the production-wired classes. `-e class <FQCN>`
still works for a single class.

Build WITHOUT the property afterwards to restore the fake-suite APK:

```bash
./gradlew assembleDebugAndroidTest
```

Current inventory: 19 cases in 4 classes - `ProductionStartupTest` (real
`MainActivity` reaches RESUMED through the production graph; production
bindings stay in place: `SettingsRepositoryImpl`, real on-demand
WorkManager), `ProductionFilePersistenceTest` (a production write lands in
the `readaloud.db` FILE, read back by an independent file-backed connection;
the settings write lands in the DataStore file on disk),
`ProductionWorkSchedulingTest` (startup schedules exactly ONE periodic
updates scan on the persistent WorkManager - whose WorkDatabase lives in
`no_backup/androidx.work.workdb`, with `-wal`/`-shm` journals - the persisted
WorkSpec row names the real `UpdatesScanWorker` class and the 12-hour
interval, the scan carries the app's real CONNECTED constraint, it is
expected idle (ENQUEUED; RUNNING accepted if a device fires the first period
early), and KEEP re-schedules keep the SAME work id without duplicating it),
and `ProductionTransportObservationTest` (the first transport-evidence
slice, D01.3 - read the four scope distinctions below before citing it).

Transport-evidence slice distinctions (what is and is NOT claimed):

- Fixture Retrofit vs production transport: the test-constructed Retrofit
  instance wraps the REAL LibriVox API declaration with the PRODUCTION call
  factory and Json reached through `TransportObservationGraph`, but its BASE
  URL is the loopback fixture server - the production Retrofit singletons
  are never re-pointed. Every call is executed by the production client
  chain (retry, ReadAloud User-Agent, per-call timeout, the client's real
  redirect policy); only the endpoint boundary is a fixture (cleartext
  loopback per the shipped network security config - no TLS or credential
  policy is touched, no public source is contacted).
- Unchanged production bindings, changed debug bytes: the entry point lives
  in the app's DEBUG source set (`app/src/debug/java/.../di/
  TransportObservationGraph.kt`), so the DEBUG variant's generated Hilt
  component gains exactly these test-access accessors and the RELEASE
  variant's compilation contains no trace of them. Bindings, providers and
  runtime behavior are unchanged in both variants; the generated components
  are NOT byte-identical across variants or to the foundation's.
- Android evidence PENDING: this slice is compile-verified (debug +
  release + androidTest) and host-verified (a JVM replay drives the same
  fixture routes through a real MockWebServer against the real reconciler,
  including the interleaved bypass, redirect-profile, pinned-fidelity and
  fail-closed scenarios). No DEVICE run has recorded a pass yet - the
  production route is executed by the coordinator; device evidence is
  pending, not claimed.
- Wider device-level outbound observation UNIMPLEMENTED: failing on ANY
  outbound traffic outside the controlled windows (not just traffic to the
  controlled server) has no implementation in this slice - the
  BYPASSED_ON_SERVER detection is scoped to the controlled loopback
  server's own record of what arrived during the case. Coil, downloads,
  ABS, scraper clients, enrichment and worker traffic remain later
  transport slices.

Response-chain scope: the in-app collector records the hops of COMPLETED
response chains only. Failed attempts (the fixture's disconnect-after-
request route) and retried attempts reach the controlled server WITHOUT a
completed in-app response chain, and the reconciliation FAILS CLOSED on
their server-side evidence (BYPASSED_ON_SERVER / MISSING_LEDGER_ENTRY) -
proved by a dedicated failure control; no universal hop claim is made.
Pinned-query fidelity: collectors retain ONLY the pinned query names, and
for those names EVERY value in wire order (repeats repeated, bare
parameters as nulls) - `title=ok&title=changed` cannot masquerade as
`title=ok` and a bare `title` is flagged against the exact singleton
profile (dedicated regression controls); unpinned values are never
retained (debug builds' BASIC request logging may still print the
synthetic loopback URLs - minimization governs retained evidence records,
not debug logs).

The fourteen transport cases: the POSITIVE case drives a LibriVox-shaped
catalogue request and its 301 redirect and reconciles destination, redirect
chain and the pinned request fields (User-Agent, title/format/limit value
sequences) across BOTH collectors - the in-app wire-hop observation
(`ObservingCallFactory`) and the controlled server's own record of device
activity - against a narrow evidence ledger whose EXACT retained query
profile pins the redirect's empty query on both sides; zero violations.
Negatives: an unaccounted request (UNEXPECTED_REQUEST); a request that
never crosses the observed boundary (BYPASSED_ON_SERVER), driven both
sequentially and INTERLEAVED between the catalogue hop and its redirect
(the pairing matches by identity independent of position, attributes the
bypass exactly, and never shifts the legitimate redirect into a false
BYPASSED or a sequence mismatch); a wrong EXPECTED User-Agent on an
observed single-hop fixture (MISSING_REQUIRED_FIELD, once per collector).
Red controls: reordered server records break the matched calls' relative
order (SEQUENCE_MISMATCH naming both calls); a paired field mismatch is
flagged on BOTH collectors with its side named; an unpinned query value is
proven absent from every retained record; a server-only title on the
redirect is flagged as a COLLECTOR_DISAGREEMENT plus a server-side
exact-profile breach; a Location that echoes the request's query onto the
redirect violates the redirect profile on both collectors even though the
collectors agree; a duplicate request cannot reuse a consumed ledger entry
(UNEXPECTED_REQUEST); the fail-closed failure control above; and two
pinned-fidelity regressions (a bare `title` retained as [null] and
`title=ok&title=changed` retained as [ok, changed], each failing the exact
singleton profile on both collectors).

What it deliberately does NOT prove (separate D01.3 slices): external process
death / PID exit + relaunch recovery, worker re-execution after force-stop,
and any live network behaviour.

Suite selection between the two routes is STRUCTURAL, per APK, via the
instrumentation element's manifest runner args (see
app/src/androidTest/AndroidManifest.xml): the default fake-Hilt APK carries
`notAnnotation=org.readaloud.app.prodwire.ProductionWired` (the
@ProductionWired classes are absent from `connectedDebugAndroidTest` - not
skipped in it), and the -Pprodwired APK carries a positive
`package=org.readaloud.app.prodwire` filter (only the production-wired
classes are enumerated there). No route runs the other's cases, and no case
is skipped anywhere.


## Test architecture

- **Fakes:** `app/src/androidTest/java/org/readaloud/app/testing/FakeRepositories.kt`
  - In-memory implementations of all four repository interfaces, shared through
    `FakeHolder`. Every test resets them in `@Before` via `FakeHolder.reset()`.
- **Module replacement:** `FakeRepositoryModule` (@TestInstallIn) replaces
  `RepositoryModule` + `SettingsModule` and provides the fakes plus an
  always-online `NetworkMonitor`. `FakePersistenceModule` (@TestInstallIn)
  replaces `DatabaseModule` + `UpdatesModule`: the test graph runs on ONE
  in-memory Room database and an in-memory updates DataStore, both pinned on
  `FakeHolder` (Hilt builds a component per test method; `PlaybackService`
  outlives tests) and emptied in `FakeHolder.reset()`. The Hilt graph never
  opens the app's database file; `MigrationChainTest` builds its own file on
  purpose, to run the real migrations.
- **Workers:** tests that run a `@HiltWorker` or reach `WorkManager` use
  `WorkManagerTestRule` (`testing/WorkManagerTestRule.kt`), which initializes
  `WorkManagerTestInitHelper` with the injected `HiltWorkerFactory` and a
  `SynchronousExecutor`. Each use starts from an empty in-memory work queue,
  and outside a rule's test there is no WorkManager (`getInstance` throws,
  as it does in any test without the rule). The executor makes the
  *scheduling* synchronous, not the worker: a `CoroutineWorker` still runs
  `doWork()` on `Dispatchers.Default`, and `getWorkInfoById(id).get()` returns
  the state at that moment. Wait with `awaitFinishedWork(id)`.
- **Waiting:** wait for a concrete condition (`composeRule.waitUntil { ... }`,
  `awaitTag`, a recorded fake call), never `Thread.sleep`. An absence check is
  meaningful only after the pipeline that would show the element has reached
  its last observable step. For the playback service, that observable step of
  a start request is its `restoreFromContinue` call (the last statement of
  `loadAndPlay`); see `PlaybackServiceIntegrationTest.startQueue`.
- **Test tags:** every interactive control carries a `testTag` following the
  `screen.control` convention (`search.field`, `player.playPause`,
  `detail.chapterRow.{id}`, ...). Tag constants live next to each screen
  (e.g. `SearchTags`, `PlayerTags`).
- **Playback integration:** `PlaybackServiceIntegrationTest` exercises the real
  `PlaybackService` + ExoPlayer + MediaController against bundled 3-second test
  MP3s (`app/src/androidTest/assets/test-a.mp3`, `test-b.mp3`) served from
  `file://` URLs.
- **D12 playback integrity:** `Phase0PlaybackIntegrityTest` uses the same real
  service/session/controller path with a generated local WAV and a recording
  reporter. Run it alone on the assigned emulator:

  ```bash
  ANDROID_SERIAL=emulator-5556 ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.readaloud.app.service.Phase0PlaybackIntegrityTest
  ```

  The seven cases pin timer checkpoint/pause/volume-restore/30s rewind with zero
  listening delta and a shared edit timestamp; once-only Undo across a service
  restart before smart rewind; per-book clamped pitch through speed and second-
  controller changes plus skip-silence; generation-safe paused-decoder rebuild
  and sensor cleanup; rejection of stale local/remote saves across the sleep
  edit fence; and generation/identity re-checks that prevent a suspended sleep
  or Undo continuation from seeking, persisting or notifying against a newly
  loaded item. The raw ABS body remains the separately verified flat
  `currentTime`/`duration` payload—no `lastUpdate` or listening-delta field is
  invented.

### D12 service/control matrix

| Surface | Contract | Verification |
|---|---|---|
| Own `MediaController` only | Authenticated custom commands arm preset/end-of-chapter timers, cancel, select shake mode, consume sleep Undo, set per-book pitch (±6 semitones), and toggle skip-silence. They are not exported intent controls and are not granted to foreign packages. | `Phase0PlaybackIntegrityTest` plus the existing package-grant tests |
| System UI / Bluetooth / lockscreen | Default transport commands remain available. Speed changes preserve the current pitch and ExoPlayer skip-silence state; D12 custom commands are not added to the system grant. | `pitchSpeedSkipSilenceAndLockscreenPreserveParameters` |
| Sleep effects | Linear-acceleration listening exists only while armed + playing + shake-enabled, with prompt pause/end/destroy cleanup and API-31-guarded double buzz. Timer state is exposed by `PlaybackSessionHolder`, separately from DataStore defaults. | `timerEndPausesRestoresAndPushesZeroListeningTime`, `pausedDecoderRebuildAndSensorCleanupAreGenerationSafe` |
| Rewind notice host | `sleep_rewind_snackbar` formats the actual localized rewind duration and `jump_undo_label` is the separate action. Five minutes is Undo **eligibility**, not snackbar display time: a host snackbar uses 8s, pauses on touch/focus, and uses Indefinite + Close for TalkBack. | Service state covered here; presentation timing belongs to the later UI host |
| Position integrity | Service saves and `ProgressReporter` share a per-book monotonic edit-time mutex. Sleep checkpoint and rewind carry `firedAt` and zero listening delta; Undo precedes smart resume; paused decoder positions remain frozen until the latest rebuild generation; suspended sleep/Undo continuations re-check load generation and item identity before mutation. | All seven `Phase0PlaybackIntegrityTest` cases |

## Adding a control test

1. Add a `testTag` to the control if it does not have one (follow the naming
   convention above).
2. Add the control to the matrix below.
3. Write the test in the screen's E2E class using
   `composeRule.onNodeWithTag(...).performClick()` / `performTextInput()` and
   `composeRule.waitUntil { ... }` for async state.
4. The PR template has a checklist item: a UI control without a matrix row
   fails review.

## Control matrix

| Screen | Control | Test | Level |
|---|---|---|---|
| Global | Bottom nav tabs (Home/Search/Library) | NavigationE2ETest.bottomNavSwitchesToSearchAndLibrary | L1 |
| Global | **REGRESSION: Search tab from book detail** (dead-tap bug) | NavigationE2ETest.regressionSearchTabFromBookDetailLandsOnSearch | L1 |
| Global | **REGRESSION: Search tab from Settings after detail** (stale-screen bug) | NavigationE2ETest.regressionSearchTabFromSettingsAfterDetailLandsOnSearch | L1 |
| Global | Search query survives tab switch | NavigationE2ETest.searchQuerySurvivesTabSwitch | L1 |
| Global | Settings icon + back returns | NavigationE2ETest.settingsOpensAndBackReturns | L1 |
| Global | Downloads management lives in Library | NavigationE2ETest.downloadsManagementLivesInLibraryTab | L1 |
| Home | Empty-hero state with browse button | retired - M17 removed the hero; Home is a lane stack. The cold-start browse button is uncovered (no E2E taps it) | - |
| Home | Browse button switches to Search | uncovered - the cold-start browse button has no E2E | - |
| Home | Recently Available section + card tap | HomeE2ETest.coldStartShowsRecentlyAvailableLane + recentlyAvailableTapOpensDetail | L1 |
| Home | Hero card with controls (seek/skip/play) | retired - M17 removed the hero; playback controls live in the player and the mini-player | - |
| Home | Hero chapter label | retired - M17 removed the hero | - |
| Home | Continue row tap resumes + opens player | HomeE2ETest.continueListeningLaneResumeOpensPlayer | L1 |
| Mini-player | Hidden without book / shown on Home | MiniPlayerE2ETest.hiddenWithoutLoadedBook, HomeE2ETest.miniPlayerShownOnHome (Phase 11 inverts the shipped hidden-on-Home rule) | L1 |
| Mini-player | Visible on Search with book + title | MiniPlayerE2ETest.visibleOnSearchWithLoadedBook | L1 |
| Mini-player | Tap opens player | MiniPlayerE2ETest.tapOpensPlayer | L1 |
| Mini-player | Hidden on player screen | MiniPlayerE2ETest.hiddenOnPlayerScreen | L1 |
| Mini-player | Play/pause button | MiniPlayerE2ETest.playPauseButtonOnMiniPlayer | L1 |
| Search | Source facet scopes and resets | SearchE2ETest.sourceFacetDialogTogglesAndResets | L1 |
| Search | Genre chip bar (scrollable LazyRow) | SearchE2ETest.genreBarScrollsToRevealAllGenres | L1 |
| Search | Genre multi-select toggle | SearchE2ETest.genreMultiSelectQueriesEachGenreAndToggles | L1 |
| Search | akniga section chips (original Russian labels) | SearchE2ETest.genreBarShowsFederatedUnionWithOriginalLabels | L1 |
| Search | Search field + typing | SearchE2ETest.typingFiltersResults | L1 |
| Search | Result row tap | BookDetailE2ETest.tappingResultOpensDetail | L1 |
| Search | Bookmark toggle | SearchE2ETest.bookmarkTogglePersists | L1 |
| Search | Error state + retry | SearchE2ETest.errorStateShowsRetry / retryRecoversAfterError | L1 |
| Detail | Play (fresh/resume) + player immersive | BookDetailE2ETest.playNavigatesToPlayer | L1 |
| Detail | Player back returns to detail | BookDetailE2ETest.playerBackReturnsToDetail | L1 |
| Detail | Bookmark toggle | BookDetailE2ETest.detailBookmarkToggles | L1 |
| Detail | Chapter rows | BookDetailE2ETest.detailShowsChapters | L1 |
| Detail | Download all | BookDetailE2ETest.downloadAllEnqueues | L1 |
| Player | Play/pause | PlaybackServiceIntegrationTest.playPauseAndSpeed | L2 |
| Player | Speed control | PlaybackServiceIntegrationTest.playPauseAndSpeed | L2 |
| Player | D12 timer, rewind/Undo, edit fence and generation-safe continuations | Phase0PlaybackIntegrityTest.timerEndPausesRestoresAndPushesZeroListeningTime / undoPrecedesSmartRewindAcrossServiceRestart / staleSaveCannotOverwriteSleepEditFence / sleepContinuationAfterPlayBookDoesNotRewindReplacement / undoContinuationAfterItemChangeDoesNotSeekReplacement | L2 |
| Player | Pitch, skip-silence, system speed controls | Phase0PlaybackIntegrityTest.pitchSpeedSkipSilenceAndLockscreenPreserveParameters | L2 |
| Player | Paused decoder and shake-sensor lifecycle | Phase0PlaybackIntegrityTest.pausedDecoderRebuildAndSensorCleanupAreGenerationSafe | L2 |
| Player | Seek | PlaybackServiceIntegrationTest.seekWithinChapter | L2 |
| Player | Auto-advance + position save | PlaybackServiceIntegrationTest.autoAdvanceToNextChapter | L2 |
| Player | Queue from repository | PlaybackServiceIntegrationTest.queueLoadedFromRepository | L2 |
| Player | akniga offset clipping | PlaybackServiceIntegrationTest.aknigaOffsetChaptersClipAtRangeEndsAndAutoAdvance | L2 |
| Library | Empty state | LibraryE2ETest.emptyStateWithoutBooks | L1 |
| Library | Merged rows with badges (All tab) | LibraryE2ETest.mergedRowsWithBadges | L1 |
| Library | Row tap / remove bookmark | LibraryE2ETest | L1 |
| Library | Downloaded tab: management, delete, pin, empty | LibraryE2ETest.downloadedTabShowsManagement / downloadedTabDeleteCallsRepository / downloadedTabPinToggle / downloadedTabEmptyState / downloadedTabShowsRunningProgressWithCancel | L1 |
| Settings | All controls persist | SettingsE2ETest | L1 |
| Settings / About | Exact-tag release source Custom Tab, offline Licenses route, and non-affiliation replace stale catalogue attribution | Phase0LicensesOfflineSmokeTest.aboutSourceUsesExactReleaseArchiveAndLicensesRoute | L1 |
| Licenses | Offline SPDX accordions expose complete AGPL/GPL/MIT/BSD/Apache/OFL texts, planned-port inventory, Absorb section 7 permission and third-party attributions; no bottom nav | Phase0LicensesOfflineSmokeTest.offlineAccordionsExposeFullTextsAndAttributions | L1 |
| Recovery | Failed Room open enters standalone non-exported recovery without eager Hilt/Room consumers; Retry preserves failed files, unsafe reset is blocked, verified snapshot exports through SAF and restores atomically before re-migration | Phase0RecoverySafetySmokeTest.failedOpenShowsRecoveryWithoutOpeningDatabaseAgain / restoreExportRetryPreserveFailedFilesAndBlockUnsafeReset | L2 |
| Recovery / FileProvider | All three backup blocks exclude secrets, private artifacts and recovery copies with zero includes; only `cacheDir/exports/` and `cacheDir/external_open/` are shareable, with 24-hour staging retained, content URIs, ClipData read grants and per-application-ID authorities | Phase0RecoverySafetySmokeTest.allThreeBlocksExcludeSecretsArtifactsAndNoIncludes | L2 |
| DAO layer | Books/positions/search cache | BookDaoTest, PlaybackPositionDaoTest, SearchCacheDaoTest | instrumented |
| Library | Saved filter (`library.filter.saved`) uses `library_saved` (Saved / Сохранённые), filters `is_bookmarked`, and keeps backup kind `bookmark` | LibraryFormatScopeChipsE2ETest.savedChipUsesLibrarySavedEnAndRuWithIsBookmarkedColumnUnchanged | L1 |

## Production tag constant control matrix

This roster is the complete reflected public `const val` String inventory for production objects ending in `Tags`; it is not a list of additional controls. Each row links to the existing control/action/disabled-state matrix that owns the behavior. `E2EDocMatrixCoverageTest` and `TagConstantUniquenessTest` discover this inventory recursively from main Kotlin sources, so adding or changing a constant requires updating this roster in the same change. Objects with no String constants (currently `LanguageTags`) have no row. The four legacy `HomeTags.INTEREST_*` accessors are computed aliases of `InterestSheetTags` and intentionally have no duplicate backing constants.

| Tag object | Owning behavior matrix | Constant values |
|---|---|---|
| `BookDetailTags` | [Control matrix](#control-matrix) | `detail.play`, `detail.bookmark`, `detail.downloadAll`, `detail.downloadChapter`, `detail.downloadProgress`, `detail.downloadFailed`, `detail.downloadRetry`, `detail.downloadCancel`, `detail.chapterRow`, `detail.title`, `detail.retry`, `detail.error`, `detail.fallback`, `detail.copyServer`, `detail.followAuthor`, `detail.followNarrator`, `detail.series`, `detail.enrichment`, `detail.whereToListen`, `detail.availableRecordings`, `detail.yandexPaywall`, `detail.sourceAttribution`, `detail.librofmSample`, `detail.librofmBuy`, `detail.yandexAuth`, `detail.availableRecordingRow` |
| `DestinationSheetTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `detail.destinationSheet`, `detail.destination`, `detail.rememberDestination` |
| `DiscoverV2Tags` | [Discovery recommendations matrix](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `discoverV2.list`, `discoverV2.module.browseBy`, `discoverV2.module.intent`, `discoverV2.module.genre`, `discoverV2.module.mosaics`, `discoverV2.module.series`, `discoverV2.module.chartsGlance`, `discoverV2.module.people`, `discoverV2.module.newReleases`, `discoverV2.module.follows`, `discoverV2.seeAll.genre`, `discoverV2.seeAll.series`, `discoverV2.seeAll.chartsGlance`, `discoverV2.seeAll.newReleases`, `discoverV2.seeAll.follows`, `discoverV2.genre.personalize`, `discoverV2.genre.dropdown`, `discoverV2.people.directory`, `discoverV2.chartsGlance.card`, `discoverV2.follow.coldCard`, `discoverV2.follow.open`, `discoverV2.collection.root`, `discoverV2.newReleases.sourcePill`, `discoverV2.newReleases.menu`, `discoverV2.newReleases.manage`, `discoverV2.newReleases.manageAction`, `discoverV2.ratings.card`, `discoverV2.ratings.combined`, `discoverV2.ratings.how`, `discoverV2.ratings.howBox`, `discoverV2.ratings.goodreadsLink` |
| `DiscoveryBookTags` | [Discovery recommendations matrix](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `discoveryBook.title`, `discoveryBook.missing`, `discoveryBook.connect`, `discoveryBook.connectContinue`, `discoveryBook.connectCancel`, `discoveryBook.findCopy`, `discoveryBook.retryCopy`, `discoveryBook.manageSources`, `discoveryBook.sourcePriority`, `discoveryBook.offerRow`, `discoveryBook.outsideFilters`, `discoveryBook.offerAction`, `discoveryBook.candidateRow`, `discoveryBook.externalLink`, `discoveryBook.externalDetails`, `discoveryBook.ratingRow` |
| `DownloadsTags` | [Continue-listing removal & trash matrix](#continue-listing-removal--trash-matrix-030) | `downloads.snackbar`, `downloads.row`, `downloads.delete`, `downloads.pin`, `downloads.storageLabel`, `downloads.empty`, `downloads.progress`, `downloads.workState`, `downloads.retry`, `downloads.cancel`, `downloads.reclaimed` |
| `EntityTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `entity.title`, `entity.kind`, `entity.follow`, `entity.bookRow`, `entity.loading`, `entity.empty`, `entity.unsupported`, `entity.seriesSection`, `entity.seriesRow` |
| `FollowingTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `following.row`, `following.unfollow`, `following.section`, `following.empty` |
| `HomeTags` | [Control matrix](#control-matrix) and [discovery recommendations](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `home.empty`, `home.browseButton`, `home.shelfSection`, `home.topRatedGenres`, `home.shelfLoading`, `home.shelfRetry`, `home.card`, `home.snackbar`, `home.interestInvitation`, `home.genreLane`, `home.genreChip`, `home.seeAll` |
| `ImportBooksTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `importBooks.choose`, `importBooks.preview`, `importBooks.confirm`, `importBooks.cancel` |
| `InterestSheetTags` | [Discovery recommendations matrix](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `home.interestSheet`, `home.interestChip`, `home.interestSave`, `home.interestSkip` |
| `LicensesTags` | [Control matrix](#control-matrix) | `licenses.screen`, `licenses.intro`, `licenses.agpl`, `licenses.gpl`, `licenses.thirdParty`, `licenses.apache`, `licenses.ofl` |
| `LibraryTags` | [Control matrix](#control-matrix) and [continue/trash matrix](#continue-listing-removal--trash-matrix-030) | `library.snackbar`, `library.trash`, `library.trashBadge`, `library.row`, `library.remove`, `library.tabAll`, `library.tabDownloaded`, `library.empty`, `library.progress`, `library.chapterLabel`, `library.downloadBadge`, `library.serverBadge`, `library.following`, `library.savedSearches`, `library.updates`, `library.filter.saved` |
| `MiniPlayerTags` | [Control matrix](#control-matrix) | `miniPlayer.bar`, `miniPlayer.title`, `miniPlayer.playPause`, `miniPlayer.error`, `miniPlayer.retry` |
| `PlayerTags` | [Control matrix](#control-matrix) and [D12 service/control matrix](#d12-servicecontrol-matrix) | `player.back`, `player.playPause`, `player.skipBack`, `player.skipForward`, `player.seekBar`, `player.speedButton`, `player.speedOption`, `player.chaptersButton`, `player.chapterOption`, `player.error`, `player.retry`, `player.chapterLabel`, `player.bookTitle` |
| `SavedSearchesTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `savedSearch.row`, `savedSearch.run`, `savedSearch.pin`, `savedSearch.delete`, `savedSearch.rename`, `savedSearch.renameField`, `savedSearch.renameConfirm`, `savedSearch.empty` |
| `SearchTags` | [Control matrix](#control-matrix) and [discovery recommendations](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `search.field`, `search.openButton`, `search.closeButton`, `search.sortButton`, `search.sortItem`, `search.genreChipBar`, `search.genreChip`, `search.resultRow`, `search.bookmarkToggle`, `search.retry`, `search.saveButton`, `search.saveNameField`, `search.saveConfirm`, `search.errorText`, `search.emptyText`, `search.entitySection`, `search.entityChip`, `search.entityFailure`, `search.noSources`, `search.audioTypeChipBar`, `search.audioTypeChip`, `search.filterSources`, `search.filterLanguages`, `search.sourceDialog`, `search.sourceToggle`, `search.sourceReset`, `search.languageDialog`, `search.languageToggle`, `search.focusTab`, `search.focusTabBar`, `search.partialBanner`, `search.partialRetry`, `search.scopeNote`, `search.manageSources`, `search.coverageNote`, `search.cacheNote`, `search.externalDisclosure`, `search.externalAccept`, `search.externalConnectedOnlyChoice`, `search.externalDismiss`, `search.externalScopeChip`, `search.externalSection`, `search.externalRow`, `search.externalPending`, `search.externalPartial`, `search.externalRetry`, `search.seeAllBooks`, `search.filterAdvanced`, `search.filterSheet`, `search.sortChip`, `search.narrationChip`, `search.durationChip`, `search.listeningChip`, `search.sheetGenreChip`, `search.clearFacets`, `search.sheetDone`, `search.recentBar`, `search.recentItem`, `search.recentClear`, `search.expandModeBar`, `search.expandModeChip`, `search.expandAction`, `search.expandedSection`, `search.expandedWork`, `search.expandedFailure`, `search.disclosureDialog`, `search.disclosureAccept`, `search.disclosureDismiss`, `search.privateLookup`, `search.privateLookupRecipient`, `search.privateLookupApprove`, `search.privateLookupCancel`, `search.privateDialog`, `search.privateAccept`, `search.privateDismiss`, `search.loadMore`, `search.appendError`, `discover.landing`, `discover.browseCard`, `search.categoryDirectory`, `search.categoryFilterField`, `search.categoryItem`, `search.categoryList`, `search.entityBrowsePage`, `search.entityKindSwitcher`, `search.entityBrowseField`, `search.entityBrowseSubmit`, `search.entitySuggestion`, `search.canonicalGenreBar`, `search.canonicalGenreChip`, `search.sortDialog`, `search.categoryUnsupported`, `search.pillFilter`, `search.categoryInfo`, `search.resultsDetails`, `search.coverageDialog`, `search.externalSearchCta`, `search.rowRating` |
| `SeriesDetailTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `seriesDetail.title`, `seriesDetail.kind`, `seriesDetail.follow`, `seriesDetail.bookRow`, `seriesDetail.providerLabel`, `seriesDetail.readElsewhere`, `seriesDetail.finished`, `seriesDetail.loading`, `seriesDetail.empty`, `seriesDetail.unsupported`, `seriesDetail.retry`, `seriesDetail.list`, `seriesDetail.loadMore`, `seriesDetail.missingSection`, `seriesDetail.missingRow`, `seriesDetail.findBook` |
| `SettingsTags` | [Phase 9 matrix](#phase-9-control-matrix-audiobookshelf) and [discovery recommendations](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `settings.sourceToggle`, `settings.speed`, `settings.skip`, `settings.cache`, `settings.autoCleanup`, `settings.version`, `settings.absUrl`, `settings.yandexAccountState`, `settings.yandexSignIn`, `settings.yandexSignOut`, `settings.librofmAccountState`, `settings.litresSignIn`, `settings.librofmSignIn`, `settings.librofmSignOut`, `settings.absUser`, `settings.absPass`, `settings.absConnect`, `settings.absDisconnect`, `settings.absStatus`, `settings.absInsecureDialog`, `settings.absLibrary`, `settings.absFolder`, `settings.absWifi`, `settings.destination`, `settings.language`, `settings.languageClear`, `settings.narration`, `settings.enrichment`, `settings.discovery.searchExternal`, `settings.discovery.externalInRecs`, `settings.discovery.storefront`, `settings.discovery.editInterests`, `settings.sourcePriority`, `settings.discoverySources`, `settings.discoverySources.none`, `settings.shelfToggle`, `settings.shelfUp`, `settings.shelfDown`, `settings.shelfRestore`, `settings.updateNotifications`, `settings.muteType`, `settings.digest`, `settings.notificationPermissionHint`, `settings.notificationSettings`, `about.sourceCode`, `about.licenses` |
| `ShelfListTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `shelfList.row`, `shelfList.loading`, `shelfList.error`, `shelfList.retry`, `shelfList.empty`, `shelfList.loadMore` |
| `SourceChartsTags` | [Discovery recommendations matrix](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `discover.sourceShelf`, `discover.sourceShelf.list`, `discover.sourceShelf.source`, `discover.sourceShelf.measure.POPULAR`, `discover.sourceShelf.measure.TOP_RATED`, `discover.sourceShelf.seeAll`, `sourceShelf.loading`, `sourceShelf.empty`, `sourceShelf.error`, `sourceShelf.retry`, `sourceShelf.enableAudible`, `discover.seriesTag`, `discover.sourceCharts.list`, `discover.sourceCharts.market.US`, `discover.sourceCharts.market.GB`, `discover.sourceCharts.metricButton`, `discover.sourceCharts.marketButton`, `discover.sourceCharts.filterButton`, `discover.sourceCharts.infoButton`, `discover.sourceCharts.infoDialog`, `discover.charts`, `discover.sourceShelf.topRatedGenres`, `discover.sourceCharts.topRatedGenresPage` |
| `SourcePriorityTags` | [Discovery recommendations matrix](#discovery-recommendations-control-matrix-discovery-design-phases-p1-p8) | `sourcePriority.handle`, `sourcePriority.row`, `sourcePriority.up`, `sourcePriority.down` |
| `TrashTags` | [Continue-listing removal & trash matrix](#continue-listing-removal--trash-matrix-030) | `trash.row`, `trash.restore`, `trash.delete`, `trash.meta`, `trash.source`, `trash.empty`, `trash.emptyTrash`, `trash.count`, `trash.snackbar`, `trash.deleteConfirm`, `trash.emptyConfirm` |
| `UpdatesTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `updates.row`, `updates.dismiss`, `updates.markAll`, `updates.empty`, `updates.reason` |
| `WorkTags` | [Phases 10-16 matrix](#phases-10-16-control-matrix-multilingual-catalogue-and-discovery) | `work.title`, `work.author`, `work.year`, `work.provenance`, `work.availability`, `work.checkAvailability`, `work.findAudiobook`, `work.noPlayNotice`, `work.loading`, `work.track` |

## Manual-only register

These controls cannot be honestly automated; verify them by hand before each release:

| Control | Why manual | How to verify |
|---|---|---|
| Real headset hardware buttons | Emulator cannot emulate Bluetooth/headset mic buttons | Pair a headset, test play/pause/next |
| Lock screen media controls | Lock screen UI is not automation-accessible | Play a book, lock the device, check controls |
| Notification action buttons | System UI surface (API 33+ populates from the session, but tap-through is manual) | Play, pull down notifications, tap each action |
| Phone-call audio focus | Requires a real call or telephony simulation | Start playback, place a call, verify pause/duck |
| Offline download resume (Range) | Needs a real flaky network | Kill wifi mid-download, reconnect, verify resume |
| DDoS-Guard challenge behavior | Live-site dependent, non-deterministic | Manual probe of the akniga token flow when reports arrive |

## Release-variant automated tests: investigated, not viable (2026-12-05)

Running the instrumented suite against the minified release variant
(`testBuildType = "release"`) was attempted and abandoned. The **app** APK
minifies fine, but AGP also minifies the **test APK**, and its R8 config only
reads dependency consumer rules - there is no project-level hook to add keep
rules. R8 full mode then strips Hilt's reflectively-loaded test infrastructure
(`HiltTestApplication` loses its `GeneratedComponentManager` interface; the
AutoValue reference from Hilt's testing artifact is another instance). Each
stripped class crashes the instrumentation process before any test runs, and
fixing them one-by-one is unbounded whack-a-mole with no rule-injection point.

The test APK is a harness - minifying it adds risk with no benefit. Release
safety is instead verified by the mandatory manual smoke test below on the
exact minified artifact, plus the app's keep rules (serialization, Room,
Media3) and the debug suite covering all app logic.

## Release build verification (mandatory before publishing)

The instrumented suite runs against the DEBUG build. Debug builds automatically get
the INTERNET permission from AGP; release builds do not. A manifest that omits a
permission therefore passes all tests and crashes only in the release artifact.

Release builds are signed with a pinned key - never the debug keystore. The
key is configured through `local.properties` (`release.storeFile`,
`release.storePassword`, `release.keyAlias`, `release.keyPassword`) or the
`RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` /
`RELEASE_KEY_PASSWORD` environment variables. `assembleRelease` fails with a
message naming the missing properties when the key is not configured. The
debug keystore under `~/.android` is never read for release signing: Android
Studio silently regenerates a missing debug keystore, which would ship a
different certificate.

**Rule: never publish a release APK without a runtime smoke test of that exact
artifact** (install the release APK on an emulator, then walk the flows):

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n org.readaloud.app/.MainActivity
adb logcat -b crash -d          # must be empty
```

Smoke flows (via adb input taps + `uiautomator dump` assertions):
1. App launches on Home; the shelf lanes render; the federated feed loads
2. Tab switch Search -> type query -> results render
3. Book detail opens; chapters listed
4. Play -> player renders; media session PLAYING (real audio)
5. Player back arrow returns; bottom bar hidden on player, visible elsewhere
6. Mini-player appears on Search when a book is loaded; tap opens player
7. Settings: gear opens it full-screen (no bottom bar); back arrow returns
8. Library: All tab lists touched books; Downloaded tab shows management
9. Offline check: `adb shell svc wifi disable && svc data disable`, force-stop,
   relaunch - cached content renders, no crash

History: v0.0.1 shipped without INTERNET in the manifest and crashed on every
launch (SecurityException from DNS on a background dispatcher). Caught only when
a user reported it; reproduced by installing the release APK on the emulator.

## Litres provider matrix (feat/litres)

| Screen | Control | Test | Level |
|---|---|---|---|
| Settings | Litres opt-in round-trip (the Knigavuhe/Yandex/librofm pattern) | SettingsE2ETest extensions (device-tier; the JVM DiscoveryScopeTest covers the scope contract) | L1 |
| Settings | Litres account accordion states (WebView sign-in / chip / expired) | SettingsE2ETest extensions (mocked WebView seam) | L1 |
| Search | Litres cards: Fragment chip + rating badge + DRM flag | SearchE2ETest extensions (fixtures) | L1 |
| Detail | Anonymous: count line + trial row + buy row; the trial plays as the ephemeral preview (no progress rows, no Continue Listening) | BookDetailE2ETest extensions | L1 |
| Detail | Entitled: chapter list + streaming; expired: re-login row; downloaded chapters keep playing after sign-out | BookDetailE2ETest extensions (mocked session) | L1 |
| Detail | Reviews: lazy first page, cursor load-more, bounded per session | BookDetailE2ETest extensions | L1 |
| Downloads | Entitlement gate + failure kinds (session-expired / not-entitled) | ChapterDownloadWorkerTest extensions (unit) | unit |
| Copy | Marker-first + currently-entitled gate at four layers | LibraryAbsE2ETest harness extensions | L1 |
| Privacy | The anonymous client carries no cookies signed-in-or-not; session cookies only to *.litres.ru; three-store sign-out | LitresPrivacyCaptureTest (unit-side interceptor fixtures) | unit |
| Player | Chapter-link URLs resolve to signed content URLs per open | LitresDtoTest + the media-client interceptor unit tests | unit |

## libro.fm provider matrix (0.6.0)

| Surface | Control | Test | Level |
|---|---|---|---|
| Settings | libro.fm opt-in round-trip (the Knigavuhe/Yandex pattern) | SettingsE2ETest.libroFmOptInRoundTrip | L1 |
| Settings | libro.fm account accordion states (form/chip/expired/bad-credentials) | SettingsE2ETest extensions (accordion + the JVM auth-manager contract tests; device-tier suite pending) | L1/L2 |
| Download | owned book -> manifest -> ZIP -> local chapters committed | LibroFmDownloadE2ETest.downloadCommitsRowsAndLocalFiles | L1 |
| Download | the deletion policy (rows + files + progress together) | LibroFmDownloadE2ETest.deletionRemovesRowsFilesAndProgress | L1 |
| Copy | anonymous copy refused at the worker gate | LibroFmDownloadE2ETest.anonymousCopyIsRefusedByTheWorkerGate | L1 |
| Copy | owned+downloaded copy uploads every chapter (staged-count assert) | AbsUploadWorkerTest.libroFmOwnedCopyUploadsEveryChapter (pending-device; the JVM staging-dedup tests cover the identity) | L1 |
| Extraction | zip-slip/caps/corrupt/completeness guards | LibroFmZipAndPolicyTest (JVM) | L2 |
| Ladder | malformed/bot-gate -> per-source FAILED, deep-link fallback | LibroFmBookRepositoryTest + LibroFmHttpClientTest (JVM) | L2 |
| Privacy | the bearer reaches only libro.fm API paths; stripped across redirects; the password travels once | LibroFmHttpClientTest (JVM) | L2 |

## Phase 9 control matrix (Audiobookshelf)

| Screen | Control | Test | Level |
|---|---|---|---|
| Settings | ABS section renders when unconfigured | SettingsAbsE2ETest.unconfiguredSectionRendersConnectControls | L1 |
| Settings | Bad credentials surface on status | SettingsAbsE2ETest.badCredentialsSurfaceOnStatus | L1 |
| Settings | Configured section shows connected state | SettingsAbsE2ETest.configuredSectionRendersConnectedState | L1 |
| Settings | Destination chip persists; Wi-Fi control renders | SettingsAbsE2ETest.wifiAndDestinationPersistToSettings | L1 |
| Search | Dropdown hides server when unconfigured | SearchAbsE2ETest.sourceDialogHidesUnconfiguredServer | L1 |
| Search | Configured source browses server, chips hidden | SearchAbsE2ETest.configuredSourceBrowsesServerAndHidesChips | L1 |
| Search | Dead server surfaces error + retry | SearchAbsE2ETest.deadServerSurfacesErrorState | L1 |
| Detail | Sheet opens for public book when unremembered | DestinationSheetE2ETest.sheetOpensForPublicBookWhenUnremembered | L1 |
| Detail | Picking server enqueues a copy | DestinationSheetE2ETest.pickingServerEnqueuesCopy | L1 |
| Detail | Remembered destination skips the sheet; sheet/remembered BOTH chain a server copy only when `copyAllowed` passes | DestinationSheetE2ETest.rememberedDestinationSkipsSheet + Phase0EntitlementPolicyTest.bothDestinationCannotBypassCopyAllowed | L1 + instrumented policy |
| Library | Copied book shows server badge | LibraryAbsE2ETest.copiedBookShowsServerBadge | L1 |
| Library > Downloaded | Queue lists jobs; cancel removes row; terminal COPIED/COPIED_CHAPTERS_MISSING outcomes can be dismissed without deleting the server item or device audio | LibraryAbsE2ETest.copyQueueListsJobsAndCancelRemovesRow; copied-outcome dismissal remains a manual UI check | L1 + manual |
| Unit | Auth: login stores token/secret; one silent re-login on 401; repeated 401 surfaces; bearer only for ABS host | AbsClientAuthTest | unit |
| Unit | Upload multipart carries identity + files; 403/500 surface raw | AbsUploadTest | unit |
| Unit | Progress merge: larger timestamp wins, ties to server | AbsProgressMergeTest | unit |
| Unit | Destination resolution: sheet vs direct vs device | DestinationDefaultTest | unit |
| Manual | Live server round trip: browse, play, copy, cache | manual register (docs/akniga-token-flow.md style steps) | manual |

**Copy to server (F4.8):**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Marker | The mandatory pre-upload lookup: an item found copies without uploading, an inconclusive answer refuses to upload (FAILED_INCONCLUSIVE), a failure never uploads | AbsUploadWorkerTest.preUploadLookupFoundCopiesWithoutUploading, preUploadLookupInconclusiveRefusesToUpload, lookupFailureNeverUploadsAndTheRetryCapEndsTheJob | L1 (WorkManager) |
| Marker | UPLOAD_SENT is written right before the send; a marker row (UPLOAD_SENT or FAILED_PENDING_SCAN) is poll-only before every provider gate and is never overwritten by an entitlement failure or server mismatch; successful and error response bodies close | AbsUploadWorkerTest.uploadAlways500EndsPendingScanAndNeverReuploads, appCancelDuringUploadKeepsThePendingScanMarker, aMarkerRowWithNoVisibleChaptersStillPolls, stagingFetchFailureNeverMarksUploadSentAndTheRetryRedoesTheLookup + ServerCopyDaoTest (markCopyingUnlessSentInsertsAnAbsentRowAsCopying, markCopyingUnlessSentKeepsAMarkerRow, markCopyingUnlessSentMarksAFailedRowCopying, deleteUnlessMarkedKeepsAMarkerRow) + BookDetailE2ETest.copyToServerOnAPendingScanRowKeepsTheMarker + LibraryAbsE2ETest.retryOfAPendingScanRowRunsPollOnlyWithNoUpload, cancelOfAnUploadSentJobKeepsTheMarkerRow + Phase0EntitlementPolicyTest.markedCopiesStayPollOnlyAndBodiesClose | L1 (WorkManager) + L1 |
| Cap-out | A retry cap ends the job FAILED_PENDING_SCAN (on the next scan it would land), never a silent drop | AbsUploadWorkerTest.uploadAlways500EndsPendingScanAndNeverReuploads, lookupFailureNeverUploadsAndTheRetryCapEndsTheJob | L1 (WorkManager) |
| akniga (D3) | The book's ONE audio file uploads once; chapter offsets post to `/api/items/{id}/chapters` with backoff, and ONLY to an item this app uploaded | AbsUploadWorkerTest.aknigaUploadsSingleFileThenPostsChaptersWithBackoff | L1 (WorkManager) |
| Staging | Chapters stage as files in `files/copy-staging/`; staging survives retries and is deleted in a terminal state; a staging fetch failure never marks UPLOAD_SENT and the retry redoes the lookup | AbsUploadWorkerTest.stagingSurvivesRetriesAndIsDeletedInATerminalState, stagingFetchFailureNeverMarksUploadSentAndTheRetryRedoesTheLookup | L1 (WorkManager) |
| Constraints | Wi-Fi-only copies wait on UNMETERED, otherwise CONNECTED; the queue shows "Waiting for Wi-Fi" while the copy work is ENQUEUED and clears when it runs | LibraryAbsE2ETest.waitingForWifiShowsAndClearsLive (the CopyWifiSettingWatcher re-enqueue itself has no dedicated test - the visible queue behavior is covered) | L1 |
| Both | "Device + server" chains the copy after the last download unit only when `copyAllowed` passes; locked/preview rows disable copy-after, and a copy-after on a pending-scan row never uploads | DownloadRepositoryImplTest.aBothDownloadEnqueuesTheCopyAfterItsLastUnit, bothCopyAfterOnAPendingScanRowNeverUploads + Phase0EntitlementPolicyTest.bothDestinationCannotBypassCopyAllowed | L1 + instrumented policy |
| Queue states | The library names the failure reason; failed statuses are retryable | LibraryAbsE2ETest.copyQueueNamesTheFailureReason + LibraryViewModel.isRetryable (code contract) | L1 |
| Manual | Wi-Fi gating on real mobile data | manual register | manual |
| Manual | Notification Cancel action on a real device | manual register | manual |
| Manual | Offline playback of cached server book with server stopped | manual register | manual |

## Phases 10-16 control matrix (Multilingual Catalogue and Discovery)

Every new feature lands with at least one automated test or a manual-register row
with a reason. Test classes are the deliverable; levels are L1 (Compose UI),
L2 (MediaController), unit (JVM), or manual.

**Phase 10 - Foundation and defect fixes.** The two ABS rows ship standalone as
v0.0.13 (Task 10.1); the rest is the foundation release.

| Area | Control / behaviour | Test | Level | Release |
|---|---|---|---|---|
| ABS | Search envelope parses `{book:[{libraryItem}],...}`; server-source query returns books | AbsSearchResponseTest + SearchAbsE2ETest.serverSourceQueryReturnsBooks (real shape) | unit + L1 | v0.0.13 |
| ABS | Items request sends `desc=1/0`, not `sortDesc` | AbsClientSearchSortTest | unit | v0.0.13 |
| Domain | `Book` round-trips pre-extension cached JSON via defaults; full field set round-trips | BookPersistenceCompatTest | unit | foundation |
| Domain | Language normalisation incl. display names (German/deu/de), subtag preservation, unknown/multilingual null; native value retained | LanguageTagsTest | unit | foundation |
| Domain | All genres + native language + dates survive Book -> BookEntity -> Book | BookPersistenceCompatTest | unit | foundation |
| DB | Migration walk from v1 keeps bookmarks, positions, server_copies; new book columns read and write | MigrationChainTest (walks MIGRATION_1_2..11_12 from any start version) | instrumented | foundation |
| Capabilities | Destination sheet options conditional on supportsCopyToServer; Phase 9 rows unchanged | DestinationSheetE2ETest + SourceCapabilityRegistryTest | L1 + unit | foundation |
| Settings | preferredLanguages + narrationPreference persist; HUMAN_ONLY keeps UNKNOWN labelled | SettingsLanguageE2ETest.preferredLanguagesAndNarrationPreferencePersist + humanOnlyKeepsUnknownLabelled | L1 | foundation |
| Settings | Each source builds its filter from the source-native value, not the normalised tag | LanguageFilterParamTest | unit | foundation |
| LibriVox | Language surfaced on results; the language facet rides the federated appends | LibriVoxMapperTest (fixture) + SearchViewModelTest.genreLoadMoreContinuesTheLandedLanguagesAndFocus | unit + JVM | foundation |
| ABS | Shared MockWebServer harness parses recorded personalized/series/filterdata/search fixtures (no FakeAbsServer class exists) | AbsHarnessTest | unit | foundation |

**Unified catalogue & Discover (UNIFIED_DISCOVER_DESIGN.md rev 2):**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Sources | Per-source discovery enablement; unconfigured server never eligible; empty list = all enabled (lenient migration) | SettingsE2ETest, DiscoveryScopeTest | L1 + unit |
| Sources | Enabling/disabling re-runs discovery; zero eligible sources shows a manage-sources notice, not a spinner | SearchE2ETest.zeroSourcesShowsManageSourcesNotice | L1 |
| Federation | One query merges enabled sources deterministically (round-robin, workKey-then-recording dedupe); per-source outcomes | DiscoveryFederationTest, UnifiedSearchE2ETest.oneQueryMergesResultsFromTwoProviders | unit + L1 |
| Federation | Failing source isolated with a coverage banner; all-failed is an error, not zero matches | UnifiedSearchE2ETest (2 tests) | L1 |
| Scope | A query scoped to disabled sources is explained with a manage-sources action, never broadened | DiscoveryFederationTest.scopeToDisabledSourceIsExplainedNotBroadened | unit |
| Search | No mandatory source choice; optional source facet scopes transiently and resets | SearchE2ETest.sourceFacetDialogTogglesAndResets | L1 |
| Search | Type tabs narrow results without re-querying | UnifiedSearchE2ETest.typeTabsNarrowResultsWithoutReQuerying | L1 |
| Genres | Federated vocabulary union; a genre routes only to sources whose vocabulary carries it, others report unsupported with a coverage note | SearchE2ETest.genreBarShowsFederatedUnionWithOriginalLabels, ExploreGenresE2ETest, DiscoveryFederationTest.genreRoutesOnlyToSourcesWhoseVocabularyCarriesIt | L1 + unit |
| Facets | Filter sheet: sort/narration/duration/listening; unknowns never folded in; local coverage stated; Clear restores | SearchE2ETest.filterSheetAppliesFacetsAndClears, DiscoveryFederationTest | L1 + unit |
| Autocomplete | Recent queries record on submit/close, bounded and clearable | SearchE2ETest.recentQueriesRecordOnSubmitAndClear | L1 |
| IA audio types | Podcast marker query; audiobooks-first merge duplication-free (kept from 0.0.17) | uncovered as an E2E - the audio-type chips have no instrumented test on this branch; the query clause shapes are unit-covered by InternetArchiveQueryTest | - |
| Saved searches | A saved query round-trips the effective discovery semantics (mode, facets, language, sort); legacy JSON decodes to available-only defaults | SavedSearchRepositoryTest.discoveryFacetsSurviveTheRoundTrip, legacyQueryJsonDecodesToAvailableDefaults | L2 |
| Saved searches | Pinned Home shelves rerun the saved query through the federated path | SavedSearchShelfE2ETest | L1 |
| Home | The Recently Available feed is federated (one browse query merges the enabled sources); enablement/server changes re-run it | HomeE2ETest.recentlyAvailableFeedIsFederated | L1 |
| Updates | The scan scope follows source enablement; a disabled source is never scanned | UpdateScannerTest.disabledSourceIsNeverScanned | L2 |
| Shelf list | The See-all list is the federated browse feed; paging follows the repository's hasMore | ShelfListE2ETest | L1 |
| Expanded discovery | The first expansion shows the one-time disclosure; later expansions do not repeat it; one action back removes metadata-only results | ExpandedDiscoveryE2ETest.firstExpandedUseShowsDisclosureOnce | L1 |
| Expanded discovery | The no-match state offers the expand action; it is never taken automatically | ExpandedDiscoveryE2ETest.noMatchOffersTheExpandAction | L1 |
| Expanded discovery privacy | A personal-only scope is confirmed before anything leaves; dismissing keeps available-only results | ExpandedDiscoveryE2ETest.personalScopeRequiresExplicitConfirmation, ExpandedDiscoveryTest (unit: scopeBlocked, request carries the query text only) | L1 + unit |
| Expanded discovery | A metadata-service failure retains the recording results with a partial-coverage note | ExpandedDiscoveryE2ETest.metadataFailureRetainsRecordingResults | L1 |
| Expanded discovery | Verified title matches stay with their recordings; availability is three-state (found / none in sources / check incomplete); failures are never cached; results are bounded | ExpandedDiscoveryTest | unit |
| Work page | The metadata-only work page carries no playback affordances; Check availability and Find audiobook are explicit | ExpandedDiscoveryE2ETest.workPageCarriesNoPlaybackAffordances | L1 |
| Tracked availability | Track/untrack is explicit; the bounded scanner recheck emits one deduplicated availability event per (work, recording); rescans never repeat; a failed check is never unavailability; disabled sources are never rechecked | UpdateScannerTest (4 tracked-work tests), TrackedWorkRepositoryTest, ExpandedDiscoveryE2ETest.workPageTracksAvailabilityExplicitly | L1 + L2 |
| Tracked availability | The migration walk 1->9 keeps user data and creates tracked_works | MigrationChainTest | L2 |
| Work grouping | Verified same-work recordings (enrichment workKey) list as availability options; tapping selects that recording explicitly; unverified same-title never groups | AvailableRecordingsE2ETest (2 tests) | L1 |
| Entity pages | The author page exposes the series the provider attributes to its books | EntitySearchE2ETest.entityChipsRenderAndOpenTheEntityPage | L1 |
| Find Book | Find Book runs the unified search; the no-match state offers expanded discovery (never automatic) | Existing series Find Book tests + ExpandedDiscoveryE2ETest.noMatchOffersTheExpandAction | L1 |
| Offline | Cached discovery is marked, never labelled confirmed live | DiscoveryFederationTest.offlineResultsAreMarkedCached | unit |
| Pagination honesty | A later page's failure never marks a source unavailable while its books are on screen: outcomes merge across pages | UnifiedSearchE2ETest.laterPageFailureNeverMarksASucceededSourceUnavailable, DiscoveryOutcomeMergeTest | L1 + unit |

**Knigavuhe provider (KNIGAVUHE_PROVIDER_DESIGN.md, v0.2.0):**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Opt-in | The empty-list default never includes Knigavuhe; an explicit list enables it; the settings toggle round-trips without collapsing | DiscoveryScopeTest.knigavuheIsOptInOnly, SettingsE2ETest.knigavuheOptInRoundTrip | unit + L1 |
| Exclusion | Intro-only pages (no track block) and paid books (Litres audiotrial URLs) never enter results; card-level prefilter skips them before validation; a malformed page excludes | KnigavuheBookRepositoryTest (3 exclusion tests), KnigavuheScraperTest (paid/intro fixtures) | unit |
| Client contract | Parallel validation batch (no serial gap), bounded retries with backoff, challenge/403 reported never bypassed | KnigavuheHttpClientTest (4 tests) | unit |
| Privacy | Requests carry only the query text and polite headers - no server identifiers or library data | KnigavuheBookRepositoryTest.requestsCarryOnlyTheQueryTextAndPoliteHeaders | unit |

**Yandex Books provider (YANDEX_PROVIDER_DESIGN.md, v0.4.0):**

| Behavior | Test | Level |
|---|---|---|
| Opt-in | The empty-list default never includes Yandex Books; the settings toggle round-trips | DiscoveryScopeTest amendments, SettingsE2ETest.yandexBooksOptInRoundTrip | unit + L1 |
| Persisted query | The Search constant stays byte-identical to the Y0 whitelisted capture (local-drift guard); whitelist rejection at HTTP 200 degrades to the FAILED outcome | YandexGraphQlClientTest (4 tests) | unit |
| Entitlement tiers | The four live shapes (fully-free / locked-rest / multi-track-window / single-partial) map to the exact chapter contract: available = full, partial = capped + stream-only + clipped and never downloadable/copyable, unavailable = locked rows and never playable/downloadable/copyable | YandexBookRepositoryTest (fixtures) + Phase0EntitlementPolicyTest.yandexPreviewAndLockedCopiesRemainUnavailable | unit + instrumented policy |
| Search honesty | Page 0 truncates to pageSize-1 (no fabricated second page); page > 0 is empty without network; results cache | YandexBookRepositoryTest (3 tests) | unit |
| Credential scoping (R11) | The Auth-Token header attaches only to allow-listed authorities; a cross-host 302 strips it; anonymous requests carry nothing | YandexHttpClientTest (3 scoping tests) | unit |
| Auth capture | OAuth fragment/query capture, anti-CSRF state, wrong-state rejection, restore, sign-out; the ABS secret survives Yandex sign-out (R4) | YandexAuthManagerTest (7 tests) | unit |
| Download boundary | Locked rows and fullDurationMs previews are disabled/refused at detail, enqueue, retry and copy-worker boundaries; rotation refresh once per chain; .m4a handling; HLS-variant resolution | Phase0EntitlementPolicyTest.yandexPreviewAndLockedCopiesRemainUnavailable + worker branch (Y2.6) - live register pending | instrumented policy + unit + live |
| Live register (Y4.3) | Anonymous search, free-window playback + boundary stop, paywall deep link, sign-in -> entitled playback -> download -> rotation refresh, real-host cover load | Y4.3 register - pending owner entitled session | L2 (device) |
| Pagination | Exclusion-shrunk pages over-fetch (bounded) so pagination does not stop early | KnigavuheBookRepositoryTest.searchOverfetchesWhenExclusionsShrinkThePage | unit |
| Discovery | Enabled source feeds Discover; disabling excludes new results; card-derived entity chips; genre-lane slug routing | KnigavuheDiscoveryE2ETest (4 tests) | L1 |
| Series | Continue Your Series plans the next instalment across sources; the merged series page lists both providers with per-row labels | KnigavuheSeriesE2ETest.continueYourSeriesPlansAcrossSources, anUnlabelledPartnerIsNotGuessedAsTheNext, mergedSeriesPageLabelsEveryRow | L1 |
| Series matching | Conservative name+author rules: anthology separation, name-order/ё-е normalization, verbatim fractional positions, workKey dedupe | SeriesCrossMatcherTest (7), SeriesMergeTest (6) | unit |
| Series resolution | Химеролог fixture resolves in both directions; persisted partner short-circuits; disabled sources never probed | SeriesCrossResolverTest (5, recorded fixtures) | unit |
| akniga series | Series page parsing (visible listing over undercounting JSON-LD); book "Серия" identity with verbatim position | AknigaScraperTest (3 series tests) | unit |
| Migration | The 1->10 walk keeps user data; follows gain additive partner columns | MigrationChainTest | L2 |
| Rotated URLs | Downloads refresh once on a 4xx and re-enqueue; copies refresh before staging | ChapterDownloadWorkerTest (anHtmlErrorPageFromAnExpiredKnigavuheUrlTriggersTheRotationRefresh, knigavuheRotatedUrlRefreshKeepsThePartNameAndResumes); the copy-side refresh before staging is implemented in AbsCopyWorker but has no dedicated test (live register) | L3 |
| Live register | Opt-in toggle, isolation, genre-lane vocabulary on the release APK | scripts/smoke-test-release.sh Flow 11 (gated on site reachability) | L3 |

**Phase 11 - Home shelves:**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Home | Lanes render with one shared BookCard; consistent across personal/public | HomeShelvesE2ETest.sharedCardAcrossLanes | L1 |
| Home | Per-lane error isolation (a failed remote lane keeps personal lanes) | HomeShelvesE2ETest.laneErrorIsolation | L1 |
| Home | Resume from card starts at saved position | HomeShelvesE2ETest.resumeFromCard | L1 |
| Home | See-all opens the lane's full list (paginated feeds) and rows open the book; non-paginated lanes offer no See all | ShelfListE2ETest (2 tests) | L1 |
| Home | Cold start omits personal shelves, shows discovery | uncovered - the cited method was never written; the intent is partially covered by HomeE2ETest.coldStartShowsRecentlyAvailableLane + continueLaneHiddenWithoutProgress | - |
| Home | Offline usable; cached content retained during refresh | uncovered - no Home offline E2E exists | - |
| Home | Completion updates shelf membership without manual refresh | uncovered - no E2E finishes a book and checks the lanes | - |
| Home | Multiple unfinished titles render in last-played order with correct progress | uncovered - no E2E seeds several positions and checks the lane order | - |
| Home | Discovery language/source filter change does not hide personal lanes | uncovered - no E2E changes discovery filters with a seeded history | - |
| Home | Preferred-source switch reloads only affected lanes (risk 7) | uncovered - the preferred-source setting is retired; the enablement re-run is covered at unit level (HomeViewModelTest.feedGuard) and via SearchE2ETest.zeroSourcesShowsManageSourcesNotice | - |
| Recommendations | Pure engine: grounded reasons, provider-scoped follows, suppression, workKey-vs-recording dedupe, diversity caps, no invented popularity | RecommendationEngineTest (9 unit) | unit |
| Recommendations | Lane renders from real signals with a grounded reason; cold start without signals shows no lane | RecommendationShelfE2ETest (2 tests) | L1 |
| Recommendations | "Not interested" dismisses and persists; snackbar undo restores; playback history untouched | RecommendationShelfE2ETest.notInterestedDismissesAndUndoRestores | L1 |
| Home | Hero removed; **mini-player IS shown and functional on Home** (inverts the shipped `miniPlayerHiddenOnHome`) | HomeE2ETest.miniPlayerShownOnHome + play/pause/tap-to-open rows | L1 |
| Render | CJK + diacritic + long-title intact at large-text, RTL, landscape; no truncated actions, no trapped focus | uncovered - no E2E drives font-scale/RTL/landscape on Home | - |
| Home | Explore Genres lane offers only the source's filterable vocabulary; LibriVox hands off to the search chip bar, the server source opens its genre entity page | ExploreGenresE2ETest (2 tests) | L1 |
| Prefs | Shelf hide removes the lane but not the data; restore defaults brings it back; reorder changes the lane sequence | ShelfPrefsE2ETest (2 tests) | L1 |
| A11y | Card/progress contentDescriptions; not colour-alone | uncovered - BookCard exposes a contentDescription only on the remove action; the card and progress bar have none | - |

**Phase 12 - Following, entity search, saved searches:**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Following | Follow/unfollow persists; management view in Library | FollowingE2ETest | L1 |
| Following | Repository contract: idempotent re-follow, provider-scoped identity, per-type observation | FollowRepositoryTest | instrumented |
| Following | Empty state when nothing followed | FollowingE2ETest.followingEmptyStateShowsWhenNothingFollowed | L1 |
| Following | Toggling the author star off in detail removes the follow | FollowingE2ETest.togglingAuthorOffInDetailRemovesTheFollow | L1 |
| Saved searches | Repository contract: save/rerun/edit/delete/pin; corrupted query skipped | SavedSearchRepositoryTest | instrumented |
| Following | All four entity types can be followed/unfollowed; series/genre arrives with entity pages | FollowRepositoryTest.observeByTypeFilters + entity-page tests | instrumented |
| Following | Same-name entities stay distinct per source and type | FollowRepositoryTest.sameExternalIdDifferentSourceIsADifferentFollow | instrumented |
| Privacy | Public adapters (LibriVox/IA/Wikimedia) carry no ABS auth interceptor or token | PublicAdapterNoAbsAuthTest | unit |
| Entity search | Grouped view + entity chip navigation | EntitySearchE2ETest.entityChipsRenderAndOpenTheEntityPage | L1 |
| Entity search | Envelope groups map to provider-scoped refs (recorded fixtures + source-verified shapes) | AbsEntityMapperTest + AbsReuseSurfaceTest | unit |
| Entity search | Failing source surfaces a notice; other results survive | EntitySearchE2ETest.failingSourceSurfacesTheErrorStateNotZeroMatches | L1 |
| Entity search | Stale query cancelled; newer query wins (entity search rides the same cancellable debounce job) | SearchViewModelTest (cancelled search never writes Error, stale results dropped) - JVM | unit |
| Entity pages | Author page lists the source's books via the server filter; Follow present and provider-scoped | EntitySearchE2ETest.entityChipsRenderAndOpenTheEntityPage | L1 |
| Saved searches | Save, rerun, edit, delete (query, not frozen results) | SavedSearchesE2ETest (saveQueryFromSearchThenRunItFromLibrary, renameUpdatesTheSavedSearchName) | L1 |
| Saved searches | Pin control persists; unsupported filter reported, not broadened | SavedSearchesE2ETest.pinAndDeleteASavedSearch + SavedSearchRepositoryTest.setPinnedControlsThePinnedShelfSource | L1 + instrumented |
| Saved searches | Pinned search renders as a Home shelf titled with the search name; the lane reruns the query against current catalogues; unpinning removes the shelf | SavedSearchShelfE2ETest (2 tests) | L1 |

**Phase 13 - Series:**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Series | Membership order; fractional/unknown positions preserved; replace swaps membership; delete removes rows | SeriesRepositoryTest | instrumented |
| Series | Multi-series membership; same id on different sources stays distinct; work-state read mark is reversible without progress | SeriesRepositoryTest | instrumented |
| ABS | Series response maps to local model (corrected fixture) | AbsSeriesMappingTest + SeriesAbsE2ETest | unit + L1 |
| Series detail | Opened from the book-detail series link; ordered rows with verbatim position labels | SeriesAbsE2ETest.seriesPageShowsOrderAndEvidencedGap | L1 |
| Series detail | Missing instalments only when whole-number labels evidence a gap; Find Book offered explicitly | SeriesAbsE2ETest.seriesPageShowsOrderAndEvidencedGap + SeriesGapsTest (unit) | unit + L1 |
| Series detail | Per-recording completion (finished badge from real playback state); mark-read-elsewhere reversible; no playback progress fabricated | SeriesAbsE2ETest.completionIsPerRecordingAndReadElsewhereIsReversible | L1 |
| Series detail | Book detail records series membership locally from provider metadata | SeriesAbsE2ETest.bookDetailRecordsSeriesMembershipLocally | instrumented |
| Series detail | Mark-read-elsewhere issues no ABS write (local-only state) | planned (work state is local-only by construction) | pending |
| Series detail | Progress denominator shown only when scope/completeness clear | planned | pending |
| Series | Cross-source series merging is out of scope until a trusted identifier exists (provider-scoped follows stay separate) | - (design decision, not a test) | unit |
| Continue Your Series | One eligible next instalment per followed series; finished/read-elsewhere instalments skipped; completeness never invented | ContinueSeriesE2ETest.followedSeriesShowsNextUnfinishedInstalment + ContinueSeriesPlannerTest (firstUnfinishedInstalmentIsPlanned, readElsewhereInstalmentsAreSkipped, partialSeriesKnowledgePlansOnlyFromKnownBooks) | L1 + unit |
| Continue Your Series | Series the listener is inside is suppressed (current book among known instalments); a finished current book still plans the next | ContinueSeriesE2ETest.currentBookSuppressesItsSeriesLane + ContinueSeriesPlannerTest (currentBookSuppressesItsSeriesOnly, anUnfinishedCurrentBookSuppressesItsSeries, aFinishedCurrentBookStillPlansTheSeries) | L1 + unit |
| Continue Your Series | Skip is explicit and reversible (snackbar undo restores the row) | ContinueSeriesE2ETest.skipHidesTheRowAndUndoRestoresIt + ContinueSeriesPlannerTest.skippedSeriesIsExcludedUntilUnskipped | L1 + unit |
| Continue Your Series | Cross-source next only when both sides are labelled; a partner next appears only when the listener progressed into the partner narration; a partner volume labelled like a finished own volume is suppressed; same-name series stay distinct; a book is planned at most once | ContinueSeriesPlannerTest (bothSidesLabelledPlansAcrossSources, aPartnerInProgressOffersItsNextVolume, anUnlabelledPartnerGroupIsNeverGuessedAsTheNext, anUnlabelledPartnerBookIsSuppressedWhenItsLabelMatchesAFinishedOwnVolume, providerGroupedMergePlansFromTheOwnSectionFirst, theMergedInterleaveSurvivesASuppressedPartnerVolume, sameNameSeriesOnDifferentSourcesStayDistinct, aBookIsPlannedAtMostOnceAcrossSeries, duplicateNextInstalmentCollapsesToOneRow) + KnigavuheSeriesE2ETest.anUnlabelledPartnerIsNotGuessedAsTheNext | unit + L1 |
| Continue Your Series | Listings are cached per follow identity with a 10-minute TTL; position saves re-plan from the cache without a refetch; a failed or lapsed cache refetches; a failing follow hides only its own row; a disabled partner loses its rows at plan time and is never fetched | HomeViewModelTest (positionSavesReplanWithoutRefetchingTheListings, retrySeriesLaneRefetchesTheListings, aFailedListingIsNotCachedAndIsRefetched, aLapsedCacheRefetchesOnTheCollectorPath, theTtlPathNeverCancelsARunningSameIdentityFetch, aPartnerPersistedMidFetchDoesNotRestartTheLane, aFailingFollowHidesOnlyItsOwnRowAndIsRefetched, aDisabledPartnerSourceLosesItsRowsAtPlanTime, aDisabledPartnerSourceIsNeverFetched, followFlowAThenBThenAPlansFromFreshCacheAWithoutStickingOnLoading) | unit |
| Continue Your Series | One next instalment per active series; suppressed while playing | ContinueSeriesE2ETest.currentBookSuppressesItsSeriesLane + ContinueSeriesPlannerTest (aBookIsPlannedAtMostOnceAcrossSeries, duplicateNextInstalmentCollapsesToOneRow) | L1 |
| Continue Your Series | Missing vs next-available distinct; explicit reversible skip | ContinueSeriesE2ETest.skipHidesTheRowAndUndoRestoresIt + SeriesDetailViewModelTest (the missing-instalment note) + ContinueSeriesPlannerTest.partialSeriesKnowledgePlansOnlyFromKnownBooks | L1 + unit |
| Series detail | Own listing shows before the partner resolves; an enabled partner merges; a failed own listing is a retryable error; a disabled partner keeps the own listing; incomplete pages show a note, complete pages show none | SeriesDetailViewModelTest (ownListingShowsBeforeThePartnerResolves, anEnabledPartnerMergesIntoTheListing, aFailedOwnListingIsARetryableError, aDisabledPartnerSourceKeepsTheOwnListing, aCompleteOwnPageWithAnIncompletePartnerShowsTheNote, anIncompleteOwnPageShowsTheNoteWithoutAPartner, twoCompletePagesShowNoNote) | unit |
| Continue Your Series | Preferred-language edition selection without transferring offsets | planned (planner takes the provider's order as delivered) | pending |
| Series | Shelf renders from cache when offline | planned (lane fetches through the server filter; offline caching deferred) | pending |

**Phase 14 - New providers:**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Manifest | Valid entries load; unverified excluded; per-action eligibility | EligibilityManifestTest | unit |
| Manifest | LibriVox mirror detection; derivative files excluded | EligibilityManifestTest | unit |
| IA | Search, details, chapters, language filter uses native 639-2 (MockWebServer) | InternetArchiveE2ETest.internetArchiveIsFederatedAndBrowses + languagePreferenceIsSentToIAAsIso6392 | L1 |
| IA | Audio-type chips in query mode: podcast filter sends the subject marker; audiobooks merge tagged-first then untagged, duplication-free (MockWebServer) | uncovered as an E2E - the chips have no instrumented test on this branch; the tagged/rest clause shapes are unit-covered by InternetArchiveQueryTest | - |
| IA | Tagged/rest clause shapes (collections + self-tags; De Morgan exclusions) | InternetArchiveQueryTest | unit |
| Search | Query-mode load-more paginates the search itself (feed pages no longer append to results) | SearchE2ETest.loadMoreAppendsUnderADurationFacet + SearchViewModelTest (paging: continuations, cursors, facet retire) | L1 + unit |
| IA | Audio format filter; mirror dedup; m4b/tier selection | InternetArchiveMapperTest (tier selection, derivative exclusion) | unit |
| IA | Multi-file chapter resolution against a fixture | uncovered - the cited E2E method was never written; the mapper fixtures cover the resolution | - |
| IA | Real playback (302 redirect, range, tier selection) via media session | manual register (the planned L2 playback class was never written) | manual |
| Wikimedia | Category paging (continuation); audio-only filter | retired - no Wikimedia source exists in the app | - |
| Wikimedia | CC BY-SA attribution shown | retired - no Wikimedia source exists in the app | - |
| Detail | Source and licence information accessible on book details for every new provider | retired - no provenance field exists in any provider payload (recorded in the Knigavuhe provider plan); licence notes are static per source (SourceCapabilities) | - |
| Sources | Dropdown lists new sources; capability-gated copy; router routes the new source | retired - no separate registration flow exists; source enablement is Settings-driven and covered by SettingsE2ETest, routing by the federation tests | - |
| Sources | Enum serialization round-trips (toolchain compile check) | BookSourceSerializationTest | unit |
| Live | Approved IA + Wikimedia item browse/play with chapters | manual register (pre-release); the Wikimedia half is retired (no source) | manual |

**Phase 15 - Recommendations and Your Updates:**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Engine | Reasons match fixture signals; priority order; no invented popularity | RecommendationEngineTest (9 unit tests) | unit |
| Engine | No repeat of current/completed/dismissed; workKey dedupe; no title/author merge when workKey is null | RecommendationEngineTest | unit |
| Engine | Language eligibility (match/unknown/mismatch); provider-scoped follows | RecommendationEngineTest | unit |
| Shelves | Recommended lane renders from real signals with grounded reasons; cold start shows no lane | RecommendationShelfE2ETest | L1 |
| Shelves | "Not interested" dismisses and persists; snackbar undo restores; history untouched | RecommendationShelfE2ETest.notInterestedDismissesAndUndoRestores | L1 |
| Updates | First catalogue scan records the baseline and emits nothing; later scans emit only post-baseline matches | UpdateScannerTest (5 tests) | instrumented |
| Updates | Rescans are idempotent; seen/dismissed state never resets | UpdateScannerTest.rescanIsIdempotentAndKeepsSeenState | instrumented |
| Updates | Feed rows carry grounded reasons; dismiss hides; mark-all clears unseen; tap opens the book | UpdatesE2ETest (3 tests) | L1 |
| Updates | Migration 1->7 walk validates against the exported schema (update_events included) | MigrationChainTest | instrumented |
| Updates | Notification delivery rules: master switch gates everything, per-type mutes affect notifications only, digest cadence decides immediate vs deferred | UpdateNotificationRulesTest (5 unit) | unit |
| Updates | Notification settings persist (master, per-type mutes, digest cadence); chips compose only while enabled | SettingsE2ETest.updateNotificationSettingsPersist | L1 |
| Updates | Permission-denied posts nothing and the feed stays the contract | UpdateNotifier permission gate (code contract); feed E2E runs without any notification grant | L1 |
| Updates | Disconnected private source never fetched via public services | UpdateScanner reaches the server only through its own client when configured (code contract); UpdatesE2ETest covers the feed UI | L1 |

**Phase 16 - Enrichment (opt-in):**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Enrichment | Opt-in gating: default off means no request ever leaves the device | EnrichmentRepositoryTest.disabledByDefaultMakesNoRequest | instrumented |
| Enrichment | Exact normalized-title match links the work identity with provenance (source, confidence, verifiedAt) | EnrichmentRepositoryTest.enabledExactMatchLinksTheWorkWithProvenance | instrumented |
| Enrichment | Ambiguous matches stay unlinked and are cached; failures never cached | EnrichmentRepositoryTest (ambiguous + failure tests) | instrumented |
| Enrichment | Query carries only bibliographic data (title, author); no private ids | EnrichmentRepositoryTest.queryCarriesOnlyBibliographicData | instrumented |
| Enrichment | Migration walk validates the enrichment table | MigrationChainTest (1->8) | instrumented |
| Enrichment | Detail line follows the opt-in gate: hidden while off, shows the linked work with provenance when on | BookDetailE2ETest.enrichmentLineFollowsTheOptInGate | L1 |
| Enrichment | Settings toggle persists both directions | SettingsE2ETest.enrichmentTogglePersists | L1 |
| Enrichment | Exact-match workKey writes back to the cached book so recommendation dedupe sees it (engine dedupe unit-tested) | BookDetailViewModel write-back + RecommendationEngineTest.workKeyDedupesAcrossRecordingsWithoutMergingOnTitleAuthor | unit + code contract |

**Phase 16 - Metadata enrichment (opt-in):**

| Area | Control / behaviour | Test | Level |
|---|---|---|---|
| Enrichment | Opt-in gating; default off | EnrichmentRepositoryTest | unit |
| Enrichment | No private data to public endpoints by default | EnrichmentRepositoryTest | unit |
| Enrichment | Provenance recorded; ambiguous matches unlinked | EnrichmentRepositoryTest | unit |
| Work identity | Linkage; no false merges; correction precedence | WorkIdentityTest | unit |
| UI | Detail enrichment renders with provenance; missing never blocks playback | EnrichmentE2ETest | L1 |

## Continue-listing removal & trash matrix (0.3.0)

Data layer and invariants (plan R0/R1):

| Layer | Control | Test | Level |
|---|---|---|---|
| DB | Save path preserves the removal mark (remove, save, still removed) | RoomPlaybackRepositoryTest.savePathPreservesTheRemovalMark | L1 (Room) |
| DB | Removal parks the row with its position; trash queries; restore; permanent delete | RoomPlaybackRepositoryTest | L1 |
| DB | Filtered/unfiltered most-recent pair; unfiltered observations | RoomPlaybackRepositoryTest | L1 |
| Migration | Walk 1->11 against the exported schema + removed_at round trip | MigrationChainTest | L1 |
| Service | Play-start restore at the choke point; holder set on queue-ready | PlaybackServiceIntegrationTest.playStartRestoresARemovedBook | L2 |
| Service | Remove while playing: session continues, saves preserve the mark, live progress | uncovered at service level - the F2 rewrite removed the old integration test; the DB invariant (saves preserve the mark) is covered by RoomPlaybackRepositoryTest.savePathPreservesTheRemovalMark | - |
| Fake | Modeled preservation / restore / includeFinished semantics | FakePlaybackRepositoryBehaviorTest | L1 |

Consumers (R2):

| Surface | Control | Test | Level |
|---|---|---|---|
| Home | Removed books leave the continue lane | HomeE2ETest.removedBooksLeaveTheContinueLane | L1 |
| Library | Removed row loses continue info, keeps bookmark/download membership | LibraryE2ETest.removedBookLosesContinueInfoButKeepsMembership | L1 |
| Library | Removed book without membership leaves the list | LibraryE2ETest.removedBookWithoutMembershipLeavesTheList | L1 |
| Mini-player | Nothing for a removed most-recent with no session | MiniPlayerE2ETest.removedMostRecentShowsNothingWithoutSession | L1 |
| Mini-player | Live session keeps the removed book visible | MiniPlayerE2ETest.liveSessionKeepsRemovedBookVisible | L1 |
| Mini-player | Cold-start resume picks the session book over the most-recent row | MiniPlayerE2ETest.playPauseResumesTheSessionsBookNotTheMostRecent | L1 |
| Player | Cold open with a removed most-recent restores nothing | MiniPlayerE2ETest.coldOpenWithRemovedMostRecentRestoresNothing | L1 |
| Planner | Removed FINISHED instalment stays finished (never re-planned) | ContinueSeriesE2ETest.removedFinishedInstalmentStaysFinishedForThePlanner + ContinueSeriesPlannerTest.aFinishedCurrentBookStillPlansTheSeries | L1 + unit |
| Recommendations | Removed FINISHED book stays suppressed | RecommendationShelfE2ETest.removedFinishedBookStaysSuppressed | L1 |
| Series | Removed FINISHED recording keeps its series-page state | SeriesAbsE2ETest.removedFinishedRecordingKeepsItsSeriesPageState | L1 |
| Discovery | Listening-facet classification does not flip | DiscoveryFederationTest.removedFinishedBookKeepsItsFacetClassification | unit |

Home & Library actions (R3/R4):

| Surface | Control | Test | Level |
|---|---|---|---|
| Home | X removes the card; undo restores with position intact | HomeE2ETest.dismissButtonRemovesCardAndUndoRestores | L1 |
| Home | Long-press menu removes | HomeE2ETest.longPressMenuRemovesCard | L1 |
| Home | Removed card never reappears on its own | HomeE2ETest.removedCardNeverReappearsOnItsOwn | L1 |
| Library | Swipe removes; undo restores | LibraryE2ETest.swipeRemovesContinueRowAndUndoRestores | L1 |
| Library | Long-press menu removes | LibraryE2ETest.longPressRemovesRowInAllTab | L1 |
| Library | Rows without an active position do not react | LibraryE2ETest.rowsWithoutActivePositionDoNotReact | L1 |
| Library > Downloaded | Row stays listed after removal; no re-removal offered | LibraryE2ETest.downloadedTabRowStaysAfterRemoval | L1 |

Trash (R5):

| Surface | Control | Test | Level |
|---|---|---|---|
| Library | Entry badge hidden at zero; counts removals | TrashE2ETest.trashEntryHiddenAtZeroAndCountsRemovals | L1 |
| Trash | Identity listing (source, live progress, removed-at) | TrashE2ETest.trashListsRemovedBooksWithIdentity | L1 |
| Trash | Restore returns an unfinished book to lane AND library | TrashE2ETest.restoreReturnsUnfinishedBookToLaneAndLibrary | L1 |
| Trash | Restored FINISHED book returns to the LIBRARY only | TrashE2ETest.restoreFinishedBookReturnsToLibraryOnly | L1 |
| Trash | Permanent delete erases (never-played again) | TrashE2ETest.permanentDeleteErasesTheBook | L1 |
| Trash | Session-held book blocked; empty trash keeps it and reports | TrashE2ETest.sessionHeldBookIsBlockedAndEmptyTrashKeepsIt | L1 |
| Trash | Row opens the detail; playing from the detail restores | TrashE2ETest.trashRowOpensDetailAndPlayingRestores | L1 |
| Manual | Live trash flow on a device (remove a played book, restore, permanent delete, empty-trash confirmations) | Manual register - the emulator NAT corruption blocked the live smoke path for this release; recorded in the release notes | manual |

Standard behaviours covered by Compose semantics rather than dedicated rows:
the snackbar undo replacement (only the most recent removal is snackbar-undoable;
earlier removals are recoverable from the trash) and the swipe-to-dismiss
threshold.

## Local checks (no CI)

There is no CI: the project has a single contributor and every check runs
locally before a commit:

| Check | Command | What it proves |
|---|---|---|
| Unit tests | `./gradlew testDebugUnitTest` | the JVM unit suite passes |
| Lint | `./gradlew lintDebug` | zero lint errors (there is no lint baseline) |
| Compile instrumented tests | `./gradlew assembleDebugAndroidTest` | the instrumented sources compile against the current DAOs and APIs |
| Instrumented tests (touched classes) | `./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=...` (comma-separate several classes) | the instrumented classes the commit touches pass on an emulator; run those classes before a commit that changes UI, database or playback code. The FULL `./gradlew connectedDebugAndroidTest` suite runs only before a release |

**Future Phase 2.4 — not implemented:** standard/neural product flavors do not
exist in this build. When that later work lands, its `connectedDebugAndroidTest`
wrapper must run `connectedStandardDebugAndroidTest` and then
`connectedNeuralDebugAndroidTest` sequentially, with real connected-test evidence
for both; the current commands above remain the ones to use now.

### UI-test scheduling hazards (learned 2026-12-14, v0.8.2 debug round)

- **The activity launches BEFORE `@Before`.** `createAndroidComposeRule`
  starts the activity in the rule's `before()`, which runs BEFORE `@Before`
  methods; the ViewModel reads settings and starts its collectors
  synchronously inside `onCreate`. A graph reset only in `@Before` therefore
  leaves the first frame rendering the PREVIOUS test's leftover settings
  (interests, toggles), and body writes equal to that processed value never
  re-emit (StateFlow compares full data-class equality). PopularE2ETest AND
  DiscoverySettingsE2ETest reset through a rule ordered BETWEEN the Hilt rule
  and the compose rule; journeys that flip settings toggle OFF→ON with a
  distinguishing field so the emission is always distinct.
- **NEVER run a bounded-retry fetch INLINE in a settings collector.** The
  interest-genres candidate fetch retried with 3s+6s backoff INSIDE the
  HomeViewModel settings collect — a leftover-interests test order blinded
  the collector for exactly 9s, delaying every later settings emission (the
  mixed-mode journey's toggle) by its backoff. Both the interest fetch and
  the charts fetch now run as cancellable `viewModelScope.launch` jobs that
  write + recompute on completion; the charts job re-checks the toggle at
  write time (cancellation is cooperative — a job past its last suspension
  point would otherwise resurrect toggled-off content).
- **A click can be DELIVERED TWICE under full-suite load.** A switch clicked
  once may end up toggled twice (net OFF) — a journey asserting on the
  toggled-ON state then fails against CORRECT product behavior. The
  mixed-mode journey drives the setting through the fake's state instead of
  the switch; the switch's own persistence has its own journey.
- **A passive tag poll cannot see a lane outside the composed viewport.**
  An off-screen LazyColumn/LazyRow child is DISPOSED; poll with a
  `performScrollTo` on the section tag (runCatching-wrapped — the section
  itself may not be composed yet) so the poll forces the lane to compose
  and lay out.
- **Diagnosing a UI timeout:** reproduce order-dependent failures by running
  the suspected predecessor class comma-joined with the failing class (e.g.
  `PlaybackServiceIntegrationTest,DiscoverySettingsE2ETest`) instead of the
  full 8-minute suite; instrument the fake settings repository with a
  change trace (SETTINGS_TRACE in FakeSettingsRepository) and dump the
  built shelves (SHELVES_DEBUG in recomputeShelves) — the state trace plus
  a MediaStore screenshot pin whether the failure is state, render, or
  scroll.

Live-API suites (LibriVox fixture re-recording, akniga token flow) are tagged
manual and run before releases:

```bash
# Re-record LibriVox fixtures when the API shape is suspected to have changed
# (see IMPLEMENTATION_PLAN.md Phase 2 for the probe commands)

# Re-verify the akniga token flow
# Follow docs/akniga-token-flow.md steps 1-5 with curl; compare against fixtures
```

## Discovery recommendations control matrix (discovery design, phases P1-P8)

Appended per phase during implementation (plan: the matrix is append-only, one
section per phase).

| Screen | Control | Test | Level |
|---|---|---|---|
| Search | External-search first-use disclosure (accept / Connected only / dismiss) | DiscoverySearchE2ETest.firstSubmissionShowsTheDisclosureAndHoldsTheExternalQuery, .connectedOnlyChoiceTurnsTheGlobalSwitchOffAndSendsNothing, .dismissalReoffersWithoutRecordingAChoice | ✅ |
| Search | Submitted-query scope chips (All sources / Connected only) | DiscoverySearchE2ETest.scopeChipCancelsAndRestoresTheExternalColumn | ✅ |
| Search | External listing rows (attributed rating, price, verified link-out) | DiscoverySearchE2ETest.firstSubmission… (row + rating), DiscoveryBookE2ETest.externalListingRouteRestoresLocallyWithoutRequests | ✅ |
| Search | Checking more services / partial failure + Retry | DiscoverySearchE2ETest.partialFailureNamesItselfAndRetryRecovers | ✅ |
| Search | Typing and suggestions send NO external query | DiscoverySearchE2ETest.typingNeverQueriesExternalProviders | ✅ |
| Search | Private-library paths send NO external query | DiscoveryBookE2ETest.externalListingRoute… (route request-count assert) + E09 unit-level orchestrator tests | ✅ |
| Home | Interests invitation → sheet → Save/Skip | DiscoveryHomeE2ETest.savePersistsGenresAndCompletesSetup, .skipCompletesSetupWithoutRecordingSelections | ✅ |
| Home | Recommendation card dismissal + Undo (event semantics) | DiscoveryHomeE2ETest.dismissalRecordsTheDominantGroupAndUndoRemovesExactlyItsEvent | ✅ |
| Home | Popular lane measure labels and ordering | PopularE2ETest.popularLaneOrdersByPublishedProof, .popularHidesWhenNothingCarriesPublishedProof | ✅ |
| Popular | Provider chart rows (Audible bestsellers/top-rated): measure labels, published ratings, ordering, shared book view, outage keeps local lane | PopularE2ETest.chartRowsJoinThePopularLaneWithMeasureLabelsAndRatings, .chartCardOpensTheSharedBookView, .aChartOutageKeepsTheLocalPopularLane (scripted chart provider; capability matrix addendum A) | ✅ |
| Book | Shared book view routes and offers | DiscoveryBookE2ETest.externalListingRouteRestoresLocallyWithoutRequests | ✅ |
| Settings | Discovery switches, storefront, interests editor | DiscoverySettingsE2ETest.searchExternalSwitchPersistsTheChoice, .storefrontChipPersistsTheMarketplace, .editInterestsSavesCanonicalIdsFromSettings | ✅ |
| Settings/Home | Mixed mode surfaces retained external listings in For you (no new requests) | DiscoverySettingsE2ETest.mixedModeSurfacesRetainedExternalListingsInTheForYouLane | ✅ |