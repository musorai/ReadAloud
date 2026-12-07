# ReadAloud - Continue Listening Removal & Trash: Implementation Plan

**Date:** 7 December 2026
**Design:** `../CONTINUE_LISTING_REMOVAL_DESIGN.md` (rev 2, post-review)
**Status:** For review; no code changes yet
**Branch pattern:** single branch `feat/continue-listing-removal` with
per-phase commits (R0-R6); a single release at the end.

## 0. Confirmed decisions and verified code facts

### Owner decisions (2026-12-07)

1. Re-add: BOTH playback-restore and the trash management screen.
2. Swipe scope: BOTH Library tabs, rows carrying a saved position.
3. Trash entry: the Library entry row.
4. Home removal control: BOTH a dismiss button per card and a long-press menu.
5. Framing: removed/trash (not "hidden"); permanent deletion erases progress.
6. Permanent deletion of the currently-playing book: BLOCKED with a message.
7. Library accessibility: the long-press menu mirrors Home; swipe stays fast.

### Verified code facts (the plan builds on these)

- `PlaybackPositionDao.upsert` is `@Insert(onConflict = REPLACE)` - a full-row
  replace; the service saves every 5s (`POSITION_SAVE_INTERVAL_MS = 5000`), on
  chapter transitions, on idle/ended and on destroy. The removal mark MUST
  survive this path (design 4.1 - the review blocker).
- `PlaybackPositionEntity` PK is `(book_id, book_source)` - SQLite
  `ON CONFLICT(book_id, book_source) DO UPDATE` is available (minSdk 29 ships
  SQLite >= 3.28).
- `PlaybackService.loadAndPlay` is the single choke point for
  `ACTION_PLAY_BOOK` - the restore-on-play-start hook (design 4.4).
- `MiniPlayerViewModel` identity = `observeAllPositions().maxByOrNull {
  updatedAt }` (unfiltered today); `PlayerViewModel.restoreLastBook` uses
  `getMostRecentPosition()` (unfiltered today).
- `HomeViewModel` consumers: the lane (`observeContinueListening()`),
  recommendation `finishedKeys` (`includeFinished = true`), `lastCurrentKey`
  (`observeAllPositions`), the series planner (`rebuildSeriesLane`: finished
  set from `includeFinished = true`, `currentBookKey` from
  `getMostRecentPosition`), and a dead hero refresh.
- `LibraryViewModel.rows` merges downloads first (position null), then
  continue items; `DownloadsViewModel.DownloadRow` carries NO position today
  (the Downloaded-tab swipe gate needs a join).
- `BookCard` (160dp) has `clickable` only - no long-press; its skip affordance
  is a full-width labeled TextButton; the continue lane currently passes no
  per-card action.
- `LibraryScreen`/`DownloadsScreen` have no SnackbarHost; HomeScreen does.
- `FakePlaybackRepository.observeContinueListening` ignores
  `includeFinished` and models no removal state; `DiscoveryFederationTest`
  has a `StubPlaybackRepository` - both need compile updates.
- No session-state observable exists today for "the book playing right now";
  the trash's playing-book block needs one (R1).

## 1. Phases

### R0 - Data layer (size: M)

Tasks:
1. Migration 10 -> 11: `ALTER TABLE playback_positions ADD COLUMN removed_at
   INTEGER` (additive; NULL = active). Register `MIGRATION_10_11`, bump the
   database version, export `11.json`.
2. `PlaybackPositionEntity` += `removedAt: Long?`; domain `PlaybackPosition`
   += `removedAt: Long? = null`; mappers carry it (the continue observations
   return removed books per design 4.2 - the flag rides along).
3. `PlaybackPositionDao`:
   - Replace the REPLACE upsert on the SAVE path with a preservation upsert:
     `INSERT ... ON CONFLICT(book_id, book_source) DO UPDATE SET chapter_id,
     position_ms, updated_at` - `removed_at` is never written by a save.
     (No read-modify-write: it races a concurrent removal - design 4.1.)
   - `markRemoved(bookId, source, removedAt)`, `restore(bookId, source)`,
     `observeTrashed()` (`WHERE removed_at IS NOT NULL ORDER BY removed_at
     DESC`), `getMostRecentActive()` (`WHERE removed_at IS NULL ORDER BY
     updated_at DESC LIMIT 1`).
   - KEEP the unfiltered `getMostRecent()` and `observeAll()` (the consumer
     inventory decides; the planner and the facet consumers rely on them).
4. `PlaybackRepository` interface: `removeFromContinue`, `restoreFromContinue`,
   `permanentlyDelete` (row erase), `observeTrashed(): Flow<List<PlaybackPosition>>`,
   `getMostRecentActivePosition()`. `savePosition` keeps its signature; the
   preservation lives in the implementation.
