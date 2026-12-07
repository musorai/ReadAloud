# Knigavuhe Provider - Implementation Plan

**Date:** 7 December 2026
**Design:** `../KNIGAVUHE_PROVIDER_DESIGN.md` (proposed, 7 December 2026)
**Status:** For review; no code changes yet
**Branch pattern:** single branch `feat/knigavuhe` with per-phase commits; a single release at the end (owner decision pattern from the unified catalogue work)

## 0. Confirmed decisions and verified research

### Confirmed by the owner (2026-12-07)

- **Access model:** the akniga scraping model. Bounded, polite scraping of
  catalogue pages plus direct MP3 streaming and downloads through the existing
  player and download infrastructure, with backoff, caching and a graceful
  unavailability ladder. The site has no documented public API or content-reuse
  terms; this matches the situation and the shipped treatment of akniga.org.
- **Intro-only books:** excluded from discovery entirely. A book page without
  hosted tracks (the full version is delegated to the performer's YouTube
  channel or Litres) never appears in search or browse results.
- **Cross-provider series:** name+author series matching ships in this project.
  Series are matched across akniga and Knigavuhe by normalized series name plus
  author; instalments merge into the series view and Continue Your Series.

### Verified live (2026-12-07, direct fetches; recorded for the fixture phase)

- **Playback is feasible.** Book pages embed
  `new BookPlayer(<bookId>, [tracks])`; each track is
  `{id, title, url, duration, duration_float, player_data}` with a direct CDN
  MP3 URL (`s12.knigavuhe.org/1/audio/<bookId>/<hash>/<file>.mp3`). Range
  requests return 206 `audio/mpeg` with no auth headers: ExoPlayer streaming,
  seeking and per-chapter downloads work through the existing
  `ChapterDownloadWorker` model. Sampled track counts: 1 to 158 per book.
- **URL rotation.** `player_data` carries `url_refresh: true`,
  `url_refresh_at`, `url_refresh_in` (~61h). Chapter URLs must be re-fetched
  per session; downloaded files are local and unaffected. Same freshness
  discipline as the akniga token flow.
- **Catalogue structure.** Search `/search/?q=...` (page-jump parameter
  present; result cards carry title, author, genre, narrator with verified
  marker, series with link, total duration, cover, description snippet).
  Series pages list the full set in page order (Discworld: 99 books) without
  explicit volume numbers on the listing itself. Author `/author/<slug>/`,
  narrator `/reader/<slug>/`, genre `/genre/<slug>/` pages exist. `/rss/` is a
  standard feed of recently added books (guid = book URL, pubDate).
- **Book metadata.** og:title (author - title), og:image cover, keywords
  (genre/author/narrator), description, "Добавлен" catalogue addition date,
  readers, "Цикл" series block. No publication year on book pages: stays
  unknown (design 3 no-invention rule).
- **Intro-only books exist.** Sampled book pages without an embedded track
  block delegate the full version externally ("В целях поддержки исполнителя
  полная версия временно доступна только на его YouTube-канале..."). In one
  sampled search the intro-only card lacked the views/comments stats blocks
  the playable cards carry - a candidate zero-cost discriminator, NOT yet
  confirmed on a corpus; the reliable fallback is bounded book-page validation
  (see K1.6).
- **Protection.** The site sits behind DDoS-Guard (cookie set, HTTP/2; HEAD
  returns 501 - never use HEAD). Limited GETs with a normal User-Agent succeed
  without challenges. The integration must stay within polite bounds and never
  bypass protection.
- **Terms.** `/rules/` is comment moderation; no API or reuse terms published.

### Codebase fit (verified)

- `BookSource.KNIGAVUHE` breaks the exhaustive `when`s at compile time in
  `BookRepositoryRouter`, `SourceCapabilityRegistry` and the four source-label
  sites (search, settings, following, saved searches) - the intended safety
  net.
- No Room migration: sources persist as strings and `BookSource.fromStored`
  is lenient; the enablement list stores names.
- Opt-in default conflicts with the current "empty list = all eligible"
  semantics: `DiscoveryScope` needs an opt-in-only rule for KNIGAVUHE (the
  ABS `absUrl` gate is the existing precedent).
- akniga's series page is scrapable without the token flow (listing HTML is
  public; root-level book slugs).
