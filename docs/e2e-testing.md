# E2E Testing Guide

## How to run

```bash
# Unit tests (JVM, fast, always in CI)
./gradlew testDebugUnitTest

# Instrumented tests (DAO + E2E + playback integration; needs a device/emulator)
./gradlew connectedDebugAndroidTest

# A single test class
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.readaloud.app.ui.SearchE2ETest
```

The instrumented suite runs under `HiltTestRunner`, which swaps in
`HiltTestApplication` so `@TestInstallIn` fake modules are active.

## Test architecture

- **Fakes:** `app/src/androidTest/java/org/readaloud/app/testing/FakeRepositories.kt`
  - In-memory implementations of all four repository interfaces, shared through
    `FakeHolder`. Every test resets them in `@Before` via `FakeHolder.reset()`.
- **Module replacement:** `FakeRepositoryModule` (@TestInstallIn) replaces
  `RepositoryModule` + `SettingsModule` and provides the fakes plus an
  always-online `NetworkMonitor`.
- **Test tags:** every interactive control carries a `testTag` following the
  `screen.control` convention (`search.field`, `player.playPause`,
  `detail.chapterRow.{id}`, ...). Tag constants live next to each screen
  (e.g. `SearchTags`, `PlayerTags`).
- **Playback integration:** `PlaybackServiceIntegrationTest` exercises the real
  `PlaybackService` + ExoPlayer + MediaController against bundled 3-second test
  MP3s (`app/src/androidTest/assets/test-a.mp3`, `test-b.mp3`) served from
  `file://` URLs.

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
| Home | Empty hero + browse button | HomeE2ETest.emptyHeroShownWithoutPosition | L1 |
| Home | Browse button switches to Search | HomeE2ETest.browseButtonSwitchesToSearch | L1 |
| Home | New releases section + card tap | HomeE2ETest.newReleasesShownFromPreferredSource / newReleaseTapOpensDetail | L1 |
| Home | Hero card with controls (seek/skip/play) | HomeE2ETest.heroShownWithSeededPosition | L1 |
| Home | Hero chapter label | HomeE2ETest.heroChapterLabelShown | L1 |
| Home | Continue row tap resumes + opens player | HomeE2ETest.continueListShownAndTapOpensPlayer | L1 |
| Mini-player | Hidden without book / hidden on Home | MiniPlayerE2ETest.hiddenWithoutLoadedBook, HomeE2ETest.miniPlayerHiddenOnHome | L1 |
| Mini-player | Visible on Search with book + title | MiniPlayerE2ETest.visibleOnSearchWithLoadedBook | L1 |
| Mini-player | Tap opens player | MiniPlayerE2ETest.tapOpensPlayer | L1 |
| Mini-player | Hidden on player screen | MiniPlayerE2ETest.hiddenOnPlayerScreen | L1 |
| Mini-player | Play/pause button | MiniPlayerE2ETest.playPauseButtonOnMiniPlayer | L1 |
| Search | Source chips | SearchE2ETest.sourceChipsSwitchSource | L1 |
| Search | Genre chip bar (scrollable LazyRow) | SearchE2ETest.genreBarScrollsToRevealAllGenres | L1 |
| Search | Genre multi-select toggle | SearchE2ETest.genreMultiSelectQueriesEachGenreAndToggles | L1 |
| Search | akniga section chips (original Russian labels) | SearchE2ETest.genreBarShowsAknigaSectionsWithOriginalLabels | L1 |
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
| Player | Seek | PlaybackServiceIntegrationTest.seekWithinChapter | L2 |
| Player | Auto-advance + position save | PlaybackServiceIntegrationTest.autoAdvanceToNextChapter | L2 |
| Player | Queue from repository | PlaybackServiceIntegrationTest.queueLoadedFromRepository | L2 |
| Player | akniga offset clipping | PlaybackServiceIntegrationTest.aknigaOffsetChaptersClipAtRangeEndsAndAutoAdvance | L2 |
| Library | Empty state | LibraryE2ETest.emptyStateWithoutBooks | L1 |
| Library | Merged rows with badges (All tab) | LibraryE2ETest.mergedRowsWithBadges | L1 |
| Library | Row tap / remove bookmark | LibraryE2ETest | L1 |
| Library | Downloaded tab: management, delete, pin, empty | LibraryE2ETest.downloadedTab* | L1 |
| Settings | All controls persist | SettingsE2ETest | L1 |
| DAO layer | Books/positions/search cache | BookDaoTest, PlaybackPositionDaoTest, SearchCacheDaoTest | instrumented |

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

Release builds are auto-signed with the debug keystore via a guarded signing
config, so `assembleRelease` produces an installable APK directly.

**Rule: never publish a release APK without a runtime smoke test of that exact
artifact** (install the release APK on an emulator, then walk the flows):

```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n org.readaloud.app/.MainActivity
adb logcat -b crash -d          # must be empty
```

Smoke flows (via adb input taps + `uiautomator dump` assertions):
1. App launches on Home; hero/empty state renders; new releases load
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

## Phase 9 control matrix (Audiobookshelf)

| Screen | Control | Test | Level |
|---|---|---|---|
| Settings | ABS section renders when unconfigured | SettingsAbsE2ETest.unconfiguredSectionRendersConnectControls | L1 |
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
| Unit | Auth: login stores token/secret; one silent re-login on 401; repeated 401 surfaces; bearer only for ABS host | AbsClientAuthTest | unit |
| Unit | Upload multipart carries identity + files; 403/500 surface raw | AbsUploadTest | unit |
| Unit | Progress merge: larger timestamp wins, ties to server | AbsProgressMergeTest | unit |
| Unit | Destination resolution: sheet vs direct vs device | DestinationDefaultTest | unit |
| Manual | Live server round trip: browse, play, copy, cache | manual register (docs/akniga-token-flow.md style steps) | manual |
| Manual | Wi-Fi gating on real mobile data | manual register | manual |
| Manual | Notification Cancel action on a real device | manual register | manual |
| Manual | Offline playback of cached server book with server stopped | manual register | manual |

## CI

The unit suite runs on every push (JVM only). The instrumented suite needs an
emulator; on GitHub Actions use the Gradle managed-devices plugin or a
`reactivecircus/android-emulator` action. Live-API suites ( LibriVox fixture
re-recording, akniga token flow) are tagged manual and run before releases:

```bash
# Re-record LibriVox fixtures when the API shape is suspected to have changed
# (see IMPLEMENTATION_PLAN.md Phase 2 for the probe commands)

# Re-verify the akniga token flow
# Follow docs/akniga-token-flow.md steps 1-5 with curl; compare against fixtures
```