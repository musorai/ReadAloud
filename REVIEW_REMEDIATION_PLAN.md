# Code Review Remediation - Implementation Plan

**Date:** 7 December 2026 (rev 2 after independent plan review, same date)
**Source:** the full-codebase review of `176b45f` (v0.2.1), re-checked against
`main` at `e2582b9` (v0.3.0: continue-listing removal R0-R6 merged; database
v11, the `PlaybackSessionHolder`, the trash). Finding IDs C*, H*, S* are the
review's; M* and T* numbers are assigned in sections 3 and 4.
**Scope:** every Critical, High and Medium finding, plus the test gaps.
Low findings are listed in section 6 and deferred, except where a phase
rewrites the same code anyway.
**Status:** For review; no code changes yet.
**Branch pattern:** single branch `fix/review-remediation` cut from `main`
(`e2582b9`), with per-phase commits F0-F10. F1 ships early as hotfix 0.3.1
(D1); everything else ships in one release at the end.
**Review:** two independent agents reviewed rev 1 against the code on `main`
(one for F0-F4, one for F5-F10 and the plan's structure). Their 61 findings
(3 blockers) are all incorporated; tasks cite them as (A1-A31) and (B1-B30).
Section 7 records the main changes.

## 0. Decisions, shared rules and verified facts

### 0.1 Decisions for the owner (proposed defaults; reject at review if wrong)

- **D1 - Release cadence.** C1 destroys bookmarks and download records in
  normal use, in every shipped version including 0.3.0. Default: F0.2-F0.5
  and F0.7 plus F1 ship as hotfix 0.3.1 (F1.8) before the rest of the
  program.
- **D2 - Downloads orphaned by C1.** A partial file looks the same as a
  complete one. Default: a start-up reconciler (F4.6) re-verifies each
  orphan against the server's total size, using a freshly resolved URL, and
  re-links it when the sizes match. A file is deleted only on a definite
  mismatch; when verification cannot run (offline, stale URL, server down)
  the file is kept and retried later (A14). Until F4 ships, the hotfix lets
  users clear a book's files by deleting its download (F1.6). Lost bookmarks
  cannot be recovered; the release notes say so.
- **D3 - akniga copy to server.** akniga serves one MP3 per book with
  chapters as time offsets. Default: upload the single file once, then post
  akniga's chapter offsets with `POST /api/items/<id>/chapters` if F0.6
  confirms the endpoint on the owner's server; otherwise the server copy has
  no chapter marks (A22). Alternative: disable copy-to-server for akniga.
- **D4 - Release signing.** The published releases were signed with the
  build machine's `~/.android/debug.keystore` (`app/build.gradle.kts:13-17`).
  Default: copy that keystore to a dedicated release keystore, change its
  store and key passwords with `keytool` (the certificate stays the same),
  back it up off the machine, and read it from `local.properties` or the
  environment (F9.2). No reinstall for anyone. A later move to a new key
  uses an APK Signature Scheme v3 lineage made with `apksigner` (v3 rotation
  needs API 28+; minSdk is 29). Android Studio silently regenerates a
  missing debug keystore, which is why the key must be pinned (A23).
- **D5 - Live ABS verification.** F0.6 needs a real Audiobookshelf server.
  Default: the owner's server, a scratch library, and a test account
  supplied at execution time through the secret prompt (never committed).
- **D6 - Scheme-less ABS URLs.** Default for NEW entries: try `https://`;
  if the TLS connection fails, ask "Connect without encryption?" before
  using `http://`. Existing stored URLs without a scheme are migrated once to
  `http://`, which is what they resolve to today (A15).
- **D7 - Playback error policy.** Default: network-class errors pause and
  show "Connection lost - Retry", keeping the position; HTTP 401/403/404/410
  re-resolve the book once and rebuild the queue at the same point;
  decoder/format errors skip the chapter, capped. No automatic skipping on
  network errors.
- **D8 - Pruning.** The trash owns the lifecycle of `playback_positions`, and
  `update_events` rows (dismissed ones included) are the de-duplication
  record that stops events from reappearing (B8). Default: prune
  `search_cache` (F9.3) and `scan_seen` by age (F8.4) only.

### 0.2 Shared rules for every phase

- **Strings.** Every new user-facing text lands in `res/values/strings.xml`
  and `res/values-ru/strings.xml` in the same commit (A26, B23).
- **Catching.** `catching {}` (F0.4) replaces `runCatching`: an inline
  function, usable in suspend and non-suspend code, that rethrows
  `CancellationException` except a `TimeoutCancellationException` thrown by
  a nested `withTimeout` (that one is a failure, not the caller's
  cancellation) (A21, B30). It decides by exception class, so do not wrap
  `catching` in `withTimeout` and rely on the rethrow: an outer timeout
  comes back as a failure and only cancels at the next suspension point.
- **HTTP clients.** One bare base client owns the connection pool and
  dispatcher (no interceptors, no call timeout). Purpose-built clients derive
  from it with explicit interceptor sets (F6.6). Call timeouts are set per
  call (`call.timeout()`) on API and scraper requests only. Download, copy
  and streaming requests never have a call timeout, because OkHttp's call
  timeout covers reading the whole body (B1, B2).
- **Source results.** From F5.0 on, `search` and `getNewReleases` return a
  `SourcePage` and a failed fetch throws; no repository turns a failure into
  an empty list (B3, B4).
- **Tests and Hilt.** The Hilt test `SingletonComponent` is created per test
  method, and `PlaybackService` outlives a test. The service touches the
  database only through repositories, and any singleton it shares with tests
  (including the in-memory database) is pinned in `FakeHolder` and reset in
  `reset()` (A8). Worker tests use the F0.3 WorkManager test rule.

### 0.3 Verified code facts this plan builds on

- `BookDao.upsert` and `ChapterDao.upsertAll` are `@Insert(REPLACE)`.
  SQLite executes REPLACE as delete-then-insert; `chapters` has
  `ON DELETE CASCADE` to `books` and Room turns foreign keys on, so replacing
  a book deletes its chapters (reproduced in sqlite3 by the review and by
  reviewer A). The `toEntity()` mappers never carry `is_bookmarked`,
  `is_pinned`, `last_played_at`, `is_downloaded`, `local_path`.
- Schema v11 declares no SQL defaults for those flag columns, so a
  partial-entity insert is impossible. Room `@Upsert` avoids the cascade but
  writes every column, so it would still reset the flags.
- minSdk 29 ships SQLite 3.22: no `INSERT ... ON CONFLICT DO UPDATE` (3.24)
  and no `NULLS FIRST` (3.30); plain `ASC` already sorts NULL first (B16).
  The continue-listing R0 pattern (`PlaybackPositionDao.savePreservingRemoval`:
  targeted `UPDATE` + `INSERT OR IGNORE` in `@Transaction`) is the template
  for F1.
- All five `getBookDetails` implementations return chapters built from the
  network response; only their offline fallbacks map database rows (A3).
  Internet Archive chapter ids are file names (`InternetArchiveMappers.kt:89`)
  (A1).
- The shared `OkHttpClient` (`NetworkModule.kt:38-51`) carries
  `RetryInterceptor`, a User-Agent override (`ReadAloud/0.1`) and BASIC
  logging. `ChapterDownloadWorker` and `AbsCopyWorker` use it for audio
  bodies; streaming uses the ABS client, which deliberately has no retry
  (`AbsModule.kt:25-26`) (B1, B2).
- The domain `Chapter` has no local-path field. `enforceCacheLimit()`,
  `cancelBook()`, `touchLastPlayed()`, `updateAudioUrl()`,
  `onChapterSelected()` have no callers; `PlaybackRepository.observePosition`
  exists but emits once.
- Media3 custom session commands must be granted per controller in
  `MediaSession.Callback.onConnect` (A4).
- `HomeViewModel` takes an `@ApplicationContext` for reason labels
  (`HomeViewModel.kt:709-717`); the project has no Robolectric or mockito
  (B12).
- `androidx.work:work-testing` is not a dependency; the manifest removes the
  default WorkManager initializer and instrumented tests run under
  `HiltTestApplication` (A2, B25).
- Main code has 105 `runCatching` calls; none rethrows cancellation.
- Unit tests on `e2582b9`: 224. The `lintDebug` report (21 errors) predates
  `e2582b9`; F0.2 re-runs it (A31). No CI workflow exists, and none is
  planned (owner decision, 7 December 2026: single contributor).
- The ABS API docs require `filter=` values base64- then URL-encoded;
  IMPLEMENTATION_PLAN records the raw form as "verified live". F0.6 settles
  it.

## 1. Phase overview

| Phase | Theme | Findings | Size | Depends on |
|---|---|---|---|---|
| F0 | Safety net: lint, test infra, helpers, live ABS checks | T5, T6, T8, T10 | M | - |
| F1 | Persistence integrity + hotfix 0.3.1 | C1, H14, T3, T4 | M | F0.2-F0.5, F0.7 |
| F2 | Playback | C2, C3, H1-H5, S4, M14, M15, M18 | L | F1 |
| F3 | Audiobookshelf | H6-H11, S3, S5, M16, M25-M31 | L | F0.6, F2.5 |
| F4 | Downloads and copy to server | C4, H12, H13, H15, M19-M24 | L | F1, F2.1, F2.5, F3.1, F3.2, F3.6 |
| F5 | Source result contract; akniga and Knigavuhe | C5, H17, H26-H28, M9-M13 | L | F0.4 |
| F6 | JSON sources, HTTP clients, networking | H29-H32, S1, M1-M8, M51 | M | F0.4, F5.0 |
| F7 | Discovery, search, Home | H16, H18-H21, M17, M32-M41 | L | F2.8, F5.0, F6 |
| F8 | Series, updates, notifications | H22-H25, M42-M49 | M | F5, F6, F7 |
| F9 | Security, privacy, release hygiene | S2, S6, M50 | S | F3, F4.6 |
| F10 | Docs, test register, acceptance, release | T7, docs drift | M | all |

### 1.1 Execution lanes (owner decision, 7 December 2026)

After F0, the work runs in four parallel lanes. Each lane executes packages
(groups of plan tasks) in order; task IDs and the traceability table are
unchanged.

| Lane | Machine, emulator | Packages, in order |
|---|---|---|
| 1 Storage and playback | this Mac, emulator-5554 | F1 -> 0.3.1 release -> F2 -> F4 -> F9.1, F9.2 |
| 2 Sources | this Mac, RA_Lane2 | F5 (incl. F5.0) -> F6 -> F8.2-F8.4, F8.6 (scan side), F8.7 -> F7.2 -> F8.5, F8.8 (series page states) |
| 3 Audiobookshelf | mpro | F3 without F3.5/F3.7 -> F3.5 (after F0.6) -> F3.7 (after F2.5 merges) -> F9.3 |
| 4 UI and domain | mpro | F7.0 (also removes the dead Home hero code, M17) -> F7.3-F7.10 -> F8.1, F8.6 (permission UI), F8.8 (SeriesMerge, SeriesGaps) -> rest of F7.11 |
| End | this Mac | the rest of F7.1 -> F10 |

Cross-lane waits: F4 needs F3.1, F3.2 and F3.6 merged; F7.2 needs F7.0;
F8.5 needs F7.5; F3.7 needs F2.5; F9.1 needs F3.9 and F4.6.

Rules:
- Every package starts from the current head of `fix/review-remediation`,
  is implemented, reviewed and fixed in its own checkout, then merged back;
  the unit suite and `assembleDebugAndroidTest` run after every merge.
- Nothing outside lane 1 merges before 0.3.1 is released.
- Each lane converts the raw `runCatching` calls in the files it touches
  (rule 0.2); F7.1 then sweeps only what is left.
- M17 (Home hero removal) moves from F2.8 to F7.0; F2.8 keeps M14, M15, M18.
- F9.2 (signing) runs in lane 1, because the release key lives on this Mac.
- Re-assignment (8 December 2026): every `UpdateScanner`/`UpdatesScanWorker`
  change (F8.2-F8.4, the scan side of F8.6, F8.7) and the series page states
  of F8.8 belong to lane 2, so two lanes never edit the scanner at once;
  lane 4 keeps the digest (F8.1), the notification-permission UI (F8.6) and
  the pure series model fixes (F8.8 SeriesMerge/SeriesGaps). F4 runs in two
  parts: F4.1-F4.7 now, F4.8-F4.10 after F3 merges. C6 ships with the final
  release (owner decision).
- mpro lanes exchange code through work branches on GitHub, deleted after
  merging.

ABS (F3) comes before downloads (F4) because the copy worker's 401 handling,
ABS orphan verification and worker credentials all need F3 (A17). F8 comes
after F7 because both rework the series planner and `HomeViewModel` (B30).

Every task lands with its tests. Each phase ends with the local checks from
`docs/e2e-testing.md` green (unit suite, `lintDebug`,
`assembleDebugAndroidTest`, and the
instrumented classes the phase touches), then a phase commit. The full
instrumented suite runs only before a release: F1.8 (0.3.1) and F10.3 (owner
decision, 7 December 2026).

## 2. Phases

### F0 - Safety net (size: M)

1. **Removed: no CI (owner decision, 7 December 2026).** The project has a
   single contributor. `docs/e2e-testing.md` lists the local checks that run
   before each commit (including `assembleDebugAndroidTest`, which catches
   test-source breakage from DAO changes, A19) and no longer claims that CI
   runs anything.
2. **Lint to zero errors (T10).** Re-run lint on `e2582b9` first. Add
   `@OptIn(UnstableApi::class)` where Media3 needs it and switch to
   `C.AUDIO_CONTENT_TYPE_SPEECH`. Suppress the `RestrictedApi` use of
   `NavController.currentBackStack` with `@SuppressLint` and a comment: the
   tab logic needs the whole back stack, no public API gives it, and the
   behaviour-neutral fix belongs in F7.10 with navigation tests (A18). Add a
   `lint {}` block with `abortOnError = true`.
3. **Test isolation and infrastructure (T5, A2, A8).**
   - `@TestInstallIn` replaces `DatabaseModule` with an in-memory database
     pinned in `FakeHolder` (one instance across per-method Hilt
     components), emptied with `clearAllTables()` in `reset()`; the same for
     `UpdatesModule`'s DataStore. Fix the `FakeRepositoryModule` KDoc that
     already claims an in-memory database.
   - `applicationIdSuffix = ".debug"` and a distinct launcher label for
     debug builds; audit tests and scripts for a hard-coded
     `org.readaloud.app`.
   - Add `androidx.work:work-testing`; a `WorkManagerTestRule` initializes
     `WorkManagerTestInitHelper` with a `Configuration` that uses the injected
     `HiltWorkerFactory` and a `SynchronousExecutor`.
   - Replace `Thread.sleep` waits (`AvailableRecordingsE2ETest`,
     `UnifiedSearchE2ETest`) with `waitUntil` on a concrete condition.
   - As built: `FakePersistenceModuleTest`, `WorkManagerTestRuleTest` and
     `WorkManagerTestRuleIsolationTest` prove the isolation; the settings and
     secrets DataStores are pinned on `FakeHolder` as well (F0 review).
4. **Helpers (A21, B30).** `catching {}` per rule 0.2, with unit tests for
   caller cancellation (rethrown), nested timeout (captured) and ordinary
   errors. `suspend fun Call.await(): Response` on `enqueue` +
   `suspendCancellableCoroutine` + `invokeOnCancellation { cancel() }`, with
   MockWebServer tests proving cancellation aborts the socket.
   The `runCatching` gate script was dropped on 7 December 2026 (four
   parallel lanes would conflict on its shared allowlist): lanes convert the
   calls in the files they touch and F7.1 greps
   for the rest.
5. **Flaky playback test (T6).** In `PlaybackServiceIntegrationTest`, wait
   for the media id of the queue under test (never `mediaItemCount > 0`)
   and for `playWhenReady` to settle before `pause()`. As built: every test
   starts at 1x speed, and `ACTION_STOP` uses Media3
   `pauseAllPlayersAndStopSelf()`, which ends Media3's post-stop foreground
   grace period; without it the grace-period notification update re-created
   the service after a test class's teardown and crashed the process.
6. **Live ABS verification (D5, A17, A30).** Against a scratch library on
   the owner's server, record into `app/src/test/fixtures/abs/`:
   - `GET /api/libraries/{id}/items?filter=...` result counts with raw vs
     base64 values for authors, series, narrators, genres -> F3.5;
   - `GET /api/items/{id}` with and without `expanded=1`: `media.tracks`
     (`startOffset`, `duration`, `contentUrl`, `ino`) -> F3.7;
   - `GET /api/me/progress/...`: `lastUpdate` -> F3.7;
   - `POST /api/upload` into an existing folder and with a duplicate file
     name: status and body -> F4.8;
   - `POST /api/items/{id}/chapters` -> D3, F4.8.
   Delete everything the probes created. Strip host, token and user ids from
   the fixtures before committing. Record the results in DESIGN.md's ABS
   section.
7. **Smoke script (T8).** `set -euo pipefail` around the install with its
   exit code checked; refuse to run unless the target is an emulator
   (`ro.kernel.qemu`) or `ANDROID_SERIAL` is set; `mktemp` for XML dumps;
   exit with the failure count.

### F1 - Persistence integrity and hotfix 0.3.1 (size: M)

1. **Books (C1).** Replace `BookDao.upsert` with:
   - `insertOrIgnore(BookEntity)` (`@Insert(IGNORE)`);
   - `updateMetadata(...)`: an explicit `@Query UPDATE` of metadata columns
     only, with `work_key = COALESCE(:workKey, work_key)` and
     `first_seen_at = COALESCE(first_seen_at, :firstSeenAt)`, and
     `cached_at` set;
   - `@Transaction cacheMetadata(entity)` calling both.
   `is_bookmarked`, `is_pinned`, `last_played_at` are written only by their
   targeted setters.
2. **Chapters (C1, A1).** Replace `ChapterDao.upsertAll` with
   `@Transaction cacheChapters(bookId, source, chapters)`:
   - insert-or-ignore each row; `UPDATE` title, position, audio URL,
     duration, start offset, `url_resolved_at` by id;
   - delete stale rows only where `is_downloaded = 0`;
   - an empty new list is a no-op (never "delete everything");
   - never touches files. Downloaded stale rows stay for the F4.6
     reconciler or an explicit user delete.
3. **`BookCache` (A3, A20).** An interface with a Room implementation backed
   by a DAO `@Transaction` method that writes book and chapters together and
   returns the persisted details read back inside the transaction. The
   returned details therefore carry preserved flags and, from F2.1, local
   paths. JVM tests use a fake that honours the same contract.
4. **Call sites.**
   - All five `getBookDetails` implementations write through `BookCache`
     and return its result.
   - Every `setBookmarked`: `insertOrIgnore` + `setBookmarked`.
   - `BookDetailViewModel` enrichment write-back: targeted
     `setWorkKey(bookId, source, workKey)`.
   - `DownloadRepositoryImpl.downloadBook/downloadChapter`: stop writing
     chapter rows; `insertOrIgnore` only when a row is missing.
   - Knigavuhe `refreshChapterUrls`: `ChapterDao.updateAudioUrl` per
     chapter.
   - Delete `BookDao.upsert` and `ChapterDao.upsertAll`. Update the test
     sources that call them: `BookDaoTest.kt:51-85`,
     `Migration2To3Test.kt:128`,
     `RoomPlaybackRepositoryTest.kt:48/60/132/138`, and the JVM fake DAO in
     `KnigavuheBookRepositoryTest.kt:57-90` (its 10 tests stay on the JVM,
     B15).
5. **416 on a complete file (H14, A2).** In `ChapterDownloadWorker`, a 416
   with `Content-Range: bytes */<total>` equal to the local length marks the
   chapter downloaded and continues the chain. Any other 416 (different
   total, no header) deletes the file and re-requests without `Range`
   within the same `doWork` (no self-REPLACE re-enqueue). This is also the
   recovery path for C1 victims who tap Download again.
6. **Delete clears files (A29).** `deleteDownload` cancels work under the
   existing `book:<id>` tag and deletes `downloads/<source>/<bookId>`
   recursively, so C1 orphans can be cleared before F4 ships.
7. **Tests (T3, T4).**
   - Instrumented DAO tests (`BookDaoTest`, new `ChapterDaoTest`):
     re-caching keeps bookmark, pin, last-played, work key, first-seen;
     chapter rows survive a book refresh; download flags survive a chapter
     refresh; bookmarking a downloaded book keeps its chapters; an empty
     list, a shrunk list and a shared `local_path` behave as F1.2 says;
     explicit `delete` still cascades.
   - A contract test runs `getBookDetails` for all five sources
     (MockWebServer + the in-memory Room) on a bookmarked, downloaded book
     and asserts nothing user-owned changed.
   - Worker tests with the F0.3 rule and MockWebServer: 416 with matching
     total, with a different total, with no `Content-Range`; the chain
     continues.
   - Migrations: rename `Migration2To3Test` to `MigrationChainTest`; one
     `MigrationTestHelper` case per shipped starting version (1, 2, 3, 8, 9,
     10, 11), each seeding every table that exists at that version (books,
     chapters with download state, positions, follows, series, saved
     searches, update events, enrichment, tracked works).
8. **Hotfix 0.3.1 (D1, A29, B9).** Version bump; release notes (the C1 fix,
   bookmarks lost earlier cannot be recovered, how to clear orphaned files);
   full unit suite and the full instrumented suite; smoke script on
   the release APK; `apksigner verify --print-certs` digest equal to
   0.3.0's; tag; merge to `main`.

### F2 - Playback (size: L)

1. **Offline playback (C2, A3).** Add `localPath` to the domain `Chapter`
   and both mappers. Local paths reach the player online as well, because
   `getBookDetails` returns `BookCache`'s read-back details (F1.3).
   `PlaybackService` uses `Uri.fromFile(...)` when the chapter is downloaded
   and the file exists, else the remote URL; akniga clipping keeps working
   because its chapters share one file (F4.1).
2. **Offline fallback in one place (C2, A28).** `BookRepositoryRouter`:
   when `NetworkMonitor` says offline, return cached details immediately (no
   timeout wait); online, any non-cancellation failure returns cached
   details when they exist with chapters, flagged `fromCache`. Remove the
   divergent per-repository fallbacks (akniga and Knigavuhe have none; the
   ABS catch is bypassed by `AbsUnreachableException`; LibriVox/IA skip
   `HttpException`). A LibriVox 404 maps to `BookNotfoundException`. The
   router takes its repositories by interface so JVM tests can build it.
   Follow-ups from the F1 re-check: the cached (offline) details still
   include stale downloaded rows next to their replacements, which
   Continue Listening counts; filter them the way the online read-back
   does, or mark them. A Knigavuhe page that is no longer playable returns
   no chapters, so a book the user already downloaded must fall back to its
   downloaded chapters instead of stopping playback.
3. **Error policy (C3, D7, A5, A17).** Rewrite `onPlayerError`:
   - classify by `PlaybackException.errorCode`; for
     `ERROR_CODE_IO_BAD_HTTP_STATUS` read `InvalidResponseCodeException.responseCode`;
   - network class: pause, keep the position, publish the error;
   - 401/403/404/410: re-resolve details once (fresh URLs; ABS's existing
     `withAuthRetry` handles a 401 on `item()`), then rebuild the queue at
     the current index and position through a rebuild path that does NOT
     call `restoreFromContinue` or re-set the session holder, so a book the
     listener removed stays removed;
   - decoder/format: skip, capped at `MAX_CONSECUTIVE_ERRORS`;
   - reset the counter and `retriedCurrentItem` only after `STATE_READY`
     with playback progressing; never save a position for an error-driven
     transition.
   `PlayerViewModel` and `MiniPlayerViewModel` observe `playerError` and
   show a banner with Retry.
4. **Start path and load serialization (H5, S4, A4, B14).**
   - Custom `SessionCommand`s `PLAY_BOOK` and `STOP`, granted in `onConnect`
     only to controllers whose `packageName` is the app's own. System UI and
     Bluetooth keep the default commands. The service stays exported, as
     `MediaSessionService` requires.
   - Every caller sends `PLAY_BOOK` through its own connected controller via
     a small `PlaybackCommands` helper, replacing `startForegroundService`
     and the intent actions: `ReadAloudApp.kt:254` and `:428`,
     `HomeViewModel.kt:755`, `MiniPlayerViewModel.kt:140`,
     `PlayerViewModel.kt:132`, and the intent start/stop in
     `PlaybackServiceIntegrationTest.kt:125/450`.
   - The Player route carries the request (book id, source, chapter id,
     position); `routeBookId` is already in the route and unused.
     `PlayerViewModel` sends the request after it connects and restores the
     last book only when the route has no request (a `SavedStateHandle`
     "consumed" flag), and then restores paused, as plan Task 3.6
     specified. `PlaybackSessionHolder` keeps its continue-listing semantics
     (no pending state); re-check design 4.4/4.5 before merging.
   - One `loadJob` in the service; a new request cancels the previous one.
     A failed load publishes an error to controllers and never calls
     `stopSelf()` while another queue is loaded. The service's
     `runCatching` calls move to `catching`.
5. **Position persistence (H3, A6, A8).**
   - `setMediaItems(items, startIndex, startPositionMs)` in one call; no
     save on `MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED`.
   - Save the outgoing book's position before replacing the queue.
   - Save on `onIsPlayingChanged(false)`.
   - Exit and STOP: save, then `playbackSessionHolder.clear()`, inside one
     `NonCancellable` job on an application-scoped `CoroutineScope`, so a
     permanent delete can never slip between them and resurrect the row.
     The final ABS push runs in the same job. The STOP path keeps
     `pauseAllPlayersAndStopSelf()` (F0.5), or the teardown crash returns.
   - `touchLastPlayed` on play start, exposed through `PlaybackRepository`
     (the service never uses a DAO directly).
   - A `ProgressReporter` seam for F3.7's ABS coordinate mapping.
6. **Detail resume (H4, A7).** Back `PlaybackRepository.observePosition`
   with a DAO `Flow` (the E2E fake already emits reactively);
   `BookDetailViewModel` collects it so Resume reflects the latest position
   after Player -> back.
7. **Player controls (H1, H2).** The slider keeps a local drag value and
   seeks to it in `onValueChangeFinished`; chapter rows are `clickable`, call
   `onChapterSelected`, then close the sheet.
8. **Mediums (A16).**
   - M14: the service applies `settings.playbackSpeed` when it builds a
     queue.
   - M15: `setWakeMode(C.WAKE_MODE_NETWORK)`.
   - M17: moved to F7.0 (section 1.1).
   - M18: one JOIN query (positions, books, chapter count and durations)
     with `distinctUntilChanged` backs both `observeContinueListening` and
     `observeTrashedContinue` (one implementation, as the continue-listing
     plan requires); Home collects it once.
9. **Tests.**
   - `PlaybackServiceIntegrationTest` with MockWebServer streams: a network
     error pauses without moving the position; 403 re-resolves and resumes
     at the same point; a removed book that hits a 403 stays removed; a
     decoder error skips with the cap; resume by chapter id and position;
     a book switch saves the outgoing position and never writes 0:00 for
     the incoming one; the exit save lands before the holder clears; a
     foreign-package controller cannot send `PLAY_BOOK`.
   - A downloaded book plays from `file://` with the server offline, using
     a real repository online first (not `FakeBookRepository`), so the local
     path must survive `getBookDetails` (A3).
   - Router fallback JVM tests for each failure type and for offline.
   - Continue-listening query tests: position within 30 s of the last
     chapter's end, fallback to book duration, unknown durations, a removed
     finished book, a missing book row (A16).
   - `PlayerScreen` E2E: drag the slider and assert the controller
     position; tap a chapter row and assert the index. Detail E2E: Resume
     updates after returning from the player.

### F3 - Audiobookshelf (size: L)

1. **Credentials in any process (H10, A25).** `AbsSessionBootstrap.awaitReady()`
   restores token and host from storage on its first call (unit-tested);
   `Application.onCreate` triggers it eagerly; workers and the ABS playback
   queue build call it before their first request.
2. **Host matching (H9).** `AbsHostHolder` stores the normalized `HttpUrl`
   from `AbsClient.normalize` (trimmed, lower-case host). The interceptor and
   the download worker match scheme, host, port and path prefix.
3. **URL normalization (D6, A15).** Case-insensitive scheme check; new
   entries default to `https://` with the confirmed http fallback; a
   one-time migration rewrites a stored scheme-less URL to `http://`.
4. **Library selection (H8).** Stored `absLibraryId` first; the first
   library only when none is stored (and then persisted).
5. **Filter encoding (H7) and item tracks (C6).** F0.6 (ABS 2.38.0, local
   Docker server, fixtures in `app/src/test/fixtures/abs/live/`) confirmed:
   raw filter values return 0 items (a raw Cyrillic value crashed the
   server); base64 then URL-encode in one helper inside `AbsClient.items`
   and update the MockWebServer matchers. New finding C6 (critical):
   `GET /api/items/{id}` without `?expanded=1` has no `media.tracks`, only
   `media.audioFiles`; the app reads only `tracks`, so every ABS book falls
   back to one chapter at `file/0` and playback fails in every shipped
   version. Request `?expanded=1` (tracks carry `startOffset`, `duration`,
   `ino`) and fall back to `audioFiles` when `tracks` is absent; contract
   tests on the live fixtures.
6. **Auth retry (H11, M27, M28).** `withAuthRetry` also checks
   `Response<T>.code() == 401`; a `Mutex` single-flights re-login and skips
   it when the token changed while waiting; a session generation counter
   aborts a re-login that began before a disconnect; `reportProgress`
   checks `isSuccessful`.
7. **Progress coordinates (H6, M16, T2).** Per F0.6 the track model gains
   `startOffset` and `duration`; chapters carry durations. Report
   book-absolute `currentTime = startOffset + position` with the book
   duration through F2.5's `ProgressReporter`; map a server position back to
   (track, offset) on resume. The merge fetches server progress whenever the
   user did not pick a chapter and compares `lastUpdate` with the local
   `updatedAt` (DESIGN's rule). M16: ABS "finished" uses these durations;
   with unknown durations progress is "unknown". Rename
   `AbsProgressMergeTest` cases to what they assert.
8. **Status and re-auth (M25, M26).** `refreshLibraries` maps
   `AbsAuthException` to `UNAUTHORIZED`; Settings shows the real status in
   the configured branch, with a "Sign in again" form. `connect()` never
   overwrites a failure; URL, token, user and secret are committed together
   only after login and library fetch succeed.
9. **Credential storage and UI (S3, A24).** Move the token into
   `SecureSecretStore` with a copy-then-delete migration from the plain
   DataStore (no forced logout, no plaintext left behind); a decrypt
   failure deletes the blob and sets `UNAUTHORIZED`. Password field masked
   (`PasswordVisualTransformation`, `KeyboardType.Password`), URL field
   `KeyboardType.Uri`; credentials cleared from Compose state on submit and
   disconnect; disconnect also clears the remembered download destination.
10. **Settings robustness (M29-M31).** Read-modify-write inside one
    `edit {}` per repository method; one byte unit for the cache default and
    the chips; `ReplaceFileCorruptionHandler` plus
    `.catch { IOException -> emptyPreferences() }` on every DataStore.
11. **Privacy (S5).** Enrichment skips `ABS_SERVER` books unless the same
    private-scope confirmation as expanded discovery was given.
12. **Tests.** `AbsConnectionManager` unit tests (restore, connect,
    disconnect, status, atomic commit); `awaitReady()` restore from cold
    storage; interceptor negative cases (mixed-case host, other port, other
    scheme, foreign host) written as the register's missing
    `PublicAdapterNoAbsAuthTest`; 401 on `Response<T>` endpoints; Keystore
    loss; token migration; stored-URL migration; progress round-trip;
    filter encoding against the F0.6 fixture; enrichment skipping ABS books
    (the register's `EnrichmentE2ETest` row); `SettingsAbsE2ETest` asserts
    status text, not only the tag.

### F4 - Downloads and copy to server (size: L)

1. **Download units (C4, A9).** A unit groups chapters that share one audio
   file. Its key is stable: the lowest chapter id of a shared-file group
   (akniga), otherwise the chapter id, never the URL (Knigavuhe URLs rotate
   and ABS URLs follow the base URL). File name: key + real extension (URL
   path, else `Content-Type`); legacy `<chapterId>.mp3` files stay readable.
   All chapters of a unit share `local_path`. Deletion, eviction and storage
   accounting work on distinct paths, and a path is deleted only when no row
   references it.
2. **Worker correctness (H13, M19, M23, A10).**
   - Write to `<name>.part`, rename atomically on completion; `Range`
     resume only from a `.part` file; validate `Content-Range` start on 206
     and the content type (reject `text/html`).
     F4 review note: the `text/html` rejection applies to 200/206 bodies
     only. A 416 or 4xx with an HTML error page goes through normal status
     handling (416 completes a full `.part`; a Knigavuhe 403/404/410 takes
     the rotation refresh). A captive portal that answers 403/511 with HTML
     therefore fails the unit instead of retrying; portals usually answer
     302 or 200, which are still caught.
   - H13: a `KEY_CHAIN` input flag, true only from `downloadBook`.
   - M19: `NetworkType.CONNECTED` constraint.
   - M23: progress throttled to about one update per second.
   - Long units (an akniga book is one multi-hour file) run with
     `setForeground` (dataSync), with the same fallback as F4.8.
3. **Visible state (A31).** Downloads and detail screens observe `WorkInfo`
   by a per-book tag that includes the source: progress, failed state with
   Retry, Cancel. Cancellation targets both the new tag and the legacy
   `book:<id>` tag.
4. **Delete and cancel (H15).** Builds on F1.6 with the new tags and unit
   paths. F1's bounded wait cannot see a cancelled worker that is still
   running (WorkManager marks it CANCELLED before stopping it), so a
   worker mid-write can recreate the book directory; wait on the work ids
   until they finish, or make the worker check `isStopped` before creating
   files. Fix the `DownloadRepositoryImpl` KDoc that still says
   deleteDownload removes chapter rows.
5. **Cache limit (H15, A13).** `enforceCacheLimit()` runs after each
   completed unit and once at app start. It skips pinned books, the book
   `PlaybackSessionHolder` holds, books with queued or running work, and the
   book that triggered the run; LRU by `last_played_at` (F2.5), then
   `downloaded_at`; it stops when only protected books remain.
6. **Reconciler (D2, A14, B13).** A one-off start-up worker with a network
   constraint:
   - file without a flagged row -> verify against a freshly resolved URL;
     re-link on a size match, delete on a definite mismatch, keep and retry
     when verification cannot run;
   - file with no chapter row at all -> delete;
   - flagged row whose file is missing (for example after a backup restore
     that excluded downloads, F9.1) -> clear the flags.
   Freed space is reported once on the Downloads screen.
7. **List performance (M24).** A SQL aggregate per book (count, distinct
   paths); file sizes on `Dispatchers.IO` via `flowOn`;
   `distinctUntilChanged`.
8. **Copy worker (H12, M19, M21, M22, A11, A12, A27).**
   - `setForeground` with a `dataSync` type; manifest gains
     `FOREGROUND_SERVICE_DATA_SYNC` and the `SystemForegroundService`
     `foregroundServiceType` override. `setForeground` can throw when the
     launch is restricted (background starts are the normal case here):
     catch `IllegalStateException` /
     `ForegroundServiceStartNotAllowedException` and continue as a normal
     worker, relying on staged resume. Android 15 limits `dataSync` to 6
     hours per 24 at targetSdk 35+; a timed-out run resumes from staging.
   - The `ForegroundInfo` notification replaces the separately posted one;
     Cancel uses `WorkManager.createCancelPendingIntent` (M21).
   - Wi-Fi-only becomes a `NetworkType.UNMETERED` constraint; otherwise
     `CONNECTED`.
   - Bounded retries (`runAttemptCount` vs `MAX_RETRIES`). Status mapping:
     400 -> FAILED; 403 -> FAILED_FORBIDDEN; 404 -> FAILED_NOT_FOUND; 401 ->
     one re-login via F3.6, then FAILED_AUTH; 409 or the older 500 "exists"
     -> look the item up, then COPIED with `itemId`. The new `CopyStatus`
     values need no migration (`status` is TEXT; unknown values already map
     to FAILED, so a rollback degrades safely) (A27).
   - Staging survives retries and is deleted only in a terminal state;
     device files upload directly; blocking IO on `Dispatchers.IO`;
     `fetchToFile` failures retry.
   - File names `NNN - <sanitized title>.<ext>`; akniga uploads its single
     file once and posts chapters per D3.
   - M22: "Both" passes a copy-after flag through the download chain; the
     worker that finds no next chapter enqueues the copy, which uploads the
     device files (A12).
   - Upload only the visible listing (`ChapterDao.getVisibleChapters`,
     F2's `chapters.is_stale`), never stale downloaded rows.
   - A pre-upload lookup reports "already on your server". It is
     mandatory: on ABS 2.38 a duplicate upload returns 200 and appends the
     files to the existing item (no 409), and two files with the same name
     in one request collapse to one (F0.6). Chapters are posted as
     `{"chapters": [{index, start, end, title}]}` to
     `POST /api/items/{id}/chapters` (D3).
9. **Library state (M20).** `LibraryViewModel` combines and collects
   settings and the network flow, so "Waiting for Wi-Fi" shows; the copy
   queue names the failure reason.
10. **Copy text.** `detail_dest_server_sub` (en, ru) describes what "Copy to
    server" actually does.
11. **Tests (T1).** Instrumented, with the F0.3 WorkManager rule and
    MockWebServer:
    - download: resume from `.part`; captive-portal HTML rejected; single
      chapter does not chain; Knigavuhe rotated-URL refresh keeps the `.part`
      name; akniga one unit for N chapters; foreground fallback path;
    - `DownloadRepositoryImpl`: eviction skips pinned, session-held,
      downloading and triggering books; a book larger than the limit does
      not loop; LRU order; distinct-path accounting; delete cancels both
      tags;
    - reconciler: re-link on match, delete on mismatch, keep when offline,
      clear flags for missing files;
    - copy: 401 re-login once, 409 -> COPIED, 400/403/404 mapping, retry
      cap, staging kept across retries, `ForegroundInfo` set, akniga single
      upload, "Both" copies after the last chapter;
    - the originally promised `AbsUploadWorkerTest`, `CacheAccountingTest`,
      `DownloadQueueE2ETest`.

### F5 - Source result contract; akniga and Knigavuhe (size: L)

0. **Source result contract (B3, B4).** `search` and `getNewReleases`
   return `SourcePage(books, fullPage, partial, nextCursor, fromCache)`; a
   failed fetch throws. All five repositories, `BookRepositoryRouter`,
   `UnifiedDiscoveryRepository` (`fullPage` comes from the page, not from
   `books.size >= pageSize`) and the fakes (`DiscoveryFederationTest`,
   `FakeRepositories.kt`, `SearchAbsE2ETest`, `InternetArchiveE2ETest`)
   change together. Offline short-circuits return cached data with
   `fromCache = true` or throw an offline error; never an empty list.
1. **akniga series (C5, T2, B6).** `parseSeriesPage` reads only the series
   cards (`.content__main__articles--series-item` / `pageBooks`): `data-bid`
   becomes `Book.id`; author and title come from `h2.caption__article-main`
   via `splitAuthorTitle`, as `parseCard` does, so cross-provider matching
   has authors; `#fragment` links and the sidebar are ignored. `span.number`
   is NOT treated as a series position until a recorded multi-volume akniga
   series fixture with a numbering gap shows it is one (record it in this
   task); until then positions stay null. Fix the tests that assert the bug
   or its premise: `AknigaScraperTest:104-110`, the anthology cases in
   `SeriesCrossMatcherTest` and `SeriesCrossResolverTest`, and DESIGN/K3
   text. `KnigavuheSeriesE2ETest` is re-derived in F8.5.
2. **Cancellable IO (H17, B1).** Both clients use `Call.await()` (F0.4) with
   a per-call timeout (`call.timeout()`); the federation's per-source timeout
   then bounds wall time.
3. **akniga session recovery (H26, B22).** Parse the token response
   defensively; a non-JSON or "Hacking" body becomes `AknigaException`,
   resets the security key and retries once inside the lock. The repository
   invalidates the session on any non-cancellation failure. Surface `sMsg`
   when `bStateError` is set. Subscription-only ("Подписка") cards are
   excluded from search, series and updated pages, matching the K1.6
   paid-book rule.
4. **Knigavuhe honesty (H27, B22).** Count failed validations: any failure
   skips the cache; all failed -> unavailable; a timeout returns the
   validated books with `partial = true`. Entity pages apply exactly the
   search path's rule (card prefilter plus validation within budget); rows
   not validated in budget are omitted and the page is partial, so an
   unverified book is never shown or planned as a next volume.
5. **Cookie jars (H28, B21).** One thread-safe `ScraperCookieJar` class;
   each client keeps its own instance, so `invalidateSession()` on one site
   never clears the other's DDoS-Guard cookies.
6. **Mediums (B19).**
   - M10: akniga pages request `page${page + 1}`; `fullPage` judged against
     akniga's 12-card page (via F5.0).
   - M11: first-open metadata uses `bookUrl ?: bookData.bookUrl`.
   - M12: a throttle mutex separate from the session mutex and never
     acquired before it (the class KDoc records the v0.0.1/0.0.2 deadlock);
     covers every request path.
   - M13: Knigavuhe load-more continues from `nextCursor`; entity search
     reuses the parsed first search page; a raised Knigavuhe per-source
     timeout and one deadline shared across selected genres.
   - M9: skip tracks with `error != 0` or a non-CDN URL; `contentOrNull` and
     per-track parsing.
   - Supporting H27 and F8.2: no failure is cached as an empty result
     (akniga `getUpdated`, Knigavuhe RSS, entity lists); akniga gains
     challenge-page detection; Knigavuhe retry decisions use typed
     exceptions and never retry a challenge.
7. **Tests.** New `AknigaBookRepositoryTest` (first-open metadata, null
   audio URL, invalidate on failure, failures throw); akniga client negative
   cases (plain-text "Hacking", HTML token, `bStateError`, 403); a
   cold-session `getBookDetails` test (lock ordering); series parser against
   both fixtures; null JSON in tracks; request count on a challenge
   (`served == 1`); cookie-jar concurrency and per-site isolation; page
   mapping; `SourcePage` contract tests per source.

### F6 - JSON sources, HTTP clients and networking (size: M)

1. **IA pagination (H29).** Fetch with `rows = pageSize`, take pages `k`
   and `k + 1` when the tagged/untagged split needs it, slice; failures
   propagate (F5.0).
2. **IA multi-valued fields (H32).** `creator`, `language`, `title`,
   `description` become `JsonElement?` with flattening helpers; fixtures
   with array values.
3. **Language override (H30).** LibriVox and IA browse honour
   `query.languageOverride ?: settings.preferredLanguages`; `fullPage` from
   the raw page (F5.0); language comparison by primary subtag.
4. **Solr escaping (H31, B20).** Escape Lucene special characters, then
   phrase-quote each user token (whether archive.org's parser honours
   lower-cased operators is unconfirmed); update `InternetArchiveQueryTest`;
   a live check in the F10 register.
5. **Release logging (S1).** Enable `buildConfig`; logging only when
   `BuildConfig.DEBUG`.
6. **HTTP client topology, retries, timeouts (M1, M2, M4, B1, B2).**
   - A bare base client (pool, dispatcher; no interceptors; no call
     timeout). Derived clients, each with an explicit interceptor set:
     API (retry, ReadAloud UA, debug logging); ABS (auth only, no retry);
     scrapers (own cookie jar and browser UA, no shared retry); downloads
     (UA only, no call timeout). `AbsModule` uses the injected
     `AbsAuthInterceptor`.
   - `RetryInterceptor` stops when `chain.call().isCanceled()`, retries
     only GET/HEAD, handles 429 with a bounded `Retry-After`, and raises a
     typed rate-limit error that the UI names (en/ru).
   - Per-call timeouts on API requests; none on audio bodies.
   - A graph test (extending `AbsModuleTest`) asserts each client's
     interceptors and timeouts.
7. **Mediums.**
   - M3: `NetworkMonitor` also requires `NET_CAPABILITY_VALIDATED`.
   - M5: `est` -> `et`; delete the `*2` junk keys.
   - M6: IA chapters sorted by the parsed `track` field, natural-sort
     fallback.
   - M7: IA language clause ORs every code variant.
   - M8: a blank IA identifier throws not-found; the book is built with the
     requested id.
   - M51: enrichment caches empty lookups with a TTL, skips the placeholder
     author "Unknown", and gives records a TTL.
   - Map IA `publicdate` to `addedAt` (removes IA from F8.4's seen-set
     path, B18).
8. **Tests (T1).** `RetryInterceptor` (cancellation, method filter, 429,
   body closing); client graph test; `LibriVoxBookRepository` and
   `InternetArchiveBookRepository` (cache TTL, 404, offline, language
   override, Audiobooks pagination beyond page 2) - covering the register's
   `LanguageFilterParamTest` row; Language table test.

### F7 - Discovery, search and Home (size: L)

0. **Behaviour-neutral split (B30), first commit of the phase.** Split
   `SearchScreen.kt` (filter sheet, dialogs, entity sections, banner),
   `SearchViewModel.kt` (search session, expansion controller, saved-search
   mapper) and `HomeViewModel.kt` (a pure shelf builder); replace
   fully-qualified type names with imports. Also delete the Home hero
   state, controller connection and 500 ms polling from `HomeViewModel`
   (M17; prerequisite for F7.11's JVM tests). Existing tests pass unchanged.
1. **Cancellation sweep (H16).** Every remaining raw `runCatching` becomes
   `catching`; a final grep finds none left. Results carry the query
   token they belong to; stale results are dropped.
2. **Search session (M32, M33).** One `launchSearch {}` owns the job;
   load-more uses the query and page of the results on screen. Per-source
   cursors come from `SourcePage.nextCursor` (F5.0); the merged list is
   re-sorted in the ViewModel on append and de-duplicated by `workKey`
   across pages. Since F7.0 a cancelled search no longer writes Error or
   resets `isLoadingMore`/`expandedLoading` (`catching` rethrows
   cancellation), so `launchSearch {}` resets both in a `finally` block.
   F7.0 and F7.3-F7.10 merge together (lane 4 folds the F7.0 review fixes
   into its second package).
3. **Expanded consent (H18, B10).** Store the expanded text; any user text
   change or closing search resets the mode to AVAILABLE. Rerunning an
   expanded saved search sets the text and the expanded mode together, so it
   comes back expanded.
4. **Focus (H19).** Focus is view-only; entities are fetched for text
   queries on page 0 in their own `async` with their own timeout; focus
   resets to ALL when the query is blank or genre mode starts.
5. **Duplicate keys (H20).** `ContinueSeriesPlanner.plan()` de-duplicates by
   `bookKey`; lane items keyed by `seriesId + bookKey`.
6. **Recently available (H21).** Feed markers set only on success;
   languages in the signature; a cancelled job clears its loading flag; the
   explore-genres load runs separately from the feed.
7. **Saved searches (M34, M35).** One `SavedSearchQuery <-> UI state` mapper
   for save, rerun and Home pinned lanes; genre-only searches can be saved;
   narration, focus and IA audio type are stored; Retry updates only its own
   lane.
8. **Load-more trigger (M36, B11).** Observe (last visible index,
   `totalItemsCount`, `canLoadMore`, `isLoadingMore`) together, and have the
   ViewModel continue automatically, up to a small bound, when an append adds
   no visible rows. No load-more item in the ALL preview or entity focus.
9. **Layout (M37, B24).** Genre chips, recents, facets, tabs, mode bar,
   banner and entity rows move into the `LazyColumn` (items or sticky
   headers); `EntityScreen` likewise. Existing E2E clicks on those nodes use
   `performScrollToKey`.
10. **Navigation (M38-M41, A18, B24).** `Uri.encode` in routes and no second
    decode (Work, Entity and SeriesDetail routes, `SeriesDetailViewModel.kt:184`);
    Work `year` read as the declared type; an `openWith(query | genre)` entry
    that resets transient scope, language, sort and focus and opens the
    field; Home genre taps select instead of toggling. Replace the suppressed
    `currentBackStack` use (F0.2) with public API, covered by
    `NavigationE2ETest`.
11. **Tests (T1, B12).**
    - Prerequisites: reason labels become string resource ids in UI state
      (no `Context` in `HomeViewModel`); M17 removed in F7.0;
      `SeriesCrossResolver` behind an interface.
    - JVM ViewModel tests with `kotlinx-coroutines-test` and a fake
      `DiscoveryRepository` with delays: a cancelled search never writes
      Error; stale results dropped; per-source cursors; title sort across
      pages; expanded resets on new text and survives a saved rerun; focus
      resets on blank; saved-search round trip; Home feed guard; pinned retry
      keeps other lanes.
    - E2E: load-more with a heavy facet; names with `+` and `%` through
      Work, Entity and SeriesDetail routes; the register's
      `HomeShelvesE2ETest` row. `DiscoveryFederationTest` uses its unused
      `throwOnSources`.

### F8 - Series, updates and notifications (size: M)

1. **Digest schedule (H22, B26).** At app start cancel only non-selected
   cadences and enqueue the selected one with KEEP. When the cadence setting
   changes, cancel the old cadence's unique work and enqueue the new one
   (each cadence has its own unique name, so UPDATE does not apply).
   `reschedule()` also runs on the notifications toggle and must not
   re-enqueue an unchanged cadence. The worker stores `lastDigestAt` and
   skips a run when the period has not elapsed.
2. **Per-source baseline (H23, B3).** A baseline per source in
   `update_prefs`, seeded from the existing global baseline on upgrade,
   advanced only after that source's `getNewReleases` succeeds completely
   (not `partial`, not `fromCache`; F5.0). A failure or partial result leaves
   the baseline and `scan_seen` untouched.
3. **Date-only sources (H24, B17).** A per-source `addedAt` precision;
   Knigavuhe dates are parsed in Europe/Moscow, and day-precision sources
   compare against the start of the baseline's day in that zone (event ids
   already de-duplicate).
4. **Sources without addedAt (M45, B18).** Migration 11 -> 12 adds
   `scan_seen(source, book_id, first_seen_at, PK(source, book_id))`. The
   window is the unfiltered first page; it is recorded on a complete
   success only. A follow newer than the source's last successful scan
   (`Follow.followedAt`) emits nothing for books already seen. Rows are
   pruned by age. After F6.7, only LibriVox and akniga use this path.
5. **Continue Your Series (H25, B5, B6).**
   - Candidate listings are fetched only when SERIES follow identities change
     (ignoring partner fields), on a TTL, or on Retry, and cached; fetches
     run in parallel with a concurrency limit.
   - Planning re-runs without network on `distinctUntilChanged` of
     (finished keys, current unfinished key, read-elsewhere, skipped) - never
     on every 5-second position save.
   - `currentBookKey` is passed only when that book is unfinished.
   - A partner volume whose position label equals a finished own volume's
     label is suppressed (only where labels exist; akniga stays unlabelled
     unless F5.1 proves otherwise); ambiguous cross-provider order is offered
     per provider (plan K3.5).
   - The resolver and both call sites check source enablement before using a
     persisted partner.
   - Re-derive `KnigavuheSeriesE2ETest.continueYourSeriesPlansAcrossSources`
     to the corrected expectation (T2).
6. **Notifications (M42, M49).** `scan()` returns the created events; the
   worker notifies only for new unmuted ones. Enabling update notifications
   requests `POST_NOTIFICATIONS` on API 33+, with a hint and a settings link
   when denied (en/ru).
7. **Tracked works (M43, M44, B16).** DAO query `ORDER BY last_checked_at ASC`
   (NULL sorts first on SQLite 3.22) with a limit; `last_checked_at` is not
   advanced when the recheck's outcomes contain FAILED or TIMED_OUT; one
   shared title+author matcher for the scanner and `WorkViewModel`.
8. **Series model (M46-M48, B7).** `SeriesMerge` interleaves only when both
   sides have labels; `SeriesGaps` accepts a trailing dot ("1.");
   `EntitySearchRepositoryImpl.booksFor` throws on failure (callers:
   `HomeViewModel`, `SeriesDetailViewModel`, `EntityViewModel`, the
   resolver; and `FakeEntitySearchRepository`); the resolver caches only
   verified non-matches; the series page has loading and error states
   (nullable books flow, Retry, en/ru) and shows the own listing before the
   partner resolves.
9. **Tests (T1, B25).** With the F0.3 WorkManager rule:
   `UpdateDigestScheduler` (no immediate run on a cold start; cadence change),
   `UpdatesDigestWorker` (`lastDigestAt` guard), `UpdatesScanWorker`,
   `UpdateNotifier`. Scanner cases: null `addedAt`, each source's failure
   mode, partial result, date-only `addedAt` across time zones, a second
   bounded scan rotating works. Planner: finished current book; no network
   on position saves. Resolver: persisted partner with a disabled source;
   failure not cached. `SeriesMerge` unlabelled own side with a labelled
   partner. Migration 11 -> 12 in `MigrationChainTest`. The M49 permission
   decision logic on the JVM. The register's `WorkIdentityTest` row.

### F9 - Security, privacy and release hygiene (size: S)

1. **Backup rules (S2).** `dataExtractionRules` (API 31+) and
   `fullBackupContent` (API 29-30) exclude `files/downloads/`,
   `files/copy-staging/` and the secrets DataStore; the token already lives
   there after F3.9. A restored device's download rows are repaired by the
   F4.6 reconciler (B13). A test reads the XML resources.
2. **Signing (S6, D4, B9).** The release `signingConfig` reads the pinned
   key from `local.properties` or the environment; `assembleRelease` fails
   when it is missing. README documents the key backup.
3. **Pruning (M50, D8).** `search_cache.deleteExpired` from the periodic
   scan worker. `update_events` and positions are not pruned (D8).
4. **Cross-references.** S1 is F6.5; S3 is F3.3 and F3.9; S4 is F2.4; S5 is
   F3.11; M4 is F6.6.

### F10 - Docs, test register, acceptance, release (size: M)

1. **Test register (T7, B29).** Every row of the `docs/e2e-testing.md`
   control matrix points at an existing test or says "uncovered".
   - Missing `HomeE2ETest` methods (8, including `newReleaseTapOpensDetail`):
     the hero rows are retired (M17 removed the hero); the rest are written
     in F7.11 or retired with a reason.
   - The 15 missing classes: written in their owning phase
     (`PublicAdapterNoAbsAuthTest`, `EnrichmentE2ETest`, `AbsSearchResponseTest`,
     `AbsClientSortParamTest`, `AbsHarnessTest` in F3.12;
     `InternetArchivePlaybackL2Test` in F2.9; `LanguageFilterParamTest`,
     `SettingsLanguageE2ETest`, `EligibilityManifestTest` in F6.8;
     `HomeShelvesE2ETest` in F7.11; `WorkIdentityTest` in F8.9;
     `BookSourceSerializationTest` in F1.7), or retired with a reason
     (`WikimediaE2ETest`: no Wikimedia source exists;
     `ProviderAttributionE2ETest`, `SourceRegistrationE2ETest`: the Knigavuhe
     plan recorded that no provenance field exists).
2. **Docs.** README (five sources plus Open Library, current Home and
   Discover, offline playback, signing); DESIGN.md (stale Phase-1 model and
   akniga sections, ABS token storage, cleartext scope, merge rule, F0.6
   findings, client topology); `docs/akniga-token-flow.md` (no
   `AknigaTokenManager`); IMPLEMENTATION_PLAN statuses.
3. **Acceptance.** Full unit and instrumented suites; the hardened smoke
   script on the release APK; a live register: offline playback of a
   downloaded book per source, akniga download and copy (with chapters per
   D3), ABS progress seen correctly by another ABS client, entity pages on
   a real ABS server, akniga and Knigavuhe series pages, IA searches with
   `:`, `(` and `NOT` (F6.4).
4. **Release.** Version bump; release APK signed with the pinned key and
   the same certificate digest as 0.3.x; release notes.

## 3. Test-gap mapping

T legend (from the review's test section): T1 untested components, T2 tests
that assert buggy behaviour, T3 fakes that hide bugs, T4 migrations tested
only from v1, T5 E2E on the on-disk database and debug sharing the release
package, T6 the flaky `playPauseAndSpeed`, T7 the control matrix citing
missing tests, T8 the smoke script, T9 no CI, T10 lint failing.

| Gap | Closed by |
|---|---|
| T1 workers, `DownloadRepositoryImpl` | F1.7 (416), F4.11 |
| T1 `RetryInterceptor`, HTTP clients | F6.8 |
| T1 `RoomPlaybackRepository` (partly covered by continue-listing R0) | F2.9 (continue-listening query cases) |
| T1 notifications and digest scheduling | F8.9 |
| T1 ViewModels without unit tests | F7.11 (Search, Home JVM); F2.9, F3.12, F4.11, F8.9 cover Player, Settings, Library, Downloads, SeriesDetail through E2E; a ViewModel whose logic a phase changes gets a JVM test when its dependencies allow |
| T2 tests asserting bugs | F5.1 (`AknigaScraperTest`, matcher/resolver anthology cases), F8.5 (`KnigavuheSeriesE2ETest`), F3.7 (`AbsProgressMergeTest` names) |
| T3 fakes hiding C1-C3 | F1.7 (real Room contract tests), F2.9 (real repository before offline play; remote streams) |
| T4 migrations | F1.7, F8.9 |
| T5 test isolation | F0.3 |
| T6 flaky playback test | F0.5 |
| T7 control matrix | F10.1 |
| T8 smoke script | F0.7 |
| T9 CI | Out of scope (owner decision: no CI; local checks in `docs/e2e-testing.md`) |
| T10 lint | F0.2 |

## 4. Traceability (every in-scope finding)

| ID | Task | ID | Task | ID | Task |
|---|---|---|---|---|---|
| C1 | F1.1-F1.4 | H20 | F7.5 | M19 | F4.2, F4.8 |
| C2 | F2.1, F2.2 | H21 | F7.6 | M20 | F4.9 |
| C3 | F2.3 | H22 | F8.1 | M21 | F4.8 |
| C4 | F4.1 | H23 | F8.2 | M22 | F4.8 |
| C5 | F5.1 | H24 | F8.3 | M23 | F4.2 |
| H1, H2 | F2.7 | H25 | F8.5 | M24 | F4.7 |
| H3 | F2.5 | H26 | F5.3 | M25, M26 | F3.8 |
| H4 | F2.6 | H27 | F5.4, F5.6 | M27, M28 | F3.6 |
| H5 | F2.4 | H28 | F5.5 | M29-M31 | F3.10 |
| H6 | F3.7 | H29 | F6.1 | M32, M33 | F7.2 |
| H7 | F3.5 (F0.6) | H30 | F6.3 | M34, M35 | F7.7 |
| H8 | F3.4 | H31 | F6.4 | M36 | F7.8 |
| H9 | F3.2 | H32 | F6.2 | M37 | F7.9 |
| H10 | F3.1 | S1 | F6.5 | M38-M41 | F7.10 |
| H11 | F3.6 | S2 | F9.1, F3.9 | M42 | F8.6 |
| H12 | F4.8 | S3 | F3.3, F3.9 | M43, M44 | F8.7 |
| H13 | F4.2 | S4 | F2.4 | M45 | F8.4 |
| H14 | F1.5 | S5 | F3.11 | M46-M48 | F8.8 |
| H15 | F1.6, F4.4, F4.5 | S6 | F9.2 | M49 | F8.6 |
| H16 | F7.1 (F0.4) | M1, M2, M4 | F6.6 | M50 | F9.3 |
| H17 | F5.2 (F0.4) | M3, M5-M8 | F6.7 | M51 | F6.7 |
| H18 | F7.3 | M9-M13 | F5.6 | T1-T10 | section 3 |
| H19 | F7.4 | M14, M15, M18 | F2.8 | M16 | F3.7 |
| M17 | F7.0 | | | | |

The review did not number its Medium findings; this plan numbers them in the
order of the review's condensed list: M1 retry after cancel, M2
429/timeouts, M3 VALIDATED, M4 four clients, M5 Estonian, M6 IA sort, M7 IA
language codes, M8 IA blank id, M9 Knigavuhe tracks, M10 akniga pagination,
M11 akniga first-open metadata, M12 akniga throttle, M13 Knigavuhe re-fetch,
M14 default speed, M15 wake mode, M16 ABS finished, M17 hero polling, M18
continue-listening queries, M19 network constraints, M20 Wi-Fi label, M21
copy notification, M22 "Both", M23 progress writes, M24 download list IO,
M25 ABS status/re-auth, M26 connect overwrite, M27 parallel logins, M28
disconnect race, M29 settings races, M30 cache units, M31 DataStore
corruption, M32 untracked jobs, M33 shared page index, M34 saved facets, M35
pinned retry, M36 load-more stall, M37 header layout, M38 double decoding,
M39 Work year, M40 genre toggle, M41 stale scope, M42 muted notify, M43
recheck rotation, M44 title-only match, M45 no-addedAt flood, M46
SeriesMerge, M47 SeriesGaps, M48 series loading, M49 notification
permission, M50 pruning, M51 enrichment cache.

Tasks without a review ID: F4.10 (copy text, from the review's doc-drift
notes), F5.0 and F6.6's topology (enabling work the reviewers required), F7.0
(enabling refactor), F1.8 and F10 (release work).

## 5. Risks and mitigations

- **Overlap with the continue-listing work.** `PlaybackService`,
  `RoomPlaybackRepository`, `HomeViewModel`, Library and Downloads changed in
  R0-R6. F2.3, F2.4 and F2.5 are written against continue-listing design
  4.4/4.5 (restore at play start, holder semantics, the permanent-delete
  block) and add tests for each rule they touch.
- **Hotfix scope.** F1 changes DAO behaviour on every detail load. It has no
  schema change, depends on nothing after F0.3, and ships with DAO, contract,
  worker and migration tests plus a signature check (F1.8).
- **Schema change (11 -> 12).** One unreleased migration combining two
  lanes: F2 adds `chapters.is_stale` (stale downloaded rows kept by F1's
  re-cache), F8.4/F8.7 add `scan_seen` (with `last_seen_at`) and
  `tracked_works.last_attempted_at`. The second branch to merge combines
  both into a single `MIGRATION_11_12` and one exported `12.json`;
  `MigrationChainTest` covers 11 -> 12 from every shipped version.
- **Playback start path (F2.4).** Session commands touch notification,
  lock-screen and Bluetooth flows. Integration tests cover start, stop,
  failure, restore and foreign controllers; the F10 live register checks the
  notification and Bluetooth controls.
- **HTTP client topology (F6.6).** A wrong interceptor set breaks akniga
  (UA), Knigavuhe (retry on challenges) or uploads (retry). The graph test
  pins each client's interceptors and timeouts.
- **Behaviour change: pausing on network errors (D7).** Intended; release
  notes say so.
- **ABS server variation.** Filter encoding, track shape, upload status codes
  and the chapters endpoint differ across server versions. F0.6 records the
  owner's server; the copy worker accepts both 409 and the older 500
  "exists" path.
- **Debug package rename (F0.3).** Scripts or tests that hard-code
  `org.readaloud.app` break; audited in F0.3.
- **Scraper drift.** Selectors stay fixture-tested; malformed pages surface
  as unavailability, never as empty results (F5.0).
- **Large surface.** About 110 findings across 11 phases. Per-phase commits,
  the local checks and the F0 test isolation keep each step reviewable and
  reversible.

## 6. Out of scope

CI (T9): dropped by owner decision on 7 December 2026, because the project
has a single contributor.

Low findings, deferred: copy-queue Retry icon; Settings shelf-list labels; "Clear recents" label;
Explore genres reordering; English placeholders ("Chapter N", "Unknown")
stored in Room for Russian sources; unknown authors sorting first; dead code
not touched by a phase (`PlaceholderScreen`, `clearPosition`,
`PlaybackState`, the unused `series`/`series_books` reads, unused ABS
endpoints, Knigavuhe series/genre parsers, `Eligibility` helpers,
`DownloadState`, `MetadataAvailability.FOUND_IN_SOURCES`,
`SourceCapabilities.licenseNote`); unused dependencies (`media3-ui`,
`room-testing` in unit tests); scraper duplication beyond the shared cookie
jar class; the stale User-Agent strings.

## 7. Review record (rev 2)

All 61 findings were accepted; none was rejected. The changes with the
widest effect:

- **Blockers.**
  - A1: F1.2 no longer deletes downloaded rows or files, and an empty list
    is a no-op.
  - B1: no client-wide call timeout; per-call timeouts on API and scraper
    requests only.
  - B2: an explicit client topology replaces `newBuilder()` from the shared
    client, which would have copied its retry and UA interceptors into the
    scraper and ABS clients.
- **Structure.**
  - ABS moved before downloads (A17).
  - F8 now follows F7 (B30).
  - A source result contract (F5.0) was added (B3, B4).
  - The shared rules in 0.2 were added (A8, A21, A26, B1, B23, B30).
  - The hotfix gained its worker test infrastructure, a delete path for
    orphans and release logistics (A2, A29, B9).
- **Playback.**
  - Local paths flow through the read-back from `BookCache` (A3).
  - The start path uses session commands restricted to the app's own
    package, with the request carried in the Player route (A4).
  - Error-driven rebuilds never restore removed books (A5).
  - The exit save happens before the session holder clears (A6).
- **Downloads.**
  - Units are keyed by stable ids (A9).
  - Long units and copies have a foreground fallback (A10, A11).
  - The copy is chained by a flag passed through the download chain (A12).
  - Eviction protects active work (A13).
  - The reconciler deletes only on a definite size mismatch (A14) and
    repairs rows after a backup restore (B13).
- **Correctness details.**
  - Existing scheme-less ABS URLs are migrated to `http://` (A15).
  - The token migration keeps users signed in (A24).
  - `span.number` is unconfirmed as a position, and author/title come from
    the card caption (B6).
  - Continue Your Series no longer fetches over the network on every
    position save (B5).
  - `booksFor` surfaces failures (B7).
  - Dismissed update events are kept (B8).
  - Expanded saved searches keep their mode on rerun (B10).
  - SQLite 3.22 has no `NULLS FIRST`, so the query uses plain `ASC` (B16).
  - Knigavuhe dates are parsed in Moscow time (B17).
