# Knigavuhe Provider - Implementation Plan

**Date:** 7 December 2026 (rev 2 after independent plan review, same date)
**Design:** `../KNIGAVUHE_PROVIDER_DESIGN.md` (proposed, 7 December 2026)
**Status:** COMPLETE - implemented on feat/knigavuhe (per-phase commits K0-K4);
released as v0.2.0. Live smoke register: the Knigavuhe flow is green on the
release APK (opt-in toggle, source isolation, genre-lane vocabulary). The
LibriVox/ABS live flows were blocked by an emulator NAT fault in the release
session (host network clean, emulator packets corrupted); the automated
suites (unit + 180/180 instrumented) are the release gate and are green.
**Branch pattern:** single branch `feat/knigavuhe` with per-phase commits; a single release at the end (owner decision pattern from the unified catalogue work)
**Review:** an independent agent reviewed rev 1 against the design, the codebase
and the live site (7 requests). Its 22 findings are incorporated below; the
two blockers (paid books, validation budget) changed core mechanics.

## 0. Confirmed decisions and verified research

### Confirmed by the owner (2026-12-07)

- **Access model:** the akniga scraping model. Bounded, polite scraping of
  catalogue pages plus direct MP3 streaming and downloads through the existing
  player and download infrastructure, with backoff, caching and a graceful
  unavailability ladder. The site has no documented public API or content-reuse
  terms; this matches the situation and the shipped treatment of akniga.org.
- **Intro-only books:** excluded from discovery entirely. A book that does not
  host playable audio on Knigavuhe (intro-only pages, and the paid-book
  category whose "tracks" are Litres trial landing pages) never appears in
  search or browse results.
- **Cross-provider series:** name+author series matching ships in this project.
  Series are matched across akniga and Knigavuhe by normalized series name plus
  author; instalments merge into the series view and Continue Your Series.

### Verified live (2026-12-07, direct fetches; recorded for the fixture phase)

- **Playback is feasible for hosted books.** Book pages embed
  `new BookPlayer(<bookId>, [tracks])`; each track is
  `{id, title, url, duration, duration_float, error, player_data}` with a
  direct CDN MP3 URL (`s*.knigavuhe.org/1/audio/<bookId>/<hash>/<file>.mp3`).
  Range requests return 206 `audio/mpeg` with no auth headers: ExoPlayer
  streaming, seeking and per-chapter downloads work through the existing
  `ChapterDownloadWorker` model. Sampled track counts: 1 to 158 per book.
- **Paid books pass a naive track check (review finding 1).** `/paid/book/...`
  pages embed a BookPlayer whose track URL is a `litres.ru/audiotrial` HTML
  landing page (duration 0, reader "Литрес Авточтец"). Exclusion must test the
  track URL against the CDN MP3 pattern, not merely the presence of a track
  block. Paid cards also lack the views/comments/likes stats blocks.
- **URL rotation.** `player_data` carries `url_refresh: true`,
  `url_refresh_at`, `url_refresh_in` (~61h). Chapter URLs must be re-fetched
  per session; downloaded files are local and unaffected.
- **Catalogue structure.** Search `/search/?q=...`; the page-jump parameter
  name is NOT yet recorded (the pager input exists; K0 discovers the exact
  parameter). Result cards carry title, author ("Имя Фамилия" order), genre,
  narrator with verified marker, series with link, total duration, cover,
  description snippet; playable cards additionally carry views/comments/likes
  stats blocks. Series pages carry `bookitem_serie_index` labels ("1." through
  "41.", including fractional "4.1.", "13.1.") - the listing IS ordered with
  visible position labels (rev 1 claimed otherwise; review finding 3). The
  static HTML truncates the Discworld listing (44 of 99 entries); a JS
  "Показать" mechanism loads the rest - K0 records the endpoint or accepts
  partial listings. Author `/author/<slug>/`, narrator `/reader/<slug>/`,
  genre `/genre/<slug>/` pages exist. `/rss/` is a standard feed of 20 recent
  items (guid = book URL, pubDate, "Author - Title", description; no
  author/genre/narrator/series fields).
- **Book metadata.** og:title (author - title), og:image cover, keywords
  (genre/author/narrator), description, "Добавлен" catalogue addition date,
  readers, "Цикл" series block. No publication year on book pages: stays
  unknown (design 3 no-invention rule).
