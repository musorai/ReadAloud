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
| Global | Bottom nav tabs | NavigationE2ETest | L1 |
| Global | Settings icon | NavigationE2ETest | L1 |
| Search | Source chips | SearchE2ETest.sourceChipsSwitchSource | L1 |
| Search | Genre chip bar (scrollable LazyRow) | SearchE2ETest.genreBarScrollsToRevealAllGenres | L1 |
| Search | Genre multi-select toggle | SearchE2ETest.genreMultiSelectQueriesEachGenreAndToggles | L1 |
| Search | akniga section chips (original Russian labels) | SearchE2ETest.genreBarShowsAknigaSectionsWithOriginalLabels | L1 |
| Search | Search field + typing | SearchE2ETest.typingFiltersResults | L1 |
| Search | Result row tap | BookDetailE2ETest.tappingResultOpensDetail | L1 |
| Search | Bookmark toggle | SearchE2ETest.bookmarkTogglePersists | L1 |
| Search | Error state + retry | SearchE2ETest.errorStateShowsRetry / retryRecoversAfterError | L1 |
| Detail | Play (fresh/resume) | BookDetailE2ETest.playNavigatesToPlayer | L1 |
| Detail | Bookmark toggle | BookDetailE2ETest.detailBookmarkToggles | L1 |
| Detail | Chapter rows | BookDetailE2ETest.detailShowsChapters | L1 |
| Detail | Download all | BookDetailE2ETest.downloadAllEnqueues | L1 |
| Player | Play/pause | PlaybackServiceIntegrationTest.playPauseAndSpeed | L2 |
| Player | Speed control | PlaybackServiceIntegrationTest.playPauseAndSpeed | L2 |
| Player | Seek | PlaybackServiceIntegrationTest.seekWithinChapter | L2 |
| Player | Auto-advance + position save | PlaybackServiceIntegrationTest.autoAdvanceToNextChapter | L2 |
| Player | Queue from repository | PlaybackServiceIntegrationTest.queueLoadedFromRepository | L2 |
| Library | Empty state / listing | LibraryE2ETest | L1 |
| Library | Remove + filter tabs + row tap | LibraryE2ETest | L1 |
| Downloads | Empty / progress rows | DownloadsE2ETest | L1 |
| Downloads | Delete / pin | DownloadsE2ETest | L1 |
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

## Release build verification (mandatory before publishing)

The instrumented suite runs against the DEBUG build. Debug builds automatically get
the INTERNET permission from AGP; release builds do not. A manifest that omits a
permission therefore passes all tests and crashes only in the release artifact.

**Rule: never publish a release APK without a runtime smoke test of that exact
artifact** (install the signed release APK on an emulator, launch, browse, play):

```bash
./gradlew assembleRelease
# sign with the release/debug key, then:
adb install -r ReadAloud-x.y.z.apk
adb shell am start -n org.readaloud.app/.MainActivity
adb logcat -b crash -d          # must be empty
# verify: search loads real data, a book opens with chapters, playback plays
# offline check: adb shell svc wifi disable && svc data disable, force-stop, relaunch
```

History: v0.0.1 shipped without INTERNET in the manifest and crashed on every
launch (SecurityException from DNS on a background dispatcher). Caught only when
a user reported it; reproduced by installing the release APK on the emulator.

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