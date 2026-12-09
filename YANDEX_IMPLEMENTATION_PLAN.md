# Yandex Books Provider - Implementation Plan

**Date:** 9 December 2026 (rev 2 after independent plan review, same day)
**Design:** `YANDEX_PROVIDER_DESIGN.md` (rev 2, 9 December 2026)
**Investigation:** `YANDEX_INVESTIGATION.md` (2026-12-07; API findings verified live,
anonymous)
**Status:** rev 2 - incorporates all 19 findings from the independent review
(Kimi K3.1 Pro, verdict REQUEST_CHANGES; findings referenced below as R1-R19 in
review order). Five blockers R1-R5, eight majors R6-R14, six minors R15-R19.
**Branch pattern:** single branch `feat/yandex-books` with per-phase commits
(Y0-Y4); a single release at the end (owner decision pattern from the Knigavuhe
and unified-catalogue work)

## 0. Confirmed decisions and verified research

### Confirmed by the owner (2026-12-09)

- **Access model:** tiered (design section 2) - anonymous discovery, the
  service's own free listening windows inline, full playback for entitled
  (signed-in) users.
- **Decision 6.3 FLIPPED (R1):** copy-to-server is allowed for **entitled
  content only** - a signed-in user's fully-playable books may be copied to
  their own ABS server; anonymous and free-window content is never
  copy-eligible. Copying to one's own server is personal use, not
  redistribution, but the gate is required because nothing today consults a
  capability flag (see Codebase fit) and a server copy is entitlement-blind.
  Enforced at four layers (Y2.4); the eligibility manifest gains an entry
  (Y4.5).
- **Boundary honesty is a product rule, not a defence:** the app renders the
  service's own entitlement boundaries (`availability` / `duration.preview` /
  signed JWT scope) and never probes, retries-into, or otherwise extends them.
  A locked chapter is a designed state (paywall row), never a generic error.
- **Boundary enforcement is explicit, not implied (R3):** the current player
  clips only for akniga (`PlaybackService` gates on `AKNINGA`), and the
  download worker persists the whole HTTP response - `durationMs` metadata
  alone does NOT stop playback or downloads at the preview boundary. Y0.8
  measures whether partial-track media naturally ends at `duration.preview`;
  regardless of the answer, Y2 adds playback clipping for Yandex partial
  chapters and downloads are restricted to fully-available chapters (a
  partial chapter is stream-only; this removes the bounded-download problem
  entirely).

### Verified live (recorded in the investigation; the fixture baseline)

- Anonymous REST metadata + playlists on `api.bookmate.yandex.net/api/v5`
  (HTTP 200, no challenge). Covers on `api.bookmate.ru` verified Coil-safe.
- GraphQL search/showcase on `api-gateway.bookmate.yandex.net` and the site
  proxy work anonymously **only with byte-identical whitelisted query texts**
  (`Whitelist: query not found` otherwise). Legacy host `reader.bookmate.com`
  is Cloudflare-challenge-gated - never used; host pinning is a design rule.
- Anonymous playback exists and is the free window: four distinct shapes
  verified (full first track; first N tracks then partial; single partial
  track; fully-available book). Audio = per-track signed URLs on
  `audio.bookmate.ru`; the `offline.*_bit_rate.url` `.m3u8`→`.m4a` transform
  served the full progressive file with Range/206 (sampled once; Y0.2 must
  sample 20 books before the player path is trusted).
- **Entitlement-boundary shapes (R10 correction):** the Books-side verified
  shapes are `401 not_authenticated` (profile/library under no session) and
  **404 on locked variant playlists**. The `403 track-download-info-error /
  no-rights` shape quoted in rev 1 belongs to the Yandex Music API
  (`YANDEX_MUSIC_INVESTIGATION.md`), not Books - it is removed from the
  fixture list; a Books 403 fixture is captured only if observed live (Y0.3),
  and any synthetic 403 fixture is labelled defensive coverage.
- Entitled playback shape is UNVERIFIED (needs one real Книги session -
  Y0.3, the plan's only hard external dependency; needed again at release
  Y4.3, R13).