- **Intro-only books exist.** Sampled book pages without an embedded track
  block delegate the full version externally. In one sampled search the
  intro-only card lacked the views/comments stats blocks the playable cards
  carry - a candidate zero-cost discriminator, NOT confirmed on a corpus;
  book-page validation remains the ground truth (K1.6).
- **Protection.** DDoS-Guard (cookie set, HTTP/2; HEAD returns 501 - never use
  HEAD). Limited GETs with a normal User-Agent succeed without challenges.
- **Terms.** `/rules/` is comment moderation; no API or reuse terms published.
- **akniga series pages** are public HTML (root-level book slugs; the token
  flow is audio-only) and carry JSON-LD BookSeries (@id, name). akniga book
  listings expose NO series identity today (AknigaSearchResult/AknigaBookMetadata
  have no series fields) - K3.1 adds them. akniga series pages mostly lack
  per-volume position labels, and its JSON-LD hasPart undercounts the listed
  links: the two sources can disagree even about membership.

### Codebase fit (verified; review finding 4 corrected the rev 1 claims)

- Compile-time safety net (exhaustive `when`s) covers: `BookRepositoryRouter`,
  `SourceCapabilityRegistry`, `FollowingScreen.labelRes`,
  `SavedSearchesScreen.labelRes`. It does NOT cover
  `SearchScreen.sourceLabelRes` (has `else -> LibriVox`: a missing branch
  silently mislabels the source in the facet dialog, the failure banner and
  the available-recordings rows), the hardcoded settings toggle rows, or
  `EntitySearchRepositoryImpl.genreSuggestions` (`else -> emptyList()`: a
  forgotten branch silently reports every Knigavuhe genre unsupported). K1
  makes `sourceLabelRes` exhaustive and lists the other sites explicitly.
- No Room migration: sources persist as strings and `BookSource.fromStored`
  is lenient; the enablement list stores names. Rollback reality (finding 6):
  an old client relabels Knigavuhe books/chapters to LIBRIVOX via fromStored
  while follows/series/updates skip unknown-source rows. Documented, not
  fixed (additive-only policy).
- Opt-in default conflicts with "empty list = all eligible": `DiscoveryScope`
  needs an opt-in-only rule (ABS `absUrl` precedent), and the settings
  toggle-collapse logic needs the fix in K1.2 (finding 5).
- `SourcePreference` needs no new entry (retired, lenient decode).
- The akniga remote stack is the structural template (Scraper 180 +
  HttpClient 311 + Crypto 92 + Repository 200 lines). NOTE: the akniga
  HttpClient serializes requests through a global mutex with a 2s minimum
  gap - Knigavuhe must NOT copy that throttle design for validation fetches
  (finding 2); it gets a concurrency-capped fetcher instead.

## 1. Scope and non-goals

**In scope:** the provider end to end (catalogue, playback, downloads, copy
destination), discovery integration (federation, facets, entity pages, Home
lanes, saved searches), intro-only AND paid-book exclusion, opt-in
enablement, cross-provider series matching by name+author, reliability work,
fixtures, E2E and live smoke.

**Non-goals (design-delegated or deferred):** ratings/popularity UI, curated
collections, chapter-by-chapter progress tracking for ongoing recordings
(design 3 "optional follow-up"), Wikidata/Commons, any change to existing
provider behaviour, any new standalone UI. Rendering `licenseNote` in the UI
is a non-goal: the registry's capability flags are consumed by code
(`supportsEntitySearch`), not rendered; the test matrix below states what is
actually verifiable (finding 14).

## 2. Phases

### K0 - Fixtures (size: S)

Record the live pages used by every later phase as test fixtures, exactly as
the akniga fixtures were recorded (docs pattern: structure comments + captured
HTML):

1. Search page: results, the ACTUAL page-jump parameter (discovered here, not
   assumed - finding 15), and the stats-block discriminator sample (at least
   10 playable and 5 intro-only cards).
2. Book pages: one playable multi-chapter book, one single-track book, two
   intro-only books (gospodin-zima, troll-pod-mostom as recorded 2026-12-07),
   and one PAID book page + paid search card (finding 1: the Litres-trial
   track shape).
