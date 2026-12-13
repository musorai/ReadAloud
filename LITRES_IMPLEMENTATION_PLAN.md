# Litres Provider - Implementation Plan

**Status (2026-12-13, end of the implementation session): LI0-LI7 COMPLETE
on `feat/litres` - the anonymous AND entitled tiers implemented, the full
unit suite green (incl. the privacy-capture and policy matrices). The
entitled tier rides the LI0.4 live contract (the session-id header + the
per-chapter signed URLs + free-book acquisition, all browser/session
-verified on the owner's test account; the earlier "unregistered
identifier" finding was the anti-bot edge rejecting the scripted client -
the real browser login works, which is why the app uses WebView sign-in).
REMAINING before a release: (a) the device-tier E2E suites
(SettingsE2E/BookDetailE2E/LitresCopy extensions) - no emulator in the
implementation session; (b) the LI7.5 live smoke on a signed APK; (c) the
release itself - blocked on the release-signing keys (the same blocker as
the pending 0.5.0).**
**Date:** 12 December 2026 (rev 2 same day, after the independent Kimi K3.1
Pro plan review: 22 findings - 1 blocker, 15 majors, 6 minors - all
incorporated; the phases are renumbered LI0-LI7 because the review showed
rev 1's LI1 concealed an XL (finding 16), and the design's §7 streaming
routing was corrected in `LITRES_PROVIDER_DESIGN.md` as well: the trial
routes through the anonymous client, not the session client)
**Design:** `LITRES_PROVIDER_DESIGN.md` (rev 2, 12 December 2026)
**Investigation:** `LITRES_INVESTIGATION.md` (2026-12-07; API surface,
entitlement boundary, trial streaming and ratings/reviews verified live,
anonymous)
**Mockups:** `docs/mockups/litres-detail-states.html` (five book-detail
states) + `docs/mockups/litres-cards-settings.html` (search cards + the
settings accordion) - **owner approval is the gate for the UI tasks**
(LI3.3/LI3.4 detail+cards, LI4.3 settings, LI4.4 entitled detail, LI6.1
reviews; the librofm precedent: mockups settled before implementation)
**Branch pattern:** single branch `feat/litres` with per-phase commits
(LI0-LI7); a single release at the end (the Knigavuhe/Yandex/librofm owner
pattern)

## 0. Confirmed decisions and verified research

### Confirmed by the owner (2026-12-12)

- **Access model:** tiered per the Yandex design - anonymous discovery, the
  store's trial fragment as an ephemeral preview, entitled (purchased or
  active-subscription) streaming/downloads behind session cookies.
- **Copy-to-server (design 2.3):** **currently entitled at copy time -
  purchased + active subscription, confirmed by the owner 2026-12-12**; DRM
  books never copy. The copy persists on the server by design (no purge on
  subscription lapse) - stated plainly, not dressed as ownership.
- **Durable offline ownership (design 2.5):** downloaded MP3s keep playing
  after sign-out, expiry, or a later non-entitled response - an explicit
  owner policy, not dependent on any claim about revocation APIs.
- **Ratings scope (design 2.4):** star badges on cards + detail header,
  cursor-paginated reviews section on the detail screen. The licence line on
  the detail attribution card is **mandatory**, not space-permitting (review
  finding 21 - rev 1 made it optional contrary to settled UX).
- **Evidence grading (rev-2 rule):** anonymous denial of chapter audio is
  verified; authenticated success, cookie sufficiency and URL stability are
  K0 (LI0.4). No task may treat them as proven.

### Verified live (the fixture baseline)

- Anonymous JSON API on `api.litres.ru/foundation`: search
  (`?searches=&types=1&offset=`, page size 10 observed, `pagination.next_page`
  carries the next offset; **text editions (`art_type: 0`) contaminate
  `types=1` results** - client-side filter required), book metadata (persons
  with roles, series with `arts_count`/`art_order`, genres, rating,
  entitlement flags, `is_drm`, price, `preview_file_id`), `files/grouped`
  (per-chapter MP3 list with `id`/`filename`/`size`/`seconds` - anonymous),
  reviews (cursor `?after=`, **the observed `next_page` path is
  `/api/arts/{id}/reviews?after=...` - relative and WITHOUT the `/foundation`
  prefix**; resolve against the API origin exactly as issued).
- `get_mp3_trial/{bookId}.mp3` streams anonymously (Range 206 verified);
  `download_book_subscr/{bookId}/{fileId}/{filename}` answers **403
  anonymous** - the entitlement boundary. The trial file's `seconds` field
  carries the FULL book duration (design analysis; fixture-pin in LI0).
- Genre tree `partnersdnld.litres.ru/genres_list_2/` (XML, 200 anonymous) -
  static display vocabulary only.
- Entitlement payloads (flag conjunctions per kind, purchased URL variant,
  the "Мои книги" listing, logged-in signal, stale-session shape, cookie
  lifetime, URL stability, free-book audio delivery, availability enum) are
  UNVERIFIED - one real Litres account is the plan's only hard external
  dependency (LI0.4; re-run as the release live smoke, LI7.5). **The
  "Мои книги" capture is evidence-only in this plan**: runtime library
  integration is a deferral recorded in section 1 - entitled books are
  reached through discovery/details, never through a library shelf
  (review finding 20).

### Codebase fit (verified against the code; the reviews' corrections)

- **Compile-time safety net:** `BookRepositoryRouter` (also its constructor),
  `SourceCapabilityRegistry`, and the three labelRes `when`s break on a new
  `BookSource` - LI1.1 adds branches. **The compiler does NOT cover:**
  `UpdateScanner.addedAtPrecision` (exhaustive; `LITRES ->
  AddedAtPrecision.NONE` or nothing compiles), the hardcoded Settings rows,
  `EntitySearchRepositoryImpl.genreSuggestions` (`else -> emptyList()`), the
  detail screen's error `when` (**`else -> generic` silently absorbs new
  kinds**), and the browser-fallback source list (hardcoded
  AKNINGA/KNIGAVUHE/YANDEX). LI1.1/LI4.4 add every one explicitly.
