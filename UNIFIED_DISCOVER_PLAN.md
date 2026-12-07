# Unified Catalogue & Discover - Implementation Plan

**Date:** 7 December 2026
**Design:** `../UNIFIED_DISCOVER_DESIGN.md` (revision 2, availability-first confirmed)
**Status:** U1-U6 implemented; U7 in progress (acceptance walk done, docs reconciled, release pending)
**Branch pattern (owner decision 2026-12-07):** all phases land on one branch with per-phase commits; a single release at the end

## 0. Confirmed decisions and review assumptions

### Confirmed by the owner (2026-12-07)

- **Expanded discovery privacy:** per-query consent. Tapping "Expand discovery" is
  the explicit act; a one-time disclosure (what is sent: title/author; to whom:
  the bibliographic service) shows on first use. The existing default-off
  "Metadata enrichment" setting keeps its current meaning (automatic work
  linking on the detail screen) and does not gate expanded discovery.

### Assumptions stated in the design body (not re-asked; reject at review if wrong)

These are specified in the design text, listed here so review can confirm them
in one place (design section 10 calls them out as "to confirm during review"):

1. Public shipped sources default ON for existing and new installs (design 4.1).
2. A configured Audiobookshelf migrates discovery-enabled without re-entering
   credentials (design 4.1).
3. Source filter is an optional facet, never a blocking dropdown (design 5.3).
4. Discovery enablement is independent of connection state and copy destination
   (design 4.2).
5. New all-source saved searches resolve their scope dynamically at run time;
   explicit saved scopes stay scoped (design 8).
6. Discover is the middle tab; Home stays personalised (design 3).

### Planning decisions delegated by the design (section 10); reject at review if wrong

7. **Federation, not a local index.** v1 composes provider queries with bounded
   concurrency and deterministic merging. No catalogue download, no new index
   database. Rationale: minimal cohesive change over the working per-source
   repositories; a local index adds crawl/maintenance cost the design does not
   require ("no full-catalogue crawl requirement"). Hybrid indexing stays a
   future option if federation proves insufficient.
8. **Merge strategy:** bounded wait (all enabled sources, ~6s cap), then
   deterministic round-robin interleave of per-source pages, dedupe by
   `workKey` when known else `source:recordingId`. No cross-source score
   comparison; each source keeps its native relevance order. Progressive
   refinement (fast sources first, late arrivals appended) is deferred; the
   bounded wait already satisfies "no duplicates or skips within a stable
   session" and keeps ordering predictable.
9. **ABS enablement for NEW connections:** after a successful connect, the
   source entry appears with discovery ON and a visible independent toggle
   (connect = the explicit act, mirroring the migration rule). Existing
   connected installs migrate ON.
10. **Entity groups in v1:** full groups from Audiobookshelf (existing fan-out)
    plus provider-scoped author hits from Internet Archive (IA's own creator
    index). LibriVox/akniga have no native entity endpoints; they contribute
    books only, stated by coverage notes. No entities are invented from
    unverified text.
11. **Autocomplete v1:** recent queries only (local, clearable). Entity-match
    suggestions deferred to a later phase (the design says "can offer").
12. **Expanded-discovery service:** Open Library first (the OL client already
    exists for enrichment). Wikidata deferred.
13. **Landing "Curated collections" and "Start a new series":** rendered only
    when backed by real metadata (series: ABS when enabled; collections: only
    if a provider exposes real ones). Otherwise the sections hide, per the
    design's "show only categories backed by real metadata".
14. **Discover route name:** the tab route renames `search` -> `discover`;
    internal navigations and tests update intentionally (the design requires
    retiring source-first assumptions and updating their tests).
15. **IA audio-type chips:** kept, available as a filter while IA is in scope
    (All/Audiobooks/Podcasts from 0.0.17), folded into the filter sheet when IA
    is one of several scoped sources.

## 1. Current-state audit (what exists and is reused)

Verified in the checkout on 2026-12-07 (main at v0.0.17):