3. Series page: the Discworld capture with its `bookitem_serie_index` labels;
   record the JS "Показать" (show-more) endpoint, or accept partial listings
   and note the K3 merge-completeness consequence (finding 15).
4. Author, narrator, genre pages; the genre index captured as a static
   vocabulary list (finding 13); the RSS feed.
5. A DDoS-Guard interstitial capture IF one is ever observed (none in the
   2026-12-07 session; the handling path is coded defensively regardless).
6. Worst-case validation timing: measure book-page fetch latency and compute
   the K1.6 validation budget numbers (finding 2).

Acceptance: fixtures committed under `app/src/test/fixtures/`; parser
selectors documented against them the way AknigaScraper documents its card
structure.

### K1 - Provider foundation (size: L)

1. `BookSource.KNIGAVUHE` appended AFTER `INTERNET_ARCHIVE` (entry order
   drives `firstEnabled`, fan-out order and round-robin merge position -
   finding 20) + the compile-broken `when`s: router, capability registry,
   FollowingScreen and SavedSearchesScreen labels. PLUS the sites the compiler
   does NOT cover (finding 4): make `SearchScreen.sourceLabelRes` exhaustive
   (drop the `else -> LibriVox` branch), add the settings toggle row
   (SettingsScreen source rows are hardcoded), add the
   `EntitySearchRepositoryImpl.genreSuggestions` branch (K2 implements it;
   K1 adds the explicit empty/unsupported branch so a gap can never silently
   look like "no genres"). K1 tests assert the label resolves to Knigavuhe in
   the facet dialog, the failure banner and the available-recordings rows.
2. Opt-in eligibility in `DiscoveryScope`: KNIGAVUHE joins the effective set
   only when explicitly listed in `enabledSources`; the empty-list default
   never includes it. Settings toggle-collapse fix (finding 5): collapse to
   empty ONLY when the new list equals exactly the non-opt-in eligible set and
   contains no opt-in source; otherwise persist the explicit list. The
   pre-existing quirk (disabling the last eligible source writes an empty
   list, which re-enables everything) must not regress.
   `DiscoveryScopeTest` updates are part of this task, not a surprise
   (finding 6): `emptyListMeansEveryEligibleSourceEnabled`,
   `legacyPreferredSourceNeverNarrowsTheScope` and
   `eligibleNamesDriveTheToggleCollapse` encode the entries-based default and
   change with the new semantics; `DiscoveryFederationTest`'s default-set
   assertion already matches the opt-in expectation and stays green.
   SettingsE2E round-trips: enable KV from default, disable it, partial-list
   cases (using the settings.sourceToggle.KNIGAVUHE tag).
3. `KnigavuheHttpClient` (akniga template, with the throttle difference):
   shared OkHttpClient pattern, descriptive User-Agent, cookie jar for
   DDoS-Guard, timeouts, bounded retries with backoff on 429/5xx, never HEAD,
   never bypass protection. Concurrency-capped parallel fetcher (NOT akniga's
   global serial 2s-gap mutex - finding 2). On sustained failure raise
   `KnigavuheUnavailableException` (akniga precedent). Degradation ladder
   integration (finding 12): `BookDetailViewModel` gains a KNIGAVUHE branch -
   error kind + fallback URL from the cached book URL + `detail_error_knigavuhe`
   strings in both locales - so the browser fallback actually renders
   (BookDetailScreen only shows the fallback when fallbackUrl != null).
4. `KnigavuheScraper` (jsoup, fixture-verified selectors): search cards, book
   page (og metadata + the BookPlayer track JSON + cur.book id + Добавлен
   date + `bookitem_serie_index` position labels on series pages), series page
   order WITH position labels (finding 3: the listing is numbered, including
   fractional labels), author/narrator/genre listings, RSS items.
