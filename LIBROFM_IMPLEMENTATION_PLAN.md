# libro.fm Provider - Implementation Plan

**Date:** 12 December 2026 (rev 2 same day, after the independent Kimi K3.1
Pro plan review: 18 findings - 2 blockers, 14 majors, 2 minors - referenced
below as P1-P18 in review order; all addressed in this revision, with the two
design claims the review falsified corrected in `LIBROFM_PROVIDER_DESIGN.md`
as well: the reconciler staging naming and the router fallback behaviour)
**Design:** `LIBROFM_PROVIDER_DESIGN.md` (rev 2.1, 12 December 2026)
**Investigation:** `LIBROFM_INVESTIGATION.md` (2026-12-07, extended
2026-12-11; API findings verified live, anonymous; entitlement boundaries
verified 401)
**Mockups:** `docs/mockups/librofm-detail-options.html` +
`docs/mockups/librofm-settings-options.html` - owner picked **option A on
both** (2026-12-12)
**Branch pattern:** single branch `feat/librofm` with per-phase commits
(L0-L4); a single release at the end (the Knigavuhe/Yandex owner pattern)

## 0. Confirmed decisions and verified research

### Confirmed by the owner (2026-12-11 and 2026-12-12)

- **Access model:** tiered (design 2.2) - anonymous discovery, the store's
  own anonymous sample inline, full playback/download for owned (signed-in)
  books.
- **Copy-to-server (design 2.3):** owned **and fully downloaded** books only.
  Enforced at four layers (L3.6); the eligibility manifest gains an entry
  (L4.4). **Copy entry points are default-deny from L1** (P9: the existing
  detail button enables copy for every non-ABS source - `yandexCopyAllowed`
  returns true for non-Yandex sources and the static capability flag is
  consulted nowhere - so an anonymous-only split release must never expose
  ungated LIBRO_FM copy).
- **Durable offline ownership (design 2.5):** extracted files keep playing
  after sign-out, expiry, or a later `owned=false` response. Session checks
  live only where libro.fm API calls live - never in the player.
- **Unowned track list (design 2.6):** `track_count` only, carried in the
  new `BookDetails.trackCount` field (P7 - the UI derives counts from
  `chapters.size` today, which is 0 pre-download).
- **Download format (design 2.4):** MP3 ZIP parts -> extracted per-chapter
  files; M4B deferred.
- **Layouts:** mockup option A on both surfaces (header line above).

### Verified live (recorded in the investigation; the fixture baseline)

- Anonymous catalogue on `https://libro.fm/api/v10` (search with
  `page`/`total_pages` - **observed page size 24, pages 1-based, `page=0`
  clamped to the first page**; details **requiring** `X-LibroFm-AppVer` -
  verified 404 without; curated playlists; covers Coil-safe; samples with
  Range 206). No per-chapter streaming URLs - owned playback is
  download-first by design.
- Entitlement boundaries: `library` and `download-manifest` 401 anonymous;
  login failure is HTTP **400** with body `{"status_code":401}` (BadCredentials,
  never Expired). Website HTML is bot-gated - API only.
- No customer ratings (full-payload scan); bookseller reviews,
  `best_genre_rank`/`bestseller_rank`, `ai_narrated`, `purchase_info` (incl.
  `requires_drm` false on the sample, `owned`, `for_sale`, USD `price`) are on
  the anonymous details payload.
- Deep link `https://libro.fm/audiobooks/{isbn}` verified 200 with a browser
  UA (2026-12-11); canonical slug redirect fixture-pinned in L0.
- Entitlement payloads (token lifetime, library, manifest details) are
  UNVERIFIED - one real libro.fm account is the plan's only hard external
  dependency (L0.4; re-run as the release live smoke, L4.5).

### Codebase fit (verified against the code; P-corrections bolded)

- **Compile-time safety net:** `BookRepositoryRouter` (also its constructor),
  `SourceCapabilityRegistry`, and the three labelRes `when`s all break on a
  new `BookSource` - L1.1 adds branches. **The compiler does NOT cover:** the
  hardcoded Settings rows, `EntitySearchRepositoryImpl.genreSuggestions`
  (`else -> emptyList()`), `DetailErrorKind` (make the mapping explicit), and
  **`UpdateScanner.addedAtPrecision` (line 364, exhaustive - P-confirmed:
  L1.1 must add `LIBRO_FM -> AddedAtPrecision.NONE` or nothing compiles)**.