- The akniga remote stack (Scraper + HttpClient + repository, 583 lines,
  jsoup) is the structural template.

## 1. Scope and non-goals

**In scope:** the provider end to end (catalogue, playback, downloads, copy
destination), discovery integration (federation, facets, entity pages, Home
lanes, saved searches), intro-only exclusion, opt-in enablement, cross-provider
series matching by name+author, reliability work, fixtures, E2E and live smoke.

**Non-goals (design-delegated or deferred):** ratings/popularity UI, curated
collections, chapter-by-chapter progress tracking for ongoing recordings
(design 3 "optional follow-up"), Wikidata/Commons, any change to existing
provider behaviour, any new standalone UI.

## 2. Phases

### K0 - Fixtures (size: S)

Record the live pages used by every later phase as test fixtures, exactly as
the akniga fixtures were recorded (docs pattern: structure comments + captured
HTML):

1. Search page (results + the page-jump parameter behaviour + the stats-block
   discriminator sample: at least 10 playable and 5 intro-only cards).
2. Book pages: one playable multi-chapter book, one single-track book, two
   intro-only books (gospodin-zima, troll-pod-mostom as recorded 2026-12-07).
3. Series page (Discworld, truncated capture with the full link order).
4. Author, narrator, genre pages; the RSS feed.
5. A DDoS-Guard interstitial capture IF one is ever observed (none in the
   2026-12-07 session; the handling path is coded defensively regardless).

Acceptance: fixtures committed under the existing test-resources location;
parser selectors documented against them the way AknigaScraper documents its
card structure.

### K1 - Provider foundation (size: L)

1. `BookSource.KNIGAVUHE` + the compile-broken `when`s: router, capability
   registry (declared from verified behaviour only), the four label sites
   (Russian native name "Книга в Ухе" in both locales; the settings toggle
   carries the Latin name as a sub-label).
2. Opt-in eligibility in `DiscoveryScope`: KNIGAVUHE joins the effective set
   only when explicitly listed in `enabledSources`; the empty-list default and
   the settings "collapse a full list to empty" logic treat it as opt-in (it is
   never part of the default set). Existing preferences and stored lists decode
   unchanged.
3. `KnigavuheHttpClient` (akniga template): shared OkHttpClient pattern,
   descriptive User-Agent, cookie jar for DDoS-Guard, timeouts, bounded retries
   with backoff on 429/5xx, never HEAD, never bypass protection. On sustained
   failure raise `KnigavuheUnavailableException` (akniga precedent: metadata
   survives, audio offers the browser fallback).
4. `KnigavuheScraper` (jsoup, fixture-verified selectors): search cards, book
   page (og metadata + the BookPlayer track JSON + cur.book id + Добавлен
   date), series page order, author/narrator/genre listings, RSS items.
5. `KnigavuheBookRepository`:
   - `search`: q + page mapping; cards map to Book (title, author, genre,
     narrator, seriesName/seriesId from the Цикл link, duration, cover,
     description); `language = "ru"` (honest native tagging; the existing
     post-filter keeps it whenever ru is preferred/selected, and "All languages"
     passes through); search-cache DAO reuse.
   - `getBookDetails`: chapters from the track JSON (stable chapter identities
     = track ids; titles verbatim; durations from `duration`); audio URLs are
     session-fresh (re-fetch the book page per detail load; cached chapters'
     URLs are refreshed, never blindly reused); `addedAt` from the catalogue
     date, publication year left null.
   - `getNewReleases`: the RSS feed (newest first), replacing page-0 scraping.
   - Downloads: per-chapter MP3s through `ChapterDownloadWorker` (the
     LibriVox/IA model, not the akniga single-file-offset model).