5. `KnigavuheBookRepository`:
   - `search`: q + page mapping (parameter discovered in K0); cards map to
     Book (title, author, genre, narrator, seriesName/seriesId from the Цикл
     link, duration, cover, description); `language = "ru"` (the existing
     post-filter keeps it whenever ru is preferred/selected; "All languages"
     passes through); search-cache DAO reuse (keys already carry the source
     prefix - no cross-source collisions).
   - **Pagination honesty (finding 10):** `fullPage` is computed AFTER
     exclusion filtering in `UnifiedDiscoveryRepository.doFetch`, so a page
     that drops books reports short and pagination stops early. The repository
     over-fetches: keep paging within the source's budget until `pageSize`
     playable books are collected or the source is exhausted (bounded);
     fixture test where exclusions shrink a full page.
   - `getBookDetails`: chapters from the track JSON. Chapter ids are
     NAMESPACED (`"{bookId}-tr{trackId}"`) because the chapters table PKs on
     id alone and LibriVox chapter ids are numeric - raw track ids can collide
     and corrupt download state (finding 16). Tracks with `error != 0` are
     invalid and skipped. Track titles are filenames ("01-1.MP3" in the live
     sample): used verbatim, documented. Audio URLs are session-fresh
     (re-fetch the book page per detail load; cached chapters' URLs refreshed
     via the existing-but-unused `ChapterDao.updateAudioUrl`, never blindly
     reused); `addedAt` from the catalogue date, publication year left null.
   - `getNewReleases`: the RSS feed. Mapping specified (finding 11): author
     split from "Author - Title" (the split is fragile when a title contains
     " - "; documented limitation), `addedAt` = pubDate, degraded fields stay
     null. Consequence documented: UpdateScanner genre/narrator/series match
     (exact field equality) never fires for RSS-only books with those fields
     null; author matching depends on the split. `page > 0` returns empty
     (the feed has no pages). Feed items are subject to the K1.6 exclusion
     within the validation budget.
   - Downloads: per-chapter MP3s through `ChapterDownloadWorker`. Rotated-URL
     handling (finding 17): the worker takes audioUrl at enqueue and has no
     refresh path; specify worker-invoked repository refresh on 403/404 with
     cancel-and-re-enqueue using fresh URLs, and a pre-copy refresh in
     `enqueueCopy` (AbsCopyWorker fetches DB chapter.audioUrl with no
     refresh). Rotated-URL test in K4.
6. Intro-only AND paid-book exclusion (owner decision, corrected by finding 1):
   a. Card-level filters (cheap, best-effort): skip `/paid/book/` URLs
      outright; the stats-block discriminator is used only if the K0 corpus
      confirms it.
   b. Ground truth (always-on): a book is playable only if its page carries a
      track block WITH at least one track URL matching the CDN MP3 pattern
      (`s*.knigavuhe.org/1/audio/...`). Litres-trial URLs and missing blocks
      both exclude. Validation runs with the concurrency-capped fetcher under
      an EXPLICIT budget that fits the source's federation slice: the
      Knigavuhe per-source timeout is raised/overridden for validation (the
      default 8s `SOURCE_TIMEOUT_MS` cannot hold 20 serial fetches - finding
      2), worst case quantified in K0.6. Incremental behavior: validate the
      first N cards within the budget; cards not validated within the budget
      are reported honestly (source outcome partial), never silently included
      or silently dropped as a whole-source failure.
   c. Results and feeds are cached (details + search caches) so repeat
      searches are instant; the validation budget bounds cold searches.
7. Capabilities declared from verified behaviour: language filter false
   (Russian-only, akniga pattern), series/author/narrator/genre browse true,
   entity search stays FALSE until K2 (finding 7: declaring it true earlier
   flips `EntitySearchRepositoryImpl.supports()` and the federation would run
   the ABS code path for Knigavuhe queries, sending search text to the user's
   ABS server), download true (range requests verified; re-verified in K4),
   copy-to-server true (MP3; verified in K4), licenseNote in the akniga style.
8. Cover images (finding 19): verify the s*.knigavuhe.org CDN serves covers
   to Coil's default loader; if DDoS-Guard challenges non-app clients, route
   cover loading through KnigavuheHttpClient.
9. Privacy assertion (design 5): captured requests to Knigavuhe carry only
   the search text and page URLs - never ABS identifiers, credentials,
   library data or listening history. Mirrors the expanded-discovery privacy
   test. (Cover/CDN requests are asset fetches, covered by item 8.)