### Codebase fit (verified against the code; R15/R4/R1/R6/R3/R8 corrections)

- Compile-time safety net: `BookRepositoryRouter` and `SourceCapabilityRegistry`
  are exhaustive `when`s. **The labelRes sites are ALREADY exhaustive** (R15:
  the Knigavuhe finding-4 fix landed - `SearchScreen.sourceLabelRes`'s KDoc
  documents it; same for `FollowingScreen.labelRes` and
  `SavedSearchesScreen.labelRes`): a new BookSource BREAKS compilation in all
  three. Y1.1 therefore only ADDS branches. The remaining compiler-uncovered
  sites are: the hardcoded Settings rows, `EntitySearchRepositoryImpl.
  genreSuggestions` (`else -> emptyList()` - a forgotten branch silently
  reports no genres), and `DetailErrorKind` (new kinds are additive; the
  `else -> generic` branch would silently swallow the Yandex error kind -
  Y1.9 makes it explicit).
- No Room migration: sources persist as strings; `BookSource.fromStored` is
  lenient. Rollback reality (Knigavuhe finding-6 pattern): an old client
  relabels Yandex books/chapters to LIBRIVOX; documented, not fixed.
- Opt-in enablement needs `DiscoveryScope.OPT_IN_SOURCES` + the settings
  toggle-collapse fix (collapse to empty only when the new list equals the
  non-opt-in eligible set; the pre-existing empty-list quirk must not
  regress).
- **`SecureSecretStore` is a single-slot ABS store (R4):** its key is the ABS
  password (`abs_password`); `saveSecret`/`readSecret`/`deleteSecret` operate
  on that one slot. Storing the Yandex token "via SecureSecretStore" would
  overwrite the ABS credential and sign-out would delete it. Y2.1 introduces
  namespaced secrets (keyed store) without migrating the ABS key.
- **Copy is ungated today (R1):** the detail button's condition is a hardcoded
  `source != ABS_SERVER && serverConfigured`; remembered SERVER/BOTH
  destinations reach `enqueueCopy` without a source eligibility check; and
  `AbsCopyWorker` stages audio by reusing device downloads **or fetching
  chapter URLs over the network** (`fetchToFile`, line 110) - so an ungated
  Yandex copy genuinely downloads Yandex audio and uploads it to the server.
  Entitled-only gating must therefore land at four layers (Y2.4).
- **The download worker hardcodes `.mp3`** (`File(dir, "$chapterId.mp3")`,
  R6): Yandex chapters are AAC/`.m4a` - the extension must be derived from
  the source/URL.
- **The player clips only for akniga** (R3): `PlaybackService` builds
  `ClippingConfiguration` under `chapter.bookSource == AKNINGA`. The Yandex
  partial-boundary clip is a new branch (Y2.6), never a `durationMs` display
  trick.
- Search pagination: the federation sets `fullPage` when a page returns
  `size >= pageSize` (R8) - a full 20-result Yandex page would advertise a
  second page that the single-page repository cannot fill. Y1.6 truncates
  page 0 to `pageSize-1` (documented, fixture-tested) until Y0.5 settles
  cursor semantics.
- Expanded discovery is built around Open Library `MetadataWork` items, not
  source-backed `Book`s (R5): routing Yandex metadata-only books into it is
  a real task (Y3.4), not a free ride on existing behaviour.
- Credential storage exists (`SecureSecretStore`/`SecretCipher`,
  AndroidKeyStore-backed) but has no WebView capture flow - Y2.1 introduces
  the first one; the pattern is verified at the redirect-fixture seam.
- `media3-exoplayer-hls` is NOT a dependency; the progressive `.m4a` path
  keeps it that way. If Y0.2 selects the HLS fallback, Y1/Y2 grow explicit
  addenda (R9): an HLS download path (segment staging or honest
  stream-only-for-Yandex degradation) - never an `.m3u8` manifest saved as
  audio.
