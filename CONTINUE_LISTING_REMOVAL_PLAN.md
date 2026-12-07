# ReadAloud - Continue Listening Removal & Trash: Implementation Plan

**Date:** 7 December 2026 (rev 2, post plan-review: the preservation-upsert
mechanism, the mini-player session identity, the holder semantics, the phase
compile split, and the named test routes)
**Design:** `../CONTINUE_LISTING_REMOVAL_DESIGN.md` (rev 2, post-review)
**Status:** For review; no code changes yet
**Branch pattern:** single branch `feat/continue-listing-removal` with
per-phase commits (R0-R6); a single release at the end.

## 0. Confirmed decisions and verified code facts

### Owner decisions (2026-12-07)

1. Re-add: BOTH playback-restore and the trash management screen.
2. Swipe scope: BOTH Library tabs, rows carrying a saved (active) position.
3. Trash entry: the Library entry row.
4. Home removal control: BOTH a dismiss button per card and a long-press menu.
5. Framing: removed/trash (not "hidden"); permanent deletion erases progress.
6. Permanent deletion of the book the session holds: BLOCKED with a message.
   The block scope is "the session holds this book's queue - playing, paused
   or ended - until stop/destroy" (see R1): a paused or finished queue would
   re-save and resurrect a purged row, so the block covers the whole loaded
   session, and the message says "still loaded in the player", not
   "currently playing".
7. Library accessibility: the long-press menu mirrors Home; swipe stays fast.

### Verified code facts (the plan builds on these)

- `PlaybackPositionDao.upsert` is `@Insert(onConflict = REPLACE)` - a full-row
  replace; the service saves every 5s (`POSITION_SAVE_INTERVAL_MS = 5000`,
  gated on `isPlaying`), on chapter transitions, on idle/ended and on destroy
  (forced). The removal mark MUST survive this path (design 4.1 - the review
  blocker).
- **SQLite on the minimum device:** minSdk is 29 (Android 10), which ships
  SQLite 3.22 - the `INSERT ... ON CONFLICT DO UPDATE` upsert syntax (SQLite
  3.24+) is NOT available. The preservation mechanism is a transactional
  targeted UPDATE + INSERT OR IGNORE (R0), valid on 3.22.
- `PlaybackPositionEntity` PK is `(book_id, book_source)`; the single
  upsert caller is `RoomPlaybackRepository.savePosition`.
- `PlaybackService.loadAndPlay` is the single choke point for
  `ACTION_PLAY_BOOK` (all callers route through it). It has two early exits
  before the queue is ready: empty chapters (`stopSelf`) and a queue-build
  exception (`stopSelf`) - the restore hook goes AFTER the queue is
  successfully set up (R1), so a book that cannot play is never restored out
  of the trash.
- `MiniPlayerViewModel` identity comes EXCLUSIVELY from the position table
  (`observeAllPositions().maxByOrNull { updatedAt }`); the MediaController
  drives only isPlaying/position/duration and play/pause - there is no
  separate live-session identity path today. `onPlayPause`'s cold-start
  resume reads the UNFILTERED `getMostRecentPosition()`.
- `PlayerViewModel.restoreLastBook` uses `getMostRecentPosition()` (gated on
  an empty session).
- `HomeViewModel` consumers: the lane (`observeContinueListening()`),
  recommendation `finishedKeys` (`includeFinished = true`), `lastCurrentKey`
  (`observeAllPositions`), the series planner (`rebuildSeriesLane`: finished
  set from `includeFinished = true`, `currentBookKey` from
  `getMostRecentPosition`), recommendation CANDIDATES (lane items + new
  releases), and a dead hero refresh.
- `LibraryViewModel.rows` merges downloads first (position null), then
  continue items; sorts by `sortKey` (position updatedAt) then title;
  `DownloadsViewModel.DownloadRow` carries NO position today.
- `BookCard` (160dp): `clickable` only (no long-press); the continue lane
  passes a Resume action (rendered as a full-width TextButton) and the skip
  pattern is a labeled TextButton wired per lane type.
- `LibraryScreen`/`DownloadsScreen` have no SnackbarHost; HomeScreen does.
- `FakePlaybackRepository`: `observeContinueListening` ignores
  `includeFinished`; `savePosition`/`seedPosition` overwrite the whole entry
  with a null-removedAt position (naive - would resurrect in tests);
  `DiscoveryFederationTest.StubPlaybackRepository` also implements the
  interface. Both need compile updates the moment the interface grows (R0).