| Piece | State | Reuse for this design |
|---|---|---|
| `BookRepositoryRouter` | routes per `SearchQuery.source` to LibriVox/akniga/ABS/IA repos | stays the per-source adapter layer; federation sits above it |
| `BookRepository` | search/getBookDetails/getNewReleases/bookmarks/cache | unchanged contracts; federation calls them concurrently |
| `EntitySearchRepository` | ABS-only fan-out with failure isolation; `genreSuggestions` | extended per assumption 10; genre vocabulary source for Discover |
| IA repository | identity-field search (title/creator/series), audio-type merge, 639-2 language clause, wildcard manifest | unchanged; becomes one federated provider |
| `SavedSearchQuery` | lenient defaults; `source: BookSource?` (null = unscoped) | extended with discovery mode + facets; legacy values decode |
| `SourcePreference` + `resolveFeedSource` | default-source resolution in Home/ShelfList/Search VMs + Settings | RETIRED (design 4.1); replaced by enabled-source scope |
| Settings | "Default source" chips, languages, narration, enrichment, shelves, notifications, ABS section | source section replaced by source management; the rest stays |
| Home lanes | Continue Listening (personal, source-independent), Continue Your Series, Recently Available (single source), Recommended, pinned saved searches, Explore Genres | Recently Available + recommendation candidates go federated; personal lanes untouched |
| Following / Updates | provider-scoped follows; scanner with baseline flood suppression, post-baseline emission | scanner respects disabled sources; tracked works extend the event feed |
| Enrichment | opt-in OL workKey linking, detail-screen provenance | reused by expanded discovery (assumption 12) and work identity |
| Eligibility manifest | IA wildcard (all collections, owner decision) | unchanged; new sources keep the manifest gate |
| Navigation | Home/Search/Library tabs + pushed routes (detail, player, settings, following, saved searches, updates, shelf list, entity, series) | Search tab becomes Discover; pushed routes unchanged; saved-search rerun retargets Discover |

Contradictions found between docs and code (the design warns about these):
DESIGN.md still describes the provider-first Search screen and source dropdown;
`IMPLEMENTATION_PLAN.md` progress notes describe per-source Home loading. Both
are updated in phase U7 (design section 10 requires retiring source-first
assumptions explicitly).

## 2. Architectural decisions

### 2.1 The unified catalogue boundary

One new coordination component, no changes to provider boundaries:

```
domain/model/Discovery.kt        DiscoveryQuery, DiscoveryResults, DiscoveryFacets,
                                 DiscoveryMode, SourceOutcome, SourceStatus
domain/repository/DiscoveryRepository.kt
data/repository/UnifiedDiscoveryRepository.kt   (fan-out, merge, session state)
```

- `DiscoveryQuery`: text, focus (All/Books/Authors/Series/Narrators/Genres),
  facets (language, genres, narration, duration, availability mode, listening
  status, source scope, dates), sort, page, discovery mode. Serializable for
  saved searches.
- `DiscoveryResults`: grouped books + entity hits, per-source outcomes
  (ok / failed / offline / unsupported / partial), merged `hasMore`, coverage
  notes. Never a bare concatenated list.
- `UnifiedDiscoveryRepository` injects the router, `EntitySearchRepository`,
  settings (enabled sources), and `NetworkMonitor`. It resolves the effective
  scope (enabled AND configured AND facet-intersected) once per query and uses
  the same resolution for text search, empty-query browse, entity pages, Home
  discovery, recommendations, update scans, and saved searches (design 7.1).
- A query scoped to a disabled source returns an explanation + "Manage sources"
  action; it never falls back to all (design 7.1).

### 2.2 Federation mechanics (assumption 7/8)

- Bounded concurrency: at most all enabled sources at once (typically <=4;
  a semaphore bounds it if the list grows), each call inside the caller's
  cancellable job. Stale queries cancel obsolete work; a paging request for
  one source never advances another's cursor (each source keeps its own page
  counter within the query session).
- Stable session: a query session id (text + focus + facets + sort + mode +
  scope) invalidates continuation state on any change.
- Merge: round-robin interleave of per-source pages, dedupe by workKey when
  known else `source:recordingId`, provenance preserved on every card (source
  badge already exists on cards).
- Partial state: "3 of 4 sources searched - Audiobookshelf unavailable" with
  retry; empty vs incomplete are distinct; all-failed is an error, not zero
  matches (design 7.3).
- Offline: cached discovery results are eligible and explicitly marked cached;
  stale availability is never labelled confirmed live.
- Privacy: private server item ids/tokens/metadata never leave for public
  providers; a personal-only scope never becomes an external bibliographic
  search without explicit scope expansion (design 7.3). The federated query
  text goes only to the enabled remote sources the user has.