- Chapter ids: `"{bookId}-t{trackUuid}"` (Knigavuhe namespacing pattern;
  track uuids are globally unique).
- Search cache keys already carry the source prefix - no cross-source cache
  collisions.

## 1. Scope and non-goals

**In scope:** the provider end to end (opt-in source, anonymous discovery,
card-level availability mapping, free-window playback with the boundary UI,
entitled playback + downloads, entitled-only copy-to-server, auth surface),
discovery integration (federation, facets, entity pages, Home lanes, saved
searches), fixtures, E2E, live smoke.

**Non-goals (design section 10):** copy of non-entitled content; ratings/
reviews UI; progress sync to Yandex; text books/comics/serials; search
pagination beyond page 1 (cursor plumbed but unexercised until Y0.5 says
otherwise); LitRes; any change to existing provider behaviour; any new
standalone screen.

## 2. Phases

### Y0 - Fixtures and live verification spike (size: M)

Record fixtures and answer the design's open questions before repository
code exists. Findings land in the design's open-questions list, answered or
**explicitly recorded as N/A/unresolved with a reason** (R16 - the section is
not claimed "closed"). Every fixture is sanitized (R-review note): no real
tokens, cookies, account ids, or live signed JWT URLs are committed.

1. **Anonymous fixtures:** audiobook metadata + playlists for books covering
   all four entitlement shapes; one GraphQL search response
   (`types:["AUDIOBOOK"]`); one showcase (`MainShowcaseChildren` + one genre
   child via `Showcase($uuid)`); 401 profile response; a locked-variant 404;
   one Cloudflare-challenge page (legacy host, captured once as the detector
   fixture). A Books 403 fixture only if observed live (R10).
2. **`.m4a` transform sample (20 books):** status, bytes served, duration
   served vs `duration.seconds` for full and partial shapes. PASS → the
   progressive path ships. FAIL → the HLS fallback enters Y1 with the R9
   addenda (streaming + download-path decision + re-sizing).
