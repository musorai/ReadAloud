# Yandex Books fixtures (Y0, captured 2026-12-08/09)

All captured anonymously against `api.bookmate.yandex.net/api/v5` unless noted.
Filenames are lowercased uuids. These fixtures pin the observed payload shapes;
the unit tests run against them, never against the live API.

## Entitlement shapes (metadata + playlist per book)

| Files | Shape |
|---|---|
| `meta_vtvt8gzc.json` / `playlist_vtvt8gzc.json` | Full-first-track: track 1 `available` (served FULL 1914s despite `preview: 300`), tracks 2+ `unavailable` (variant playlists 404) |
| `meta_ifc2hpy6.json` / `playlist_ifc2hpy6.json` | Multi-track window: tracks 1-2 full, track 3 `partial-available` (2600s of 2939s) |
| `meta_bo20pxbv.json` / `playlist_bo20pxbv.json` | Single partial track (340s of 3323s) |
| `meta_zbmjihix.json` / `playlist_zbmjihix.json` | Fully free: all 31 tracks `available` ("Бесплатно" topic) |

## Served-duration verdict (the R3 experiment, 2026-12-08)

Served duration = sum of `EXTINF` in the signed media playlist (ground truth,
NOT the `duration.preview` metadata field):

- `available` tracks serve the FULL duration regardless of `preview`
  (VTVT8GzC t1: meta 1915s/prev 300s → served 1914s; p42mGzst t2: meta
  3993s/prev 3350s → served 3993s). **`duration.preview` is not the playable-
  length oracle for available tracks.**
- `partial-available` tracks are server-truncated to ≈preview + one HLS
  segment (ifc2HPy6 t3: 2600→2610s; NWh6hWGI t1: 300→310s; iPJRUvJh t1:
  270→280s; DFfRDJL0 t1: 1270→1280s). The media playlist itself is cut - the
  boundary is naturally enforced server-side.
- Consequence: tier logic keys on `availability` (available = fully playable,
  partial-available = playable up to ≈preview, unavailable/URL-less = locked);
  playback clipping for partial chapters is kept as exactness hardening (the
  served media overshoots the stated preview by up to one 10s segment).

## Corpus study (`corpus_study.json`, 28 books)

- Dominant anonymous shape: N full tracks + 1 partial track + rest
  `unavailable`.
- **Zero locked-only books observed** (0 of 28): every book carries at least
  a track-1 window - the card-level default-preview rule (design section 3,
  Branch B) is justified by this corpus; detail-time tier correction handles
  exact boundaries.
- Search snippets carry NO playability signal (`subscriptionLevels` and tags
  only) - Branch A is unavailable.

## Persisted queries

- `query_search.graphql` + `search_response.json`: the byte-identical
  whitelisted `Search` query text and a live response (the byte-identity unit
  test compares constant == fixture).
- `query_MainShowcaseChildren.graphql` / `query_Showcase.graphql`: extracted
  from the SSR page (`audiobooks_page.html`, the recovery source). **These are
  REJECTED by the gateway whitelist** (`showcase_whitelist_rejection.json`)
  - the whitelisted text is the runtime printer's output of the Apollo AST
  documents embedded in the JS chunks, capturable only from a live browser
  network log (browser pane was not attached during Y0; follow-up task).
  Consequence per design section 8: `getNewReleases` ships the honest empty
  page; `supportsGenreBrowse=false` for iteration 1.

## Boundary and failure shapes

- `profile_401.json`: the unauthenticated shape (401,
  `{"error":"not_authenticated",...}`).
- `locked_variant_404.txt`: a locked track's variant playlist answers **404
  with an empty body** (a re-capture returned 9B `Not Found`; treat any 404
  as the locked boundary).
- `cloudflare_challenge.html`: the legacy host `reader.bookmate.com` 403
  challenge page (detector fixture; the api host never produced one).
- `search synthetic cursor`: re-issuing Search with a non-empty cursor
  returns GraphQL `INTERNAL_ERROR` (`io.grpc.StatusException: UNKNOWN`);
  every observed response carries `cursor: ""`. Search ships single-page.

## Entity surface (capability evidence)

- `series_tvdavl.json`: `GET /api/v5/series/{uuid}` returns series METADATA
  (authors, cover, description, parts_count, topics) but **no item list**
  (`/series/{uuid}/books` is 404) - series entity pages cannot list in-app;
  refs deep-link out.
- `person_books_author.json`: `GET /api/v5/authors/{uuid}/books?role=author`
  returns **text editions** (`can_be_read: true`, no audio uuids) - unusable
  for audiobook author pages.
- `person_books_narr2.json`: `role=narrator` returns an empty list even for a
  known narrator (Максим Суханов, RHK4JzHg).
- Consequence: `supportsAuthorBrowse=false`, `supportsNarratorBrowse=false`,
  `supportsEntitySearch=false` for iteration 1 (declared honestly per design
  section 9; follow-up needs a product decision on text-free author pages and
  the browser capture for showcases).

## Budget inputs (Y4.2 asserts these numbers)

- Cold search: 1 GraphQL POST, 0.62s observed (35KB response).
- Details: metadata GET (0.60s) + playlist GET (0.72s) = 2 requests.
- Warm search: 0 network requests (search-cache reuse).
- WAF: 10 requests @ 1/s all 200 (no challenge observed, session 2026-12-08).