- No session-state observable exists for "the book the session holds"; R1
  adds one (`PlaybackSessionHolder`).
- `RoomPlaybackRepository.buildContinueItem` (private) computes the
  progress/finished state the trash rows need (R5 reuses it).
- `PlaybackPositionDaoTest.upsertOverwrites` encodes the REPLACE contract but
  asserts only position/chapter updates - it stays green under the
  preservation mechanism.

## 1. Phases

### R0 - Data layer (size: M)

Tasks:
1. Migration 10 -> 11: `ALTER TABLE playback_positions ADD COLUMN removed_at
   INTEGER` (additive; NULL = active). Register `MIGRATION_10_11`, bump the
   database version, export `11.json`.
2. `PlaybackPositionEntity` += `removedAt: Long?`; domain `PlaybackPosition`
   += `removedAt: Long? = null`; mappers carry it (the continue observations
   return removed books per design 4.2 - the flag rides along).
3. `PlaybackPositionDao` + `RoomPlaybackRepository.savePosition` - the
   preservation mechanism, SQLite 3.22-safe (no ON CONFLICT upsert):
   - `@Transaction` in `savePosition`: targeted
     `UPDATE playback_positions SET chapter_id=?, position_ms=?, updated_at=?
     WHERE book_id=? AND book_source=?`; when 0 rows change, `INSERT OR
     IGNORE` the full row (removed_at NULL = active). The UPDATE never reads
     or writes removed_at (no read-modify-write race, design 4.1); the
     transaction makes the pair atomic against a concurrent removal/deletion.
   - `markRemoved(bookId, source, removedAt)`, `restore(bookId, source)`,
     `observeTrashedPositions()` (`WHERE removed_at IS NOT NULL ORDER BY
     removed_at DESC`), `getMostRecentActive()` (`WHERE removed_at IS NULL
     ORDER BY updated_at DESC LIMIT 1`).
   - KEEP the unfiltered `getMostRecent()` and `observeAll()` (the consumer
     inventory decides; the planner and the facet consumers rely on them).
4. `PlaybackRepository` interface: `removeFromContinue`, `restoreFromContinue`,
   `permanentlyDelete` (row erase), `observeTrashed():
   Flow<List<PlaybackPosition>>`, `getMostRecentActivePosition()`.
   `savePosition` keeps its signature; the preservation lives in the
   implementation.
5. **Compile-split (plan review finding 4):** the MECHANICAL interface
   updates land in R0 so every phase compiles and its suites run:
   `FakePlaybackRepository` and `DiscoveryFederationTest.StubPlaybackRepository`
   get the new members (stub: no-op bodies; fake: minimal state-honoring
   bodies). The BEHAVIORAL modeling stays in R1.
6. `RoomPlaybackRepository` implements the new operations;
   `observeContinueListening` and `observeAllPositions` stay unfiltered
   (design 4.2 contract).
7. Trash-row data (plan review finding 8): `observeTrashed` is backed by a
   repository-level join reusing `buildContinueItem` (title/author/progress/
   finished computed once, shared with the continue list - TrashViewModel
   does not duplicate the calculation). Exposed as
   `observeTrashedContinue(): Flow<List<ContinueItem>>` (or the position flow
   joined in the VM via the shared helper - the plan picks the repository
   join to keep one progress implementation).

Tests:
- NEW `RoomPlaybackRepositoryTest` (in-memory Room; the repository currently
  has only DAO-level tests): the save-path preservation invariant (remove ->
  `savePosition` -> still removed, position updated); the fresh-insert path
  (save a never-played book -> active row); removal keeps the row and
  position; trash queries (count, order, live progress); restore clears the
  mark; permanent delete erases; `getMostRecentActive` skips removed while
  `getMostRecent` does not; observations include removed books.
- Migration walk test extended to 11 with the exported schema and a
  `removed_at` round trip (active rows read back NULL).
- `PlaybackPositionDaoTest` stays green (it never asserts removed_at);
  optionally add a DAO-level preservation case beside the repository suite.

Acceptance: design 4.1, 5; the blocker's test ("remove, save, assert still
removed") lives here.

### R1 - Play-start restore + session observable (size: S)

Tasks:
1. `PlaybackSessionHolder`: a small `@Singleton` holding the book the
   SESSION holds (`StateFlow<Pair<bookId, source>?>`), set in
   `PlaybackService.loadAndPlay` when the queue is successfully built and
   cleared on stop/destroy. Scope (owner decision 6 refinement): the block
   covers the loaded session - playing, PAUSED or ENDED - because a resume
   or a replay after natural end re-saves and would resurrect a purged row.
   Lifecycle note: a killed service stops saving, so a stale holder cannot
   resurrect anything; the holder is the block's mechanism, the R0
   preservation covers plain removal.