- **The playability gate is genuinely new plumbing (design blocker 1):** the
  detail Play/Resume/Download buttons are unconditional
  (`BookDetailScreen.kt:268-302`), the generic download entry accepts every
  unlocked row (`DownloadRepositoryImpl.kt:70-125`), and the player queues
  every non-locked, non-librofm row with a remote-URL fallback
  (`PlaybackService.kt:861-880`, `:946-952`). `LitresPlayback`'s predicate is
  applied at ALL of these - **as named tasks, not as a shared principle**:
  detail Play/Resume/Download gating is LI4.4's subject; the download
  repository entry gates are LI5.2's; the queue filter and rebuild are
  LI5.1's.
- **`cacheMetadataOnly()` returns all visible rows and leaves existing rows
  in place** (`BookCache.kt:88-98`) - an unentitled load must CONSTRUCT its
  result (fresh tier + rows filtered to existing files), never return the
  read-back verbatim. `cacheMetadataOnly` already exists (the librofm
  addition) - reused, not created.
- **The router:** the LIBRO_FM merge branch sits at `BookRepositoryRouter.kt`
  ~69-82; the GENERIC empty-success fallback (`cached.copy(chapters=...)`)
  is at ~95-103 (rev-1's citation conflated them - corrected). The router
  also catches every online failure into the cached fallback - the LITRES
  merge branch (LI4.5) follows the LIBRO_FM shape, and **auth-shaped failures
  are converted to the expired-tier result inside the repository algorithm**
  so the router can never hide `Expired` behind cache. **The router merge
  filters with `LitresPlayback.canPlayLocally`, not `localPath != null`** -
  the nearby LIBRO_FM code checks only `localPath != null`
  (`BookRepositoryRouter.kt:79-82`); copying that shape would reintroduce
  evicted and missing-file rows (review finding 11).
- **The player maps auth failures to a generic error**
  (`PlayerViewModel.kt:173-176`: AUTH -> SERVER) - LI5.1 adds the LITRES
  mapping and the player re-login affordance; **the mini-player has its own
  error presentation** (`MiniPlayer.kt:54-66`) - covered in LI5.1 and the
  suite inventory.
- **Filtered resume has a wrong-chapter hazard (review finding 9):** when a
  requested chapter disappears from a filtered queue, current code clamps to
  the last playable item and keeps the old start position
  (`PlaybackService.kt:478-501`) - for Litres that could start an unrelated
  downloaded chapter part-way through. LI5.1 defines the dropped-target
  behaviour explicitly (refuse, or fall back to position zero of a safe
  chapter) and tests explicit resume, cold restore, and the error rebuild
  with an earlier filtered row.
- **The worker failure matrix needs three corrections (review finding 4,
  design review):** a login redirect is followed today and retried as a 200
  HTML portal (`ChapterDownloadWorker.kt:327-369`) - the manual-redirect
  session client makes it detectable; the rotation flag only refreshes when
  the URL CHANGED (`:391-421`) - the Litres refresh re-validates
  entitlement, not URL novelty; worker failure output carries no failure
  kind (`:239-249`). **The failure kind must be propagated end to end**
  (review finding 10): worker output -> `DownloadRepositoryImpl`
  (`:205-211` currently drops everything but unit/chain) -> a new
  `DownloadWorkUi.failureKind` (`Downloads.kt:25-35` has none) ->
  `DownloadsScreen` (`:251-275` renders generic "failed") and the detail
  screen, with localized strings and per-kind retry/re-login behaviour.
- **Download entry gates need method-level mapping (review finding 8):**
  `downloadBook`, `downloadChapter` and `retryUnit` receive no tier today
  and check only `locked` (`DownloadRepositoryImpl.kt:70-125`,
  `:218-237`; `DownloadRepository.kt:18-33`) - Litres rows are never
  locked, so a worker-side assert alone is not the gate. LI5.2 specifies the
  three methods' gating (signature change vs repository-injected tier) with
  the check before row insertion/enqueue and before any audio request.
- **Destination flow (review finding 12):** the destination sheet always
  offers SERVER/BOTH (`DestinationSheet.kt:45-72`); remembered destinations
  resolve in `applyDestination` (`BookDetailViewModel.kt:324-370` - named
  explicitly in LI5.4); the BOTH copy-after chain enqueues the worker
  directly (`ChapterDownloadWorker.kt:591-649`). All covered: sheet options,
  remembered resolution, `applyDestination` direct picks (SERVER/BOTH ->
  LOCAL with the reason), and the chain-time fresh check.
- **Copy marker ordering (review finding 13):** the librofm gate today runs
  before the `UPLOAD_SENT`/`FAILED_PENDING_SCAN` read
  (`AbsCopyWorker.kt:116-157`) and `failure()` overwrites rows (`:709-729`)
  - the LITRES branch reads markers FIRST; **marker-only retries with an
  expired session are a POSITIVE test case (poll proceeds, no audio staged,
  no overwrite), not a refusal case**.
- **There is NO Yandex copy branch** in `AbsCopyWorker` and NO Yandex entry
  in `eligibility-manifest.json` - the four layers are NEW Litres work on
  the librofm/Knigavuhe seams; the Yandex dialog cancels only
  token/custom-scheme navigations and continues ordinary foreign ones
  (`YandexAuthDialog.kt:64-80`) - the Litres allow-list is new work.
- **`DownloadReconciler` is a cookie-audio consumer (review finding 10):**
  it issues its own ranged GET through a non-cookie client
  (`DownloadReconciler.kt:122-135`, `:183-205`, `:235-258`) at every startup
  (`ReadAloudApplication.kt:69-71`) - the LITRES branch verifies fresh
  entitlement first, else skips remote verification and preserves the file.
- **Ratings die in the cache read-back (review finding 15, design review):**
  `BookEntity` has no rating/review columns (`BookEntity.kt:13-48`;
  `LocalMappers.kt:30-82`) and `cache()` returns the persisted book - the
  repository applies the **fresh-field overlay** after every cache
  interaction (the `YandexBookRepository.kt:159-169` precedent).
  `reviews_count` is detail-path only until a card fixture proves otherwise.
- **The preview path needs real plumbing (review finding 6, design
  review):** `sendPlayPreview` carries only title/author/URL/artwork
  (`PlaybackCommands.kt:88-103`); the service hardcodes `librofm-preview`
  and the "Sample -" label (`PlaybackService.kt:335-361`); the detail
  ViewModel's preview method is LIBRO_FM-only (`BookDetailViewModel.kt:105-119`,
  `:231-258`). LI3.1 generalises the command (source + book id + label), the
  ViewModel path, and the label ("Fragment" for Litres); replacement comes
  from `setMediaItem` - the per-book preview id is identity, not the
  mechanism.