### 2.3 Capability mapping and facet honesty

`SourceCapabilities` gains a facet-coverage map (native / local-postfilter /
unsupported per facet). Rules from design 5.3:

- Native filtering where the provider supports it (IA language/identity
  fields; ABS filter vocabulary; LibriVox genre vocabulary).
- Local post-filtering only where cached/returned metadata is reliable
  (narration type, duration ranges, listening status from local playback),
  with a concise coverage note where a source cannot enforce the facet.
- Unknown values are labelled and sort after known ones; nothing is invented.
- Strict filters never silently admit unverified records; "Include unknown"
  where appropriate.
- Sorts: relevance (query default), title, author, duration, recently
  available, release date where metadata supports it. No popularity or
  ratings; no false total counts for federated results.

### 2.4 Identity, mirrors, work grouping

- Provider-scoped identity stays the default; verified mirrors (existing
  LibriVox-mirror detection in the IA path) dedupe to one recording with
  multiple availability options.
- Work-level grouping only via trustworthy identity (enrichment workKey,
  ABS series ids). Same title/author alone never merges. Uncertain matches
  stay separate and never merge listening state.
- Playback offsets never transfer across recordings; saved keys keep exact
  recording + provider identity.

### 2.5 Availability tracking (tracked works)

- New table `tracked_works` (migration 8->9): scoped identity (workKey or a
  clearly scoped title/author identity), provenance, addedAt, lastCheckedAt.
- Recheck piggybacks the existing 12h `UpdateScanner` run: bounded (a cap on
  checks per run), opportunistic, only against enabled sources.
- A found eligible recording creates a deduplicated update event
  (reason AVAILABILITY_FOUND) under the existing notification rules and
  permissions; no historical flood (the existing baseline policy covers a
  source enabled mid-stream because emission is post-baseline only).
- Tracked works are never Home recommendation candidates, Recently Available
  entries, or playable Library books (design 5.4).

## 3. Data and settings changes

All settings changes are additive DataStore fields (no Room migration needed
for settings); two Room migrations appear where noted.

| Change | Phase | Notes |
|---|---|---|
| `AppSettings.enabledSources: List<String>` (empty = all implemented sources; ABS additionally requires absUrl) | U1 | Migration reads leniently; `preferredSource` stops being written; the key is kept but unused (legacy installs may hold any value) |
| Source management settings section (toggles, ABS status + configure, listening-languages link) | U1 | Replaces the "Default source" chips |
| Transitional scope resolution: single-source paths fall back to the first enabled source when their source is disabled | U1 | Removed when U2/U4 retire those paths |
| `SavedSearchQuery` += `discoveryMode` (AVAILABLE default), facet additions; `source` semantics: null = all enabled at run time, non-null = explicit scope intersected with enabled | U4 | Legacy JSON decodes via existing defaults; legacy saves stay available-only (design 8) |
| `tracked_works` table + DAO (migration 8->9) | U6 | Additive; migration test extends the 1->9 walk |
| Discovery session state (in-memory only) | U2 | No persistence; a fresh session on query change |

## 4. Phases

Each phase: branch -> implement -> full test suites -> release -> owner tests.
Sizes are relative effort, not calendar days.

### U1 - Source management and the scope model (size: S)

Tasks:
1. `enabledSources` setting + repository + fake; default-all semantics; ABS
   eligible only when configured.
2. Settings: replace "Default source" with "Audiobook sources" management per
   design 4.1 (name, short description, toggle, status; ABS sub-row with
   connection state + Configure; "Listening languages >" entry). No live
   probes on render.
3. Migration: first run after upgrade enables all shipped public sources;
   configured ABS enables; `preferredSource` value is ignored (design 4.3:
   "do not silently convert it into the only enabled provider"). Explicit
   opt-outs never existed for public sources, so none to preserve; legacy
   saved-search scopes are untouched here (U4).
4. Retire locale-driven routing: `resolveFeedSource` loses its AUTO/locale
   branches (transitional fallback: first enabled source); Search's initial
   source resolution and the dropdown list both honour enabled sources.
5. Zero-source state: single-source paths show a "Manage sources" notice
   instead of querying (full Discover CTA lands in U2).
6. DESIGN.md task list entry (the actual doc rewrite lands in U7).

Acceptance (design 9 rows): "New/upgrade installation", "Disable source"
(no new queries to a disabled source from the transitional paths), "ABS
enablement vs disconnect", "Migration" (credentials/data retained).