Acceptance: design 6 rows "Enabling/Disabling", "Search by Cyrillic...",
"Supported playback...", privacy row. `DiscoveryScopeTest` amendments are
part of K1 (finding 6); all other existing suites stay green (the new source
is opt-in, so no existing test's scope changes).

Tests: scraper unit tests on fixtures (including the paid-book track shape
and serie_index labels); repository unit tests (mapping, exclusion incl.
paid books, over-fetch pagination, URL freshness, namespaced chapter ids,
cache); DiscoveryScopeTest + SettingsE2ETest opt-in semantics; privacy test;
federation timeout/partial path test; detail-fallback E2E (finding 12).

### K2 - Discovery integration (size: M)

1. Entity support with an explicit dispatch refactor (finding 7):
   `EntitySearchRepositoryImpl` is monolithic ABS (injects AbsClient and its
   search/booksFor bodies are ABS-specific). K2 restructures it into
   per-source dispatch (router-style delegates or injected per-source
   handlers) BEFORE flipping any `supportsEntitySearch` declaration. Knigavuhe
   entity refs are derived from search result cards (finding 22: there is no
   dedicated entity endpoint): author links, Цикл series links, narrator
   markers and genre links on cards become EntityRefs with slug identities and
   count = 0 (unknown). `genreSuggestions` gains the Knigavuhe branch.
   **akniga posture (finding 7, decided):** akniga's `supportsEntitySearch`
   stays FALSE in this project. The K3 series lane is gated separately
   (series-follow listings resolve through the K3 matcher, not through entity
   fan-out), so flipping akniga on would enable akniga entity search that
   K3 does not implement and misroute it to ABS.
2. Genre vocabulary (finding 13): the K0-captured Knigavuhe genres become a
   static `CatalogGenres` list (the akniga pattern), NOT a live-scraped
   vocabulary (non-deterministic, costs network inside the 8s genre-mode
   budget). One canonical token (slug) across lane, chip bar, vocabulary and
   query; routing stays string-exact. The chip-union dedupe
   (`first.lowercase()`) collision between two Russian sources sharing a slug
   is resolved by namespacing Knigavuhe tokens or by documented slug
   disjointness verified in K0.
3. Search mapping details: genre parameter validation against the K0 corpus;
   pagination bounded and deduplicated by the existing merge (with the K1.5
   over-fetch); author/narrator text queries flow through `q` (the site
   searches titles, cycles and authors in one box).
4. Home lanes: Recently Available and recommendations pick up Knigavuhe books
   through the existing federated paths (no new lane code); Continue Your
   Series extends with K3.
5. Saved searches and source facet: Knigavuhe appears in the facet dialog when
   enabled; a saved explicit Knigavuhe scope reruns scoped (existing
   scopeNote explanation when disabled).

Acceptance: design 6 rows "Enabling Knigavuhe adds eligible results to unified
Discover and relevant Home shelves; disabling excludes new discovery results
without deleting personal data", filters-honesty row.

Tests: entity E2E on fixtures (card-derived refs, author/series/narrator/genre
pages), genre routing unit tests (slug token exactness, static vocabulary),
enable/disable isolation E2E, saved-search scope E2E, dispatch-refactor
regression (ABS entity search unchanged).

### K3 - Cross-provider series: name+author matching (size: L)

Prerequisite (finding 8): akniga books expose NO series identity today.
K3.1 adds seriesName/seriesId (slug; the akniga series page carries JSON-LD
BookSeries with @id and name) to akniga search cards and book details, so a
followed akniga series can be resolved and matched at all.

1. akniga series listings: `AknigaScraper` gains the series page parse
   (public HTML; the token flow stays audio-only). Note the membership
   disagreement risk: akniga JSON-LD hasPart can undercount the page's links;
   the parser trusts the visible listing and records the count mismatch.
2. `SeriesCrossMatcher` (domain, pure), inputs and normalization specified
   (finding 3; F5.1 premise correction: the akniga Химеролог listing is a
   co-authored CYCLE - "Сапфир Олег, Альтергот Марк" - not a multi-author
   anthology; the original series parse leaked sidebar books into the
   listing, which manufactured the anthology appearance):
   - Inputs: the followed series displayName (Follow stores only displayName -
     there is no author field on Follow) PLUS authors derived from each side's
     listing (akniga cards split "Фамилия Имя"; Knigavuhe cards are
     "Имя Фамилия" - name order differs per provider).
   - Normalization: case folding, ё/е unification, «»/" quote stripping,
     whitespace collapsing, token-set comparison for authors (order-insensitive,
     handles the name-order difference). There is NO title/name alias
     mechanism in the codebase to reuse (only language-code aliases) - the
     matcher carries its own normalization rules.
   - Multi-author author strings and true anthologies: a listing whose author
     strings carry several tokens merges only when the normalized name matches
     AND at least one author token is shared; an anthology NEVER merges with a
     cycle that shares no author. Uncertain matches stay separate (design 4).
3. Merged series view identity and navigation (finding 8): the SeriesDetail
   route is single-source (`series/{source}/{seriesId}/{seriesName}`) and
   SeriesDetailViewModel loads one source's booksFor with per-source
   isFollowed. K3 designs the merged identity explicitly: the follow keeps its
   provider-scoped id, and the matcher resolves a partner series (source +
   externalId) stored alongside it (new column or a small cross-reference
   table - no destructive migration); SeriesDetailViewModel renders the
   merged listing with per-row provider labels.
4. Continue Your Series: the planner receives cross-provider candidates.
   Lookup cost specified (finding 8): the matcher resolves partners once per
   lane rebuild with a bounded cache (partners rarely change; TTL documented),
   because a name search across enabled sources on every rebuild is not
   DDoS-Guard-polite.
5. Merged ordering semantics (finding 9): Knigavuhe listings carry
   `bookitem_serie_index` labels (integers and fractional); akniga mostly does
   not. Merged view: interleave by position label where BOTH sides have one;
   otherwise provider-grouped sections with verbatim labels, never an invented
   global order. `SeriesGaps.missingVolumes` derives gaps only from integer
   position labels - with null positions it returns empty, so gap claims are
   made only where labels exist on both sides; unknown order is represented
   honestly (design 6). ContinueSeriesPlanner's merged-candidate input is
   defined: it picks the next unfinished instalment within the best-evidenced
   ordering, and when ordering is ambiguous it offers the provider-grouped
   choice explicitly rather than guessing (a different narration's volume 1
   after the last finished volume is a wrong "next").
6. Recording dedupe within a merged series: a recording verified identical
   across providers (enrichment workKey) appears once with both availability
   options (the U6b detail-page section); different narrations stay separate;
   chapter offsets never transfer. Limitation documented (finding 21):
   consolidation depends on opt-in enrichment producing the same EXACT OL
   workKey, and OL transliterations of Russian titles are inconsistent - the
   seeded-workKey E2E tests the mechanism, the real-world path is documented
   as best-effort, never guaranteed.

Acceptance: design 6 rows "A cross-provider series fixture fills a missing
instalment and surfaces the correct next book; unknown order is clearly
represented", "A duplicate recording is consolidated while alternative
narrations remain selectable; uncertain matches remain separate".

Tests: SeriesCrossMatcher unit tests (same-name-different-author separation,
anthology separation, ё/е and name-order normalization, fractional positions);
akniga series scraper fixture tests (incl. series-identity exposure);
merged-series E2E on fixtures (Continue Your Series picking the next
instalment from the other provider; ambiguous-order explicit choice);
dedupe E2E with a seeded workKey; rollback leniency documented (finding 6).

### K4 - Reliability, validation, release (size: M)

1. Failure isolation hardening: DDoS-Guard interstitial/501/429 handling in
   the client; the source's failures surface as outcomes (partial banner,
   retry) and never suppress other providers (design 5/6).