5. `RoomPlaybackRepository` implements all of it; `observeContinueListening`
   and `observeAllPositions` stay unfiltered (design 4.2 contract).

Tests:
- NEW `RoomPlaybackRepositoryTest` (in-memory Room; the repository currently
  has only DAO-level tests): the save-path preservation invariant (remove ->
  `savePosition` -> still removed, position updated); removal keeps the row
  and position; trash queries (count, order, live progress); restore clears
  the mark; permanent delete erases; `getMostRecentActive` skips removed while
  `getMostRecent` does not; observations include removed books.
- Migration walk test extended to 11 with the exported schema and a
  `removed_at` round trip (active rows read back NULL).

Acceptance: design 4.1, 5; the blocker's test ("remove, save, assert still
removed") lives here.

### R1 - Play-start restore + session observable (size: S)

Tasks:
1. `PlaybackSessionHolder`: a small `@Singleton` holding the current session
   book (`StateFlow<Pair<bookId, source>?>`), updated by `PlaybackService`
   in `loadAndPlay` and cleared on stop/destroy. The trash's playing-book
   block (R5) reads it; it is the app's single "what is playing right now"
   signal. Lifecycle note: a killed service stops saving, so a stale holder
   cannot resurrect anything - the block is belt, the preservation (R0) is
   braces.
2. `PlaybackService.loadAndPlay` calls `restoreFromContinue(bookId, source)`
   at load start - the single choke point, so playback from ANY surface
   (search, library, trash detail) restores (design 4.4).
3. Test-graph updates: `FakePlaybackRepository` models removal state
   (positions carry `removedAt`, `includeFinished` honoured, restore calls
   recorded); `DiscoveryFederationTest.StubPlaybackRepository` compiles.

Tests: repository mechanics are covered by R0; play-start restore is proven
end-to-end in R3-R5 E2E; the fake's recording enables a service-level check.

Acceptance: design 4.4 bullet 1; "anywhere" holds without per-surface wiring.

### R2 - Consumer filtering per the inventory (size: S)

Tasks (the design 4.2 table, implemented):
1. `HomeViewModel`: the continue lane filters `removedAt != null` items.
2. `LibraryViewModel`: the continue-items merge filters removed books; rows
   keep their membership from downloads/bookmarks (a removed+downloaded book
   stays listed without continue progress).
3. `MiniPlayerViewModel`: identity = most recent NON-removed position (the
   fallback never resurrects a removed book).
4. `PlayerViewModel.restoreLastBook`: `getMostRecentActivePosition()`; when
   null, restore NOTHING (never auto-play the second-most-recent - a book the
   listener did not pick).
5. UNCHANGED by contract (with a code comment citing the inventory so future
   consumers get classified): the series planner's finished set and
   `currentBookKey`, recommendation `completedKeys`/`lastCurrentKey`,
   `SeriesDetailViewModel` per-volume state, the discovery listening facet,
   `BookDetailViewModel` resume (the detail page does not reflect trash
   state). The dead hero refresh stays as-is.

Tests: E2E (with the R1 fake): lane excludes removed; library row excludes
continue info but keeps a bookmarked row; mini-player shows nothing for a
removed most-recent; cold open with a removed most-recent restores nothing.