Tests: settings E2E (toggles persist; ABS entry state), migration unit test
(lenient legacy values), existing search/home suites updated for the
enabled-only dropdown, smoke script settings-flow text updated.

### U2 - Unified search federation + the Discover tab (size: L)

Tasks:
1. Domain models (2.1) + `UnifiedDiscoveryRepository` with the federation
   mechanics (2.2).
2. Discover tab replaces Search (route rename per assumption 14): landing =
   persistent search field + merged Recently Available lane (federated browse
   across enabled sources) + Explore Genres (reused vocabulary). No second
   Search tab. Keyboard does not auto-open; the search action focuses it.
3. Submitted query: All view with grouped entity sections (ABS fan-out +
   IA author hits per assumption 10), type tabs (All/Books/Authors/Series/
   Narrators/Genres) that narrow results, not providers; See-all pages a
   group; match-field highlighting where useful; exact-match ranking
   (an author query is not drowned in titles).
4. Facets v1: source multi-select (default all enabled, visible + resettable),
   language (default = preferred listening languages, All-languages override,
   unknown explicit). IA audio-type chips fold in (assumption 15).
5. Partial-failure banner ("N of M sources searched" + retry/status detail),
   empty vs incomplete distinction, all-failed error state, cached-label for
   offline results.
6. Saved-search save button migrates to Discover, capturing the effective
   query semantics (U4 persists the full shape).
7. Existing entry points retarget: saved-search rerun, Home See-all, Find
   Book, entity back-navigation all land on Discover with query/scroll state
   preserved; navigation state survives returning from detail.
8. Remove the mandatory source dropdown; provider-specific browse remains
   reachable through the source facet / entity pages (design 4.1).

Acceptance rows: "Main navigation", "Search without choosing provider"
(two providers in one list), "Entity search", "Source filter", "Relevance and
pagination" (no starvation, per-source cursors, stale-query cancellation),
"Source timeout/auth failure", "Offline", "All sources disabled" (Manage
sources CTA, no network query), "Default availability-first discovery"
(metadata-only works absent - they cannot appear before U5).

Tests: federation E2E with two MockWebServer providers (merge order, dedupe,
partial banner, all-failed error, stale cancel, per-source paging); Discover
navigation/state E2E; existing search suites retargeted; unit tests for scope
resolution and merge determinism.

### U3 - Filters, sorts, browse landing, autocomplete (size: M)

Tasks:
1. Filter sheet with active-filter chips, count/summary, Clear/Reset; facets
   per design 5.3 table as coverage allows: genre/subject (normalised common
   categories + raw provider tags retained), author/series/narrator entity
   selection, duration ranges (+unknown), narration (existing preference
   preserved), availability mode (wired in U5), listening status (recording
   semantics per 2.4; work-level only via verified workKey), dates (release /
   provider addition / original publication, never conflated).
2. Capability map per 2.3 with coverage notes; "Include unknown" where
   appropriate; no-result guidance (clear filters / expand languages / manage
   sources / retry) instead of dead ends.
3. Sorts per 2.3; A-Z/entity list sorts; unknown values labelled and placed
   after known.
4. Browse-by landing: Genres / Series / Authors / Narrators / Languages /
   Collections chips - each rendered only with a real browse path behind it
   (ABS: series, genres, narrators; LibriVox: verified genres; IA: identity
   fields; akniga: sections). Empty-query + chosen type enters a browse view,
   never an unbounded search request (design 5.2).
5. "Start a new series" lane (ABS when enabled) and "Explore more / curated
   collections" only when backed by real metadata (assumption 13).
6. Autocomplete v1: recent queries (local, clearable) per assumption 11.
7. Single Recently Available concept with clear date provenance; no
   resurrected overlapping lanes (design 5.1).

Acceptance rows: "Discover without typing", "Language and combined facets"
(OR within, AND across, unknown handling), "Series gap" (Find Book runs
unified search - full retarget completes in U6; partial here), accessibility
row (localised labels, TalkBack order, non-colour-only state, text scaling).

Tests: facet E2E (OR/AND semantics, coverage notes, strict-filter honesty),
sort E2E, browse-landing E2E per provider availability, autocomplete E2E.

### U4 - Saved searches v2 + Home/Updates integration (size: M)