- **Copy staging dedups by URL:** `AbsCopyWorker` skips chapters whose
  `audioUrl` is already staged (~line 241). Every LIBRO_FM chapter has
  `audioUrl=""` - ungated, exactly one file would upload. The LIBRO_FM branch
  stages by distinct `localPath` with a staged-count assert (L3.6).
- **The generic download path persists rows BEFORE grouping (P3):**
  `downloadBook` runs `chapterDao.insertOrIgnore` over every supplied chapter
  (~line 84) before `downloadUnits()` (~line 92); `downloadChapter` also
  inserts (~line 97). A branch "before grouping" would still write
  audio-less rows. The LIBRO_FM entry path returns **at function entry,
  before any insert**, and `downloadChapter` rejects LIBRO_FM outright
  (L3.1); the worker asserts no rows exist before its extraction commit.
- **Retry is generic and row-driven (P4):** `retryUnit` (~line 203) re-derives
  units from visible rows and always enqueues `ChapterDownloadWorker` - a
  failed pre-commit ZIP job has no rows, so Retry no-ops. L3.1 adds the
  LIBRO_FM retry branch (whole-book re-enqueue by ISBN, manifest refetch),
  compatible progress/failure output keys, and the post-commit
  `enforceCacheLimit` invocation (normally called by
  `ChapterDownloadWorker`).
- **Automatic eviction retains rows (P5):** the eviction path (~line 360) is
  documented as "an automatic deleteDownload" but calls `clearDownloadState`
  + directory delete - rows and progress survive the audio. Explicit delete
  and eviction route through **one source-aware deletion helper** (L3.5);
  the auto-eviction case is tested beside the explicit-delete case.
- **The reconciler preserves exactly `endsWith(".part")` (P1 - rev 1's
  naming was falsified):** `DownloadReconciler` (~line 139) skips only files
  whose name ends `.part`; unreferenced non-empty files are deleted, and row
  matching is by filename stem vs chapter id. Staging is therefore
  **suffix-final**: `{name}.zip.part` / `{name}.mp3.part`; finalisation
  (rename to chapter-id stems) happens only after the completeness gate;
  ZIP parts are deleted only after the row commit; the crash windows are
  specified and tested against the real reconciler (L3.2/L3.3). The
  reconciler stays unmodified.
- **The router's empty-success fallback returns the cached object (P2 - rev
  1's "no router change required" was falsified):** `getBookDetails` (~line
  81) returns `cached.copy(chapters = filtered)`, discarding every fresh
  entitlement field on an owned->unowned transition. L2.6 adds the LIBRO_FM
  merge branch: online success + empty chapters -> **fresh online details
  with cached downloaded chapters merged in**, `fromCache=false`, tested
  through `BookRepositoryRouter` (not the delegate alone).
- **`RoomBookCache.cache` persists every incoming chapter list** and returns
  persisted rows - the repository uses the new `BookCache.cacheMetadataOnly`
  for pre-download books (created in **L1**, P11 - L1.5 consumes it) and
  never calls the generic `cache()` with chapters that lack audio.
- **`PlaybackService` bookkeeping is real-book-shaped (P10/P12):** queue
  loading sets the session holder, restores Continue Listening and touches
  `lastPlayed` (~line 484) - the preview mode must bypass all three; the
  error-driven rebuild (~line 773) finds the current chapter in the raw
  chapter list and indexes into the built media items - LIBRO_FM filtering
  makes those indexes diverge, so the rebuild resolves against the **filtered
  media ids** (L3.4, with an earlier-unplayable-row test).
- **`PlaybackCommands` has no preview request (P10):** the sample path is a
  new command (detail -> route -> command -> service), not a chapter-less
  `PLAY_BOOK` (L1.6).
- **`media3-exoplayer-hls` is ALREADY a dependency (P17 - rev 1's claim was
  false):** `app/build.gradle.kts` line 233 (landed with Yandex playback).
  LIBRO_FM adds **no new playback dependency**; nothing is removed.
