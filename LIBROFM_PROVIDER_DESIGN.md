# libro.fm Provider - Design

**Status:** Draft for review - rev 1 (2026-12-11)
**Date:** 11 December 2026
**Basis:** `LIBROFM_INVESTIGATION.md` (2026-12-07; the anonymous surface verified
live). This document turns the investigation into an implementation-ready design
following the YANDEX_PROVIDER_DESIGN pattern (which itself follows
KNIGAVUHE_PROVIDER_DESIGN / `DESIGN.md`). Structural template: the Yandex Books
integration (BookSource append, exhaustive `when` registration, opt-in gating,
entitlement tiers, entitled-only copy-to-server, per-source unavailable ladder),
with the settings accordion from `settings-source-ux option C` (commit bf53f2a).

## 1. Summary and goals

Add libro.fm as an **opt-in audiobook source** with a tiered entitlement model:

1. **Anonymous discovery** - search, curated-playlist genre browse and
   new-release material federate into the unified catalogue for everyone (all
   verified live anonymously).
2. **Store's own sample tier** - every details page streams the store's
   anonymous sample inline (S3/CloudFront, Range verified 206) and renders
   bookseller reviews + merchandising rank. Unowned books deep-link out to
   purchase; the app never transacts.
3. **Owned playback** - a signed-in user's purchased books are **downloaded
   first** (DRM-free MP3 ZIP parts -> extracted per-chapter files) and then play
   through the existing local-file player path; downloads and copy-to-server
   work for owned books (owner decision 2026-12-11, same position as Yandex
   decision 6.3).

The defining difference vs every current source: libro.fm exposes **no
per-chapter streaming URLs**. Audio arrives as signed-expiring ZIP parts (or a
single M4B). Owned-book playback is therefore download-first; the sample is the
only inline-streaming audio. This is a designed state, not a degradation.

Non-goals and deferrals: section 10.

## 2. Owner decisions (adopted)

| Decision | Adopted | Rationale |
|---|---|---|
| 2.1 Posture | Accepted (mirrors Yandex 6.1): user's own account, personal use, entitlements respected, no DRM/token circumvention, no redistribution, minimal request volume, opt-in only. Audio is DRM-free **by the store's own design**, so no circumvention question exists on the audio path | The API is undocumented but is the same surface the official Android app uses; the app identifies itself honestly (real UA + AppVer header) and stays low-volume |
| 2.2 Access model | **C - tiered** (anonymous discovery + sample + owned playback/download) | Same shape as Yandex; the anonymous tier here is even simpler (sample + metadata, no free windows) |
| 2.3 Copy-to-server | **Owned books only** (owner decision 2026-12-11): a signed-in user's fully-owned books may be copied to their own ABS server, locally downloaded first; anonymous/sample content is never copy-eligible. Same decision as Yandex | DRM-free files make it technically trivial, but a server copy is entitlement-blind; the owned-only gate keeps licensed audio in the copy path only while the user's own purchase covers it. Enforced at four layers (section 7) |
| 2.4 Download format | **MP3 ZIP parts** for iteration 1 (extract -> per-chapter files); M4B single-file deferred (section 10) | Matches the app's per-chapter chapter model 1:1 after extraction; the community default is M4B-preferred, but M4B playback needs a chapter-mark story the app does not have yet |

## 3. Settled UX decisions

**Tier rendering.** A libro.fm book is *fully playable* or *sample-only* - no
intra-book boundary exists (contrast Yandex free windows). The detail screen:

- **Unowned** (`purchase_info.owned=false` or signed out): sample row (streams
  `sample_url` inline, badge "Sample"), track list rendered as metadata, and a
  buy row where `purchase_info.for_sale` - price in USD + "Buy at libro.fm"
  (deep link) + optional wishlist hint. The buy row is the paywall-state
  analogue of `YandexPaywallRow`: a designed state below the chapter list,
  never a generic error.
- **Owned** (signed in, `owned=true`): "Download to play" row (whole-book job,
  N chapters / size from the manifest `size_bytes`), then ordinary playback
  from local files. Per-chapter download toggles are hidden for this source -
  the manifest delivers whole-part ZIPs, so the download unit is the book.