Tasks:
1. `SavedSearchQuery` extension (discovery mode + facets + source semantics
   per section 3); legacy decode verified; legacy saves stay available-only.
2. Saved-search run/pin semantics: all-enabled saves resolve dynamically;
   explicit scopes intersect enablement and show disabled/unavailable sources
   with an edit path; pinning uses the same query (no second search path);
   old saves and pinned state preserved.
3. Home: Recently Available + recommendation candidates come from enabled
   sources (federated browse); the transitional fallback and `resolveFeedSource`
   are deleted. Continue Listening stays personal and source-independent
   (incl. disabled sources, per design 8). Shelf preferences unchanged.
4. UpdateScanner: skip disabled sources; baseline/digest policy unchanged
   (new-source enablement cannot flood: emission is post-baseline only).
5. ShelfList ("See all") generalised to the merged feed.

Acceptance rows: "Saved search", "Home discovery", "Disable source" (full),
"Migration" (saved queries retained), "Tracked availability" (scanner half,
U6 completes).

Tests: saved-search migration/persistence E2E, Home merged-feed E2E, scanner
scope E2E, pinned-shelf E2E.

### U5 - Expanded discovery (size: M)

Tasks:
1. `DiscoveryMode` (AVAILABLE default / EXPANDED) in query + session state;
   results-header toggle [Available audiobooks] [Expanded discovery];
   discoverable expand action in no-match/partial states; one action returns;
   never auto-expand, including on source failure; query/facets/context
   preserved across mode switches; strict filters never silently relaxed.
2. External bibliographic search: Open Library client (reused), title/author
   query construction, bounded results, caching with provenance, rate-limit
   respect. One-time disclosure dialog on first expanded use (per-query
   consent, confirmed). Privacy rules: personal-only scope never goes
   external without explicit scope expansion; no ABS ids/credentials/history
   leave; metadata failure preserves successful recording results with a
   partial-coverage message.
3. Metadata-only work page: reliable title/author/series position/publication
   details/provenance; Find audiobook / Check availability / Track actions;
   NO play/resume/download/copy/narrator/duration/progress unless a real
   recording supports them; verified match to an available work attaches to
   its recordings (workKey), uncertain matches stay separate and never merge
   listening state.
4. Availability semantics: Available / "No recording found in your enabled
   sources" / "Availability unknown - check incomplete" with retry; never a
   global "does not exist" claim; timeouts are not unavailability.
5. Saved searches store the mode; expanded saved searches label metadata-only
   results separately; pinned playable shelves exclude them.
6. Read-elsewhere-style explicit work marking stays separate from recording
   progress (existing work_states untouched).

Acceptance rows: "Explicit expanded discovery", "Metadata-only work actions",
"Availability uncertainty", "Expanded search privacy", "Expanded saved
search", "Default availability-first discovery" (full).

Tests: E2E against a mocked OL server (expand flow, disclosure once, scope
rules, mode persistence, shelf exclusion, privacy assertions on captured
requests), unit tests for mode/matching semantics.

### U6 - Availability tracking, entity aggregation, mirrors (size: M)

Tasks:
1. `tracked_works` (migration 8->9) + DAO + repository; Track/untrack/
   recheck actions on the metadata-only work page; bounded recheck inside the
   existing scanner run.
2. Deduplicated AVAILABILITY_FOUND update events in the existing feed under
   existing notification rules/permissions; no historical flood; recording
   progress never transfers to a tracked work.
3. Entity pages across enabled sources: aggregated page only on verified
   cross-provider identity; otherwise separate clearly labelled provider-
   scoped identities/results (design 6). Author pages expose available books
   + series; narrator pages their recordings; series pages ordered instalments
   with gaps (existing); genre pages filtered recordings; language pages
   eligible recordings. Back returns to query + scroll position.
4. Find Book retarget: runs unified search across enabled sources, offers
   expanded discovery when nothing is found; known-unavailable and
   next-available stay distinct in default mode.
5. Mirror dedupe: verified LV/IA mirrors shown once with availability options;
   a verified server copy links as an availability option via existing copy
   records; distinct narrations/translations/abridgements stay separate.
6. Work-level grouping where trustworthy (Time Machine example from design
   6): available recordings listed with language/narrator/duration/source;
   grouped cards show the count of KNOWN recordings; explicit recording
   choice when alternatives differ; provider priority: user's chosen
   recording > accessible local copy > transparent alternatives; a failed
   chosen source never silently switches narration.