- **Suite inventory (P14/P15 - rev 1 named suites that do not exist):** real
  suites are `SettingsE2ETest`, `BookDetailE2ETest`, `SearchE2ETest`,
  `DiscoveryFederationTest`, `DiscoveryScopeTest`, `DownloadRepositoryImplTest`,
  `ChapterDownloadWorkerTest`, `DownloadReconcilerTest`,
  `KnigavuheSeriesE2ETest`, `LibraryAbsE2ETest` (the copy E2E precedent).
  `DownloadE2E`, `CopyE2E` and `PrivacyCapture` do NOT exist - L3 creates
  `LibroFmDownloadE2ETest` + `LibroFmCopyE2ETest` beside the
  `LibraryAbsE2ETest` harness, and L1 creates the privacy-capture tests
  (OkHttp interceptor fixture pattern, unit-side). Fixtures:
  `app/src/test/fixtures/{librivox,akniga,internetarchive,knigavuhe,yandex,...}`
  is the existing convention; `fixtures/librofm/` joins it.
- **`SecureSecretStore` is already namespaced** (`SecretKey` enum) - L2.1
  adds `LIBRO_FM_TOKEN`; no migration. **Per-source DI qualifiers exist**
  (`RepositoryModule`) - L1.1 adds `@LibroFmRepository` + `@Binds`. **The
  settings accordion pattern exists** (`YandexSourceBlock`,
  `SettingsViewModel.yandexState`) - L2.3 mirrors it. **`AbsSessionBootstrap`
  is the cold-worker restore precedent** - `LibroFmSessionBootstrap` is
  awaited by the repository owned paths, `LibroFmDownloadWorker` and the
  copy branch (L2.2/L3.6).
- `BookDetails` is never Room-persisted - the entitlement extension fields
  (`sampleUrl`/`owned`/`forSale`/`requiresDrm`/`priceText`/`rankText`/
  `reviews`/`tracksStale`/`trackCount`/`downloadSizeBytes`) are additive and
  safe (L1.4).
- Language: details carry `audio_language` only -> `supportsLanguageFilter=false`;
  the mapper normalises "eng"->"en" through `LanguageTags`. Narration: cards
  carry no `ai_narrated` -> cards stay UNKNOWN and the human-only filter
  keeps them (documented limitation, design 3); SYNTHETIC lands on the
  detail path only.
- Chapter ids: `"librofm-{isbn}-t{number}"`; manifest number
  uniqueness/completeness validated in L0.2/L0.4 and re-validated before
  every commit (L3.2).

## 1. Scope and non-goals

**In scope:** the provider end to end (opt-in source, anonymous discovery +
sample preview playback + buy row, auth surface with the settings accordion,
owned library, whole-book ZIP download with extraction, local playback of
extracted chapters, owned+downloaded copy-to-server, staleness flow, deletion
policy incl. eviction), fixtures, E2E (new suites created, named in-task),
privacy capture, live smoke, release.

**Non-goals (design section 10):** M4B single-file playback; streaming
endpoints; genre browse (capability false until the playlist mapping is
pinned); wishlist/position-sync/PDF extras; purchase flows (deep-link only);
ratings (the store has none); `addedAt` mapping (scanner `NONE` until new
releases ships); card-level narration filtering; regional mirrors; any change
to existing provider behaviour; any new standalone screen.

## 2. Phases

### L0 - Fixtures and live verification spike (size: M)

1. Anonymous captures into `app/src/test/fixtures/librofm/`: search pages
   (first/middle/last, empty result, out-of-range page, exact-24 full page),
   details variants (unowned with reviews 0/1/5; `for_sale=false`;
   `ai_narrated=true`; `sample_url` absent; `requires_drm=true` if any title
   with one can be found - else labelled defensive coverage), playlist
   collection, covers (headers), sample audio headers (206 shape), the
   deep-link URL pair.
2. Corpus sweeps (30 books, scripted, recorded in the fixtures README):
   `sample_url` presence, `requires_drm` prevalence, `audio_language` values,
   manifest track-number uniqueness/completeness, `tracks_updated_at`
   stability. **The card-level decision is made with its implementation cost
   attached (P6):** "all-available" needs only federation (L1 as planned);
   "metadata-only under expanded discovery" needs real routing work (the
   unified discovery ignores `DiscoveryQuery.mode` and expanded discovery is
   built from Open Library `MetadataWork` items, not source-backed Books -
   the Yandex R5 lesson), so that outcome additionally activates **L1.9**
   and cannot ship inside L1's size.