2. Request-budget discipline: bounded concurrency, backoff, cache TTLs; a
   test asserts the search path AND the feed validation stay within the
   budget numbers quantified in K0.6 and specified in K1.3/K1.6 (finding 2:
   the test asserts the specified number, not an aspiration).
3. Live verification (recorded separately from mock tests, design 6):
   playback + seeking + resume, chapter download, ABS copy of a downloaded
   chapter, rotated-URL refresh on download and copy (finding 17), RSS-driven
   Recently Available, one Cyrillic search. Limitations recorded in DESIGN.md:
   rotation window, WAF behaviour, and mid-session rotation exposure
   (finding 18: a session on a 100+ hour book can outlast the ~61h URL window;
   the media queue is built once per loadAndPlay and onPlayerError retries the
   same URI then skips - akniga shares this exposure; acknowledged here, and a
   queue rebuild on stale-URL errors is an optional hardening task).
4. E2E suite: the design-6 rows above plus rollback leniency as it actually
   is (finding 6): an old client relabels Knigavuhe books/chapters to LIBRIVOX
   via fromStored while follows/series/updates skip unknown-source rows -
   documented, tested as behaviour, not fixed.
5. Docs: DESIGN.md provider section (Knigavuhe capabilities, access model,
   rotation, exclusion rule incl. paid books, series matching); docs/e2e-testing.md
   matrix (the matrix's promised ProviderAttributionE2ETest /
   SourceRegistrationE2ETest do not exist; the row states what is actually
   verifiable - finding 14); metadata provenance has no per-book field today
   and the plan adds none (accepted-as-is, finding 20); the design document's
   open questions answered with the recorded findings.