- **`requires_drm=true`** (flag exists, never observed true in the wild): no
  inline audio handling at all - card + link-out only, stated in the license
  note. Policy, not speculation.

**Card-level availability.** Search cards are anonymous and carry no owned
state; every card is **available as metadata + sample** (the sample exists for
essentially all titles; a book whose details lack `sample_url` renders
metadata-only under expanded discovery, the existing two-state model). No
"preview" badge is needed - the source has no partial-playable books; the
sample/full distinction lives on the detail screen only.

**Source surface.** Settings gains a "libro.fm" toggle row (opt-in, below
Yandex Books) and, per the accordion pattern of commit bf53f2a, a
**libro.fm account accordion** right under the toggle: expanded while signed
out / expired showing the email+password form and sign-in action; collapsed to
a state chip ("Signed in ▸") that re-opens the block for sign-out / re-auth;
visible while signed in even when discovery is off. Detail screen gains the
sample row, buy row and download-to-play row; search/following/saved-searches
pickers gain the source label. No new screens.

**Ratings and reviews (investigation 1.5).** The store has **no customer
ratings** (verified: no average/score/count fields anywhere) - the Book model's
`rating`/`ratingCount` stay null. What exists is rendered on the detail screen,
at zero extra request cost (it rides the details payload):

- **Bookseller reviews** (`audiobook.recommendations[]`): a collapsible
  "Bookseller reviews" block in the source-attribution card area - review text
  (HTML stripped), reviewer first name, bookstore org, org logo. Absent-state:
  the block does not render (0..5 entries observed per title).
- **Rank line**: `best_genre_rank {name, rank}` renders as "Ranked #16 in
  Science Fiction" when present; `bestseller_rank` likewise when present.
- **`ai_narrated`** maps onto `NarrationType.SYNTHETIC` (the existing
  narration-type field) - the honest badge and the existing human-only
  narration preference apply to it for free.

## 4. Source identity and gating

- `BookSource` gains `LIBRO_FM`, **appended after `YANDEX_BOOKS`** (entry order
  drives firstEnabled, fan-out and round-robin merge position). No Room
  migration: sources persist as strings and `fromStored` is lenient (an older
  client relabels libro.fm books to LIBRIVOX - the Knigavuhe rollback lesson).
- **Opt-in only:** `DiscoveryScope.OPT_IN_SOURCES` gains `LIBRO_FM` (currently
  Knigavuhe + Yandex Books) - it never joins the empty-list "all enabled"
  default. Disabling removes new discovery results; bookmarks, history,
  downloads and progress are untouched.
- The **owned tier composes the configured-gate**: entitlement features
  additionally require a live session (the ABS configured-gate pattern over the
  opt-in toggle), exactly as the Yandex entitled tier does. Anonymous discovery
  follows the plain toggle.

## 5. API surface used (verified live 2026-12-07, anonymous)

All paths on `https://libro.fm` (no separate API host). Version pinned:
**v10** (verified this session; community clients run v10 and v12 side by
side). Full payloads: `LIBROFM_INVESTIGATION.md` section 1.

| Purpose | Call |
|---|---|
| Search (paginated: `page`, `total_pages`) | `GET /api/v10/explore/search?q={q}&page={n}` |
| Details (+ tier, reviews, rank, sample) | `GET /api/v10/explore/audiobook_details/{isbn}` - **requires `X-LibroFm-AppVer`** (verified 404 without) |
| Genre browse (curated lists) | `GET /api/v10/explore/playlists/{id}` |
| Owned library (401 anonymous) | `GET /api/v10/library?page={n}` |
| Download manifest (401 anonymous) | `GET /api/v10/download-manifest?isbn={isbn}` (`format=m4b` variant deferred) |
| Single-file M4B (deferred) | `GET /api/v10/audiobooks/{isbn}/packaged_m4b` |
| Login | `POST /oauth/token` - JSON password grant (boundary verified: 400 + `{"status_code":401}` on bad creds) |
| Covers | `https://covers.libro.fm/{isbn}_1120.jpg` - verified Coil-safe |
| Sample audio | `https://samples.libro.fm/{isbn}_sample.m4a` - verified 200/206 Range |

**Hard rules carried from the investigation:**