3. Pagination probe: `page=0` vs `page=1`, `page > total_pages` shape,
   `total_pages` stability - pins the 1-based conversion contract.
4. **Entitlement captures (the hard external dependency: one real account;**
   sanitise before committing): successful `oauth/token` response
   (access_token only? refresh_token? lifetime), stale-token shape, `library`
   payload + pagination, `download-manifest` full shape (`expires_at` TTL,
   CDN host, Range + ETag presence + no-Range behaviour, `parts[].size_bytes`,
   per-track durations in v10, parts<->tracks mapping evidence from ZIP
   listings), the official app's online-mode behaviour, new-releases playlist
   id, wishlist + `sync_library` payloads (recorded, deferred), any
   observable revocation/refund API (design 2.5 note).
    **Status 2026-12-12: COMPLETE.** Token shape ANSWERED (access_token
    only - no refresh_token, no expires_in; stale bearer = plain 401);
    `library` shape captured (audiobooks/page/pending_preorders/tags/
    total_pages); **manifest fully captured** for an owned title
    (assets.libro.fm CloudFront signed URLs, TTL ~45 min, Range 206 +
    ETag, `length_msec`/`length_sec` per track, ZIP entries 1:1 ordered
    with tracks[]); CDN budget sample recorded (first 256 KiB ~1.1 s);
    streaming guesses all 404 - download-first confirmed; wishlist works
    at v10 (404 = empty wishlist); `sync_library` GET 404 at both
    versions (push undocumented - deferred). All fixtures sanitized.
5. **Rate budgets in measurable form (P16):** per-flow request counts and
   latencies recorded with thresholds L4.3 will assert - cold search (1
   request), details (1 request), manifest (1 request), a 3-part download
   job (requests + bytes) - plus the bot-gate 403 capture as the
   `LibroFmForbiddenException` fixture.
6. Fixture hygiene: bodies pinned verbatim; DTO shapes drafted (additive
   tolerance); the corpus decisions + budgets written into the fixtures
   README as the source of truth for L1-L4.

Acceptance (met 2026-12-12, `fixtures/librofm/README.md`): anonymous
fixtures committed; corpus decision recorded - **all-available** (sample
29/30; L1.9 marked N/A unless revisited); `requires_drm`/`ai_narrated`/
`for_sale=false` not observed live (0/30 + probes) -> defensive
code-constructed test shapes, no synthetic fixture files; budgets recorded
as numbers; entitlement captures explicitly **blocked pending one real
account** (L2/L3 gate on them).

### L1 - Provider foundation: anonymous tier (size: L)

1. `BookSource.LIBRO_FM` appended AFTER `YANDEX_BOOKS` + every compile-broken
   `when` (router `repo()` **and constructor parameter**, capability
   registry, three labelRes sites) + the uncovered sites:
   `UpdateScanner.addedAtPrecision` -> `AddedAtPrecision.NONE` (compile
   break), settings toggle row (below Yandex Books, test tag),
   `EntitySearchRepositoryImpl` branches + explicit `genreSuggestions`
   branch, `DetailErrorKind.LIBROFM_UNAVAILABLE` (+ explicit Screen mapping),
   `RepositoryModule` `@LibroFmRepository` qualifier + `@Binds`. Tests:
   label resolution; scanner branch.
2. Opt-in eligibility: `DiscoveryScope.OPT_IN_SOURCES` gains `LIBRO_FM`;
   `DiscoveryScopeTest` amendments in-task; SettingsE2E round-trips.
3. `LibroFmHttpClient`: shared OkHttp (no global serial mutex), the header
   contract (`X-LibroFm-AppVer` `7.38.2` + Device/OsVer + real OkHttp UA),
   typed exceptions (incl. the bot-gate/HTML-body ->
   `LibroFmForbiddenException` detector), bounded backoff on 429/5xx, and
   the credential-scoping interceptor as plumbing (strips the bearer on any
   cross-host redirect; 302 fixture tests prove it never reaches a CDN).