6. Release: full suites, version bump, release APK, smoke script update
   (opt-in source flow), single release at the end.

## 3. Test-strategy mapping (design 6 -> suites)

| Design 6 row | Suite(s) |
|---|---|
| Enabling adds results; disabling excludes without data loss | Knigavuhe E2E (fakes), SettingsE2ETest opt-in round-trips (finding 5), DiscoveryScopeTest amendments (finding 6) |
| Cyrillic search wherever supported; bounded pagination; honest filters | Scraper fixture tests, pagination over-fetch test (finding 10), federation tests, Knigavuhe E2E |
| Duplicate consolidated; narrations separate; uncertain separate | SeriesCrossMatcher unit, dedupe E2E (seeded workKey; real-world limitation documented - finding 21), available-recordings E2E extension |
| Cross-provider series fills instalment; unknown order represented | K3 E2E, SeriesGaps tests, ambiguous-order planner test (finding 9) |
| Playback/seeking/resume/download regression | Existing player/download suites + K4 live register incl. rotated-URL refresh (finding 17) |
| Unsupported actions not offered | Capability registry unit tests (declared values); UI absence assertions where a gate exists (copy gating, entity dispatch) - no licenseNote rendering exists, so no UI test claims it (finding 14) |
| Outage/malformed/offline conditions | KnigavuheUnavailableException tests, detail fallback E2E (finding 12), federation partial-result tests, malformed-fixture tests |
| Existing settings/downloads/progress/ABS intact | Full existing suites (regression), DiscoveryScopeTest amendments, rollback behaviour test (finding 6) |
| Privacy: no private data leaves | Request-capture test (K1.9); CDN asset fetch verified (finding 19) |

## 4. Risks and mitigations

- **DDoS-Guard escalation** (challenges under load): defensive interstitial
  detection, backoff, the unavailability ladder; the source is opt-in, so
  existing users are unaffected by a Knigavuhe outage. Cover CDN behaviour
  verified separately (K1.8).
- **URL rotation** breaking cached chapter URLs: details re-fetch the track
  block per session; downloads store files, not URLs; worker-invoked refresh
  on 403/404 with cancel-and-re-enqueue (K1.5); mid-session rotation on
  very long books acknowledged with an optional queue-rebuild hardening
  (findings 17/18).
- **Validation budget vs federation timeout** (finding 2): explicit raised
  per-source budget, concurrency-capped fetcher, incremental validation with
  honest partial reporting; K0.6 quantifies the worst case; the K4.2 test
  asserts the specified number.
- **Intro-only/paid exclusion cost**: the card-level filters keep common cases
  cheap; the validation budget bounds the worst case; caches amortise it.
- **Series mis-merge**: name+author matching is conservative (shared author
  token or single-author equality), anthologies never merge, and the matcher
  is tested against same-name-different-author fixtures; uncertain matches
  stay separate by construction.
- **Membership disagreement between providers** (finding 9): akniga JSON-LD
  can undercount its own listings; the merged view never claims completeness,
  and ordering is only asserted where both sides carry labels.
- **Catalogue drift** (page changes): the scraper documents selectors against
  fixtures; malformed pages degrade to the unavailability ladder, never a
  crash (design 5).