- **No preview badge exists on cards** (`SearchScreen.kt:505-565`) - the
  Fragment chip, rating badge and DRM chip are NEW UI (LI3.4). Cards DO
  carry `is_drm` (absence = UNKNOWN). Expanded discovery is the Open Library
  lane, not a source-backed fallback - there is no source-backed
  metadata-only routing, and none is promised.
- **`supportsSeries=true` would ship a dead link:** the detail screen makes a
  series clickable whenever `seriesId != null` and `SeriesDetailViewModel`
  rejects sources without entity support (`SeriesDetailViewModel.kt:86-95`)
  - Litres maps series NAME and POSITION display-only; `seriesId` maps only
  in the commit that lands a verified series listing.
- **`SecureSecretStore` is namespaced** (`SecretKey` enum) and stores a
  single string (`SecureSecretStore.kt:12-38`, `:84-105`) - LI1.3 adds
  `LITRES_COOKIES` holding a **versioned JSON cookie document whose schema
  enumerates every scope field** (`name`, `value`, `domain`, `path`,
  `expiresAt`, `secure`, `hostOnly`; malformed -> discard + SignedOut;
  unsupported version -> discard; round-trip tests per field - review
  finding 4, plan review). The exact-host `ScraperCookieJar` is NOT reused.
  **`AbsSessionBootstrap` is the mutex/one-shot cold-worker precedent** -
  `LitresSessionBootstrap` is awaited by the repository entitled paths, the
  download worker, the copy branch and the reconciler branch.
- **`LitresAuthDialog` lives under `ui/components`** beside
  `YandexAuthDialog` - its allow-list contract is NEW work (the Yandex
  dialog continues ordinary foreign navigations, `YandexAuthDialog.kt:64-80`);
  Litres cancels every non-litres.ru navigation.
- **The detail re-login flow has no Litres surface today (review finding 6):
  `BookDetailViewModel`'s auth state and pending-dialog fields are
  Yandex-specific (`BookDetailViewModel.kt:62-65`, `:296-322`) and the
  screen renders only the Yandex dialog (`BookDetailScreen.kt:583-588`) -
  LI4.4 names every added field, action (sign-in / redirect / dismiss /
  sign-out), dialog callback, and the post-auth reload, with an E2E tap
  from the expired row through successful re-authentication.
- **Test churn declared:** `DiscoveryScopeTest` asserts the opt-in set
  literally in four expectations - amended in LI1.2 with a new Litres opt-in
  test; `EligibilityManifestTest` asserts the shipped entry count - amended
  in LI5.4. R8 keeps go in `app/proguard-rules.pro`, verified by a release
  minification build.
- **`licenseNote` has no UI consumer today** - the Litres licence/policy
  line renders in the settings accordion footer AND on the detail
  attribution card (mandatory, design 3); strings both locales.
- Suite inventory: real suites are `SettingsE2ETest`, `BookDetailE2ETest`,
  `SearchE2ETest`, `DiscoveryFederationTest`, `DiscoveryScopeTest`,
  `DownloadRepositoryImplTest`, `ChapterDownloadWorkerTest`,
  `DownloadReconcilerTest`, `PlayerE2ETest`, `LibraryAbsE2ETest` (the copy
  E2E harness). New: `LitresCopyE2ETest` (LI5.4), `LitresDownloadE2ETest`
  (LI5.5), **`MiniPlayerE2ETest` extensions (LI5.1 - the mini-player error
  surface, review finding 15)**, and the unit-side privacy-capture tests
  (LI2 tests, LI7.1). Fixtures join `app/src/test/fixtures/litres/`.
- Language: `language_code` normalises through `LanguageTags` (null for the
  unnormalisable); `supportsLanguageFilter` settles after the LI0.2
  language-spread probe (expected FALSE, ru-first).
- Chapter ids: `"litres-{bookId}-f{fileId}"`; chapter titles are filenames
  verbatim unless LI0 finds a real title source.
- **Mapping completeness (review finding 2):** the design's section 6 tables
  are the mapping source of truth; LI2.1 pins the COMPLETE card/detail/
  chapter tables as fixture-tested mapper contracts - explicitly stating
  that **search never performs per-book metadata or files fetches** (cards
  render from the search payload alone; detail-only fields stay null on
  cards; duration on cards comes from the card payload's own seconds field
  when present, else null - never from a per-card `files/grouped` request).

## 1. Scope and non-goals