2. `PlaybackService.loadAndPlay` calls `restoreFromContinue(bookId, source)`
   AFTER the queue is successfully set up (plan review finding 7: a book with
   empty chapters or a failed queue build is NOT restored out of the trash -
   pressing play on it changes nothing). The choke point makes playback from
   ANY surface (search, library, trash detail) restore (design 4.4).
3. Fake behavioral modeling (the R0 compile stubs grow behavior):
   - `FakePlaybackRepository.savePosition` MERGES position fields into the
     existing entry, PRESERVING removedAt when the incoming value is null
     (models the R0 preservation; without it an E2E would assert the fake's
     naivety, not the invariant); `includeFinished` honoured; restore calls
     recorded; positions carry `removedAt`.
   - **E2E routes for the playing-book scenarios (plan review finding 6):**
     "remove while playing, session continues, trash shows live progress"
     uses the PlaybackServiceIntegrationTest pattern (real service + bundled
     test audio + fakes) - which also proves the holder is set in
     loadAndPlay; the trash block / empty-trash UI tests use direct holder
     injection (the holder is a @Singleton reachable under HiltAndroidRule)
     with the service never started.

Tests: repository mechanics are covered by R0; play-start restore and the
holder lifecycle are proven by the service-integration route above; the fake
preservation semantics are unit-checkable (save after remove keeps the mark).

Acceptance: design 4.4 bullets 1-3; "anywhere" holds without per-surface
wiring; the block semantics are pinned.

### R2 - Consumer filtering per the inventory (size: S)

Tasks (the design 4.2 table, implemented):
1. `HomeViewModel`: the continue lane filters `removedAt != null` items.
2. `LibraryViewModel`: the continue-items merge filters removed books; rows
   keep their membership from downloads/bookmarks (a removed+downloaded book
   stays listed without continue progress).
3. `MiniPlayerViewModel` (plan review finding 2 - the design 4.5 bullet 3
   mechanism): live identity comes from `PlaybackSessionHolder` when set
   (holder -> `getCachedBook` for title/cover); the most-recent NON-removed
   position is the fallback only when the holder is null (no live session).
   `onPlayPause`'s cold-start resume takes identity AND position from the
   same resolved source (getPosition of the resolved book, or one filtered
   most-recent fetch used for both) - no identity/position mix-ups.
4. `PlayerViewModel.restoreLastBook`: `getMostRecentActivePosition()`; when
   null, restore NOTHING (never auto-play the second-most-recent - a book the
   listener did not pick).
5. UNCHANGED by contract (with a code comment citing the inventory so future
   consumers get classified): the series planner's finished set and
   `currentBookKey`, recommendation `completedKeys`/`lastCurrentKey`,
   `SeriesDetailViewModel` per-volume state, the discovery listening facet,
   `BookDetailViewModel` resume (the detail page does not reflect trash
   state). The dead hero refresh stays as-is.
6. **Classification note (plan review finding 12):** filtering the lane
   collector also drops removed books from the recommendation CANDIDATE list
   (`recomputeShelves`: new releases + continue items). ACCEPTED: a removed
   book should not be re-recommended; the completedKeys/lastCurrentKey
   suppression is unchanged. Recorded in the design inventory.

Tests:
- E2E (with the R1 fake): lane excludes removed; library row excludes
  continue info but keeps a bookmarked row; **removing the playing book keeps
  the mini-player showing it** (design 4.5 bullet 3 - the row the design
  mapping now names); mini-player shows nothing for a removed most-recent
  with no session; cold open with a removed most-recent restores nothing.
- **Removed-FINISHED book (plan review finding 5):** seed a removed finished
  book and assert the four unfiltered consumers keep seeing it: the planner's
  finished set includes it (it is never re-planned as "the next instalment"),
  recommendation completedKeys suppress it, SeriesDetailViewModel still shows
  its per-volume progress/finished, and the discovery facet classification is
  unchanged (no COMPLETED -> IN_PROGRESS flip).