6. Intro-only exclusion (owner decision). Implementation order:
   a. Validate the card-level discriminator (stats blocks) against the K0
      corpus. If it holds on the corpus, use it as the cheap filter.
   b. Always-on ground truth: book-page validation with bounded concurrency
      (e.g. 4-6 parallel fetches inside the source's federation budget),
      results cached (details cache + search cache) so repeat searches are
      instant. A book whose page carries no track block is dropped from
      results and from feeds.
   c. A search whose validation budget is exceeded reports the source as
      TIMED_OUT through the existing outcome path - partial honesty, never a
      silent inclusion.
7. Capabilities declared from verified behaviour: language filter false
   (Russian-only, akniga pattern), series/author/narrator/genre browse true,
   entity search true (K2), download true (range requests verified 2026-12-07;
   re-verified in K4), copy-to-server true (MP3 files; verified in K4),
   licenseNote in the akniga style (personal use, minimal volume, no
   redistribution).
8. Privacy assertion (design 5): captured requests to Knigavuhe carry only the
   search text and page URLs - never ABS identifiers, credentials, library data
   or listening history. Mirrors the expanded-discovery privacy test.

Acceptance: design 6 rows "Enabling/Disabling", "Search by Cyrillic...",
"Supported playback...", privacy row; existing suites stay green (the new
source is opt-in, so no existing test's scope changes).

Tests: scraper unit tests on fixtures; repository unit tests (mapping,
exclusion, URL freshness, cache); DiscoveryScopeTest extension (opt-in rule,
empty-list default unchanged, collapse logic); privacy test; federation
timeout path test.

### K2 - Discovery integration (size: M)

1. Entity support: `EntitySearchRepositoryImpl` gains KNIGAVUHE
   (`supports`, `search` over author/narrator/series/genre pages, `booksFor`
   per kind, `genreSuggestions` from the genre index). Discover's entity
   fan-out and entity pages get Knigavuhe coverage through the existing
   U2/U6 machinery; follows stay provider-scoped (existing semantics).
2. Genre routing: the genre vocabulary union (Explore Genres lane, search chip
   bar) gains Knigavuhe genres; the federation routes a genre only to sources
   whose vocabulary carries it (existing honesty rule).
3. Search mapping details: genre parameter validation against the K0 corpus;
   pagination bounded and deduplicated by the existing merge; author/narrator
   text queries flow through `q` (the site searches titles, cycles and authors
   in one box).
4. Home lanes: Recently Available and recommendations pick up Knigavuhe books
   through the existing federated paths (no new lane code); Continue Your
   Series extends with K3.
5. Saved searches and source facet: Knigavuhe appears in the facet dialog when
   enabled; a saved explicit Knigavuhe scope reruns scoped (existing
   scopeNote explanation when disabled).

Acceptance: design 6 rows "Enabling Knigavuhe adds eligible results to unified
Discover and relevant Home shelves; disabling excludes new discovery results
without deleting personal data", filters-honesty row.

Tests: entity E2E on fixtures (author/series/narrator/genre pages), genre
routing unit tests, enable/disable isolation E2E (fake book repository
per-source maps), saved-search scope E2E.

### K3 - Cross-provider series: name+author matching (size: L)

1. akniga series listings: `AknigaScraper` gains the series page parse (the
   listing HTML is public; the token flow stays audio-only). `booksFor`
   supports AKNINGA series targets. Verbatim sequence labels and fractional
   positions follow the existing Phase 13 rules.
2. `SeriesCrossMatcher` (domain, pure): given a series identity (normalized
   name + author), decide whether two provider-scoped series listings are the
   same cycle. Conservative by construction: normalized name AND author must
   both match; a same-name different-author cycle never merges; uncertain
   matches stay separate (design 4). Normalization reuses the existing
   language/alias mechanisms for Russian titles.
3. Merged series view: the series entity page for a followed series lists
   instalments from both providers, each row carrying its provider label; a
   volume present on one provider only is shown as-is (never presented as the
   full series - design 4).
4. Continue Your Series: the planner receives cross-provider candidates -
   after finishing a volume, the next eligible instalment is searched across
   the enabled sources' listings of the matched cycle, without the user
   changing providers (design 4).
5. Recording dedupe within a merged series: a recording verified identical
   across providers (enrichment workKey, the existing mechanism) appears once
   with both availability options (the U6b detail-page section); different
   narrations stay separate; chapter offsets never transfer between recordings
   (existing rule).
6. Gap honesty: a missing next instalment is surfaced accurately (the existing
   SeriesGaps machinery), and an incomplete provider listing is never presented
   as complete.

Acceptance: design 6 rows "A cross-provider series fixture fills a missing
instalment and surfaces the correct next book; unknown order is clearly
represented", "A duplicate recording is consolidated while alternative
narrations remain selectable; uncertain matches remain separate".

Tests: SeriesCrossMatcher unit tests (same-name-different-author separation,
normalization, fractional positions); akniga series scraper fixture tests;
merged-series E2E on fixtures (Continue Your Series picking the next
instalment from the other provider); dedupe E2E with a seeded workKey.

### K4 - Reliability, validation, release (size: M)

1. Failure isolation hardening: DDoS-Guard interstitial/501/429 handling in
   the client; the source's failures surface as outcomes (partial banner,
   retry) and never suppress other providers (design 5/6).
2. Request-budget discipline: bounded concurrency, backoff, cache TTLs; a
   test asserts the search path stays within the declared budget on the
   fixture corpus (no per-result unbounded fetching).
3. Live verification (recorded separately from mock tests, design 6):
   playback + seeking + resume, chapter download, ABS copy of a downloaded
   chapter, RSS-driven Recently Available, one Cyrillic search. Limitations
   (e.g. rotation window, WAF behaviour) recorded in DESIGN.md.
4. E2E suite: the design-6 rows above plus the migration/leniency row (a
   stored v9 database with Knigavuhe data decodes; an old client ignores the
   source leniently).
5. Docs: DESIGN.md provider section (Knigavuhe capabilities, access model,
   rotation, exclusion rule, series matching); docs/e2e-testing.md matrix;
   the design document's open questions answered with the recorded findings.
6. Release: full suites, version bump, release APK, smoke script update
   (opt-in source flow), single release at the end.

## 3. Test-strategy mapping (design 6 -> suites)

| Design 6 row | Suite(s) |
|---|---|
| Enabling adds results; disabling excludes without data loss | Knigavuhe E2E (fakes), SettingsE2ETest extension, DiscoveryScopeTest |
| Cyrillic search wherever supported; bounded pagination; honest filters | Scraper fixture tests, federation tests, Knigavuhe E2E |
| Duplicate consolidated; narrations separate; uncertain separate | SeriesCrossMatcher unit, dedupe E2E, available-recordings E2E extension |
| Cross-provider series fills instalment; unknown order represented | K3 E2E, SeriesGaps tests |
| Playback/seeking/resume/download regression | Existing player/download suites + K4 live register |
| Unsupported actions not offered | Capability registry tests, UI E2E (absence assertions) |
| Outage/malformed/offline conditions | KnigavuheUnavailableException tests, federation partial-result tests, malformed-fixture tests |
| Existing settings/downloads/progress/ABS intact | Full existing suites (regression), migration leniency test |
| Privacy: no private data leaves | Request-capture test (K1.8) |

## 4. Risks and mitigations

- **DDoS-Guard escalation** (challenges under load): defensive interstitial
  detection, backoff, the unavailability ladder; the source is opt-in, so
  existing users are unaffected by a Knigavuhe outage.
- **URL rotation** breaking cached chapter URLs: details re-fetch the track
  block per session; downloads store files, not URLs; a stale-URL failure
  refreshes once before reporting.
- **Intro-only exclusion cost**: the discriminator (if the corpus confirms
  it) keeps searches cheap; the validation budget bounds the worst case;
  caches amortise it.
- **Series mis-merge**: name+author matching is conservative and tested
  against same-name-different-author fixtures; uncertain matches stay separate
  by construction.
- **Catalogue drift** (page changes): the scraper documents selectors against
  fixtures the way AknigaScraper does; malformed pages degrade to the
  unavailability ladder, never a crash (design 5).