**In scope:** the provider end to end (opt-in source; anonymous discovery
with rating badges and the Fragment chip; trial preview playback; the buy
row; auth surface with the settings accordion and WebView sign-in; entitled
streaming and downloads behind session cookies; the playability predicate
across play/download/copy; currently-entitled copy-to-server; durable
offline playback; the reconciler branch; the failure matrix with end-to-end
failure-kind propagation; ratings overlay; the reviews section), fixtures,
E2E (new suites named in-task), privacy capture, live smoke, release.

**Non-goals (design section 10):** purchase flows (deep-link only); review
replies/posting/likes; LiveLib aggregates; M4B/ZIP formats; text books,
serials, podcasts; progress sync back to Litres; regional mirrors; genre
lanes and author/narrator/series/entity browse (capability false until
verified; series fields display-only); wishlist/cart/subscription
management; ratings schema persistence (no Room migration); **runtime
library shelf** ("Мои книги" is captured as evidence; entitlement is
reached through discovery/details - a library surface is a future item).

## 2. Phases

### LI0 - Fixtures and live verification spike (size: M)

1. Anonymous captures into `app/src/test/fixtures/litres/`: search (first /
   middle offsets, text-contaminated page, empty result), metadata variants
   (trial / no-trial, `is_drm=true`, series `art_order` null vs int,
   no-series book, multi-author, the "Литрес Авточтец" marker person, FREE
   book, `availability != 1`), `files/grouped` (multi-chapter + single-file),
   reviews (first / next / empty pages **+ the exact relative `next_page`
   path shape for the resolution rule**), trial headers (Range -> 206) +
   the trial-`seconds` fixture, genre tree, covers host + Coil-safety, deep
   link.
2. Corpus sweeps (30 books, scripted, recorded in the fixtures README):
   trial presence rate (**decides the card-level static default**),
   `is_drm` prevalence ON CARDS, `art_type` contamination rate (**drives
   the over-fetch bound**), `art_order` nullability, chapter-title
   availability, **`language_code` spread (settles
   `supportsLanguageFilter`)**, duration cross-check (Σ chapter `seconds`
   vs the aggregate field - the aggregate never maps without this).
3. **Probes (review finding 19):** the stricter-search-parameter probe
   (does a parameter exclude `art_type: 0`? else the client filter stays);
   the foundation new-releases/catalogue probe (**explicit deferral note**:
   until pinned, `getNewReleases` ships the honest empty page and
   `addedAtPrecision` maps NONE); rate-limit/challenge capture - **observed
   only, never provoked**.
4. **Entitlement captures (the hard external dependency: one real account;
   sanitise before committing; GATES LI4/LI5):** the entitlement-flag
   conjunction against actual audio success for a PURCHASED book, an
   ACTIVE-SUBSCRIPTION book, and an **INACTIVE-SUBSCRIPTION book** (the
   negative boundary - review finding 14), plus a FREE book and a
   not-for-sale book; **which flags require the session cookie at all**;
   the purchased download URL variant; the "Мои книги" listing path +
   payload (**evidence-only** - see section 1); the logged-in detection
   signal; the stale-session shape (403 body vs 302-to-login); cookie
   lifetime; audio URL stability across sessions; Range on
   `download_book_subscr`; the WebView login capture.
5. Budget probe (numbers LI7.2 asserts): cold search up to 4 requests (the
   UI asks for 20, the API serves 10), details = 2, review page = 1.
6. Fixture hygiene: bodies pinned verbatim; DTO shapes drafted (additive
   tolerance); corpus decisions, probe outcomes and budgets written into
   the fixtures README as the source of truth for LI1-LI7.

Acceptance: anonymous fixtures committed; corpus default + probe outcomes
recorded with implementation costs attached; entitlement captures
explicitly gated on the real account (LI4/LI5 wait for them; default: no
split release).

### LI1 - Registration, networking and domain pieces (size: L)

1. **Registration:** `BookSource.LITRES` appended AFTER `LIBRO_FM` + every
   compile-broken `when` (router `when` **and constructor parameter**,
   capability registry, three labelRes sites) + the uncovered sites:
   `UpdateScanner.addedAtPrecision` -> `NONE` (compile break), settings
   toggle row (below libro.fm, test tag), `EntitySearchRepositoryImpl`
   branches + explicit `genreSuggestions` branch,
   `DetailErrorKind.LITRES_UNAVAILABLE` **with the explicit screen mapping**
   (no `else` reliance), the browser-fallback LITRES branch,
   `RepositoryModule` `@LitresRepository` qualifier + `@Binds`. Tests:
   label resolution in the three surfaces; scanner branch.
2. **Opt-in eligibility:** `DiscoveryScope.OPT_IN_SOURCES` gains `LITRES`;
   **`DiscoveryScopeTest` amendments in-task** (the four literal
   expectations + a new Litres opt-in test); SettingsE2E round-trips.
3. **`LitresHttpClient`:** the **anonymous + session client pair**: the
   anonymous client is structurally cookie-free; the session client carries
   the domain-suffix cookie jar persisted as a **versioned JSON document in
   `SecureSecretStore` (`SecretKey.LITRES_COOKIES`) whose schema enumerates
   `name`, `value`, `domain`, `path`, `expiresAt`, `secure`, `hostOnly`**
   (malformed -> discard + SignedOut; unsupported version -> discard;
   round-trip unit test per field); **manual redirects** on the session
   client (never followed with credentials); typed exceptions
   (`LitresUnavailableException` / `LitresUnauthorizedException` /
   `LitresEntitlementRefusedException`); bounded backoff on 429/5xx, never
   HEAD, no global serial mutex. Unit tests: serialization round-trip per
   field + corruption + unsupported version, host matching, the anonymous
   client carries no cookies even with a live session.
4. **DTOs + keep rules:** `LitresApi` DTOs from the LI0 fixtures
   (`@SerialName`, additive tolerance); R8 keeps in `app/proguard-rules.pro`
   verified by a release minification build.