Acceptance: design 4.2, 4.5; a removed FINISHED book stays finished for
planning/suppression (the review's re-appearance bug cannot occur).

### R3 - Home UI: dismiss + long-press + undo (size: M)

Tasks:
1. `BookCard`: optional `onDismiss` (a small X icon button overlaid on the
   cover - the card's Box already exists) and `onLongPress` via
   `combinedClickable`; long-press opens a `DropdownMenu` with "Remove from
   Continue Listening". The X overlay and the long-press coexist with the
   existing Resume TextButton and progress bar inside the cover Box (plan
   review finding 11: the continue lane DOES pass Resume today).
   Dismiss/long-press are wired ONLY for the CONTINUE LISTENING lane (the
   lane wires `onSkip` per type today - same pattern); other lanes keep the
   current card.
2. `HomeScreen`/`HomeViewModel`: `removeFromContinue(book)` (repository call)
   + undo via the existing snackbar host ("Removed - Undo" ->
   `restoreFromContinue`). Only the most recent removal is snackbar-undoable
   (standard Compose replacement); the trash covers the rest (design 2.1).
3. Strings en/ru + content descriptions (the X button, the menu item).

Tests: E2E: X removes the card and undo restores it (position intact);
long-press menu removes; a removed card never reappears on its own.

Acceptance: design 2.1 (Home), decision 4.

### R4 - Library UI: swipe + long-press + undo, both tabs (size: M)

Tasks:
1. All tab: rows with an ACTIVE saved position (`LibraryRow.position !=
   null` - after R2 filtering this is active-only) get standard
   swipe-to-dismiss (either horizontal direction; right-swipe is the
   canonical one - no custom direction gating) + the long-press menu
   (decision 7). Row click (navigation) is untouched. A removed+bookmarked/
   downloaded row stays visible after the gesture (it keeps its other
   membership) and no longer offers removal (its position is gone).
2. **Named ViewModel operations (plan review finding 10):**
   `LibraryViewModel.removeFromContinue(book)` + `undoRemoval(book)`
   (repository calls + snackbar trigger), and the `DownloadsViewModel`
   equivalent for its tab.
3. `SnackbarHost` + undo snackbar in `LibraryScreen` and `DownloadsScreen`
   (neither exists today).
4. Downloaded tab: `DownloadsViewModel` joins positions (inject
   `PlaybackRepository`, observe all positions -> `DownloadRow` gains
   `hasActivePosition` - the join FILTERS removedAt, so a removed+downloaded
   row does not offer re-removal); `DownloadRowItem` gets the same swipe gate
   + long-press menu; SnackbarHost. Rows stay listed (the download remains) -
   only the continue membership goes.
5. **Reorder decision (plan review finding 13):** a removed+downloaded/
   bookmarked row loses its position, so its `sortKey` falls to 0 and the row
   sorts down with the non-continue rows. ACCEPTED and documented (design
   2.1): the row stays listed; its position in the list follows the existing
   sort, not a preserved slot.
6. **Swipe test technique (plan review finding 15):** target the row's
   content node with `performTouchInput { swipeRight() }` (+ idle waits;
   `useUnmergedTree` if needed), assert via the snackbar/row state; the
   long-press path is the deterministic fallback in the test matrix.
7. Strings en/ru + content descriptions.

Tests: E2E: swipe removes in both tabs (undo restores); long-press removes;
rows without an active position do not react; the Downloaded-tab row stays
listed after removal.

Acceptance: design 2.1, decisions 2 + 7.

### R5 - Trash (size: L)

Tasks:
1. Library entry row: "Trash" entry + count badge (`observeTrashed().size`;
   the badge counts position rows, matching the list; **hidden at zero** -
   plan review finding 16). The entry row already fits three entries tightly
   and squeezed once in another locale: single-line labels, numeric-only
   badge, verified in en + ru.
2. **Navigation wiring, explicitly (plan review finding 9):** `Screen.Trash`
   in Screen.kt; the composable registration in the ReadAloudApp NavHost;
   the top-bar title branch; the back-arrow condition; exclusion from the
   bottom bar (a pushed management screen, like Following/SavedSearches/
   Updates); the `onTrashClick` callback plumbing from LibraryScreen's entry
   row (which takes onFollowingClick/onSavedSearchesClick/onUpdatesClick
   today).
3. `TrashScreen` + `TrashViewModel` over the R0 repository join (titles,
   authors, CURRENT progress - live while a removed book plays - source
   label, removed-at; positions are per recording, so two same-title
   recordings stay distinguishable). Tapping a row opens the book detail
   (the play affordance for books the trash exists for; playback restores
   via R1).
4. Per-book Restore and Delete permanently; Empty trash. Confirmation dialogs
   for both destructive paths (irreversibility wording; empty trash states the
   count AND, when the session's book is kept, that it was kept - wording per
   decision 6: "still loaded in the player"). No undo for permanent deletion.
5. The session-holds block (decision 6): per-book permanent delete of the
   `PlaybackSessionHolder` book is blocked with the message; empty trash
   deletes every removed book EXCEPT the holder's and reports what was kept.
6. Strings en/ru + content descriptions.

Tests: E2E: entry count tracks removals (hidden at zero); the trash lists
removed books with identity; restore returns a NON-finished book to lane AND
library, and a removed FINISHED book to the LIBRARY only (the existing
finished rule takes precedence - plan review finding 5); permanent delete
erases (the book behaves as never-played); the session-held book is blocked
and empty trash keeps it (holder-injection route, R1); tapping a trash row
opens the detail; playing from the detail restores it.

Acceptance: design 2.2, 4.3, decisions 1 + 6.

### R6 - Validation, docs, release (size: S)

1. Full acceptance walk against design section 6; live checks recorded
   separately (the established pattern).
2. DESIGN.md: a "Continue Listening removal & trash" section (the state
   model, the consumer inventory incl. the recommendation-candidates
   classification, the save-path invariant, the block semantics).
   docs/e2e-testing.md: matrix rows for every phase's tests.
3. Full suites; version bump (0.3.0 - a new feature); release APK; smoke
   script: a minimal trash-flow addition if the uiautomator path is reliable,
   otherwise recorded in the manual register; merge to main; tag; release.

## 2. Test-strategy mapping (design 6 -> suites)

| Design 6 criterion | Suite(s) |
|---|---|
| Removal from both surfaces; undo restores position | R3/R4 E2E (X, long-press, swipe, both tabs) |
| Position kept; restore resumes exactly | RoomPlaybackRepositoryTest + E2E restore |
| Save-path invariant (remove while playing, session continues) | RoomPlaybackRepositoryTest (the blocker test) + service-integration E2E (R1 route) |
| Mini-player keeps the session book; never resurrects a removed one | R2 E2E (the design 4.5 bullet-3 row) |
| Trash list/restore/delete/empty; session-held block | R5 E2E (holder-injection route) |
| Play from anywhere restores | R1 choke point + R3/R5 E2E |
| Cold open never resurrects; removed most-recent restores nothing | R2 E2E |
| Removed books out of lanes/recommendation candidates; removed-FINISHED stays finished for planning/suppression/series page/facet | R2 E2E (the removed-finished test) + existing planner/recommendation suites (regression) |
| Restored finished book: Library only, not the Home lane | R5 E2E |
| Existing behaviour intact | Full suites green with the R0 compile-split updates |
| Accessibility: no gesture-only initiation; localised labels | R3/R4/R5 E2E (long-press paths) + string checks |
| Migration | Walk test to 11 |

## 3. Risks and mitigations

- **The save-path change touches every position write.** The preservation
  mechanism is a transactional UPDATE + INSERT OR IGNORE (SQLite 3.22-safe,
  atomic); R0's tests cover save, preserve, fresh-insert and the removal
  race window. Full suites gate.
- **The SQLite floor:** the ON CONFLICT upsert syntax is unavailable at
  minSdk 29 (SQLite 3.22) - the chosen mechanism avoids it entirely; a
  comment in the DAO records why (a future "upgrade" to the upsert syntax
  would break API 29 silently, and test devices on API 30+ would hide it).
- **The permanent-delete block depends on the session holder.** A killed
  service stops saving, so a stale holder cannot resurrect anything; the
  holder lifecycle (set on queue-ready, cleared on stop/destroy) matches the
  session, and the block intentionally over-covers (paused/ended queues would
  re-save and resurrect). The R0 preservation covers plain removal (the row
  survives with its mark).
- **Restore-after-queue-ready:** a play attempt on a book that cannot build
  its queue restores nothing - the book stays in the trash (finding 7
  decision), so a broken item never masquerades as restored.
- **Swipe vs row click on Android.** The standard swipe-to-dismiss coexists
  with click; E2E covers both gestures per tab, with the long-press path as
  the deterministic fallback.
- **BookCard is shared across lanes.** Dismiss/long-press are optional params
  wired only for the continue lane; other lanes' cards keep their behaviour
  (their suites stay green untouched); the X overlay coexists with Resume.
- **The Downloaded-tab join adds an observation to DownloadsViewModel.** Rows
  are download-driven; the position join (active-only) flags the swipe gate -
  no ordering or membership change.
- **New SnackbarHosts** in Library/Downloads are additive; no existing
  interaction changes.
- **Migration** is additive with a walk test; NULL means active for every
  existing row.