- **Header contract.** `X-LibroFm-AppVer` (constant, trivially updatable;
  Bookclerk pins it per APK probe - we start with the current `7.38.2` and
  treat a new 404-shape on details as the update trigger), `X-LibroFm-Device`,
  `X-LibroFm-OsVer`, and the real OkHttp User-Agent (the official app is an
  OkHttp client; no spoofing beyond the version header).
- **API only, never HTML.** The website is bot-gated (verified 403 to
  non-browser UAs); a challenge-shaped or 403 HTML response from the API host
  degrades to the unavailability ladder.
- **Signed manifest URLs are never persisted as truth.** The ISBN is the
  durable key; manifest URLs live for the duration of one download job
  (`expires_at`, fresh-on-retry per OperaLibre's observed contract).
- **Entitlements respected.** Library/manifest endpoints 401 without a session;
  the client never probes beyond what the session unlocks. The sample is the
  store's own anonymous offer - playing it is not a boundary extension.

## 6. Data model mapping

**Book (search/browse/detail):**

| Book field | libro.fm payload |
|---|---|
| `id` | `isbn` (string; source-scoped ids make the namespacing question moot) |
| `title` | `title` (+ `subtitle` appended for display, akniga pattern) |
| `author` | `authors[]` joined |
| `narrator` | `audiobook_info.narrators[]` joined - structured, no string splitting |
| `description` | `description` (HTML stripped) |
| `coverUrl` | `cover_url` absolutised (`https:` prefix; `covers.libro.fm` verified Coil-safe) |
| `durationMs` | `audiobook_info.duration` (seconds) × 1000 |
| `language` / `languageNative` | `audiobook_info.audio_language` ("eng") / `audio_language_display` - **details only**; search cards carry no language, so `supportsLanguageFilter=false` (per-book detail fetches for filtering would be request-volume hostile) |
| `narrationType` | `ai_narrated ? SYNTHETIC : HUMAN` (UNKNOWN when the field is absent) |
| `genres` / `genre` | `genres[].name` / first |
| `seriesName` / `seriesId` / `seriesPosition` | `series` / null (no series id) / `series_num?.toString()` |
| `releaseDate` | `publication_date` epoch millis |
| `addedAt` | `created_at` epoch millis |
| `url` | deep link - the share/product URL shape pinned in K0 (probe: `https://libro.fm/audiobooks/{isbn}`) |
| `rating` / `ratingCount` / `listenersCount` / `reviewCount` | null (section 3: the store publishes none; reviews are the bookseller block instead) |
| `workKey` | not set - no cross-provider work id; enrichment stays Open Library only |

**Chapters - the deliberate difference.** `manifest.tracks[]` yields
`number` + `chapter_title` (+ per-track durations where the pinned version
carries them - v10 shape confirmed in K0; bookclerk records `length_msec`).

- Chapter `id = "librofm-{isbn}-t{number}"` - the namespacing pattern; chapter
  id is the Room PK alone.
- **`audioUrl` is empty by design.** LIBRO_FM has no remote per-chapter audio.
  Chapter rows are **persisted only when their local audio exists**: the
  whole-book download job extracts the ZIP parts, then writes the chapter rows
  atomically with `audioUrl = ""` (sentinel meaning "local-only") and
  `localPath` set; the player prefers `localPath` whenever it exists (F2.1
  behaviour), so playback never touches the empty URL. Clearing downloads
  removes the rows - re-download is the only recovery, which is the honest
  model for a no-streaming source.
- `locked` is never set (no partial entitlement exists); `startOffsetMs` stays
  0 (one file per chapter).
- The **un-downloaded** detail screen renders the track list from the
  manifest-derived `BookDetails.chapters` held in memory; the repository skips
  the chapter cache write until extraction (the existing cache-reuse path
  persists only what exists). `durationMs` per chapter comes from the manifest
  when present, else null (model allows it; the player reads real durations
  from the files).

**Entitlement metadata.** `LibroFmBookRepository` computes the tier on every
detail load from `purchase_info` + session state - `owned` (full playback +
downloads + copy), `for_sale` (sample + buy row), `requires_drm` (link-out
only). Never cached as truth; recomputed per load like the Yandex tier.

## 7. Playback and download plumbing

- **Sample playback (anonymous).** ExoPlayer streams `sample_url` over the
  existing OkHttp data source - Range verified (206); no auth headers on the
  sample host (it is public).
- **Owned playback.** Download-first. The "Download to play" action enqueues
  one whole-book work job; when extraction completes and chapter rows carry
  `localPath`, playback flows through the existing local-file path (queue,
  bookmarks, progress all unchanged). The player/queue surfaces gate enqueueing
  on `localPath` presence for LIBRO_FM chapters.
- **`LibroFmDownloadWorker`** (new; beside `ChapterDownloadWorker`, which keeps
  per-chapter semantics for the other sources): fetches the manifest with the
  session token, downloads each `parts[].url` as `{part}.zip.partial` with
  Range resume, extracts MP3s (entry-name sanitisation + duplicate-name
  handling - OperaLibre's rejected-shapes list), maps extracted files to
  `tracks[]` by track number, writes chapter rows atomically, then records the
  book as downloaded. Any 401 -> session-expired ladder (never a retry loop);
  manifest URL 4xx after job start -> one fresh-manifest retry (`rotation-refreshed`
  flag, the Knigavuhe rotation lesson), then fail the job cleanly.
- **Copy-to-server (owned only; decision 2.3).** `supportsCopyToServer=true`
  with a runtime owned-gate enforced at four layers - detail button (enabled
  only for owned + signed in), destination resolver (remembered SERVER/BOTH
  never routes a non-owned libro.fm book to the server), `enqueueCopy` (asserts
  owned), and `AbsCopyWorker` (asserts again with fresh entitlement data).
  Staging reuses the already-extracted local files (a copy of an un-downloaded
  book runs the download job first); uploads carry the per-chapter MP3s with
  chapter titles from the manifest. `eligibility-manifest.json` gains the
  LIBRO_FM entry (licensed-DRM-free, owned-only gate, personal server,
  evidence-linked).
- **Session attachment.** `LibroFmHttpClient` (shared OkHttp) injects
  `Authorization: Bearer` on `libro.fm` API paths only (host + path scoped;
  stripped on any cross-host redirect - the ABS/Yandex credential-scoping
  rule). Audio hosts (samples/covers/CDN) carry nothing. The password travels
  exactly once, in the TLS-protected `POST /oauth/token`, and is never
  persisted - only the token is (next key).

## 8. Search, discovery and new releases

- **Search:** `explore/search` with real pagination (`page`, `total_pages`
  verified) - iteration 1 ships page 1 in the fan-out plus explicit
  load-more on the source-filtered search screen (the existing pagination
  path; no fabricated pages). Result cards map onto `Book` per section 6.
- **Federation:** standard fan-out participation; malformed payloads or
  bot-gate responses degrade to `FAILED`, never a crash, and partial results
  name the source (existing merge behaviour).
- **New releases:** K0 pins a curated "new releases" playlist id and
  `getNewReleases` serves that collection (`explore/playlists/{id}` verified
  anonymous; cards carry `catalog_info.new_release` for cross-checking).
  Accepted fallback until pinned: honest empty page (shelf collapses, the
  Yandex precedent), never a fabricated list.
- **Genre browse:** a static `LIBROFM_GENRES` list (the `KNIGAVUHE_GENRES`
  CatalogGenres pattern) maps genre labels -> curated playlist ids;
  `supportsGenreBrowse=true`. `SearchViewModel`/`HomeViewModel` genre options
  gain the branch (both consult CatalogGenres today).
- **Entity search:** `supportsEntitySearch=false` (flat result collection);
  author/narrator browse false (no endpoints). `EntitySearchRepositoryImpl.genreSuggestions`
  keeps its non-exhaustive fallback - add the explicit LIBRO_FM branch anyway
  (Knigavuhe finding 4).

## 9. Architecture changes

New package `data/remote/librofm/`:

| File | Role |
|---|---|
| `LibroFmHttpClient.kt` | Shared OkHttp (KnigavuheHttpClient pattern, no global serial mutex); bearer injection scoped to libro.fm API paths + AppVer/Device/OsVer headers; typed exceptions `LibroFmUnavailableException` / `LibroFmUnauthorizedException` / `LibroFmForbiddenException` (bot-gate shape) |
| `LibroFmApi.kt` | Calls + kotlinx.serialization DTOs: search, details, playlists, library, manifest, oauth token; snake_case field names -> `@SerialName` (R8 keeps like the Yandex DTOs) |
| `LibroFmAuthManager.kt` | Email/password sign-in -> `POST /oauth/token` (password grant) -> store the token via `SecureSecretStore` under a new `SecretKey.LIBRO_FM_TOKEN` (namespaced, never the ABS/Yandex slots); state machine `SignedOut -> SignedIn -> (401 observed) Expired -> re-auth -> SignedIn`, silent restore at startup; **no WebView** - the password grant is a single POST, the ABS in-app-form precedent |
| `LibroFmBookRepository.kt` | The `BookRepository` delegate: paginated search, getBookDetails (details + tier + manifest track list for owned), getNewReleases (pinned playlist), Room cache reuse with the deferred-chapter rule (section 6) |
| `dto/` | DTOs pinning the observed shapes; fixtures under `app/src/test/fixtures/librofm/` |

Worker: `LibroFmDownloadWorker` (section 7; ZIP download + extraction is new
capability - the existing `ChapterDownloadWorker` fetches bare media URLs and
is unchanged).

Registration touchpoints (the compiler covers most; the labelRes surfaces are
the known gap - Knigavuhe finding 4):

- `BookRepositoryRouter` - exhaustive `when`: new branch.
- `SourceCapabilityRegistry` - exhaustive `when`:
  `supportsLanguageFilter=false` (cards carry no language; section 6),
  `supportsSeries=false` (series fields exist on details but no series-browse
  endpoint; the data feeds SeriesCrossResolver, not browse),
  `supportsAuthorBrowse=false`, `supportsNarratorBrowse=false`,
  `supportsGenreBrowse=true` (curated playlists, static list),
  `supportsEntitySearch=false`, `supportsDownload=true` (whole-book, owned
  only), `supportsCopyToServer=true` with the owned-only runtime gate
  (decision 2.3 - the static flag alone enforces nothing), `licenseNote` =
  commercial store, personal use, entitlements respected, no redistribution,
  DRM-free by the store's own design.
- `DiscoveryScope.OPT_IN_SOURCES` - add `LIBRO_FM`.
- `SearchScreen` / `FollowingScreen` / `SavedSearchesScreen` source labels -
  exhaustive `when`s: add the branches.
- `SettingsScreen` - toggle row + the account accordion
  (`LibroFmSourceBlock` beside `YandexSourceBlock`/`AbsSourceBlock`; expanded
  while signed out/expired, state chip once signed in; test tags
  `LIBROFM_ACCOUNT_STATE` / `LIBROFM_SIGN_IN` / `LIBROFM_SIGN_OUT` beside the
  YANDEX_* ones).
- `BookDetailViewModel` / `DetailErrorKind` - `LIBROFM_UNAVAILABLE` +
  `LIBROFM_SESSION_EXPIRED` (the Yandex pair shape); the sample/buy/download
  rows are states, not errors (section 3). New strings both locales
  (`search_source_librofm`, `settings_librofm_*`, `detail_error_librofm`,
  `detail_librofm_sample/buy/download` strings).
- `ChapterDownloadWorker` / `AbsCopyWorker` - copy staging reuses extracted
  local files; the owned-assert branch beside the Yandex one.
- `UnifiedDiscoveryRepository` / `EntitySearchRepositoryImpl` /
  `CatalogGenres` - LIBRO_FM_GENRES + the genreSuggestions branch.

## 10. Non-goals (iteration 1)

- **M4B single-file playback** (decision 2.4): no chapter-mark story yet; the
  ZIP path ships. Revisit when Media3 chapter support is evaluated.
- **Streaming endpoints**: none known; if K0 captures per-track streaming URLs
  from the official app's online mode, a follow-up design change flips
  owned playback to streaming (chapters gain audioUrls; the download-first UX
  becomes optional). Until then the app never invents stream URLs.
- **Wishlist sync** (`explore/wishlist`), **listening-position sync back**
  (`library/sync_library`), **PDF extras** (`pdf_extra_url`) - payloads are
  recorded in K0 but the features are deferred.
- **Purchase/credit flows** - the app deep-links out; it never transacts or
  stores payment data.
- **Ratings** - impossible from the store (no such fields); Open Library
  ratings via enrichment remain a separate, future item (investigation 1.5).
- **`format=m4b` manifest variant** - recorded, unused until the M4B decision.
- **Regional mirrors** - community tools all use `https://libro.fm`; no
  evidence of others exists.

## 11. Verification plan

1. **K0 spike (fixture phase, before repository code):** pinned-live payloads
   into `app/src/test/fixtures/librofm/` - search, details (owned=false and
   `requires_drm` search), playlists, covers, sample headers; the anonymous
   shapes are capturable today. Behind one real account (K0.1-K0.4 block the
   owned tier only): successful `oauth/token` response (access_token only?
   refresh_token? lifetime) and the stale-token shape; `library` payload +
   pagination; `download-manifest` full shape (`expires_at`, CDN host, Range
   on CDN URLs, parts<->tracks mapping evidence from ZIP listings, per-track
   durations in v10); the official app's online-mode behaviour (streaming
   endpoint or download-first confirmation); new-releases playlist id; the
   share/deep-link URL shape; wishlist + `sync_library` payloads (recorded,
   deferred). Also: low-rate request budget (the bot-gated homepage 403 sets
   the tone; record what an API rate-limit looks like).
2. **Unit tests:** mapper tests (search card -> Book, details -> Book + tier,
   manifest tracks -> chapters, `ai_narrated` -> SYNTHETIC), ZIP extraction
   (entry sanitisation, duplicate names, part<->track mapping, atomic
   chapter-row write), auth manager (token scoping host allow-list, corrupt
   read -> sign-out, Expired transition), header contract (AppVer present;
   bearer stripped on cross-host redirect), pagination mapping, ladder
   mapping (401/403/malformed). All against fixtures - no live network in
   tests.
3. **E2E:** extend the existing suite patterns (Knigavuhe/Yandex shapes):
   source toggle off by default; enable -> search federates; anonymous detail
   shows sample row + buy row and the sample plays; owned detail shows
   download-to-play; download -> extract -> chapters play from local files;
   copy-to-server succeeds end to end for an owned book (mocked ABS) and is
   refused at every layer for anonymous/sample books (button, destination
   resolver, enqueue, worker); signed-out detail never leaks owned affordances.
4. **Privacy test:** extends the existing capture pattern - the bearer token
   reaches only `libro.fm` API paths; the password is sent exactly once to
   `/oauth/token` and never at rest outside the Keystore-backed store;
   anonymous discovery sends query text and page numbers only; sample/cover
   requests carry no credentials.

## 12. Open questions (K0; none blocks the anonymous tier)

1. **Token durability** - lifetime/refresh unknown (bad-creds error shape
   verified 2026-12-07). Blocks the owned tier only; the ladder treats 401 as
   Expired regardless.
2. **Manifest details** - `expires_at` TTL, CDN host behaviour, Range support,
   parts<->tracks mapping, per-track durations in v10. Blocks the download
   worker.
3. **Online-mode streaming** - whether the official app streams (endpoint) or
   is download-first like every community client. Informational; the design
   ships download-first either way.
4. **New-releases playlist id** - pins `getNewReleases`; honest-empty until
   then.
5. **Deep-link shape** - the share URL pattern for the buy row (probe in K0;
   browser loads fine for real users - only bot UAs are gated).
6. **Version pin drift** - v10 vs v12 shape differences (per-track durations);
   pin v10, keep DTOs tolerant of additive fields.

## 13. Risks

From the investigation (section 4), restated as design obligations: the
undocumented API and the AppVer requirement can change silently (constant +
fixtures + degrade-never-crash; the bot-gated website shows libro.fm gates
non-app traffic when it chooses to - honest identification and minimal volume
are the posture); signed expiring URLs (never persisted; refresh ladder);
download-first is a real UX difference from every other source (the
download-to-play row is the contract, not an error path); ZIP extraction edge
cases (sanitised entries, duplicate names, huge books - resumable partials and
atomic row writes); ToS posture per owner decision 2.1 - the app renders the
store's own entitlement boundaries and never attempts to extend them; the
paid-card UX (sample + buy row) is genuinely new surface, kept minimal by
reusing the paywall-row pattern the Yandex tier introduced.