5. **Domain pieces (anonymous-determinable only - review finding 1):**
   `BookDetails` Litres extensions (`litresEntitled`/`trialUrl`/
   `litresIsDrm`/`litresSessionExpired`/`litresForSale`) + the
   `SourceReview` field additions; **`LitresPlayback`** (the playability
   predicate: `canPlayRemotely(tier)` / `canPlayLocally(chapter)` /
   `canDownload(tier)`) with the full unit matrix (fresh-entitled /
   durable / missing file / evicted / partial / signed-out / expired);
   **`LitresEntitlement` in its LI0-informable form** - the DRM boundary,
   free-book, for-sale and anonymous tiers; **the purchased/subscription
   conjunction lands in LI4.1 after LI0.4** (the tier function's Entitled
   branch is explicitly K0-gated; LI1 consumers see only
   anonymous/DRM/free tiers). `LitresSessionBootstrap` skeleton (the
   `AbsSessionBootstrap` mutex/one-shot structure) - consumed from LI4.
6. **Copy default-deny from LI1 at the four REAL layers:** the detail
   button, the destination sheet's SERVER/BOTH options (gated with the
   reason), `applyDestination` (both remembered and direct picks; SERVER/
   BOTH -> LOCAL with the reason recorded), and the BOTH copy-after chain
   check - plus a defensive worker assert (new strings both locales). The
   currently-entitled gate relaxes these in LI5.4.

Acceptance: an enabled Litres source compiles everywhere, fails honestly on
every unimplemented surface, and never exposes copy or entitled
affordances; all existing suites stay green.

Tests: cookie serialization (round-trip per field, corruption, unsupported
version, host matching, anonymous-client cookie-freeness); predicate
matrix; label/scanner tests; copy default-deny at the four layers;
`DiscoveryScopeTest` amendments; DTO keep-rule verification on the
minified build.

### LI2 - Repository and search surface (size: L)

1. **Mapping contracts (review finding 2 - self-contained, no design
   cross-reading):** the COMPLETE fixture-tested mapper tables, inlined in
   the task: card mapping (title/subtitle, persons by role, genres, series
   name+position, rating, `is_drm`, `preview_file_id` -> trial availability,
   price, duration FROM THE CARD PAYLOAD when present else null, language
   via `LanguageTags`, SYNTHETIC on the marker person, cover absolutised,
   deep-link `url`); detail mapping (everything above plus description,
   `reviews_count`, ISBN/dates, series `arts_count`, entitlement flags);
   chapter mapping (`litres-{bookId}-f{fileId}`, filename titles, per
   -chapter `seconds`, constructed URLs per entitlement kind). **Search
   NEVER performs per-book metadata or `files/grouped` fetches**; detail
   -only fields stay null on cards. Review pages map per the reviews
   fixtures (moderation filter, HTML strip, cursor).
2. **Search with the cursor contract:** follow `pagination.next_page`
   within one call; over-fetch until `pageSize` audio books are collected,
   the source is exhausted, or the 4-API-page budget is spent; **ALL
   collected audio books are returned - never truncated to force the page
   size** (review finding 3); the continuation is the next unread raw
   offset (or exhaustion marker); **`fullPage` is TRUE only when the last
   fetched raw page was full (10 items) AND the fetch ended with more pages
   available (continuation present) - FALSE on exhaustion, budget cap, or a
   short page**; the existing merge dedup handles boundary duplicates.
   Fixture tests: contaminated page, budget cap, exhaustion, the exact
   `pageSize` boundary, **surplus results on the last fetched page are
   preserved in the returned list**, continuation correctness across two
   calls.
3. **Anonymous `getBookDetails` - the constructed result (never the
   read-back verbatim):** fresh anonymous tier, empty chapters,
   `trackCount` carrier, trial URL, price/for-sale; **`cacheMetadataOnly`
   write; its row read-back never returned**; the **rating overlay**
   applied after every cache interaction; entitlement flags that require
   the session stay unentitled-null until LI4.
4. `getNewReleases` honest empty page (the LI0.3 deferral is the contract);
   `UpdateScanner.addedAtPrecision` NONE already landed in LI1.1.
5. **The review-page operation + cursor carry** as an INJECTABLE seam
   (review finding 18): the concrete `LitresBookRepository` (or a small
   `LitresReviewsRepository`) exposed beside the generic
   `@LitresRepository BookRepository` binding - the generic interface is
   untouched; DI names the binding LI6 consumes.
6. **Federation participation:** `DiscoveryFederationTest` extensions -
   per-source `FAILED` isolation, named partials for
   malformed/challenge/rate-limit fixtures.

Acceptance: search paginates honestly under every fixture shape; anonymous
details render the trial/buy state with fresh ratings; federation failures
name the source.

Tests: mapper contracts per the LI2.1 tables; pagination (contaminated
page, budget cap, exhaustion, boundary, surplus preservation, two-call
continuation); the four-shape result construction for the anonymous tier;
rating overlay; review pages (first/next/empty, cursor resolution, moderation
filter); overlay-after-readback.

### LI3 - Preview, anonymous detail and cards UI (size: M)

**Mockup approval gate: LI3.3 and LI3.4 render mockups 1, 4 and A.**

1. **Preview command generalisation:** `PlaybackCommands.sendPlayPreview`
   gains source + book id + notification label; the detail ViewModel's
   preview path generalises beyond LIBRO_FM; the service label becomes
   "Fragment - {title}" for LITRES; the per-book preview media id
   (`litres-preview-{bookId}`); cancellation in both directions (preview
   cancels in-flight real-book loads; book cancels preview). Instrumented
   tests: preview A -> preview B, preview -> book, book -> preview; the
   bookkeeping bypass (no progress rows, no Continue Listening, no
   `lastPlayed`).
