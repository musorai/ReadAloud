# libro.fm fixtures (L0, 2026-12-12)

Anonymous captures from `https://libro.fm/api/v10` (see
`scripts/librofm_capture.py`). All bodies pinned verbatim from the live API.
Entitlement captures (token, library, download-manifest) are **pending one
real account** (plan L0.4) and are captured separately, sanitised, by hand -
they are NOT in this directory yet.

## Pagination contract (pagination_probe.json + search_*.json)

- **Page size observed: 24** ("dune": 24 books / 38 total_pages; "love":
  24 / 367). Rev 1's "10" assumption is dead - the full-page heuristic is
  `count == 24 AND page < total_pages` (plan L1.6, design 8 corrected).
- **1-based, with 0 clamped to 1**: `page=0` answers 200 with the page-1
  content (same ISBN list; `page` field echoes 1). The app converts its
  zero-based query page as `apiPage = query.page + 1`, so it never sends 0.
- **Out-of-range is honest-empty**: `page=43` of 38 -> 200, empty
  `audiobooks`, `page` field echoes 43, `total_pages` preserved (38).
- **Empty query**: 200, empty list, `total_pages: 0`,
  `sort_filter_content.unfiltered_count/filtered_count` present.
- `total_pages` is per-query and stable across consecutive fetches.

## Corpus decision (corpus_study.json, 30 books)

- **`sample_url` present 29/30.** Card-level default: **all-available**
  (the two-state model's "available" side). Rationale: cards carry no
  `sample_url` field, so per-book classification is impossible; the
  1-book minority renders honestly at the detail level (no sample row,
  buy row only); expanded-discovery routing for this minority is
  disproportionate (it would require `DiscoveryQuery.mode` propagation +
  a source-backed-Book route - plan task L1.9 stays N/A unless this
  decision is revisited).
- **`requires_drm=true`: 0/30 observed** (targeted probes too). The field
  exists (`false` on the samples). Defensive handling per design 3
  (link-out-only, no inline audio) is unit-tested with code-constructed
  shapes - **no synthetic fixture file** (the Yandex R10 convention).
- **`ai_narrated=true`: 0/30 observed** (field exists, `false` on samples;
  targeted searches found no example). Detail-path SYNTHETIC mapping is
  unit-tested with constructed shapes.
- **`audio_language`: `["eng"]` only** -> the mapper normalises
  "eng" -> "en" through `LanguageTags`; the map grows with the corpus.
- **`tracks_updated_at` stable 5/5** across immediate re-fetches ->
  staleness derivation (design 3) is viable as written.
- Search cards carry no language/`ai_narrated`/`sample_url` (re-confirmed).

## Deep link (deeplink_probe.json)

- **Browser UA: 200 `text/html`; app UA: 403.** The product page is
  browser-only - the buy row opens an Intent/browser and **the app's HTTP
  client never fetches it** (the bot-gate contract, same family as
  botgate_homepage_403.txt).

## Transport fixtures

- `cover_headers.txt` - covers.libro.fm 200 image/jpeg, Coil-safe.
- `sample_range_headers.txt` - samples.libro.fm 206 with
  `accept-ranges: bytes` on `Range: bytes=0-1023` - ExoPlayer-streamable.
- `botgate_homepage_403.txt` - the website bot-gate shape (app UA -> 403
  HTML): the `LibroFmForbiddenException` detector fixture.
- `budgets.json` - cold search 1153 ms, warm search 975 ms, details
  962 ms, manifest-anon-401 703 ms; per-book latencies in
  corpus_study.json. Download-job budget pending L0.4. Request counts:
  search = 1, details = 1, manifest = 1.

## Pending (L0.4, one real account)

Token shape/lifetime, stale-token shape, `library` payload, full
`download-manifest` (`expires_at`, CDN host, Range/ETag on CDN,
per-track durations in v10, parts<->tracks ZIP evidence), official-app
online-mode capture, new-releases playlist id, wishlist/`sync_library`
payloads, revocation API observation, download-job budget.
