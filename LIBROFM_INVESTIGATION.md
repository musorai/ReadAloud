# libro.fm Provider - Investigation

**Date:** 7 December 2026
**Status:** Investigation complete; awaiting owner decisions (section 6) before design.
**Question:** can libro.fm be added as an audiobook source, and via which access
model?

libro.fm is the US audiobook store aligned with independent bookstores
(credits + à-la-carte purchases; audiobookshelf issue #2112 confirms there is
**no public developer API**). It is an entitlement source like LitRes/Yandex -
but it differs from both in the one dimension that matters most: **audio
delivery is DRM-free by the store's own design** (the retail pitch itself;
`purchase_info.requires_drm: false` verified on the live sample). Owned books
download as plain M4B or MP3 ZIPs via signed CDN URLs. No DRM circumvention
question exists on this source: the audio bytes are unencrypted by libro.fm's
choice.

A large open-source ecosystem already implements the private app API, giving
multiple independent references for every flow: `burntcookie90/libroabs`
(Kotlin/Ktorfit - closest to our stack), `advplyr/librofm-audiobook-downloader`
(Kotlin), `AlexKucera/librofm-downloader` (Python), `bfordham/librofm`
(Python), the Bookclerk libro plugin (Rust, best-documented header contract),
OperaLibre's import integration, and `bookstride` (position-sync server).

## 1. Verified live findings (2026-12-07, direct fetches)

### 1.1 Anonymous catalogue surface - clean JSON API on the app host

All API paths live on `https://libro.fm` itself (no separate api host; covers
and samples are separate CDN hosts). The following were fetched **anonymously**
(no tokens) and returned 200:

| Endpoint | Returns |
|---|---|
| `GET https://libro.fm/api/v10/explore/search?q={q}&page={n}` | Search: `user_info.signed_in` + `audiobook_collection{audiobooks[], page, total_pages, sort_filter_content, name, share_url, ...}` |
| `GET https://libro.fm/api/v10/explore/audiobook_details/{isbn}` | Full details (see 1.2). **Requires the `X-LibroFm-AppVer` header** (verified 404 without it, 200 with; search answers 200 either way) |
| `GET https://libro.fm/api/v10/explore/playlists/{id}` | A curated, named `audiobook_collection` (e.g. "Full-cast audiobooks", "Audie Hall of Fame Winners") - anonymous browse material |
| `GET https://covers.libro.fm/{isbn}_1120.jpg` | 200 `image/jpeg` - Coil-safe, no challenge headers |
| `GET https://samples.libro.fm/{isbn}_sample.m4a` | 200 `binary/octet-stream` from S3/CloudFront; **`accept-ranges: bytes`, verified 206 on a Range request** - ExoPlayer-streamable anonymously |

Search cards carry: `title`, `isbn`, `authors[]`, `cover_url`
(`//covers.libro.fm/{isbn}_1120.jpg`, protocol-relative), `catalog_info`
(`bookseller_pick` / `new_release` / `coming_soon`), `audiobook_info.narrators[]`.
Pagination is explicit (`page`, `total_pages`), not offset-chasing.

### 1.2 Details payload (sample ISBN 9781427201447, "Dune")

`data` contains `audiobook`, `sample_url`, `playlists[]`, `related_audiobooks[]`,
`purchase_info`, `gift_info`. Highlights:

- `audiobook.audiobook_info`: `narrators[]`, `duration` (**seconds** - maps
  straight onto the app's `durationMs`), `size_bytes`, `track_count` (52),
  `parts_count` (3), `pdf_extras[]`, `audio_language` ("eng") +
  `audio_language_display` ("English"), `ai_narrated` (false), `version_num`,
  `tracks_updated_at`.
- `audiobook` identity/series: `publisher`, `publication_date`, `subtitle`,
  `series` ("Dune"), `series_num`, `genres[]` (`id`, `name`, `html_name`),
  `abridged`, `description` (HTML), `recommendations[]` (bookseller reviews).
- `purchase_info` (the entitlement tier, verified anonymous `owned: false`):
  `price` (43.6 USD), `for_sale`, **`requires_drm` (false)**, `owned`,
  `purchase_available`, `credit_restricted`, `pending_preorder`,
  `wishlist_status`, genre rank, bestseller rank.
- `sample_url`: a free full-context audio sample on `samples.libro.fm`
  (`{isbn}_sample.m4a`) - the anonymous "trial" tier is the store's own, like
  Yandex's free window, not a manufactured fragment.
- `related_audiobooks[]` (20 on the sample) - "similar titles" lane material.

### 1.3 Header contract and the bot-gated website

- Community clients (Bookclerk, bookstride, librofm-downloader) send
  `X-LibroFm-AppVer` (app version, e.g. `7.38.2`; Bookclerk probes the APK in
  CI to keep it current), `X-LibroFm-Device`, `X-LibroFm-OsVer`, and
  `User-Agent: okhttp/4.12.0` - the official app is an OkHttp Android client.
  Verified requirement: `audiobook_details` 404s without `X-LibroFm-AppVer`.
- The **website HTML is bot-gated**: `https://libro.fm/` returns **403** to
  curl UA and okhttp UA alike (verified). The API paths are not gated. The app
  must therefore never scrape storefront HTML - API only, honest UA, AppVer
  header pinned and refreshable.

### 1.4 Entitlement boundary and auth surface (boundary verified; payloads not)

Verified anonymously this session:

- `GET /api/v10/library` -> **401**; `GET /api/v10/download-manifest?isbn=...`
  -> **401** - the library/manifest wall is clean, no challenge pages.
- `POST /oauth/token` with JSON `{email, password}` (bad creds) -> **400** with
  `{"status_code":401,"status":"unauthorized"}` - the login endpoint is live
  and error shape is plain JSON.

From the community clients (consistent across five independent
implementations; needs one real account to re-verify - K0):

- Login is a JSON **OAuth password grant**: `{"grant_type":"password",
  "username":"...","password":"..."}` -> `{"access_token":"..."}` (libroabs
  models only `access_token`; whether a `refresh_token` is also returned, and
  token lifetime, are unknown). No `client_id` needed (Bookclerk: current
  community tools omit it; older tools sent a mobile one).
- `GET /api/v{N}/library?page={n}` - paginated owned library (v10 in libroabs,
  v12 in Bookclerk/bookstride; both respond today).
- `GET /api/v{N}/download-manifest?isbn={isbn}&client_version={v}&format=m4b`
  - `parts[]` (`url`, `size_bytes`) + `tracks[]` (`number`,
    `chapter_title`). `format=m4b` (lowercase; omitted/null = ZIP) puts a
    single M4B URL in `parts`. Bookclerk records `expires_at` - **manifest
    URLs are signed and expiring** ("retry obtains fresh signed URLs",
    OperaLibre). Persist the ISBN, never the URL.
- `GET /api/v{N}/audiobooks/{isbn}/packaged_m4b` -> `{"m4b_url":"..."}`
  (single-file M4B; 404 when the title has none).
- `GET /api/v{N}/library/{isbn}/pdf_extra_url?filename=...` - signed PDF extras.
- `GET /api/v{N}/explore/wishlist`, `POST /api/v{N}/explore/wishlist/{isbn}`.
- Listening-position sync: the Android app's `CloudSyncHandler` pushes to
  `library/sync_library` (bookstride mirrors it on v12) - a two-way position
  sync is possible, not required for v1.
- API version churn: v7 (2023) -> v9 -> v10 -> v12 (2026), old versions still
  answering. Pin one version; treat version errors as the degradation ladder.

### 1.5 Ratings and reviews: bookseller reviews exist; customer ratings do not

- **Bookseller reviews** live in `audiobook.recommendations[]` on the details
  payload (verified on 9781427201447 "Dune": 5 entries; 9781666615050: 1;
  9781427202376: 0 - availability varies per title). Each entry:
  `review` (free text, may contain inline HTML such as `<em>`),
  `reviewer` (staff first name), `org` (bookstore name), `org_logo_url`
  (`att.libro.fm` logo image). These are the store's own "bookseller pick"
  quotes - editorial content, not user-generated reviews.
- **No customer star ratings exist anywhere in the API.** A full-payload scan
  (details + search) found no average/score/rating-count fields; the only
  ranking material is merchandising: `purchase_info.bestseller_rank` and
  `purchase_info.best_genre_rank {name, rank}` (Dune: rank 16 in Science
  Fiction). Search cards and library rows carry no review data at all - reviews
  arrive only with the details call, so rendering them on the details screen
  costs zero extra requests.
- If the owner wants numeric ratings, the store cannot provide them; the
  existing enrichment path can. Open Library exposes work-level ratings
  (`/works/{key}/ratings.json`, average + count), and `EnrichmentRecord`
  (domain/model/Enrichment.kt) is the established place where cross-source
  identity attaches - with the existing rule that enrichment never merges on a
  guess (AMBIGUOUS stays unlinked). That would be a new, separately-scoped
  design item, not part of the libro.fm provider.

**Streaming-model gap (the one real technical unknown):** the documented
surface has **no per-chapter streaming URLs** - delivery is M4B single file or
MP3 ZIP parts. The official apps stream online mode somehow (unverified). Until
K0 proves a streaming endpoint, the honest model is: stream the anonymous
sample inline; for owned books either stream the M4B directly (if its CDN URL
supports Range - likely, samples do) or download-first (ZIP -> extract, which
matches the app's per-chapter model 1:1 after extraction).

## 2. Access-model options

### Option A - Catalogue discovery + samples only (anonymous)

Search/browse/playlists discover the catalogue; each book streams its free
sample inline; "buy at libro.fm" row deep-links out (the store handles
purchase/credits; the app never transacts).

- Pros: **every call verified working anonymously today**; no account surface,
  no token storage; fastest to ship; still useful (sampling + discovery +
  wishlist-less purchase deep links).
- Cons: owned books are not playable in the app at all - a whole source that
  is "sample only" for a paying customer; weak vs the ABS mental model.

### Option B - Personal library only (authenticated, ABS-like)

The user signs in; the app lists their purchased library (the `library`
endpoint) and downloads/plays owned books (M4B or extracted MP3s). No
catalogue discovery.

- Pros: everything shown is fully playable; closest to "your content" model;
  smallest request volume.
- Cons: no discovery value (search/Home lanes have nothing to federate - the
  app's federated-discovery core gets nothing); requires the K0 auth work up
  front.

### Option C - Tiered: anonymous discovery, full playback for entitlements (recommended candidate)

Option A + Option B in one source. Anonymous search/browse/playlists for
everyone; each book renders its tier honestly:

1. **Owned (`purchase_info.owned`)** - download (M4B/ZIP) and play through the
   existing player/worker infrastructure; signed URLs mean **no per-request
   auth headers on the audio path**.
2. **Not owned, for sale** - inline sample streaming + price/credit buy row
   deep-linking to libro.fm.
3. **`requires_drm: true`** (flag exists; never observed true in the wild) -
   policy: no inline audio handling at all, card + link-out only.

Compared with LitRes Option C this is strictly simpler: no cookies, no WebView
sign-in, no per-host cookie DataSource, no per-request DRM tiers - the
entitled audio is plain files behind a bearer token and pre-signed URLs.

## 3. Codebase integration surface (verified against the code)

The Knigavuhe integration is the structural template; the same compile-broken
safety nets plus the sites the compiler does NOT cover:

| Touchpoint | Work |
|---|---|
| `BookSource` (Book.kt) | Append `LIBRO_FM` after `KNIGAVUHE` (entry order drives firstEnabled/fan-out/merge). `fromStored` stays lenient - no Room migration |
| `BookRepositoryRouter` | Exhaustive `when` - new branch |
| `SourceCapabilityRegistry` | Exhaustive `when` - declare honestly: `supportsLanguageFilter = false` (search cards carry no language; only details does - per-book detail fetches for filtering would be request-volume hostile; revisit if K0 finds a search language/sort param), `supportsSeries = false` (series fields exist on details but no series-browse endpoint - the data feeds SeriesCrossResolver, not browse), `supportsAuthorBrowse = false`, `supportsNarratorBrowse = false` (no verified endpoints), `supportsGenreBrowse = true` via curated playlists (`explore/playlists/{id}` verified anonymous - the KNIGAVUHE_GENRES CatalogGenres pattern maps onto fixed playlist ids), `supportsEntitySearch = false` (flat result collection), `supportsDownload = true` (DRM-free), `supportsCopyToServer` = owner decision (default OFF recommended - licensed, not public-domain), `licenseNote` required |
| `DiscoveryScope.OPT_IN_SOURCES` | Add `LIBRO_FM`: opt-in like KNIGAVUHE, and playback additionally gated on a live session (the ABS configured-gate composes with the opt-in gate) |
| `SearchScreen` / `FollowingScreen` / `SavedSearchesScreen` source labels, `EntitySearchRepositoryImpl.genreSuggestions`, `SearchViewModel`/`HomeViewModel` genre options | The compiler does NOT cover these - explicit branches (Knigavuhe finding 4 lesson) |
| `SettingsScreen` | Toggle row + account sign-in section (ABS section precedent: credentials entered once, token stored with the AndroidKeyStore pattern) |
| New `data/remote/librofm/` | `LibroFmHttpClient` (shared OkHttp; interceptor adds `Authorization: Bearer` to `libro.fm` API paths host-scoped, plus `X-LibroFm-AppVer`/`X-LibroFm-Device`/`X-LibroFm-OsVer`; no akniga-style serial mutex), `LibroFmApi` (kotlinx.serialization DTOs; JSON, not scraping) |
| New `LibroFmBookRepository` | search (paginated `total_pages`), getBookDetails (`audiobook_details`; namespaced chapter ids `"librofm-{isbn}-t{n}"` - chapter ids are the Room PK alone), getNewReleases (curated playlist or `catalog_info.new_release` filtering - endpoint choice in K0) |
| `ChapterDownloadWorker` / `AbsCopyWorker` | Source-specific branch precedent exists (`KNIGAVUHE` at lines 101/86). New: ZIP-part download + extraction (new capability - today the worker fetches bare MP3 URLs) or M4B single-file handling (new chapter-model question). Copy-to-server per owner decision |
| Player data source | Simplest case of all sources: manifest URLs are pre-signed - **no auth headers on the audio path**, the existing OkHttp data source works as-is (verify CDN Range in K0; samples already verified 206) |
| `BookDetailViewModel` degradation ladder | LIBRO_FM branch: 401-with-token -> re-login; no-session -> sign-in prompt; unowned -> sample player + buy row; `detail_error_librofm` strings both locales |
| `SeriesCrossResolver` | `series`/`series_num` are native strings/ints; partner-source mapping decision (libro.fm<->other-source matching is NOT automatic - different recordings; keep separate unless matcher evidence is strong) |
| `eligibility-manifest.json` | Only if copy-to-server is ever enabled |

No new Room tables strictly required (books/chapters/progress reuse); M4B
single-file playback would need a chapter-mark story if the ZIP path is not
chosen instead.

## 4. Risks

- **Undocumented API.** The app API is not a published contract (issue #2112:
  "Libro.fm does not currently have an API access"); endpoints and the
  `X-LibroFm-AppVer` requirement can change without notice (v7->v12 churn
  already happened behind a stable shape). Malformed responses degrade to the
  unavailability ladder, never a crash; fixtures pin observed shapes; the
  AppVer value must be trivially updatable. The bot-gated website (403
  verified) shows libro.fm does gate non-app traffic when it wants to - an
  honest, identifiable UA and minimal volume are the posture.
- **Terms-of-service posture.** Commercial entitlement store: the user's own
  account, entitlements respected (never expose unowned audio beyond the
  store's own anonymous sample), no redistribution, no DRM circumvention
  (moot by design - the store ships DRM-free), minimal request volume, opt-in
  only. Needs explicit owner sign-off (decision 6.1).
- **Token lifetime unknown.** `access_token` lifetime/refresh flow unverified.
  K0 records the stale-token shape; the ladder sends the user to re-login
  instead of failing silently. Token stored encrypted (ABS password pattern).
- **No per-chapter streaming URLs.** If K0 finds no online-mode endpoint, v1
  playback is download-first (ZIP -> extract matches the chapter model; M4B is
  a single-file chapter question). This is the largest design item and decides
  ChapterDownloadWorker scope.
- **Signed URL expiry.** Manifest URLs expire (`expires_at`); never persist
  them - re-request the manifest on playback/download start (the Knigavuhe
  rotated-URL lesson, here by design).
- **Paid-card UX mismatch.** Same new-UI question as LitRes Option C: the app
  has never shown "sample + buy row" books. Honest tier rendering is genuinely
  new surface.
- **AI-narrated titles.** `ai_narrated` is exposed by the store; surface it on
  the card/details honestly rather than hiding it.
- **USD-only pricing.** `purchase_info.price` is USD; buy rows show it as-is,
  deep-link out for the actual transaction - the app never handles payment.

## 5. Recommended next step

Proceed to the design phase (KNIGAVUHE_PROVIDER_DESIGN pattern) once decisions
6.1-6.5 are made. Design should drive a K0 fixture phase; the remaining
unknowns are small, enumerable, and all behind one real account login:

1. Successful `POST /oauth/token` response (access_token only? refresh_token?
   lifetime) and the stale-token response shape.
2. `library` payload shape at the pinned version (v10 vs v12) + pagination.
3. `download-manifest` with a real entitlement: parts/tracks fields,
   `expires_at`, CDN host, Range support on CDN URLs, `format=m4b` behaviour.
4. Whether an online-mode (per-track streaming) endpoint exists - capture the
   official app's traffic once; otherwise confirm download-first as the model.
5. M4B structure: does Media3 surface its chapters/seek marks, or does the ZIP
   -> per-chapter MP3 path win?
6. New-releases source of truth: curated playlist ids vs `catalog_info`
   filtering (or accept search-sort fallback).
7. Wishlist + `sync_library` position payloads (optional v2 features; record
   shapes while signed in).

## 6. Owner decisions needed

1. **Legal/product posture sign-off:** add a commercial entitlement source
   that is DRM-free but API-undocumented, under the strict rules in section 4
   (yes/no).
2. **Access model:** A (catalogue + samples), B (library only), or C (tiered,
   recommended).
3. **Copy-to-server for owned DRM-free files:** allowed or gated off
   (recommend OFF initially: licensed content, not public-domain; the ABS-copy
   flow was built for public-source books - though technically trivial here).
4. **Download format for owned books:** MP3 ZIP (matches the per-chapter model
   1:1 after extraction), M4B single-file (new chapter story), or
   M4B-preferred-with-fallback (community default; most new work).
5. **Scope of v1 extras:** wishlist sync, listening-position sync back to
   libro.fm (`sync_library`), PDF extras - in v1 or deferred?