Acceptance: design 4.2, 4.5; a removed FINISHED book stays finished for
planning/suppression (the review's re-appearance bug cannot occur).

### R3 - Home UI: dismiss + long-press + undo (size: M)

Tasks:
1. `BookCard`: optional `onDismiss` (a small X icon button overlaid on the
   cover - the card's Box already exists) and `onLongPress` via
   `combinedClickable`; long-press opens a `DropdownMenu` with "Remove from
   Continue Listening". Dismiss/long-press are wired ONLY for the CONTINUE
   LISTENING lane (the lane wires `onSkip` per type today - same pattern);
   other lanes keep the current card.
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
1. All tab: rows with a saved position (`LibraryRow.position != null`) get
   standard swipe-to-dismiss (either horizontal direction; right-swipe is the
   canonical one - no custom direction gating) + the long-press menu (decision
   7). Row click (navigation) is untouched. A removed+bookmarked/downloaded
   row stays visible after the gesture (it keeps its other membership).
2. `SnackbarHost` + undo snackbar in `LibraryScreen` (none exists today).
3. Downloaded tab: `DownloadsViewModel` joins positions (inject
   `PlaybackRepository`, observe all positions -> `DownloadRow` gains
   `hasContinuePosition`); `DownloadRowItem` gets the same swipe gate +
   long-press menu; `DownloadsScreen` gains a SnackbarHost. Rows stay listed
   (the download remains) - only the continue membership goes.
4. Strings en/ru + content descriptions.

Tests: E2E: swipe removes in both tabs (undo restores); long-press removes;
rows without a position do not react to the swipe; the Downloaded-tab row
stays listed after removal.

Acceptance: design 2.1, decisions 2 + 7.

### R5 - Trash (size: L)

Tasks:
1. Library entry row: "Trash" entry + count badge (`observeTrashed().size`;
   the badge counts position rows, matching the list). The entry row already
   fits three entries tightly and squeezed once in another locale: single-line
   labels, numeric-only badge, verified in en + ru.
2. `TrashScreen` + `TrashViewModel` (new route `Screen.Trash`): rows show
   title, author, SOURCE label (positions are per recording - two same-title
   recordings must be distinguishable), CURRENT progress (live while a removed
   book plays) and removed-at. Tapping a row opens the book detail (the play
   affordance for books the trash exists for; playback restores via R1).
3. Per-book Restore and Delete permanently; Empty trash. Confirmation dialogs
   for both destructive paths (irreversibility wording; empty trash states the
   count). No undo for permanent deletion.
4. The playing-book block (decision 6): per-book permanent delete of the
   `PlaybackSessionHolder` book is blocked with a short message; empty trash
   deletes every removed book EXCEPT the playing one and reports what was
   kept.
5. Strings en/ru + content descriptions.

Tests: E2E: entry count tracks removals; the trash lists removed books with
identity; restore returns the book to lane/library; permanent delete erases
(the book behaves as never-played: no resume, no lane); the playing book is
blocked and empty trash keeps it; tapping a trash row opens the detail;
playing from the detail restores it.

Acceptance: design 2.2, 4.3, decisions 1 + 6.

### R6 - Validation, docs, release (size: S)

1. Full acceptance walk against design section 6; live checks recorded
   separately (the established pattern).
2. DESIGN.md: a "Continue Listening removal & trash" section (the state model,
   the consumer inventory, the save-path invariant, the block).
   docs/e2e-testing.md: matrix rows for every phase's tests.
3. Full suites; version bump (0.3.0 - a new feature); release APK; smoke
   script: a minimal trash-flow addition if the uiautomator path is reliable,
   otherwise recorded in the manual register; merge to main; tag; release.

## 2. Test-strategy mapping (design 6 -> suites)

| Design 6 criterion | Suite(s) |
|---|---|
| Removal from both surfaces; undo restores position | R3/R4 E2E (X, long-press, swipe, both tabs) |
| Position kept; restore resumes exactly | RoomPlaybackRepositoryTest + E2E restore |
| Save-path invariant (remove while playing, session continues) | RoomPlaybackRepositoryTest (the blocker test) + E2E remove-playing-book |
| Trash list/restore/delete/empty; playing-book block | R5 E2E |
| Play from anywhere restores | R1 choke point + R3/R5 E2E |
| Mini-player / cold open never resurrect | R2 E2E |
| Removed books out of lanes/recommendations; finished stays finished | R2 E2E + existing planner/recommendation suites (regression) |
| Finished-book restore returns to Library, not the Home lane | R5 E2E (existing finished rule) |
| Existing behaviour intact | Full suites green with the named fake/stub updates |
| Accessibility: no gesture-only initiation; localised labels | R3/R4/R5 E2E (long-press paths) + string checks |
| Migration | Walk test to 11 |

## 3. Risks and mitigations

- **The save-path change touches every position write.** The preservation
  upsert is the one query all playback relies on; R0's tests cover save,
  preserve, remove, restore and the fresh-insert path (ON CONFLICT DO UPDATE
  only fires for existing rows - new books still insert). Full suites gate.
- **The permanent-delete block depends on the session holder.** A killed
  service stops saving, so a stale holder cannot resurrect anything; the R0
  preservation covers removal (not deletion - the row is gone), and the
  holder lifecycle (set in loadAndPlay, cleared on stop/destroy) matches the
  session. The block is best-effort by design and stated as such.
- **Swipe vs row click on Android.** The standard swipe-to-dismiss coexists
  with click; E2E covers both gestures per tab.
- **BookCard is shared across lanes.** Dismiss/long-press are optional params
  wired only for the continue lane; other lanes' cards are byte-identical in
  behaviour (their suites stay green untouched).
- **The Downloaded-tab join adds an observation to DownloadsViewModel.** Rows
  are download-driven; the position join only flags the swipe gate - no
  ordering or membership change.
- **New SnackbarHosts** in Library/Downloads are additive; no existing
  interaction changes.
- **Migration** is additive with a walk test; NULL means active for every
  existing row.