4. `BookDetails` entitlement extensions + `SourceReview` (incl. `trackCount`
   and `downloadSizeBytes`, P7); `BookCache.cacheMetadataOnly` **created here
   (P11 - L1.6 consumes it)**; `LibroFmPlayback.isPlayable` **introduced here
   with unit tests (P11 - L2 owns UI states before L3's worker uses it)**;
   `LibroFmApi` + DTOs from the L0 fixtures (`@SerialName`; additive
   tolerance; R8 keeps filed with the Y4 rules).
5. **Copy default-deny (P9):** all four entry points learn LIBRO_FM from
   this commit - the detail button condition (currently
   `source != ABS_SERVER && configured` via `yandexCopyAllowed`, which is
   true for every non-Yandex source), the destination resolver, `enqueueCopy`,
   and a defensive check in `AbsCopyWorker` - each refuses LIBRO_FM with the
   design's disabled-with-reason text (new strings both locales). The owned
   gate relaxes these in L3.6. Tests: refusal at each layer from the
   anonymous tier.
6. `LibroFmBookRepository` (anonymous surface): mapping per design 6 with
   fixture assertions (incl. `trackCount` from details, language
   "eng"->"en", cover absolutisation, deep-link `url`); `search` with the
   1-based conversion (`apiPage = query.page + 1`; the server clamps
   `page=0` to page-1 content - verified in L0 - so the app never sends 0),
   full-page = **24 results (L0-observed page size)** AND
   `page < total_pages`, exhaustion, out-of-range -> honest empty page;
   anonymous `getBookDetails`
   (fresh tier, empty chapters, `trackCount`, reviews/rank/price/sampleUrl,
   **`cacheMetadataOnly`**); `getNewReleases` (pinned playlist per L0.4 or
   honest empty page). Federation participation asserted in
   `DiscoveryFederationTest` extensions: per-source `FAILED` isolation and
   named partial results for malformed/bot-gate fixtures (P15).
7. **Sample preview path end to end (P10 - a new command, not a chapter-less
   `PLAY_BOOK`):** `PlaybackCommands` gains the preview command; the detail
   screen's sample row routes it; `PlaybackService`'s preview branch builds
   the single-item queue with `EXTRA_PREVIEW` and **bypasses the real-book
   bookkeeping** (session holder, Continue Listening restore, `lastPlayed`,
   position saves); the notification renders "Sample - {title}".
   Instrumented test: sample-row tap plays; no progress rows, no Continue
   Listening entry, no `lastPlayed` change; starting a real book replaces
   the preview.
8. Detail screen (mockup A): sample row + buy row + track-count line (from
   `trackCount`, never `chapters.size`), reviews block + rank line at the
   paywall seam; the DRM gate applied **here, not in L3 (P8)** - a
   `requires_drm` title renders card + link-out only, no sample row; the
   entitlement gate (`LibroFmEntitlement`) lands with the affordances.
   Strings both locales; test tags beside `YANDEX_PAYWALL`; degradation
   ladder (`LIBROFM_UNAVAILABLE` + deep-link fallback) with malformed/
   bot-gate/rate-limit fixtures driving the ViewModel.
9. **Conditional discovery task (P6 - activated only by the L0.2
   metadata-only outcome):** `DiscoveryQuery.mode` propagation to the source
   repositories and LIBRO_FM metadata-only routing into expanded discovery
   (the OL-`MetadataWork` shape needs a source-backed-Book route). If the
   corpus selects all-available, this task is marked N/A in the phase
   commit message.

Acceptance: design 11 rows for enabling/disabling, search, sample playback
(incl. the bookkeeping bypass), privacy. All existing suites stay green.

Tests: DTO/repository unit tests on fixtures (mapping incl. carriers, tier,
pagination, staleness groundwork); predicate + gate unit tests;
`cacheMetadataOnly` semantics; copy default-deny at four layers;
`DiscoveryFederationTest` FAILED-isolation; label/scanner/ladder tests;
preview-mode instrumented test; privacy-capture tests (new, unit-side
interceptor fixtures: anonymous requests carry query text + page numbers
only; no credential headers anywhere).

### L2 - Auth and the owned surface (size: L)

Prerequisite: L0.4 entitlement captures recorded. If blocked, L2 waits -
the anonymous tier ships without it only if the owner explicitly splits the
release (default: no).

1. `SecretKey.LIBRO_FM_TOKEN`; `LibroFmAuthManager` with the full state
   machine (`SignedOut/Connecting/BadCredentials/SignedIn/Expired`): password
   grant -> token stored (password never persisted); the verified 400-body
   maps to `BadCredentials` (field cleared, error row), 401 on an
   authenticated call maps to `Expired`, network/5xx during sign-in stays
   `SignedOut` with a generic error; silent restore; corrupt read ->
   sign-out. Unit tests on the fixture shapes.
2. `LibroFmSessionBootstrap` (the `AbsSessionBootstrap` pattern) wired at
   the same startup call site; awaited by the repository owned paths (the
   workers arrive in L3, which must await it too). Test: a cold process
   restores the session.
3. Settings: `LibroFmSourceBlock` accordion (mockup option A) beside
   `YandexSourceBlock` - expanded while SignedOut/Connecting/BadCredentials/
   Expired with the inline email+password form and the "password sent once,
   never stored" hint; collapsed state chip once SignedIn; visible while
   signed in even when discovery is off. `SettingsViewModel.libroFmState`;
   tags `LIBROFM_ACCOUNT_STATE`/`LIBROFM_SIGN_IN`/`LIBROFM_SIGN_OUT`;
   strings both locales. `SettingsE2ETest` extensions: sign-in (mocked token
   endpoint), bad-credentials row, expired re-auth, sign-out, chip
   reachability with discovery off.
4. Owned detail surface: library fetch (paginated, additive-tolerant) ->
   `owned=true`; manifest fetch -> ephemeral track list
   (`librofm-{isbn}-t{n}`; invalid manifests degrade to unavailable, never
   written); the download-to-play row sized from `downloadSizeBytes` (sum of
   manifest parts) and counted from `trackCount`; track list gated by the
   L1 predicate (metadata-only rows, no play affordances); the DRM gate
   from L1.8 re-applied (a DRM-owned title never fetches the manifest);
   staleness derivation -> `tracksStale` + the amber row.
   `BookDetailViewModel`: `LIBROFM_SESSION_EXPIRED` (ladder state with
   re-login; buy/sample rows are states, not errors). `BookDetailE2ETest`
   extensions: owned detail renders the download row (mocked session);
   signed-out detail never leaks owned affordances.
5. **The details cache algorithm (design 9):** owned+manifest -> ephemeral
   list; persisted downloaded rows win on the read-back (fresh manifest
   never bypasses the cache and loses `localPath`); staleness vs returned
   rows; unowned -> fresh tier, empty chapters, `cacheMetadataOnly`;
   persisted rows stay in place on unowned reads (durable ownership).
   Repository-level tests: owned->unowned, un-downloaded owned book, offline
   read of an un-downloaded book.
6. **Router merge branch (P2):** `BookRepositoryRouter.getBookDetails` gains
   the LIBRO_FM case - an online success with an empty chapter list and
   existing cached downloaded rows returns the **fresh online details with
   the downloaded chapters merged in** (`fromCache=false`); the cached
   details object is never returned for an online LIBRO_FM success; the
   offline-failure path keeps the existing cached fallback.
   `BookRepositoryRouter`-level tests (not delegate-only): owned->unowned
   (fresh tier + playable chapters), unowned->owned, online failure.

Acceptance: design 11 rows for sign-in, owned detail, staleness, the router
transitions; `SettingsE2ETest` green; privacy capture proves the bearer
reaches only `libro.fm` API paths and the password exactly once to
`/oauth/token`.

### L3 - Downloads, playback, copy (size: L)

Prerequisite: L0.4 manifest captures (TTL, CDN behaviour, parts<->tracks
mapping).

1. `DownloadRepositoryImpl` LIBRO_FM paths (P3/P4): the entry returns at
   **function entry - before any chapter insert** (the generic path
   persists every supplied row before grouping); `downloadChapter` rejects
   LIBRO_FM; the whole-book unit enqueues `LibroFmDownloadWorker` with the
   same root-tag convention; **`retryUnit` gains the whole-book branch**
   (re-enqueue by ISBN with a fresh manifest; a pre-commit failure has no
   rows, so the generic lookup no-ops today); compatible progress/failure
   output keys; the post-commit `enforceCacheLimit` invocation. The worker
   asserts no rows exist before its extraction commit. `ChapterDownloadWorker`
   untouched. Unit tests: branch routing, unit key, tags, retry from a
   failed pre-commit job with zero rows, progress reporting.
2. `LibroFmDownloadWorker` (design 7): bootstrap -> manifest (API 401 =
   session-expired job failure, never a retry loop) -> per-part
   `{name}.zip.part` downloads with Range resume + refresh identity
   (Content-Length match, ETag when served, else restart the part) -> no-Range
   bounded fallback -> the **free-space pre-check** (estimate =
   `audiobook_info.size_bytes` + reserve, evaluated before extraction;
   insufficient space -> book failed, staging cleaned - P13's concrete
   shape) -> extract with guards (sanitisation, numbered duplicates,
   entry-count + expansion-ratio caps, corrupt-ZIP book-level failure) ->
   completeness gate (extracted count == manifest count; numbers
   re-validated) -> finalise (rename to chapter-id stems) -> atomic commit
   (rows audioUrl=""+localPath, then isDownloaded flags) -> ZIP deletion ->
   `enforceCacheLimit`. Idempotent re-commit after process death. Fault
   injection: corrupt zip, truncated part, count mismatch, disk-full
   (pre-check AND a mid-write failure), manifest refresh mid-job, sign-out
   mid-download -> Expired (P15).
3. **Reconciler interaction against the real rules (P1):** unit tests run
   the actual `DownloadReconciler` pass over a LIBRO_FM book directory in
   each state - mid-download (`.zip.part` survives), post-download
   (`.zip.part` files awaiting extraction survive), post-finalisation/
   pre-commit (final-named MP3s without rows may be deleted; the surviving
   `.zip.part` files re-extract and commit on the next run - no re-download),
   post-commit (files match row stems; ZIPs already gone). Process-death
   E2E mirrors the same three windows.
4. **The playability predicate everywhere (P12):** `queueItems` filters
   LIBRO_FM chapters through it; **the error-driven rebuild resolves the
   current chapter against the filtered media ids** (the raw-list index
   diverges once a stale row is filtered out - unit + instrumented test
   with an earlier-unplayable-row shape); resume/restore routes through the
   predicate; `chapterUri`'s remote fallback asserted unreachable.
   Detail buttons gate on the same predicate.
5. **Deletion (P5):** one source-aware deletion helper (cancel work with
   the existing double-cancel ordering, delete files, delete chapter rows +
   chapter-scoped progress) used by `deleteDownload` **and the automatic
   eviction path**. Tests: explicit delete; **auto-eviction** (no empty-URL
   rows, no Continue Listening state after eviction); delete-while-playing
   matches the existing behaviour; re-download starts clean.
6. **Copy-to-server, four layers (design 7):** relax the L1.5 default-deny
   to the owned+downloaded+signed-in gate at every layer; the
   `AbsCopyWorker` LIBRO_FM branch - bootstrap, fresh owned re-fetch, DRM
   gate, playability re-verify, **staging by distinct `localPath`** (URL
   dedup skipped), staged-count assert, upload with manifest chapter
   titles. Refusal matrix tested at every layer: anonymous, **signed-in
   `owned=false` (P15)**, sample-only, un-downloaded, signed-out, DRM.
   E2E in the new `LibroFmCopyE2ETest` (the `LibraryAbsE2ETest` harness):
   copy succeeds end to end **asserting every expected file, title and byte
   count** reaches the server; expiry between enqueue and run fails
   visibly; a **cold-started copy worker authenticates and executes**
   (P15).
7. The new `LibroFmDownloadE2ETest` (P14): download -> extract -> chapters
   play from local files; process death at each phase resumes or recovers;
   the stale-manifest flow shows the re-download row; sign-out mid-download
   fails into Expired; Retry works from a failed pre-commit job (zero rows).

Acceptance: design 11 rows for download, playback, copy, deletion, eviction;
the named suites green; all fault-injection cases demonstrated.

### L4 - Reliability, verification, release (size: M)

1. Privacy test completion (design 11.4) in the L1 capture suite: token
   scoping (API paths only, stripped across redirects), single password
   transmission, credential-free sample/cover requests, anonymous discovery
   payload contents.
2. **Full-suite green run on the DEBUG instrumentation (P18):** unit +
   repository + E2E + `SettingsE2ETest` + `LibroFmDownloadE2ETest` +
   `LibroFmCopyE2ETest` + privacy capture + flake sweep. Release-variant
   instrumentation is documented as non-viable (`docs/e2e-testing.md`) - the
   release artefact is covered by assembly + the R8 audit + the manual
   smoke, not by the automated suite.
3. Rate-budget verification against the **L0.5 numeric thresholds** (P16):
   cold search, details, manifest, a multi-part download job - request
   counts and latencies within the recorded budget; no background polling
   anywhere.
4. `eligibility-manifest.json` review pass (entry evidence, verifiedAt).
5. **Live smoke with the real account on the signed release APK** (P18;
   sanitised log): enable -> search -> anonymous detail + sample -> sign in
   -> library -> owned detail -> download -> play from local files -> copy
   to a test ABS server -> delete download -> sign out -> downloaded file
   still plays (decision 2.5 demonstrated end to end).
6. Release: version 0.6.0 (versionCode 26), DESIGN.md provider section,
   `docs/e2e-testing.md` matrix rows, README source list + license note,
   CHANGELOG; R8 keep-rule audit on the minified build; the AppVer constant
   + its update trigger documented.

Acceptance: all automated suites green on debug; release assembled + R8
audited; the live smoke recorded on the signed artefact; tag + APK per the
existing release checklist.

## 3. Test-strategy mapping (design section 11 -> real suites)

| Design row | Suite (existing unless marked **new**) | Phase |
|---|---|---|
| 11.1 K0 fixtures + corpus + budgets | `app/src/test/fixtures/librofm/` + README | L0 |
| 11.2 mappers/predicate/gate/ZIP/auth/pagination/staleness/free-space | repository + worker unit tests; `DownloadRepositoryImplTest`, `ChapterDownloadWorkerTest`, `DownloadReconcilerTest` extensions | L1.4-L1.6, L2.5, L3.2 |
| 11.2 reconciler interaction | `DownloadReconcilerTest` extensions (the real reconciler) | L3.3 |
| 11.3 E2E states + copy asserts + process death | `SettingsE2ETest`, `BookDetailE2ETest`, `SearchE2ETest`, **`LibroFmDownloadE2ETest` (new)**, **`LibroFmCopyE2ETest` (new)**, `LibraryAbsE2ETest` harness | L1-L3 |
| Router transitions | `BookRepositoryRouter` unit tests + `BookDetailE2ETest` | L2.6 |
| Federation FAILED isolation | `DiscoveryFederationTest` extensions | L1.6 |
| Deletion + eviction | `DownloadRepositoryImplTest` + `LibroFmDownloadE2ETest` | L3.5 |
| 11.4 privacy capture | **privacy-capture tests (new, unit-side interceptor fixtures)** | L1 tests, L4.1 |
| Preview bookkeeping bypass | `PlayerE2ETest` / `BookDetailE2ETest` extensions | L1.7 |

## 4. Risks and mitigations

From design 13, as plan obligations: the undocumented API and AppVer drift
(constant + fixtures + runtime FAILED detection + the update trigger
documented in L4.6); signed-URL expiry (never persisted; the refresh
identity rule prevents generation splicing); download-first UX (the
download-to-play row and track-count line are the contract - E2E-asserted);
the row-existence invariant touching shared plumbing (entry-path, retry,
eviction, reconciler, router: every consumer enumerated in design 6/7/9 and
this plan's section 0, each with a named test); ZIP edge cases (caps,
completeness gate, suffix-final staging, crash-window tests against the
real reconciler); the single real account dependency (L0.4 gates L2/L3 only;
the anonymous tier is independently shippable if the owner explicitly
splits - with copy default-deny from L1.5, P9); corpus defaults (L0.2
decides with implementation cost attached; the metadata-only outcome
activates L1.9); rate posture (numeric budgets L0.5, asserted L4.3, no
background polls).