3. **Entitled-session spike (owner's Книги subscription, once here):** token
   captured via the real OAuth flow (manual browser first; the WebView
   redirect shape recorded for Y2.1); verify `Auth-Token` alone unlocks
   entitled playlists; record signed-URL TTL/staleness (re-fetch cadence;
   stale-URL response); **capture redirect behaviour** (does the API or any
   audio host 302 cross-host? R11); sanitized entitled fixtures for Y2.
4. **Token durability:** reuse observed across the phase; the stale-token
   response shape per endpoint. Recorded as observed - full lifetime/refresh
   semantics stay open if not observable (R16).
5. **Search cursor semantics AND sort/order parameters** (R16): page 2 via
   the returned cursor; attempt documented sort params; record page size.
6. **New-releases showcase:** pin the child uuid; verify the whitelisted
   query returns it anonymously. Fallback if unresolvable: honest empty page.
7. **Person-books live check:** `GET /authors/{uuid}/books?role=author|narrator`
   against two sampled uuids (gates Y1.7's capability declarations).
8. **Boundary-semantics sweep (incl. the R3 verdict):** the `availability`
   enum across the 20-book sample; **whether partial-track media naturally
   ends at `duration.preview`** (streamed-head + tail-byte check on the
   transformed `.m4a`); `preview.enabled=false` correlation with
   first-track-only. The verdict is recorded as a design addendum and drives
   Y2.6's clipping test expectations.
9. **Budget inputs (R12):** a low-rate, stop-on-first-block WAF probe (NOT a
   30-second load) **plus cold/warm request-count and latency measurements**
   for search and details paths (count: 1 GraphQL per search page; metadata +
   playlist per detail; cache hits on warm). These concrete numbers are what
   Y4.2 asserts.
10. **Card-level discriminator study (R5):** do search snippets carry any
    playability signal (`can_be_listened`? `subscriptionLevels`? nothing)?
    Corpus of 20 books with ground-truth playlists; measure how many books
    are locked-only (no free window at all). Verdict selects one of two
    pre-designed card rules (Y1.6):
    - **Branch A** - a reliable snippet field exists: cards carry the true
      tier from search time.
    - **Branch B** - snippets carry nothing: ordinary-lane cards default to
      the preview badge, justified by the measured locked-only rate (if the
      rate is low, the detail-time correction is honest enough; if high,
      Yandex cards default to metadata-only in ordinary lanes and only
      playlist-validated books enter ordinary discovery), with the
      approximation documented in DESIGN.md.
11. **Entity/genre/series listing captures (R7):** `Showcase(genre-child)`
    item shape (genre lanes are showcases, not text search); whether any
    series-membership listing endpoint exists (probe REST paths; expected
    answer: none - `series_list` is identity + next link only); the topic
    vocabulary for the static genre list. Also the **web-player DevTools
    runtime check** as the re-pinning recovery reference (R16).
    `popular_searches` and reviews-slimming are recorded N/A with reasons
    (R16).

Acceptance: fixtures committed with structure comments; Y0 findings appended
to the design's open-questions section (answered or N/A-with-reason); a
**per-task gate table** recorded (which Y1/Y2 tasks gate on which Y0 items -
R13); the player-path decision (progressive vs HLS) and the card-rule branch
(A/B) recorded.

### Y1 - Provider foundation: anonymous tier (size: L)

1. `BookSource.YANDEX_BOOKS` appended AFTER `KNIGAVUHE` + the compile-broken
   `when`s (router, capability registry, and the three already-exhaustive
   labelRes `when`s - just add branches, R15) + the genuinely uncovered
   sites: settings toggle row (below Knigavuhe, `settings.sourceToggle.
   YANDEX_BOOKS` tag), `EntitySearchRepositoryImpl.genreSuggestions`
   explicit placeholder branch (Y3 fills it), `DetailErrorKind` + the
   `BookDetailScreen` mapping made explicit (no silent `else -> generic`).
   Tests: the label resolves in facet dialog, failure banner and
   available-recordings rows.
2. Opt-in eligibility: `DiscoveryScope.OPT_IN_SOURCES` gains `YANDEX_BOOKS`;
   toggle-collapse fix + empty-list quirk non-regression
   (`DiscoveryScopeTest` amendments in-task; `DiscoveryFederationTest` stays
   green). SettingsE2E round-trips: enable from default, disable,
   partial-list cases.
3. `YandexHttpClient`: shared OkHttp (Knigavuhe pattern, **no global serial
   mutex**), Yandex API host pinning, bounded retries with backoff on
   429/5xx, typed exceptions (`YandexUnavailableException`,
   `YandexUnauthorizedException`, `YandexEntitlementException`);
   Cloudflare-challenge detector on response bodies → unavailable (never
   retried into). **Redirect-safe credential attachment lands here as
   plumbing (R11):** a network interceptor that strips `Auth-Token` (and
   later cookies) on any cross-host redirect, with fixture 302 tests proving
   the header never reaches `audio.bookmate.ru` or an unrelated host - the
   token itself arrives in Y2, the safety mechanism does not wait for it.
4. `YandexGraphQlClient`: persisted query constants byte-identical to the
   Y0 captures; a unit test asserts constant == fixture (**framed honestly
   as a local-drift guard only, R17** - it detects accidental reformatting,
   not remote whitelist changes; remote re-pinning is detected at runtime by
   the per-source FAILED outcome and by the Y4.3 live search, with the SSR
   HTML as the documented recovery source). GraphQL `errors` at HTTP 200 →
   honest FAILED outcome, never a crash.
5. `YandexApi` REST DTOs + calls: audiobook metadata, playlists, person-books
   (per Y0.7), profile/library (401 shape until Y2).
6. `YandexBookRepository`:
   - **Full design-section-6 mapping in code, not just research (R6):**
     `audioUrl` = `offline.max_bit_rate.url` with `.m3u8`→`.m4a` and the
     `min_bit_rate` fallback; `annotation` cleanup; `duration`×1000;
     `publication_date`×1000; `share_link`→`url`;
     `series_list[0]`→`seriesName`/`seriesId`/`seriesPosition`;
     topics→genres; narrators joined; `language="ru"`. Fixture assertions for
     every mapped field.
   - `search`: persisted Search query, **single page, page 0 truncated to
     `pageSize-1`** so the federation's `fullPage` heuristic never advertises
     a fabricated second page (R8; exact-20 fixture test proves no second
     page is offered; the 20th result's loss is documented and revisited
     when Y0.5 yields cursor semantics). **Card-level availability per the
     Y0.10 branch (A or B)** with the chosen rule in code and its corpus
     justification in the KDoc.
   - `getBookDetails`: metadata + playlist; chapter mapping
     (`{bookId}-t{trackUuid}`, position, durationMs); **tier computation and
     the chapter-eligibility contract (R2)**: `Chapter` gains `locked` and
     `fullDurationMs` (original track length; `durationMs` stays the
     PLAYABLE length - capped at `preview` for partial chapters); partial
     chapters are stream-only (never download-eligible); entitlement state
     is computed per detail load and carried in the detail UI state,
     **never persisted as truth** (signed URLs and entitlements rotate).
   - Chapter URLs session-fresh (re-fetch per detail load;
     `ChapterDao.updateAudioUrl` refresh).
   - `getNewReleases`: showcase per Y0.6, else the honest empty page.
   - Cached search/detail reuse within TTL; malformed payloads degrade to
     the unavailability ladder.
7. Capabilities from verified behaviour: `supportsLanguageFilter=false`;
   `supportsSeries=true`; author/narrator browse TRUE **only after Y0.7
   passes**, else false with a Y3 revisit; `supportsGenreBrowse=true`
   (topics/showcases); `supportsEntitySearch=false` until Y3; **`supportsDownload=true`
   for fully-available chapters only** (partial = stream-only, R3);
   `supportsCopyToServer=true` with the entitled-only runtime gate (design
   section 7 - the static flag enforces nothing, R1); licenseNote per design
   section 9.
8. Covers: **hermetic** recorded-image loader test here (R14); the real-host
   Coil check moves to the Y4.3 live register.
9. Degradation ladder: `DetailErrorKind.YANDEX_BOOKS_UNAVAILABLE` +
   `detail_error_yandex` strings (both locales) + cached-`share_link` browser
   fallback - **with tests**: malformed/challenge fixtures drive the
   ViewModel to the Yandex error kind and prove the fallback renders
   (R14); the tier boundary states are not error-ladder states (Y2.4).
10. Privacy assertion: captured requests carry only the query text and
    endpoint URLs; the token header is absent on anonymous paths **including
    across redirects** (Y1.3's 302 fixtures) (R11).

Acceptance: design section 11 rows for enabling/disabling, search, privacy;
card-availability rule implemented per the Y0.10 branch. All existing suites
stay green (opt-in source).

Tests: DTO/repository unit tests on fixtures (mapping incl. all four
entitlement shapes, tier computation, partial capping, locked-row
non-playability, `.m4a` transform + fallback, chapter id namespacing, URL
freshness, truncation/exact-20); persisted-query local-drift test; GraphQL
errors→FAILED; DiscoveryScopeTest + SettingsE2ETest opt-in round-trips;
label-resolution tests; malformed/challenge ladder tests; privacy capture
incl. cross-host redirect.

### Y2 - Entitlement and auth: the tiered surface (size: L)

Prerequisite: Y0.3 outcome recorded (Auth-Token vs cookie branch).

1. **Namespaced secret storage (R4):** `SecureSecretStore` gains keyed
   operations (`saveSecret(key, value)` etc.) with the ABS password keeping
   its existing key and call sites (no destructive migration); the Yandex
   token lives under its own key. Tests: ABS and Yandex credentials coexist,
   independent sign-out, key material never leaves the Keystore path.
2. `YandexAuthManager`: in-app WebView sign-in (Bookmate OAuth client,
   implicit flow); capture the `access_token` redirect against a
   hard-coded redirect allow-list; store via the keyed store; session state
   (signedOut / signedIn / expired); sign-out clears the secret. Tested at
   the redirect-fixture seam; the live WebView is smoke-verified in Y4.
   **Cookie-branch addendum (R9):** if Y0.3 selected cookies instead of
   `Auth-Token`, this task grows: scoped cookie jar for the audio host,
   playback/download/copy attachment, sign-out clears stored AND WebView
   cookies, privacy tests distinguish cookies from the header branch - and
   Y2 is re-sized before implementation.
3. Entitled repository behaviour: token-attached playlists; `entitled=true`
   when every track is fully available; entitled chapters are download- and
   copy-eligible; 401 mid-session → session-expired state (never a crash,
   never silent re-login).
4. Tier UI (design section 3 contract, R2):
   - Detail: tier badge; locked rows with lock affordance showing
     `fullDurationMs`; the paywall row (sign-in / session-expired /
     open-in-Yandex deep link); **Copy enabled only for entitled books**
     (R1-flip) - hidden/disabled with the stated reason otherwise.
   - Player: queue built from playable chapters only; ends cleanly at the
     boundary with the paywall row; **resume at a newly-locked position**
     stops at the previous chapter's end (progress rows for locked chapters
     never enqueue).
   - **Downloads (R19 retarget):** enforcement at the EXISTING entry points
     (detail chapter rows, download-all); no per-chapter Downloads-screen UI
     is added; aggregate counts on the Downloads screen exclude locked rows
     so the downloadable total stays honest.
   - **Copy gating at four layers (R1):** detail button (entitlement-aware),
     destination resolver (remembered SERVER/BOTH never routes non-entitled
     Yandex books to the server), `enqueueCopy` assert, worker assert with
     fresh entitlement data.
5. Settings account section (ABS section precedent): sign-in/out, state.
   Strings both locales (`settings_yandex_*`).
6. **Worker + playback enforcement (R2/R3/R6):** `ChapterDownloadWorker`
   gains the YANDEX branch beside KNIGAVUHE's: 4xx → one
   `refreshChapterUrls` (playlist re-fetch) → re-enqueue
   (`rotation-refreshed` flag) → fail; locked/partial chapters refused at
   enqueue and asserted in the worker; `chainNext` stops at the boundary;
   **file extension derived per source/URL** (`.m4a` for Yandex - the
   `.mp3` hardcode is parameterized, existing sources unchanged);
   `PlaybackService` clips Yandex partial chapters to `durationMs`
   (generalized ClippingConfiguration branch - mandatory regardless of the
   Y0.8 verdict; the test fixture uses media longer than `durationMs` so the
   clip is proven, not assumed).

Acceptance: design section 3 tier rendering; the four-layer copy gate;
boundary states as designed states, not errors.

Tests: auth-manager fixture tests (capture, allow-list, store, expire,
sign-out, **keyed-store coexistence with ABS**); host-scoping incl.
cross-host 302 never carrying the token (or cookies, in the cookie branch);
tier→UI mapping (badge, locks, paywall states, queue truncation,
resume-at-locked); worker rotation + entitlement-refusal + `.m4a` extension
tests; clipping test proving playback stops at `durationMs` with longer
media; four-layer copy tests: entitled copy succeeds (mocked ABS), anonymous
copy refused at every layer, remembered SERVER/BOTH on an anonymous Yandex
book resolves to device-only or is refused with the reason.

### Y3 - Discovery integration (size: M)

1. Entity support (R7): `YandexEntityHandler` beside
   `KnigavuheEntityHandler`; **explicit Yandex dispatch in
   `EntitySearchRepositoryImpl` lands in the same commit as (or before) the
   `supportsEntitySearch` flip** - without it the federation would run the
   ABS code path (the Knigavuhe finding-7 rule). Author/narrator pages via
   the person-books role endpoint (Y0.7). **Genre routing is showcase-based,
   not text search (R7):** the repository's genre-mode query executes the
   whitelisted `Showcase(genre-child uuid)` query; `genreSuggestions` gains
   its real branch (Y1's placeholder replaced). **Series entities:** refs
   from search results carry uuid identities; `booksFor(SERIES)` ships ONLY
   if Y0.11 verified a listing endpoint - otherwise series refs deep-link
   out and the limitation is documented (never manufactured from
   `series_list`, which is identity + next-part only).
2. Genre vocabulary: static `CatalogGenres` list from the topic/showcase
   captures (Y0.11), with the slug→showcase-uuid map; slug disjointness with
   existing sources verified in fixtures (the chip-union dedupe collision
   lesson).
3. Home lanes and saved searches: federated paths pick up Yandex books; the
   source facet and scoped saved searches ride Y1's label work;
   scoped-while-disabled shows the existing scopeNote explanation.
4. **Expanded-discovery path for source-backed metadata-only books (R5):**
   verify whether `ExpandedDiscovery` accepts a non-OpenLibrary `Book`;
   extend the model/route if OL-only, with fixtures; locked-only Yandex
   books reach expanded mode per the Y0.10 branch rule.
5. SeriesCrossResolver: **untouched** - Yandex series are native
   single-source; no cross-provider matching branch (design section 9's
   resolver row).

Acceptance: design section 11 discovery rows; filters-honesty row.

Tests: entity E2E on fixtures (persons/series/topics refs, author/narrator
pages via role endpoint, genre lanes via showcase queries, series link-out
if unverified); genre routing unit tests (slug→showcase map, static
vocabulary, disjointness); saved-search scope E2E; ABS/Knigavuhe dispatch
regression; expanded-discovery fixtures for the four card states
(signed-out/signed-in/partial/locked-only per the Y0.10 branch).

### Y4 - Reliability, verification, release (size: M)

1. Failure isolation: whitelist-rejection and challenge detection surface as
   per-source outcomes; malformed DTOs degrade (malformed-fixture tests);
   other providers never suppressed.
2. Request-budget discipline: a test asserting the CONCRETE numbers measured
   in Y0.9 (cold/warm request counts and latencies for search + details;
   R12 - the numbers exist before the test is written).
3. Live verification register (owner entitled session required AGAIN here -
   R13; recapture if expired): anonymous search; free-window playback +
   seeking + resume + boundary stop; paywall deep link; sign-in → entitled
   playback → chapter download → rotation refresh on a stale URL; entitled
   copy to a real ABS server; **real-host cover load** (R14); one Cyrillic
   search. Limitations recorded in DESIGN.md.
4. E2E suite: the design-11 rows plus rollback leniency as it actually is
   (old client relabels YANDEX_BOOKS rows to LIBRIVOX) - documented
   behaviour, not fixed.
5. Docs and packaging (R18): DESIGN.md provider section; docs/e2e-testing.md
   matrix rows stating what is actually verifiable; the design's
   open-questions section closed per the Y0 acceptance rule; **R8/ProGuard
   rules for the Yandex DTOs (or verified coverage by the existing
   package-specific keeps) + a minified-APK smoke of search and details**;
   **a both-locale checklist covering EVERY new user-facing string**
   (labels, tier badge, lock, paywall, sign-in, copy-disabled reason,
   errors - not only `detail_error_yandex`/`settings_yandex_*`); **release
   notes**; the eligibility-manifest entitled-copy entry (decision 6.3).
6. Release: full suites, version bump, release APK, smoke script (opt-in
   source flow + sign-in flow + entitled copy), single release at the end.

## 3. Test-strategy mapping (design section 11 → suites)

| Design row | Suite(s) |
|---|---|
| K0 fixture phase | Y0 fixtures + open-questions answers (answered or N/A-with-reason) |
| Mapper/DTO/tier tests | Yandex repository unit tests on fixtures (all four shapes, partial capping, locked rows, `.m4a` transform + fallback) |
| Persisted-query byte identity | Y1 local-drift test (framed per R17; runtime FAILED + Y4 live search detect remote re-pinning) |
| Opt-in enablement semantics | DiscoveryScopeTest amendments, SettingsE2ETest round-trips (Y1.2) |
| Card-level availability (4 states) | Y1.6 branch rule tests + Y3.4 expanded-discovery fixtures + E2E |
| Tier UI contract (badge/locks/paywall/queue truncation/resume-at-locked) | Y2.4 UI mapping tests + E2E (mocked sign-in seam) |
| Boundary enforcement (clipping, stream-only partials, chainNext stop) | Y2.6 clipping test (media longer than durationMs), worker refusal tests |
| Auth capture/scoping | Y2 fixture tests + cross-host 302 capture tests (R11); keyed-store ABS coexistence (R4) |
| Copy gate (four layers, entitled-only) | Y2 four-layer tests: entitled success (mocked ABS), anonymous refusal at every layer, remembered-destination resolution |
| Worker rotation + entitlement gate + `.m4a` extension | Y2 worker branch tests (Knigavuhe finding-17 pattern) |
| Federation isolation (whitelist/challenge → FAILED) | Y4 malformed-fixture + per-source outcome tests; Y1.9 ladder tests asserting the Yandex error kind + fallback rendering (R14) |
| Discovery integration (entities, genres, lanes, saved searches, expanded) | Y3 entity/genre/scope suites + expanded fixtures + ABS/Knigavuhe regression |
| Playback/download regression | Existing player/download suites + Y4 live register (incl. real-host cover, R14) |
| Privacy: token scoping, redirects, no private data out | Y1.10 + Y2 capture tests incl. 302 cross-host |
| Packaging (R8 rules, minified smoke, strings, release notes) | Y4.5 |
| Rollback leniency | Y4.4 E2E (documented behaviour) |

## 4. Risks and mitigations

- **Y0.3 external dependency (the only hard one) - needed twice (R13):**
  entitled verification at Y0.3 AND the Y4.3 release register. Y0.1/Y0.2
  unblock Y1 except its explicitly gated tasks (Y1.7 capabilities on Y0.7;
  new-releases shape on Y0.6; card rule on Y0.10; boundary clip expectations
  on Y0.8) - the gate table from Y0's acceptance is the source of truth.
- **Partial-media boundary (R3):** if served media outlives `duration.preview`,
  display metadata alone would let listeners hear past the window. Mitigation:
  the unconditional Y2.6 clip + stream-only partial chapters + the Y0.8
  verdict recorded in the design; the clipping test uses longer-than-capped
  media so the enforcement is proven, not assumed.
- **Persisted-query re-pinning mid-project:** the byte-identity test guards
  local drift only (R17); remote changes surface as runtime FAILED outcomes
  and the Y4 live search; the SSR HTML is the recovery source; degradation
  never crashes.
- **Signed-URL TTL shorter than a session:** per-detail-load refresh, the
  worker refresh-once ladder; mid-session rotation on very long books
  acknowledged (akniga/Knigavuhe share the exposure).
- **WebView sign-in fragility** (anti-bot, redirect drift): fixture-tested at
  the seam; live WebView smoke-only; capture failure degrades to "sign-in
  unavailable" honestly.
- **Secret-store collision (R4):** namespaced keys land before the first
  token is stored; ABS credentials regression-tested.
- **Fallback branches resize the plan (R9/nonblocking note):** HLS-selected
  → download-path decision + Y1/Y2 addenda + re-sizing; cookies-selected →
  audio-host scoping + sign-out + privacy addenda + re-sizing. Neither is
  absorbed silently.
- **Boundary UX regressions:** locked chapters never enqueueable, queueable
  or copyable - enforced in the repository (tier), the UI (lock affordance,
  four-layer copy gate), and the worker (assert + chainNext stop), tested at
  all layers.
- **Catalogue drift:** DTO fixtures pin observed shapes; unknown fields are
  ignored; malformed responses degrade, never crash (design 13).
- **Rollback:** old clients relabel YANDEX_BOOKS rows to LIBRIVOX via lenient
  `fromStored` - documented behaviour, tested in Y4.4.