2. **Trial streaming routing (the review's blocker, design §7 as
   corrected):** the `ReadAloudDataSourceFactory` LITRES branches routed
   BY URL KIND - the constructed entitled download paths through the
   session client; **`get_mp3_trial` through the anonymous client**; a
   request-level test proves the actual preview request carries no
   `Cookie` header while signed in.
3. **Detail screen, anonymous states (mockups 1 and 4):** chapter-count
   line from `trackCount` (never `chapters.size`), the trial row (preview),
   the buy row (`priceText` + `litresForSale`; the not-for-sale state per
   LI0), the DRM row (no inline audio at all); the rating line in the
   header; strings both locales; test tags beside the YANDEX_PAYWALL/
   LIBROFM ones; the degradation ladder (`LITRES_UNAVAILABLE`) with
   malformed/challenge fixtures driving the real ViewModel mapping. The
   session-expired state is LI4's (its wiring needs the auth surface).
4. **Cards (mockup A):** the Fragment chip, the rating badge and the DRM
   chip on search/browse rows - new UI with a11y strings; the static card
   default from the LI0.2 corpus.

Acceptance: the anonymous design rows (search + badges, trial playback
incl. the bookkeeping bypass, the buy/DRM states); all existing suites stay
green.

Tests: preview instrumented tests; the cookie-free trial request test;
ladder tests driving the real ViewModel mapping; card badge rendering
(E2E-lite on `SearchE2ETest` fixtures); privacy capture (anonymous requests
carry query text + offsets only, no cookies).

### LI4 - Auth and the entitled surface (size: L)

Prerequisite: LI0.4 entitlement captures. If blocked, LI4 waits - the
anonymous tier ships without it only if the owner explicitly splits the
release (default: no).

**Mockup approval gate: LI4.3 renders mockups B/C/D; LI4.4 renders mockups
2 and 3.**

1. **`LitresEntitlement` completes:** the purchased/active-subscription
   conjunction per LI0.4 (incl. the inactive-subscription negative case and
   which flags require the session cookie), the session-scoped metadata
   fetch, the constructed chapter URLs per entitlement kind (fixture-tested
   builders); entitled details -> chapter rows
   (`litres-{bookId}-f{fileId}`, filename titles, Σ-seconds durations);
   invalid listings degrade to unavailable, never written.
2. `LitresAuthManager` (`SignedOut/Connecting/SignedIn/Expired`; no
   BadCredentials - credentials are never handled by the app): WebView
   cookie capture -> versioned store; **sign-out clears all three stores**
   (secure blob, in-memory jar, WebView litres.ru cookies per-host expiry -
   never `removeAllCookies`); **capture-time wipe** of the WebView's copy;
   silent restore; corrupt read -> sign-out. Unit tests: capture, restore,
   expiry, three-store sign-out, the 302-never-carries-cookies assertion.
3. `LitresSessionBootstrap` consumed by the repository entitled paths (the
   workers arrive in LI5 and must await it too). Test: a cold process
   restores the session.
4. **Settings:** the `LitresSourceBlock` accordion (mockups B/C/D) beside
   `YandexSourceBlock`/`LibroFmSourceBlock` - expanded while
   SignedOut/Connecting/Expired with the WebView sign-in button and the
   cookie-scope hint; collapsed state chip once SignedIn; visible while
   signed in even when discovery is off; the **licence/policy line** in the
   footer. `SettingsViewModel.litresState`; tags
   `LITRES_ACCOUNT_STATE`/`LITRES_SIGN_IN`/`LITRES_SIGN_OUT`; strings both
   locales. `SettingsE2ETest` extensions: sign-in (mocked WebView seam),
   expired re-auth, sign-out (all three stores cleared), chip reachability
   with discovery off.
5. **Entitled detail surface (mockups 2 and 3):** the full chapter list
   (streaming play through the LI5 data source; the queue lands there -
   this phase ships the UI states), the download affordance **gated by the
   predicate**, the copy row gated, and **the detail Play/Resume gating
   named as this task's subject** (review finding 7): Play/Resume render
   only for remote-playable (fresh tier) or locally-playable (existing
   file) chapters; signed-out/expired users retain only genuinely local
   playback - tested. **The re-login flow wired end to end (review finding
   6):** the Litres auth state + pending-dialog fields on
   `BookDetailViewModel` beside the Yandex-specific ones, the
   sign-in/redirect/dismiss/sign-out actions, `LitresAuthDialog` rendering
   beside the Yandex dialog, and the post-auth reload; the session-expired
   row opens the dialog; `BookDetailE2ETest`: a tap from the expired row
   through successful re-authentication renders the entitled state.
6. **The details cache algorithm - four return shapes:** entitled load ->
   fresh rows (normal cache write/read-back + overlay); unentitled online
   load over cached downloaded rows -> fresh tier + rows **filtered to
   `canPlayLocally`** (un-downloaded rows explicitly discarded);
   anonymous/metadata-only -> empty chapters + `trackCount` +
   `cacheMetadataOnly`; offline failure -> the existing cached fallback.
   **Auth-shaped online failures convert to the expired-tier result inside
   the algorithm** - the router can never swallow `Expired` behind cache.
   Repository-level tests: entitled->unentitled, unentitled->entitled,
   offline read, the expired conversion.
7. **Router merge branch:** the LITRES case beside the LIBRO_FM one -
   online success + empty chapter list + existing cached downloaded rows ->
   **fresh online details with the downloaded chapters merged in, filtered
   by `LitresPlayback.canPlayLocally`** (NOT the LIBRO_FM
   `localPath != null` shape - review finding 11), `fromCache=false`; the
   cached details object is never returned for an online LITRES success;
   offline failures keep the existing fallback. `BookRepositoryRouter`
   -level tests: the entitled->unentitled transition with playable local
   chapters, **missing-file and evicted-file rows dropped by the merge**,
   the reverse transition, the auth-failure path.