Acceptance rows: "Cross-provider entity page", "Tracked availability",
"Mirror vs alternative narration" (saved key/position unchanged), "Series
gap" (full), "Metadata-only work actions" (track half).

Tests: tracking E2E (track/untrack/recheck/dedupe/no-flood), entity
aggregation E2E (verified vs ambiguous), mirror E2E, migration test extended
to the 1->9 walk.

### U7 - Acceptance pass, docs, release (size: S)

Tasks:
1. Walk the full design-9 matrix; record live-provider manual smoke checks
   separately from mock tests (extend the smoke script + manual register).
2. DESIGN.md rewrite: retire source-first search/routing/Home-discovery
   sections; document the unified catalogue, source management, availability
   semantics, and expanded discovery. IMPLEMENTATION_PLAN.md and
   docs/e2e-testing.md reconciled.
3. Full instrumented + unit suites; release APK smoke; release.

## 5. Test-strategy mapping (design 9 -> suites)

| Design 9 scenario | Suite(s) |
|---|---|
| New/upgrade installation; Migration | SettingsE2ETest, migration unit test, Migration2To3Test walk |
| Main navigation; All sources disabled | NavigationE2ETest, DiscoverE2ETest (new) |
| Search without choosing provider; Relevance and pagination; Source timeout/auth failure | UnifiedSearchE2ETest (new, two MockWebServer providers) |
| Discover without typing; Entity search; Source filter | DiscoverE2ETest, EntitySearchE2ETest |
| Disable source; ABS enablement vs disconnect | SettingsE2ETest, UpdatesE2ETest |
| Language and combined facets | FilterFacetsE2ETest (new) |
| Mirror vs alternative narration; Cross-provider entity page | EntityAggregationE2ETest (new) |
| Offline; Availability uncertainty | OfflineE2ETest (new or extended), UnifiedSearchE2ETest |
| Default availability-first; Explicit expanded discovery; Metadata-only work actions; Expanded search privacy; Expanded saved search | ExpandedDiscoveryE2ETest (new, mocked OL) |
| Tracked availability | AvailabilityTrackingE2ETest (new) |
| Saved search; Home discovery | SavedSearchesE2ETest, SavedSearchShelfE2ETest, HomeE2ETest |
| Series gap | SeriesAbsE2ETest, EntitySearchE2ETest |
| Privacy | request-capture assertions inside the new E2E suites |
| Accessibility | existing a11y rows + manual register additions |

## 6. Retirement list (source-first assumptions)

Code: `SourcePreference` resolution paths (resolveFeedSource, Search init
resolution, Settings chips), the mandatory source dropdown, locale-driven
source routing, preference-driven reload paths.
Tests updated intentionally: SearchE2ETest (dropdown/scope tests),
SettingsE2ETest (sourceSelectionPersists -> source toggles), HomeE2ETest
(feed source resolution), smoke script (settings flow texts).
Docs: DESIGN.md (U7), IMPLEMENTATION_PLAN.md progress notes.

## 7. Risks

1. **Federation latency**: akniga scraping and a slow ABS can dominate a
   merged query. Mitigation: bounded wait with per-source timeout, partial
   state, cached results marked; the merge never blocks on one source.
2. **Facet honesty**: providers cannot enforce all facets; silent admission
   would violate the design. Mitigation: capability map (2.3) + coverage
   notes + "Include unknown"; tests assert the notes appear.
3. **Merge determinism under progressive updates**: deferred (assumption 8);
   the bounded wait keeps ordering stable. If late sources become a UX
   complaint, refinement is additive.
4. **Saved-search compatibility**: legacy JSON must decode unchanged.
   Mitigation: defaults-only extension + a decode test against recorded
   legacy payloads.
5. **Privacy regressions**: expanded discovery is the only new external
   flow. Mitigation: scope rules in code (personal-only never external),
   request-capture assertions, one-time disclosure.
6. **Scope creep into player/downloads**: explicitly out (design 8); the
   plan touches no playback/download code paths.

## 8. Out of scope

- Multiple server/library profiles; central backend; paid metadata services.
- Local catalogue index / crawls (assumption 7 defers).
- Wikidata integration (assumption 12 defers).
- Entity-match autocomplete suggestions (assumption 11 defers).
- Wikimedia Commons provider (still deferred from the multilingual plan).