Acceptance: the design rows for sign-in, entitled detail, play/resume
gating, the transition, expiry; `SettingsE2ETest` green; privacy capture
proves cookies reach only `*.litres.ru` authorities, never cross a
redirect, and at rest live only in the Keystore-backed store.

### LI5 - Streaming, downloads, copy (size: L)

Prerequisite: LI0.4 audio-shape captures (Range, URL stability, the
login-redirect shape).

1. **Streaming + resume:** the `ReadAloudDataSourceFactory` LITRES branches
   by URL kind (entitled download paths -> session client; trial ->
   anonymous client - LI3.2 lands the factory; this task verifies it under
   the entitled queue); queue construction filters LITRES chapters through
   the predicate; **the dropped-target resume rule (review finding 9):** a
   requested chapter missing from the filtered queue REFUSES playback with
   the designed state (never silently starts an unrelated downloaded
   chapter at a stale position) - explicit resume, cold restore, and the
   error-driven rebuild (resolved against the FILTERED media ids) each
   tested with an earlier filtered row; the remote-URL fallback asserted
   unreachable for unentitled rows. **Player and mini-player re-login
   affordances** on an auth-shaped playback failure (today AUTH maps to a
   generic SERVER error; the mini-player has its own error surface,
   `MiniPlayer.kt:54-66`) - `PlayerE2ETest` + **`MiniPlayerE2ETest`
   extensions (in the suite inventory)**.
2. **`ChapterDownloadWorker` LITRES branch + the download repository gates
   (review finding 8):** the gate is named at the three repository methods
   - `downloadBook` / `downloadChapter` / `retryUnit` gain the fresh tier
   (constructor-injected `LitresEntitlement`/bootstrap; no signature change
   to the generic interface - the LI1 qualifier seam supplies it), checked
   BEFORE row insertion/enqueue; the worker re-asserts before the first
   request of any unit; fetches through the session client with Range
   resume; **the failure matrix:** anonymous 403 -> entitlement-refused
   (no retry); signed-in 403 -> refresh entitlement ONCE -> unentitled
   (refused, buy/trial state downstream) vs Expired; login-redirect 3xx ->
   Expired; an unchanged URL is still retried once (the refresh
   re-validates entitlement, not URL novelty); **failure-kind output
   propagated end to end (review finding 10):** worker output key ->
   `DownloadRepositoryImpl` -> `DownloadWorkUi.failureKind` (new field) ->
   `DownloadsScreen` messages + the detail screen, with localized strings
   and per-kind retry/re-login behaviour. Fault injection: 403 with each
   flag outcome, redirect shape, refresh mid-job, sign-out mid-download ->
   Expired.
3. **`DownloadReconciler` LITRES branch:** fresh entitlement verification
   first; entitled -> re-verify the file through the session client; no
   live session or unentitled -> **skip remote verification and preserve
   the file** (no unentitled audio probe). `DownloadReconcilerTest`
   extensions (the real reconciler).
4. **Copy-to-server, the four real layers (currently-entitled gate):**
   relax the LI1.6 default-deny at the detail button, the destination
   sheet's SERVER/BOTH options, `applyDestination` (remembered AND direct
   picks; SERVER/BOTH -> LOCAL with the reason) and the BOTH copy-after
   chain check, and the worker - **`AbsCopyWorker` LITRES branch with
   marker-first ordering**: read `UPLOAD_SENT`/`FAILED_PENDING_SCAN` BEFORE
   the entitlement check (poll-only retries work with an expired session; a
   Litres auth failure never overwrites a marker row), then bootstrap,
   fresh tier re-fetch + assert, session-client staging of the distinct
   real URLs, **staged-file names from chapter position + sanitized title
   (review finding 22)**, staged-count assert.
   `eligibility-manifest.json` gains the LITRES entry;
   **`EligibilityManifestTest` amended in the same commit**. Refusal matrix
   at every layer: anonymous, trial, signed-in unentitled, DRM.
   **Marker-only retries with an expired session are POSITIVE cases**
   (poll proceeds, no audio staged, no overwrite - review finding 13), not
   refusal cases. E2E in the new `LitresCopyE2ETest` (the
   `LibraryAbsE2ETest` harness): copy succeeds end to end asserting every
   expected file, **exact staged name**, and byte count; expiry between
   enqueue and run fails visibly with the right kind; a cold-started copy
   worker authenticates and executes.
5. **The new `LitresDownloadE2ETest`:** download -> play from local files;
   **completed download -> sign-out -> local playback survives (the
   decision-2.5 assertion, review finding 15)**; sign-out mid-download
   fails into Expired with the right kind; the predicate-filtered queue
   with an earlier-unplayable-row shape; Retry from each failure kind;
   **entitled streaming plays with cookies on the `www.litres.ru` download
   paths only** (the review finding 15 streaming assertion).

Acceptance: the design rows for streaming, downloads, the failure matrix,
copy, the reconciler; the named suites green; all fault-injection cases
demonstrated.

### LI6 - Reviews surface (size: S)

**Mockup approval gate: LI6.1 renders mockup 5.**

1. **The reviews block:** the `BookDetailUiState` fields (`litresReviews`,
   cursor, loading, exhausted, error) + the
   `expandReviews()`/`loadMoreReviews()` actions on the detail ViewModel
   (injecting the LI2.5 seam - the concrete Litres repository/reviews
   interface, not the generic `BookRepository`); first page on first
   expand (10 items), explicit load-more following the cursor verbatim,
   **bounded at 5 pages per session**; moderation-removed entries dropped
   in the mapper; HTML stripped (Jsoup); the empty/absent state does not
   render. Strings + test tags. `BookDetailE2ETest` extensions: expand
   renders, load-more appends, exhaustion hides the control, the error row
   with retry.

Acceptance: the design rows for ratings/reviews; the review payload shapes
are fixture-covered (first/next/empty + the relative-path resolution).

### LI7 - Reliability, verification, release (size: M)

1. Privacy test completion (design 11.4) in the LI2/LI3 capture suites: the
   anonymous client carries no cookies even signed in (search, reviews,
   trial, covers, anonymous-tier metadata); the session client's cookies
   reach only `https://*.litres.ru` authorities, never survive a redirect,
   and the **preview request carries no `Cookie` header while signed in**;
   at-rest cookies live only in the Keystore-backed store (the WebView copy
   wiped at capture; all three stores cleared on sign-out); anonymous
   discovery sends query text + offsets only; review fetches carry the
   book id only.
2. **Full-suite green run on the DEBUG instrumentation:** unit +
   repository + E2E + `SettingsE2ETest` + `LitresDownloadE2ETest` +
   `LitresCopyE2ETest` + `MiniPlayerE2ETest` extensions + privacy capture +
   flake sweep. The release artefact is covered by assembly + the R8 audit
   + the manual smoke (release instrumentation documented non-viable in
   `docs/e2e-testing.md`).
3. Rate-budget verification against the LI0.5 numeric thresholds; no
   background polling anywhere.
4. `eligibility-manifest.json` review pass (entry evidence, verifiedAt).
5. **Live smoke with the real account on the signed release APK** (sanitised
   log): enable -> search (+badges) -> anonymous detail + trial -> sign in
   -> entitled detail -> stream -> download -> play from local files ->
   sign-out -> downloaded file still plays (decision 2.5 demonstrated) ->
   sign back in -> copy to a test ABS server -> session expiry flow ->
   re-login.
6. Release: version bump per the checklist current at release time, the
   DESIGN.md provider section, `docs/e2e-testing.md` matrix rows, the README
   source list + licence note, CHANGELOG; the R8 keep-rule audit on the
   minified build.

Acceptance: all automated suites green on debug; release assembled + R8
audited; the live smoke recorded on the signed artefact; tag + APK per the
existing release checklist.

## 3. Test-strategy mapping (design section 11 -> real suites)

| Design row | Suite (existing unless marked **new**) | Phase |
|---|---|---|
| 11.1 K0 fixtures + corpus + probes + budgets | `app/src/test/fixtures/litres/` + README | LI0 |
| 11.2 mappers / tier / predicate / failure matrix + kinds / cookies / pagination / overlay | repository + worker unit tests; `DownloadRepositoryImplTest`, `ChapterDownloadWorkerTest`, `DownloadReconcilerTest` extensions | LI1.3-LI1.5, LI2.1-LI2.4, LI5.2-LI5.3 |
| 11.2 router transitions (canPlayLocally merge) | `BookRepositoryRouter` unit tests + `BookDetailE2ETest` | LI4.6-LI4.7 |
| 11.3 E2E states + copy asserts + streamed-cookie assertion + sign-out durability | `SettingsE2ETest`, `BookDetailE2ETest`, `SearchE2ETest`, **`LitresDownloadE2ETest` (new)**, **`LitresCopyE2ETest` (new)**, `LibraryAbsE2ETest` harness | LI3-LI5 |
| Federation FAILED isolation | `DiscoveryFederationTest` extensions | LI2.6 |
| Preview bookkeeping bypass + transitions | `PlayerE2ETest` / `BookDetailE2ETest` extensions | LI3.1 |
| Trial request carries no Cookie header | privacy-capture tests (unit-side interceptor fixtures) | LI3.2, LI7.1 |
| Player + mini-player re-login affordances | `PlayerE2ETest` + **`MiniPlayerE2ETest` extensions (inventory)** | LI5.1 |
| Reviews block + cursor | `BookDetailE2ETest` extensions + repository unit tests | LI6 |
| 11.4 privacy capture (two-client anonymity, three-store sign-out) | **privacy-capture tests (new, unit-side interceptor fixtures)** | LI2/LI3 tests, LI7.1 |
| Cached-book expiry -> sign-in row | `BookDetailE2ETest` + router tests | LI4.5-LI4.7 |

## 4. Risks and mitigations

From design 13, as plan obligations: the internal API can change silently
(fixtures + degrade-never-crash + additive-tolerant DTOs); the store's
anti-piracy posture (honest identification, the LI0.5 numeric budgets,
no background polls, challenges observed never provoked, the recorded block
shape -> unavailability ladder); cookie fragility with a THREE-store cleanup
surface (sign-out specified and tested, capture-time WebView wipe); the
entitlement boundary spanning persisted rows, generic download entries, the
player queue, resume and the reconciler - the predicate is the single gate,
every consumer enumerated in design 6/7/9 and this plan's section 0, each
with a named task and test (LI4.4/LI4.6/LI4.7, LI5.1-LI5.3); the failure
matrix must keep signed-in-unentitled distinct from session-expired (the
store's own customers must never get re-login loops) and the failure kind
must propagate to both error surfaces; **trial requests must stay
credential-free by construction** (URL-kind routing, request-level test);
the cookie-aware data source is new player plumbing (URL-kind branch,
privacy-tested, the ABS-interceptor precedent limits blast radius); DRM
books are a policy boundary; the ru-first catalogue with honest language
normalisation; ratings/reviews payload drift (cursor semantics, additive
fields); copy decisions persist on the server by design - the gate is at
copy time, stated plainly (decision 2.3); the single real account
dependency (LI0.4 gates LI4/LI5 only; the anonymous tier is independently
shippable if the owner explicitly splits - with copy default-deny from
LI1.6); card defaults (LI0.2 decides with implementation cost attached);
mockup approval gates the UI tasks (LI3.3/LI3.4/LI4.3/LI4.4/LI6.1).
