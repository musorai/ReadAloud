# ReadAloud - Android Audiobook App Design

## Overview
ReadAloud is an Android app for searching and playing audiobooks. Its
catalogue federates LibriVox (English), akniga.org and Knigavuhe (Russian),
and the Internet Archive, with an optional personal Audiobookshelf server;
Open Library provides opt-in work enrichment. Built with Kotlin and Jetpack Compose following Material 3 design principles.

## Technical Stack

### Core Technologies
- **Language:** Kotlin
- **UI Framework:** Jetpack Compose with Material 3
- **Minimum SDK:** API 29 (Android 10)
- **Compile/Target SDK:** 36 (latest Media3 requires compileSdk 36; targetSdk 34 is below current Google Play requirements)
- **Architecture:** MVVM + Repository pattern
- **Dependency Injection:** Hilt
- **Build System:** Gradle with Kotlin DSL

### Key Libraries
- **Networking:** Retrofit + OkHttp (with interceptors for retry logic)
- **Image Loading:** Coil
- **Local Database:** Room (for bookmarks, playback history, cache metadata)
- **Audio Playback:** Media3 (ExoPlayer)
- **Background Tasks:** WorkManager (for downloads)
- **JSON Parsing:** kotlinx.serialization or Moshi

## Data Sources

The app's catalogue is unified (v0.1.0, `UNIFIED_DISCOVER_DESIGN.md` rev 2):
there is no default source. Sources are discovery targets managed in Settings
("Audiobook sources"): an empty enablement list means all eligible sources,
the private Audiobookshelf server is eligible only when configured, and every
discovery query composes the enabled sources (federated, with per-source
outcomes). The sections below describe each provider's API; the unified
catalogue section describes how they compose.

### LibriVox (English)
**API:** Official REST API at `librivox.org/api/`

**Endpoints:**
- Search: `https://librivox.org/api/feed/audiobooks/?title={query}&format=json&extended=1&coverart=1`
- By Author: `https://librivox.org/api/feed/audiobooks/?author={name}&format=json`
- By ID: `https://librivox.org/api/feed/audiobooks/?id={id}&format=json&extended=1`

**Key Features:**
- Returns JSON with `sections` array containing `listen_url` for each chapter
- Cover art available via `coverart=1` parameter
- Audio files hosted on Archive.org (direct MP3/OGG URLs)
- Rate limit: max 500 records per request, respect server spacing

**Data Model Mapping:**
The API's `Audiobook`/`Book`/`Section` DTOs map onto the unified `Book` and
`Chapter` domain models (see `LibriVoxMappers`). The language field arrives
as an English display name ("German") and is normalized to a BCP-47 tag with
the native name kept; the language filter runs in the app over that tag.

### akniga.org (Russian)
**No public API.** A custom PHP application behind DDoS-Guard; the app speaks
the site's own player protocol, scraped and reverse-engineered. Personal use
only, minimal request volume (a 2 second throttle between requests), no
redistribution. The flow is documented in `docs/akniga-token-flow.md`.

**Search and listings.** HTML scraping. Search is
`/search/books/page{N}/?q={query}`; sections and the "updated" feed use the
same page scheme. Each page carries 12 cards; `fullPage` is judged against
that page size before any filtering. Cards are parsed from
`div[class*="pageBooks"]` with `h2.caption__article-main` split into author
and title (so cross-provider matching has authors), `data-bid` as the book
id. Subscription-only cards ("Подписка") are excluded from search, series
and updated listings, like paid books. Series pages parse only the series
cards; positions stay null until a recorded fixture proves the site's
numbering is reliable.

**Audio access.** Session cookies plus a security key unlock the player:
1. GET the book page: cookies, `LIVESTREET_SECURITY_KEY`, `data-bid`, JSON-LD.
2. POST `/ajax/player/token` with `bid`, `ts` and `security_ls_key`.
3. POST `/ajax/b/{bid}` with the token; the answer carries an encrypted `res`
   blob, the CDN base (`srv`) and the chapter list (`items`, time offsets in
   ONE MP3 per book).
4. `AknigaCrypto` decrypts `res` (AES-256-CBC, OpenSSL EvpKDF key derivation,
   three known passphrases tried in order) into the signed MP3 URL.
5. The audio streams from the CDN (HTTP 206 with Range works).

Requests need a realistic browser User-Agent, `Referer`, `Origin` (on POSTs)
and `Sec-Fetch-*` headers; without them the server answers "Hacking attemp!"
or nginx 403.

**Session handling.** One `AknigaHttpClient` per site keeps its own
`ScraperCookieJar` (cookies and the security key live in memory only) and its
own throttle mutex next to a session mutex, in a fixed order (the throttle
never calls back into the session). A non-JSON, "Hacking" or key-rotated
answer resets the security key and retries once inside the session lock; two
session failures raise the last error. A `bStateError` answer is a real
refusal: the site's `sMsg` text is surfaced, nothing is retried. Any
non-cancellation failure invalidates the session, and a failure is never
cached as an empty result.

**Fallback.** When the token flow or the decryption fails (the site rotated
its keys), the book page offers "Open on akniga.org" - the site's own player
works in a browser.

**Metadata.** JSON-LD on book pages (`name`, `author`, `genre`, `image`),
first-open metadata from the card's `bookUrl` when the listing omitted it.

### Knigavuhe / Книга в Ухе (Russian, opt-in since v0.2.0)
**Site:** https://knigavuhe.org/ - no documented public API or content-reuse
terms (the `/rules/` page is comment moderation). Integration follows the
akniga model: bounded, polite scraping of catalogue pages with a realistic
browser User-Agent, a cookie session for the site's DDoS-Guard edge, capped
concurrency for validation fetches, backoff on 429/5xx, and a graceful
unavailability ladder (`KnigavuheUnavailableException` -> the detail page's
browser fallback). Protection responses are reported, never bypassed.
Personal use, minimal request volume, no content redistribution.

**Opt-in enablement:** the only source that is NOT part of the empty-list
"all enabled" default - it joins discovery exclusively when explicitly
listed (the ABS configured-gate pattern). Disabling it removes new discovery
results; bookmarks, history and downloads are untouched.

**Playable ground truth:** a book is playable only when its page carries a
`BookPlayer` track block with at least one track whose URL matches the CDN
audio pattern (`s*.knigavuhe.org/<n>/audio/.../*.mp3`, range requests
verified). Two categories never enter discovery:
- **intro-only pages** (no track block; the full version is delegated to the
  performer's YouTube channel or Litres);
- **paid books** (`/paid/book/...`; the embedded track URL is a Litres
  audiotrial HTML landing page, not audio).
Neither is presented as playable; the exclusion is verified at page level,
with a card-level prefilter (stats blocks / `/paid/` hrefs).

**URL rotation:** `player_data.url_refresh` rotates CDN audio URLs (~61h
window). Chapter URLs are re-fetched per detail load; downloads refresh on a
4xx via the repository and re-enqueue once; copies refresh before staging.

**Capabilities:** search (title/series/author in one box, `page` pagination,
~10 cards/page), book details with per-chapter MP3s and durations, series
pages with verbatim `bookitem_serie_index` position labels (including
fractional), author/narrator/genre listing pages, the `/genres/` index
(static 23-genre vocabulary, slug tokens), and an RSS recent-additions feed
used for getNewReleases. Language is Russian throughout (`language = "ru"`;
the language facet filters honestly). Ratings/popularity exist on the site
and are deliberately not consumed.

**Cross-provider series (with akniga):** a followed series gains a persisted
partner identity only through the conservative matcher - normalized name
match AND corroborating authors (token sets; multi-author listings need a
shared author token; missing authors never merge; same-name-different-author
never merges). Discovered by probing the akniga name-as-slug series page (from
Knigavuhe) or the Knigavuhe search + page header (from akniga); disabled
sources are never probed. Merged listings dedupe on the verified enrichment
workKey, interleave by position label when labels exist, and otherwise group
by provider with per-row provider labels - order is never invented.
akniga series pages list the cycle's own cards only (the parse reads the
series cards and ignores the sidebar, so the akniga Химеролог listing is the
co-authored Сапфир/Альтергот cycle, not an anthology; `span.number` markers
are not read as positions until a recorded multi-volume fixture proves it).

**Known limitations:** no publication year on book pages (stays unknown);
the Discworld series page truncates its listing in static HTML (a JS
show-more loads the rest; merges never claim completeness); the series-page
JSON-LD `hasPart` undercounts the visible listing (the visible cards are the
source of truth); mid-session rotation on 100+ hour books is a shared
exposure with akniga (the media queue is built once per play).

### Yandex Books / Яндекс Книги (Russian, opt-in since v0.4.0)
**Service:** https://books.yandex.ru/audiobooks - the ex-Bookmate
subscription store (entitlement-based commercial content; the strict
posture applies: the user's own account, personal use, entitlements
respected, signed-URL boundaries obeyed, no redistribution, opt-in only).

**Tiered access model (design 2/3):** anonymous discovery federates for
everyone; each book plays exactly the service's own anonymous free window
(the `availability`/`preview` metadata states the boundary and the app
renders it honestly - locked chapters, paywall row, no probing); signed-in
users (Книги subscription) get full chapter playback, downloads and
entitled-only copy-to-server.

**API:** unofficial JSON REST (`api.bookmate.yandex.net/api/v5`; metadata +
playlists verified anonymous) plus a persisted-query GraphQL gateway for
search - the gateway rejects any query text outside its allow-list, so the
`Search` document is stored byte-identically to the captured whitelisted
text (a fixture test guards local drift; runtime failures degrade to the
per-source FAILED outcome; the SSR page HTML is the recovery source).
Legacy host `reader.bookmate.com` is Cloudflare-gated and never used; audio
streams from `audio.bookmate.ru` with per-request signed URLs (treated as
rotating - details re-fetch per load; the download worker refreshes once on
4xx). Progressive `.m4a` (offline block transform) where offered, HLS
master playback (media3-exoplayer-hls) where not; the worker resolves the
first variant's representation `.m4a` for downloads.

**Entitlement honesty:** the served-duration verdict (Y0, 28-book corpus)
is that `available` tracks serve FULL duration regardless of the
`duration.preview` metadata (the field is not the playable-length oracle)
and `partial-available` tracks are server-truncated to ~preview + one HLS
segment - the tier keys on `availability`; partial chapters are capped,
stream-only, and playback-clipped to the stated duration. The anonymous
free window ROTATES (a book observed first-track-only on 2026-12-07 was
fully free on 2026-12-08) - the tier is computed per detail load and never
persisted as truth.

**Auth (Auth-Token assumption, plan fork):** in-app WebView sign-in through
the real Yandex OAuth page (implicit flow, anti-CSRF state); the token
lives in a namespaced secret slot (KeyStore-backed) and attaches ONLY to
the allow-listed API authorities - redirects are followed manually and the
header is stripped on any cross-host hop (leak-tested). A 401 flips the
session to Expired and renders the re-login row. **The entitled tier's
final wiring is gated on the Y0.3 live check** (one real Книги session:
Auth-Token vs cookie branch, signed-URL TTL, entitled fixtures); if the
cookie branch wins, only the transport layer changes.

**Capabilities (declared from Y0 evidence, honestly false where the API
lacks the data):** language filter false (ru-first); series true (native
`series_list` with position labels); author/narrator browse false (the
author route returns text editions, the narrator route returns empty);
genre browse false and entity search false for iteration 1 (the whitelisted
showcase queries are unresolved - recovered via a browser capture when
available); download true (fully-available chapters; partials are
stream-only); copy-to-server true with the entitled-only runtime gate
enforced at four layers (button, destination resolver, enqueue, worker).
No ratings exist on the service; reviews are deferred.

### libro.fm (English/US, opt-in since v0.6.0)
**Service:** https://libro.fm - the US audiobook store aligned with
independent bookstores (credit/à-la-carte purchases; entitlement-based
commercial content; the strict posture applies: the user's own account,
personal use, entitlements respected, no redistribution, minimal request
volume, opt-in only). AUDIO IS DRM-FREE BY THE STORE'S OWN DESIGN - the
integrity red line (no protection circumvention) is met by the store's
delivery model itself.

**Tiered access model (design 2/3):** anonymous discovery federates for
everyone (search, curated playlists as genre-browse material, bookseller
reviews + merchandising rank on the details page); every title plays the
store's own anonymous SAMPLE inline (S3/CloudFront, Range-verified); owned
books (signed in, credit/à-la-carte) DOWNLOAD FIRST - no per-chapter
streaming URLs exist (the guessed streaming endpoints 404, L0.4) - the
whole-book ZIP parts extract to per-chapter local files and play from disk
(durable offline ownership: sign-out never touches downloaded audio);
owned+downloaded books copy to the user's own server (entitled-only gate
at four layers).

**API:** unofficial JSON REST on `https://libro.fm/api/v10` (module-pinned;
`X-LibroFm-AppVer` REQUIRED on details - verified 404 without it; the
website HTML is bot-gated and never fetched). The bearer token (JSON
password grant, no refresh token - the 401 ladder IS the lifetime) attaches
only to libro.fm API paths, stripped across redirects. Manifest URLs are
CloudFront-signed with a ~45-minute TTL - re-fetched per job, never
persisted. Catalogue facts (L0 corpus): page size 24, wishlist 404 = empty,
`ai_narrated` cards absent (narration filtering is detail-level only),
`sample_url` on 29/30 titles (the card-level default is all-available).

**Auth:** the in-app email+password form (the ABS precedent - no WebView):
the password travels once in the TLS grant POST and is never stored; the
access token lives in a namespaced secret slot (KeyStore-backed) and
attaches ONLY to libro.fm API paths - redirects are followed manually and
the header is stripped on any cross-host hop (leak-tested). Bad credentials
(HTTP 400 with a 401 body) surface as BadCredentials in the form, never as
an expired session.

**Chapter model (the row-existence invariant, design 6):** LIBRO_FM chapter
rows exist ONLY while their local audio does - written by the download
worker after extraction (`audioUrl=""` sentinel + localPath), deleted with
the audio by the deletion policy (rows + progress + files; eviction shares
the policy). Playability is the predicate (existing non-empty local file);
the queue filters through it and `chapterUri`'s remote fallback is
unreachable for this source.

**Copy-to-server (design 2.3, four layers):** owned + non-DRM + fully
downloaded + live session, asserted again inside the worker with fresh
entitlement data; staging dedups by distinct local files (the URL dedup
would upload one file - every URL is the sentinel); the staged-count assert
guards the upload set. Recorded in `eligibility-manifest.json`.

## Unified Catalogue & Discover (v0.1.0)

The full design lives in `UNIFIED_DISCOVER_DESIGN.md` (rev 2) and the
implementation plan in `UNIFIED_DISCOVER_PLAN.md`; this section records the
shipped behaviour.

**Source management (replaces the default source).** Settings > "Audiobook
sources" toggles discovery per source. An empty enablement list means all
eligible sources (lenient migration default); the private Audiobookshelf
server is eligible only when a URL is configured; Knigavuhe (v0.2.0) is
opt-in and never part of the default. Discovery never sends a
request to a disabled source; existing downloads, personal history and active
playback are retained when a source is disabled. Turning discovery off leaves
the server connection and copy destination intact.

**Federated queries.** One discovery query composes the enabled sources:
bounded async fan-out with a per-source timeout, round-robin merge, dedupe by
workKey (verified) then recording identity, and a per-source outcome
(OK / FAILED / OFFLINE / TIMED_OUT / UNSUPPORTED). Partial results name the
unavailable sources and offer retry; an all-failed query is an error, distinct
from zero matches; a query scoped to disabled sources is explained with a
manage-sources action and never silently broadened. Offline results are marked
cached.

**Availability-first discovery.** Ordinary search, browse and playable Home
lanes carry available recordings only. Metadata-only works appear exclusively
under the explicit expanded mode.

**Expanded discovery (per-query consent).** The [Expanded discovery] mode is
taken only by an explicit action (results header or the no-match state); it is
never automatic, including when a source fails. The first expanded use shows a
one-time disclosure; a personal-only scope must be explicitly confirmed before
anything leaves the device. The external search (Open Library) receives the
query text only - never server addresses, credentials, catalogue data or
listening history. Available matches stay first; metadata-only works live in a
separate labelled section and open a work page with no playback affordances.
Availability is three-state (available / none in your enabled sources / check
incomplete); a failed check is never unavailability, and nothing claims a work
"does not exist" globally.

**Tracked availability.** The work page's Track action stores the verified
work identity. A bounded scanner recheck (at most ten works per run, within the
existing update scan) emits one deduplicated AVAILABILITY_FOUND event per
(work, recording) under the existing feed, mute and notification rules;
rescans never repeat, history never floods, and recording progress never
transfers to a tracked work.

**Entity pages and work grouping.** Entity pages stay provider-scoped (no
implied identity across providers without verification); author pages expose
the series their books carry. Book detail lists other recordings of the SAME
verified work (enrichment EXACT workKey) as explicit availability options;
same title/author alone never groups. Mirrors and alternates stay distinct,
and each row opens its own recording.

**Saved searches v2.** A saved query stores the effective semantics: text,
scope (null = all enabled at run time, explicit scopes intersect enablement
and are explained), genres, language facet, narration/duration/listening
facets, sort and discovery mode. Legacy saves decode to available-only.
Pinned Home shelves rerun the same query through the federated path and never
show metadata-only works.

**Migration policy.** Room versions 1->9 are additive; the walk is covered by
Migration2To3Test. Prior recording IDs, follows, saved queries, bookmarks,
progress, downloads, credentials and destination preferences are retained.

## Audiobookshelf Integration (implemented in v0.0.12; API surface re-verified 2026-12-06)

The user's own Audiobookshelf server plays a dual role: a third content source
(browse, search, stream) and a copy destination for books from public sources.
API facts below were verified against https://api.audiobookshelf.org on
2026-12-06; re-probe before implementation since the server evolves.

### Settled UX decisions

1. **Per-download destination sheet.** With a server connected, tapping Download
   on a public-source book opens a bottom sheet: Save to device / Copy to server /
   Both, plus a "remember my choice" checkbox. A remembered choice becomes the
   default and is changeable in Settings.
2. **Full source.** The server joins the source dropdown like LibriVox/akniga:
   paginated item browse (default order: recently added), search field works
   against the server, tapping a book streams it.
3. **Library badges, no new section.** The Library keeps its sections; books that
   are on the server (copied or played) get a small server badge on their rows.
4. **Server books cache to device.** Their detail screen offers Download, which
   stores the audio under the existing cache management for offline playback.
   Cached server books are pinned by default: auto-cleanup never evicts them
   until the user unpins, and the size limit keeps applying to everything else.
5. **Copy from anywhere.** Any book not yet on the server (public source or
   already downloaded) gets a "Copy to server" action on its detail screen.

### Connection and auth

- Settings grows an Audiobookshelf section: server URL, username, password,
  Connect / Disconnect, connection status. One server per install.
- `POST /login` returns a JWT. The JWT and the password live encrypted in
  the secrets DataStore (`SecureSecretStore`, AndroidKeyStore AES-GCM); the
  server URL, library and folder ids stay in the plain settings store. A
  connect commits URL, token, user and secret together, only after login
  and the library fetch succeeded, with a rollback that restores the
  previous secrets if a step fails.
- A 401 triggers a silent re-login from the stored password. The re-login is
  single-flighted behind a mutex: concurrent 401s wait, and a waiter skips
  its own re-login when the token already changed. A session generation
  counter aborts a re-login that began before a disconnect, so a dead
  session never comes back.
- When silent re-login is impossible (no stored password, corrupt blob) or
  fails again, the configured branch shows a "Sign in again" form; a failure
  never overwrites a working session's stored credentials.
- Uploads require a server user with upload permission. A 403 is surfaced as
  "the server user lacks upload permission", not a generic failure.
- After a successful Connect the app fetches `GET /api/libraries`. With more
  than one library, Settings shows a library picker; the upload folder comes
  from that library's `folders[]` (default: the first folder, changeable in
  Settings). Browse and search always use the selected library.
- Settings also carries "Upload over Wi-Fi only" (default off): copy jobs wait
  on mobile data and show "Waiting for Wi-Fi" in the queue.
- Disconnect clears the URL, the stored token, password, library and folder
  ids and the remembered destination, and bumps the session generation.
  Downloaded server books stay on the device but lose the badge
  and server progress sync; `server_copies` rows are kept so re-connecting
  re-associates them.
- Cleartext and TLS: the release config permits cleartext for user-entered
  server hosts, behind the explicit "Connect without encryption?" dialog
  (see "Network Security"); debug builds also allow loopback
  cleartext for the test substrate.
- The server password is Keystore-encrypted at rest; silent re-login uses the
  stored password because Audiobookshelf has no refresh tokens.
- Discovery: the server joins the federated catalogue when it is configured
  (a URL is set) and enabled in "Audiobook sources"; it is never part of the
  empty-list default and its rows carry the user's own library only.

### API surface used

- `POST /login` for the JWT.
- `GET /api/libraries` - libraries each with a `folders[]` (id + fullPath); the
  upload target folder comes from here, no separate folder endpoint exists.
- `GET /api/libraries/:id/items?limit&page&sort=...` for browse; the response
  envelope carries `results/total/limit/page`. Default sort: `addedAt` desc.
- `GET /api/libraries/:id/search?q=` for the search field.
- `GET /api/items/:id` (tracks + chapters) and `GET /api/items/:id/cover`.
- Audio streams from the item's media endpoint with the Bearer header attached
  via an ExoPlayer RequestTransformer (the server does not take the token in
  the query string).
- Progress: `GET/POST /api/me/progress/...` and `GET /api/me/items-in-progress`
  for server-side resume.
- `POST /api/upload` multipart form: `title`, `author`, `library`, `folder` plus
  the audio files and cover (keys for files are ignored). The server arranges the
  item under `<folder>/<author>/<title>`. 403 without upload permission; 500 when
  the target directory already exists, which is treated as "already on server"
  after a re-lookup.

Verified against ABS 2.38.0 (local test server, 2026-12-08; fixtures in
`app/src/test/fixtures/abs/live/`):

- Filter encoding: `GET /api/libraries/:id/items?filter=<group>.<value>` needs the
  value base64-encoded, then URL-encoded, for all four groups (`authors.<id>`,
  `series.<id>`, `narrators.<name>`, `genres.<name>`). Raw (plain) values return
  HTTP 200 with an empty result set, so wrong encoding fails silently. A raw
  non-ASCII genre value crashes the server process outright (SQLite "unrecognized
  token" from the mangled Cyrillic value; the container exits and must be
  restarted). Base64 works for ASCII and Cyrillic values alike.
- Tracks and chapters: `GET /api/items/:id` without `expanded=1` has NO
  `media.tracks`, but DOES carry `media.chapters` (`id`, `title`, `start`, `end`,
  seconds). With `?expanded=1`, `media.tracks` appears; each track has `index`,
  `ino`, `title`, `duration`, `startOffset` (seconds), `contentUrl`
  (`/api/items/:id/file/<ino>`, no host), `mimeType`, `metadata` (file metadata:
  `filename`, `ext`, `path`, `relPath`, `size`, `mtimeMs`) and more. The single
  file of an m4b book is one track carrying the whole duration, with the chapters
  alongside.
- Progress: `PATCH /api/me/progress/:id` with `{currentTime, duration}` (seconds)
  returns 200 `"OK"`; `GET /api/me/progress/:id` returns the record with `id`,
  `userId`, `libraryItemId`, `mediaItemId`, `duration`, `currentTime`, `progress`,
  `isFinished`, `startedAt`, `finishedAt`, `hideFromContinueListening` and
  `lastUpdate` (epoch ms).
- Upload: `POST /api/upload` returns 200 `"OK"` for a new title/author, again for
  the same title/author (the extra file is written into the existing item folder
  and joins that item on the next scan; no error, no new item), and again for two
  files with the same file name in one request (only one file lands on disk, the
  last write wins, silently). None of the duplicate cases produced a 4xx/5xx.
- Chapters endpoint: `POST /api/items/:id/chapters` exists. A raw JSON array body
  is rejected with 400 `"Bad Request"`; `{"chapters": [{index, start, end, title}]}`
  returns 200 `{"success": true, "updated": true}` and the chapters show up on the
  item.
- Series: `GET /api/libraries/:id/series` returns `results[]` where each entry has
  `name` and a full `books[]` array (items carry their `seriesSequence`); a book in
  two series appears in both. `GET /api/series/:id` exists but returns only the
  series record (`name`, `description`, timestamps) without books.
- metadata.json: inside an item folder, `narrators`, `genres` and the series
  string form `"series": ["Name #seq", ...]` are picked up by the scanner (the
  object forms of series are ignored silently).

### Progress coordinates and the resume merge (F3.7)

Audiobookshelf stores ONE book-absolute time; the player addresses chapters.
The mapping lives behind the `ProgressReporter` seam:

- **Reporting.** The reported time is `chapter.startOffsetMs + positionMs`;
  the reported duration is the BOOK duration (last offset + duration), not
  the track's. A push only happens while in the FIRST chapter - later
  offsets are untrusted - and an unknown duration anywhere is omitted from
  the payload, so the server's stored duration is never overwritten. The
  server position stays "unknown", never finished, in that case. Stale
  downloaded rows are excluded from the coordinate math.
- **Resume merge.** When the user did not pick a chapter explicitly, the
  server position is fetched and compared by timestamp: the server's
  `lastUpdate` wins over the local `updatedAt`, ties prefer the server. A
  finished server book, a zero server time and a missing server record never
  win. A winning server position is BOOK-ABSOLUTE and maps back to a
  (chapter, offset) pair for the player queue.

### Architecture changes

- `BookSource` gains `AUDIOBOOKSHELF`; the source dropdown lists it only when a
  server is configured - hidden, not greyed out, otherwise.
- A dedicated `AbsClient` (Retrofit) with an auth interceptor handling token
  refresh; `AudiobookshelfRepository` implements browse/search/details/covers.
- Playback uses the local cache file when present, otherwise the stream.
  Progress is reported to the server on pause/exit and seeded from the server
  when the book is opened. Merge rule: per book, the larger of local and server
  position by playback timestamp; ties or missing timestamps prefer the server.
- Room gains `server_copies(bookKey PK, itemId, status, copiedAt)` where status
  is copying / copied / failed. This drives the Library badge and the copy
  retry action. Playing a server book does not write a row; the badge for
  played books derives from the source or an in-progress entry.
- Settings gains: absUrl, absUser, absToken, absLibraryId, absFolderId,
  absWifiOnly, downloadDestination (DEVICE / SERVER / BOTH),
  rememberDownloadDestination.

### Copy-to-server flow

1. Resolve the book's audio files: public sources use the existing downloaders
   into a staging directory; already-downloaded books reuse the cached files.
   Staging files are temporary and never count against the download size limit.
2. A one-time WorkManager worker uploads multipart (progress notification,
   survives app exit). The notification carries a Cancel action while the
   worker runs. The upload worker posts through the same POST_NOTIFICATIONS
   path as playback; if denied, the worker still runs and completion shows in
   the UI only.
3. On success record `server_copies`; delete staging unless the destination was
   Both. On failure keep the row as `failed`.
4. Failure modes surfaced distinctly: 403 permission, 404 missing library/folder,
   network errors.
5. A 500 "directory already exists" is resolved by re-querying the target
   library for a normalized title+author match; the matched item id is recorded.
   When a copy finds an existing match before uploading, the user-facing result
   is "This book is already on your server".
6. Queue surface: the Library > Downloaded tab lists copy jobs alongside device
   downloads with title, progress, cancel and retry. The badge tap on the book
   row is the primary retry surface for failed copies; the queue entry mirrors
   it. Cancelling stops the worker, deletes staging, and removes the row
   (user-cancelled jobs never enter the failed state).
7. Storage accounting: for Both, the device copy follows the normal cache rules
   for public-source downloads; server-cached books are pinned by default.
   Eviction of a device copy never removes the server copy; the badge stays.

### Destination sheet behavior

- Modal bottom sheet per Material 3: a scrim tap or swipe-down dismisses it and
  the download does not proceed; there is no other close path.
- Option subtext makes the outcome explicit: "Save to device - as today.";
  "Copy to server - uploads the book and removes the local copy; playback
  streams from your server."; "Both - keep a copy on this device and upload a
  copy to the server."
- The sheet opens only from the whole-book Download action on a public-source
  book. Per-chapter downloads are always device-only. Copy to server is always
  whole-book and never opens the sheet.
- Settings > Audiobookshelf shows "Default download destination": Ask every
  time / Save to device / Copy to server / Both. The sheet checkbox reads
  "Remember this choice"; choosing "Ask every time" in Settings clears the
  remembered default.

### Server source states

- Unreachable server: a persistent "Server unreachable" banner with Retry over
  the browse list; search shows the same state. Cached server books remain
  playable offline. Streaming an uncached book while offline fails with
  "Server unreachable - this book is not downloaded" plus Retry.
- Empty states: no libraries on the server ("Add a library on your server
  first"), zero results ("No matches on your server"), fetch failure (banner +
  Retry). A second 401 prompts re-auth with a link to Settings > Audiobookshelf.
- The sort menu applies to the server browse as well: Newest maps to addedAt
  desc, Title to the media title, Author to the author name. The choice is
  shared across sources, as it is today.
- A successful copy's snackbar points at where the book now lives: the server
  source browse.

### Badges and accessibility

- Badge states: copying (small progress dot), copied (server glyph), failed
  (alert glyph; tap retries). Played server rows carry the glyph too, per the
  settled decision.
- The row marker is a small glyph plus short label (or assist chip), not the
  Material 3 Badge component, which targets navigation counts and item counts.
- Progress indicators stay consistent: linear for row and notification progress,
  circular centered for blocking waits.
- Every badge carries a contentDescription ("Copied to server", "Copy failed -
  tap to retry", "Played from your server") and rows announce it after
  title/author.
- The Downloaded tab labels cached server books with their source ("Your
  server") so cached-vs-evicted is legible at a glance.

### Localization

All new strings ship in en and ru: sheet options and subtext, badge content
descriptions, connection and unreachable states, the copy-failure messages,
queue labels.

### Non-goals for the first iteration

Multiple servers, background auto-mirroring, server-side library/folder
management, genre chips for the server source (list + search only), podcast
libraries, OIDC/SSO sign-in and reverse-proxy custom headers (plain URL plus
user/password may not work behind auth proxies).

### Verification plan

- Unit: destination-default logic, progress merge, multipart body construction,
  token refresh (MockWebServer).
- Instrumented: destination sheet flows, badge rendering, copy-failure states
  against fakes.
- Manual register: live-server round trip (browse, play, copy, cache) before the
  release that ships it.

## App Architecture

### Module Structure
```
app/
├── data/
│   ├── local/
│   │   ├── db/ (Room database, DAOs, entities)
│   │   └── prefs/ (DataStore settings; SecureSecretStore for ABS secrets)
│   ├── remote/
│   │   ├── librivox/ (API client, mappers)
│   │   ├── internetarchive/ (API client, query builder, mappers)
│   │   ├── enrichment/ (Open Library API)
│   │   ├── abs/ (API client, auth, session bootstrap)
│   │   ├── akniga/ (scraper, HTTP session, crypto)
│   │   ├── knigavuhe/ (scraper, HTTP client)
│   │   ├── RetryInterceptor, ScraperCookieJar, NetworkMonitor
│   │   └── download/ (download and copy workers)
│   └── repository/ (implementations, unified discovery)
├── domain/
│   ├── model/ (unified models, pure planning and merge rules)
│   └── repository/ (interfaces)
├── ui/
│   ├── theme/ (Material 3 theme, colors, typography)
│   ├── navigation/ (routes; Uri-encoded path arguments)
│   ├── screens/
│   │   ├── home/ (shelf lanes)
│   │   ├── search/ (Discover: federated search, facets, modes)
│   │   ├── detail/ work/ entity/ series/ (detail, work, entity, series pages)
│   │   ├── player/
│   │   ├── library/ (library, downloads, trash, updates)
│   │   └── settings/
│   └── components/ (reusable composables)
├── service/ (Media3 playback service, session holder)
└── di/ (Hilt modules)
```

### HTTP client topology
One bare base OkHttpClient owns the connection pool and the dispatcher. It
has no interceptors and no call timeout (OkHttp's call timeout covers reading
the whole body, so a client-wide one would cut off audio downloads and
streams). Every purpose-built client derives from that base with
`newBuilder()`, never from another derived client, so interceptor sets never
stack:

- **API client** (LibriVox, Internet Archive, Open Library): the
  `RetryInterceptor`, the ReadAloud User-Agent, BASIC request logging in
  debug builds only, and a 30s timeout set per call before execution.
- **ABS client**: the auth interceptor only (the Bearer token attached to
  requests matching the stored server base), no retry - a retry would resend
  uploads and pointlessly repeat 403 answers. Longer connect/read timeouts
  and a 10 minute write timeout for uploads.
- **Scrapers** (akniga, Knigavuhe): each its own cookie jar and its own
  browser User-Agent per request, no shared retry interceptor, per-call
  timeouts. akniga answers a non-browser User-Agent with 403.
- **Download client** (audio downloads, copy staging): the ReadAloud
  User-Agent only - no retry (a resumed Range request must never be resent
  from byte 0) and no call timeout.

### Key Components

#### 1. Repository Pattern
```kotlin
interface BookRepository {
    /** Search and browse return a SourcePage (books, fullPage, partial,
     *  nextCursor, fromCache); a failed fetch throws. */
    suspend fun search(query: SearchQuery): SourcePage
    suspend fun getNewReleases(source: BookSource, page: Int,
        languageOverride: List<String>?): SourcePage
    suspend fun getBookDetails(bookId: String, source: BookSource): BookDetails
    fun getBookmarks(): Flow<List<Book>>
    suspend fun setBookmarked(book: Book, isBookmarked: Boolean)
    suspend fun getCachedBook(bookId: String, source: BookSource): Book?
    suspend fun getCachedDetails(bookId: String, source: BookSource): BookDetails?
}

interface PlaybackRepository {
    fun observePosition(bookId: String, source: BookSource): Flow<PlaybackPosition?>
    suspend fun savePosition(position: PlaybackPosition)
    fun observeContinueListening(includeFinished: Boolean): Flow<List<ContinueItem>>
    suspend fun removeFromContinue(bookId: String, source: BookSource)
    suspend fun restoreFromContinue(bookId: String, source: BookSource)
    fun observeTrashed(): Flow<List<PlaybackPosition>>
}
```
`DiscoveryRepository` composes the enabled sources into one federated result
(per-source outcomes, cursors, entity groups); `DownloadRepository`,
`ServerCopyRepository`, `FollowRepository`, `SavedSearchRepository`,
`SeriesRepository`, `UpdateRepository` and `EnrichmentRepository` cover the
rest. The per-source `BookRepository` implementations sit behind the
unified discovery layer, not behind a per-request source switch.

#### 2. Unified Book Model
```kotlin
data class Book(
    val id: String,
    val source: BookSource,      // LIBRIVOX, AKNINGA, ABS_SERVER,
                                 // INTERNET_ARCHIVE, KNIGAVUHE
    val title: String,
    val author: String,
    val narrationType: NarrationType,   // HUMAN, SYNTHETIC, UNKNOWN
    val workKey: String? = null,        // enrichment work identity
    val seriesId/seriesName/seriesPosition: String? = null,
    ...
)

data class Chapter(
    val id: String, val bookId: String, val bookSource: BookSource,
    val position: Int, val title: String?, val audioUrl: String,
    val durationMs: Long?, val startOffsetMs: Long = 0,  // akniga clips
)
```
`BookDetails` pairs a book with its chapters; `PlaybackPosition` keys by
(bookId, source) and carries `updatedAt` and the `removedAt` trash mark.

#### 3. Playback Service (Media3)
- `MediaSessionService` for background playback
- ExoPlayer instance for audio decoding
- Media notification with controls
- Lock screen integration
- Headset button handling
- **Required manifest config (targetSdk 34+):** `android:foregroundServiceType="mediaPlayback"` on the service declaration, plus `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permissions. Without these, starting the service throws `MissingForegroundServiceTypeException`. `POST_NOTIFICATIONS` runtime permission required on Android 13+ for the notification.

**Playback Features:**
- Seek bar with position indicator
- Playback speed control (0.5x - 3x)
- Skip intervals (10s, 30s, 60s)
- Auto-advance to next chapter
- Resume playback from saved position

#### 4. Download Manager
- WorkManager for background downloads
- Download progress tracking
- Auto-managed cache with size limit (default 2GB)
- Manual pin/unpin for books to keep
- Resume interrupted downloads

## UI Screens

### 1. Discover Screen (the unified catalogue; route still "search")
- Compact top bar: a search icon morphs it into the query field (X closes and
  returns to the unfiltered browse list; submit and close record recent
  queries). No source dropdown: sources are enabled in Settings and the query
  composes them (save-search and settings actions remain).
- Federated results: one query fans out to the enabled sources (bounded async,
  per-source timeout), merges round-robin with workKey-then-recording dedupe,
  and keeps per-source provenance on every row.
- Coverage honesty: a partial result names the unavailable sources with retry;
  an all-failed query is an error, distinct from zero matches; a scoped-to-
  disabled query is explained with a manage-sources action, never broadened;
  offline results are marked cached; cached discovery never claims live.
- Facet chips (transient, resettable, never blocking): source scope, language
  (preferred / all / selected), and a filter sheet (sort, narration, duration,
  listening status, genres). Local facets state their coverage.
- Type tabs (All / Books / Authors / Series / Narrators / Genres) narrow the
  displayed groups, never the providers.
- Browse landing (no query): the federated genre chip bar - the vocabulary
  union across enabled sources.
- Discovery mode header on text queries: [Available audiobooks] [Expanded
  discovery]. Expanded mode is an explicit per-query action (one-time
  disclosure; personal-only scope confirmed first) and adds a labelled
  metadata-only section; switching back removes it with one action.
- Results list rows: cover art, title, author, genre/tag, bookmark icon;
  pagination via load-more.

### 2. Book Detail Screen
- Large cover art
- Title, author, genre
- Description/synopsis
- Chapter list with:
  - Chapter number/title
  - Duration
  - Download status (if downloaded)
- Action buttons:
  - Play (starts from beginning or resume)
  - Bookmark toggle
  - Download all
- Available recordings (v0.1.0): other recordings of the SAME verified work
  (enrichment EXACT workKey) across the enabled sources, listed with
  language / narrator / duration / source; tapping one opens that recording
  explicitly. Same title/author alone never groups; nothing transfers between
  recordings. The server copy stays linked through the existing copy records.
- Metadata-only work page (v0.1.0): expanded-discovery works open a page with
  identity, provenance, three-state availability (available / none in your
  sources / check incomplete), Check availability, Find audiobook and Track
  availability actions - and no play, resume, download, copy, narrator,
  duration or progress affordances.

### 3. Player Screen
- Album art / cover display
- Book title and chapter name
- Seek bar with time indicators
- Playback controls:
  - Skip backward (10s/30s/60s)
  - Play/Pause
  - Skip forward (10s/30s/60s)
- Playback speed selector
- Chapter list (bottom sheet or drawer)
- Download status indicator
- Time remaining display

### 4. Library Screen (Bookmarks)
- List of bookmarked books
- Tab or filter: All / Downloaded
- Swipe to delete bookmark
- Empty state with call-to-action

### 5. Downloads Screen
- List of downloaded books
- Download progress indicators
- Storage usage summary
- Delete option per book
- Auto-cleanup settings

## Navigation (Phase 8 redesign)

```kotlin
sealed class Screen {
    // Bottom-bar tabs
    object Home : Screen()       // start destination
    object Search : Screen()     // labelled "Discover"
    object Library : Screen()    // "All" + "Downloaded" tabs inside
    // Pushed flows (no bottom bar interaction)
    data class BookDetail(val bookId: String, val source: BookSource) : Screen()
    data class Player(val bookId: String, val source: BookSource) : Screen()
    data class Work(val workKey: String, val title: String, ...) : Screen()
    object Settings : Screen()
}
```

Bottom navigation bar: **Home / Discover / Library**. Downloads management
lives inside Library's "Downloaded" tab (no separate tab).

- **Home**: lane stack (v0.1.0 shelf model): Continue Listening (personal,
  source-independent), Recently Available (federated browse merge across the
  enabled sources), Recommended (pure engine over accessible catalogue and
  personal history), Continue Your Series, following lanes and pinned saved
  searches. Each lane carries independent state; one failed remote lane never
  hides the others. The mini-player is the control surface for the current
  book. Metadata-only works never populate a playable lane.
- **Tab semantics**: tapping a tab on the back stack pops everything above it
  (tab state survives); tapping a non-stacked tab pops pushed flows above the
  last visited tab and pushes the new tab. Implemented with explicit
  popBackStack/navigate - deliberately NOT the
  `popUpTo{saveState} + launchSingleTop + restoreState` pattern, which caused
  dead taps and stale-screen resurrection in Navigation Compose 2.10.
- **Bottom bar visibility**: hidden on Player (immersive, own back arrow) and
  Settings (full-screen flow, back arrow). Visible on tabs and BookDetail.
- **Mini-player**: slim bar above the bottom tabs whenever a book is loaded and
  the screen is neither Home nor the Player. Tap opens the full player.
- **Settings**: gear icon in every tab's top bar; full-screen flow with back
  arrow; not a peer of the tabs.
- **Search state**: SearchViewModel is activity-scoped (not nav-entry-scoped)
  so the query, active genres, and results survive tab switches.

## Playback, downloads and updates

### Playback service (F2)

The `PlaybackService` is a Media3 `MediaSessionService`. ExoPlayer decodes;
the manifest declares `foregroundServiceType="mediaPlayback"`.

- **Start path.** The app's own controllers send the custom PLAY_BOOK and
  STOP session commands, granted per controller in `onConnect` and only to
  this app's package; system UI and Bluetooth keep the default session
  commands. One load job serializes loads: a new request cancels the
  previous one.
- **Load generation and the recovery gate.** Every user PLAY_BOOK bumps a
  load generation, so the result of a superseded rebuild fetch is dropped.
  After the error-driven fresh-URL rebuild, playback must progress past the
  recovery point before the error state clears; while a user PLAY_BOOK is
  loading, the rebuild stands down.
- **Error policy.** Network-class errors pause and keep the position. HTTP
  401/403/404/410 rebuild the queue once at the same point with fresh URLs
  (no restore, no session-holder re-set). Decoder and format errors skip the
  chapter, capped, and the counters reset only when playback progresses
  again.
- **Position persistence.** The queue is set with
  `setMediaItems(items, index, position)` in one call. The outgoing book is
  saved before a queue switch. Exit and STOP save the position and clear the
  session holder inside one `NonCancellable` job on the application scope.
- **Progress reporting.** The service reports positions through the
  `ProgressReporter` interface, never through a source client directly (see
  the ABS progress section for the coordinate mapping).

### Downloads (F4, part 1)

- **Units.** A download is a list of units (one per chapter or file part),
  each with its own key. The body is written to `{unitKey}.part` and renamed
  atomically when complete, so a file without the `.part` suffix never looks
  half-written. Range resume reads only from the `.part` file.
- **Per-book lock.** Finalize, the one-transaction row marking, and cancel
  run under one per-book lock in a fixed order: a cancel is submitted inside
  its own lock section after the finalize section, so an in-flight finalize
  can never race a delete.
- **Reconciler (D2).** A start-up worker repairs restored or interrupted
  state: a file that matches the server's total size is re-linked, a
  definite mismatch deletes it, a flagged row whose file is missing has its
  flags cleared, and when verification cannot run (offline, stale URL,
  server down) the file is kept and retried later.

### The updates scan (F8)

- **Per-source baselines.** Each source carries its own baseline: the epoch
  millis of its last completed scan. The first post-upgrade scan seeds
  baselines into the sources enabled at that moment; every other null
  baseline means "never scanned". A scan fetches the source's window,
  compares it against the baseline, and emits only post-baseline matches; a
  scan whose window did not advance keeps the unchanged baseline and window,
  and event ids dedupe.
- **`scan_seen` for cursor-less sources.** Sources without a server-side
  cursor cannot use a baseline. Their unfiltered first page is recorded in
  the `scan_seen` table on a complete success, and only books absent from it
  are emitted.
- **Tracked works.** The bounded scanner recheck emits one deduplicated
  availability event per (work, recording); rescans never repeat it, and a
  failed availability check is never reported as unavailability.
- `update_events` and positions are not pruned; only the search cache has a
  TTL sweep (D8).

### Continue Your Series and the series page (F8.5)

- **Planner rules.** A series' candidate listing arrives already merged by
  `SeriesMerge`; the planner never re-orders or re-numbers. The eligible
  instalment is the first book in the best-evidenced ordering that is not
  finished and not marked read-elsewhere; completeness is never invented, so
  partial knowledge plans only from known books. A cross-source next is
  offered only when both sides carry position labels (the interleaved
  merge); a provider-grouped listing plans from the followed source's own
  section, and when that is exhausted under an ambiguous ordering the series
  gets no guess. A partner next appears only when the listener progressed
  into the partner narration (a partner volume in progress). A partner
  volume whose position label matches a FINISHED own volume is suppressed.
  The current book suppresses its series only while UNFINISHED; a finished
  current book still plans the next instalment. Explicitly skipped series
  are excluded until un-skipped. Same-name series stay distinct by
  provider-scoped id, and a book is planned at most once across series.
- **Lane caching.** Followed-series listings are cached per follow identity
  (follow ids only - partner fields never invalidate the cache) with a
  10-minute TTL. Fetches run in parallel under a bounded concurrency limit
  per rebuild. Position saves re-plan from the cache without a refetch: the
  plan inputs (finished keys, current unfinished key, read-elsewhere marks,
  skipped series, enabled sources) are re-derived locally and compared with
  `distinctUntilChanged`. A lapsed cache refetches on the collector path and
  never cancels a running fetch for the same identity. A failed listing is
  never cached and hides only its own row; Retry refetches.
- **Cross-source resolution.** The resolver caches only verified
  non-matches (a provider 404 is a verified non-match; a failed probe is
  not cached as one), a persisted partner short-circuits the network, and
  every lookup gates on source enablement: a disabled partner source is
  never probed and a persisted partner on it is not used.
- **Series page states.** The followed source's own listing renders before
  the partner resolves; an enabled partner merges into the listing. A failed
  own listing is a named, retryable error. A disabled partner source keeps
  the own listing. An incomplete page (own or partner) shows an explicit
  note; two complete pages show none.

### Copy to server (F4.8)

A copy job stages a book's audio and uploads it to the user's
Audiobookshelf server. The safety rule is that the app never uploads blind:

- **Mandatory pre-upload lookup.** Per attempt the row's status is read
  first, then the server is searched for an existing item. Found: the item
  id is stored and the job goes COPIED without uploading. Inconclusive: the
  row ends FAILED_INCONCLUSIVE and the book is never uploaded. A failed
  lookup never uploads either - the retry-cap path ends FAILED_PENDING_SCAN
  ("on the next scan it would land").
- **The UPLOAD_SENT marker.** Right before the send, the row is marked
  UPLOAD_SENT. Callers enqueue through `markCopyingUnlessSent`, which never
  overwrites a marker row (UPLOAD_SENT or FAILED_PENDING_SCAN) with COPYING:
  a second enqueue of a book whose upload was already sent turns into a
  lookup poll, never a second upload. A user cancel and a detail-side copy
  on a pending-scan row keep the marker too, and a marker row with no
  visible chapters still polls. A retry cap ends the job FAILED_PENDING_SCAN.
- **akniga (D3).** akniga serves one MP3 per book: the single file uploads
  once (chapters sharing a file never upload it twice), and the chapter
  offsets post to `POST /api/items/{id}/chapters` - but only to an item
  reached through this app's UPLOAD_SENT marker, so an item the app did not
  upload never gets its chapters overwritten.
- **Status mapping.** Upload 500s during the poll window end
  FAILED_PENDING_SCAN; 403 maps to FAILED_FORBIDDEN; other failures map to
  FAILED (or FAILED_INCONCLUSIVE for the lookup). The library names the
  failure reason and offers Retry for the retryable statuses.
- **Staging.** Chapter audio is staged as files under
  `files/copy-staging/{copyKey}/`. Staging survives retries (a staged file
  from a previous attempt is reused) and is deleted when the job reaches a
  terminal state. A staging fetch failure never marks UPLOAD_SENT; the
  retry redoes the lookup from the top. For akniga the chapter URLs are
  refreshed before staging.
- **Network constraints.** A copy's constraint is fixed at enqueue:
  UNMETERED when the user gated copies on Wi-Fi, else CONNECTED. The
  `CopyWifiSettingWatcher` observes the setting for the app's lifetime and
  re-enqueues still-ENQUEUED copy work (never a running upload) when the
  setting changes; the queue shows "Waiting for Wi-Fi" from the ENQUEUED
  work state.
- **"Both".** The Device + server destination downloads to the device and
  chains the copy after the last download unit; a copy-after enqueued on a
  pending-scan row stays poll-only.

## Data Persistence

### Room Database
Tables live in `ReadAloudDatabase` (entities in
`data/local/db/entity/`, DAOs in `data/local/db/dao/`). The ones the
catalogue and playback touch:

- `books` - one row per known recording, keyed `(id, source)`. Catalogue
  metadata (title, author, genre, description, cover, duration, language,
  narrator, narration type, series columns, published year, release date,
  `added_at`), the enrichment `work_key`, the stable `first_seen_at`, and the
  user-owned flags: `is_bookmarked`, `is_pinned`, `last_played_at`.
- `chapters` - one row per chapter, keyed `(id, bookId, source)`; positions,
  titles, durations, and for offset-chapter providers (akniga) the clip start
  and duration inside the single MP3. A `chapters` row also tracks its
  download state.
- `playback_positions` - one row per recording, keyed `(bookId, source)`:
  `chapter_id`, `position_ms`, `updated_at`, and `removed_at` (the
  continue-listening removal mark; removal parks the row in the trash and
  never deletes listening history).
- `server_copies` - books copied to the user's Audiobookshelf server.
- `search_cache` - federated page cache with TTLs (pruned by the periodic
  scan worker).
- `update_events`, `follows`, `tracked_series`, `series_books`,
  `work_states`, `enrichment` - the updates feed, follows, series tracking
  and enrichment records.

### The cache merge rule (F1)
Re-caching a book never destroys user data. The old `INSERT OR REPLACE`
upsert was delete-then-insert: a re-cache cascaded the chapters away and
reset the flag columns. The rule now is:

1. `INSERT OR IGNORE` writes a new book row; an existing row is never
   replaced.
2. A targeted `UPDATE` refreshes metadata columns only. Two columns are
   preserved against incoming nulls: an enrichment `work_key` is kept when
   the incoming value is null (`COALESCE`), and `first_seen_at` is stamped
   only while still null.
3. User-owned flags change only through their own targeted setters
   (bookmark, pin, last-played).
4. Chapters re-cache inside one Room transaction around the book write: each
   incoming chapter inserts-or-ignores and updates its own fields (the
   stored download state is not one of them, so it survives), and stale
   chapters that the new listing no longer contains are deleted only when
   they are not downloaded.
5. Position saves merge into the existing row and never write `removed_at`;
   the removal mark survives playback (the trash keeps live progress).

### DataStore (Settings)
- Audiobook sources: per-source discovery enablement (empty list = all
  eligible; the private server is eligible only when configured). The retired
  "preferred source" value is kept only for lenient legacy decoding.
- Discovery facets and sorts (browse sort, language preference)
- Enrichment opt-in (metadata matching; default off - nothing leaves the
  device while off) and the expanded-discovery disclosure record
- Download size limit, auto-cleanup, playback speed preference
- Update notifications (master switch, muted types, digest cadence)

## Error Handling

### Network Resilience
- The API client retries GET and HEAD only, up to 3 attempts with 1s/2s/4s
  delays, on IO errors, HTTP 5xx and HTTP 429. 429 honours `Retry-After`
  (delta-seconds, bounded at 30s; a longer wait fails fast with a typed
  `RateLimitException` the UI names). Other methods and 4xx pass through
  immediately; a cancelled call never retries; the failed response body is
  closed before a retry.
- Timeouts live per client: API requests carry a 30s per-call timeout; audio
  downloads and streams have none (a body may take as long as it takes).
- Offline detection uses `ConnectivityManager` and requires
  `NET_CAPABILITY_VALIDATED`.
- Offline search and browse either serve the cached page (marked as cached)
  or raise a typed offline error; they never return an empty list that reads
  as "no results".

### akniga.org Session Recovery
- Cookies and the security key live in memory in the site's own cookie jar;
  nothing is persisted.
- A non-JSON, "Hacking" or key-rotated answer resets the security key and
  retries once inside the session lock; two session failures raise the last
  error.
- A `bStateError` answer is a server-side refusal: the site's `sMsg` text is
  shown, nothing is retried.
- Any non-cancellation failure invalidates the session; no failure is cached
  as an empty result.
- Fallback ladder: the token flow fails -> open the book in a browser (the
  site's own player works there). WebView-based fetching stays out of scope
  unless DDoS-Guard fingerprint blocking becomes chronic.

### Audio Playback Errors
- One retry of the current chapter, then advance to the next; after three
  consecutive failed chapters playback stops.
- The player UI surfaces the error kind (server, network, generic).

## Localization

### Supported Languages
- English (en)
- Russian (ru)

### String Resources
```xml
<!-- res/values/strings.xml (English) -->
<string name="app_name">ReadAloud</string>
<string name="search_hint">Search audiobooks...</string>

<!-- res/values-ru/strings.xml (Russian) -->
<string name="app_name">ReadAloud</string>
<string name="search_hint">Поиск аудиокниг...</string>
```

## Performance Optimizations

### Caching Strategy
- **Search Results:** Cache for 1 hour (Room)
- **Book Details:** Cache for 24 hours
- **Cover Art:** Coil disk cache (100MB)
- **Audio Files:** Persistent download (user-managed)

### Image Loading
- Coil with memory + disk cache
- Placeholder for loading states
- Error fallback icon

### List Performance
- LazyColumn with `items()` for efficient recycling
- Pagination for large result sets
- DiffUtil for list updates

## Security Considerations

### Audiobookshelf Credential Storage
- The server password and the session JWT are stored encrypted in a dedicated
  secrets DataStore (`SecureSecretStore`), encrypted with an AndroidKeyStore
  AES-GCM key that never leaves the hardware-backed store. Silent re-login
  needs the password at rest because Audiobookshelf has no refresh tokens.
- A decrypt failure (Keystore key lost, for example after a backup restore)
  deletes the blob and surfaces a visible UNAUTHORIZED state - never a silent
  half-session.
- A one-time copy-then-delete migration moved the JWT out of the plain
  settings DataStore; an interrupted migration falls back to the legacy plain
  token so no user is logged out.
- Credentials are cleared from the Compose state on submit and on disconnect;
  disconnect also clears the remembered download destination.
- The auth header is attached only to requests that match the stored,
  normalized server base (scheme, host, port and path prefix), so the token
  never reaches another host or a neighbour port.
- robots.txt conflict (akniga): the `/ajax/` endpoints the player flow uses
  are disallowed for all user-agents. Accepted for personal use with minimal
  request volume and no redistribution.

### Network Security
- LibriVox, archive.org, Open Library, akniga.org and Knigavuhe are accessed
  over HTTPS URLs.
- The release network security config permits cleartext globally
  (`base-config cleartextTrafficPermitted="true"`), so a user's LAN
  Audiobookshelf server (commonly plain HTTP) works out of the box.
- The cleartext scope is confirmed, not silent: a scheme-less server URL
  connects over HTTPS first. When the TLS handshake fails, connect stops
  with a dialog - "Connect without encryption?" - which says the password
  would be sent in the clear and offers the plain-HTTP retry. Confirming
  retries over HTTP; cancelling restores the state before the attempt.
  Debug builds additionally use cleartext to loopback for the MockWebServer
  test substrate.
- No sensitive data in logs: release builds log no request lines at all;
  debug builds keep BASIC request logging.

### Backup scope (F9.1)

Cloud backup and device transfer must not carry user audio or secrets:

- `dataExtractionRules` (API 31+) configures both the cloud-backup and the
  device-transfer sections; `fullBackupContent` (API 29-30) configures the
  legacy path. Both exclude the same entries.
- Excluded: `files/downloads/`, `files/copy-staging/` and the secrets
  DataStore file `files/datastore/secrets.preferences_pb` (with its `.tmp`
  sidecar). The Audiobookshelf token and password live in that file.
- Included: the settings store and the updates baseline. `allowBackup` stays
  `true`; the rules narrow the scope.
- A restored device's download rows say "downloaded" while the files are
  gone; the F4.6 reconciler clears those flags at app start.
- `BackupRulesTest` parses both resources and the manifest and asserts the
  exclusions.

## Testing Strategy

Four layers (details in IMPLEMENTATION_PLAN.md):

### Unit Tests
- Repository implementations, DAOs, cache eviction, position math
- Token manager logic, search result parsing (against recorded fixtures)

### E2E Tests (every user-facing control)
- Compose UI tests on emulator against fake repositories and MockWebServer fixtures
- Three automation levels: Compose UI (L1), MediaController (L2), adb keyevent/UiAutomator (L3)
- Full control matrix in IMPLEMENTATION_PLAN.md Phase 7; deterministic and runnable locally on an emulator

### Integration Tests (tagged, manual, pre-release)
- Live LibriVox API, live akniga token flow

### Manual Register
- Explicit list of controls automation cannot cover (real headset hardware, phone-call audio focus) - documented, never silently skipped

## Build Configuration

### Gradle Dependencies (key libraries)
```kotlin
dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    
    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.01.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose")
    implementation("androidx.navigation:navigation-compose")
    
    // DI (KSP preferred over kapt for build speed)
    implementation("com.google.dagger:hilt-android:2.48")
    ksp("com.google.dagger:hilt-compiler:2.48")
    
    // Networking
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.jakewharton.retrofit:retrofit2-kotlinx-serialization-converter:1.0.0")
    
    // Database
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    
    // Media3 (1.11.x requires compileSdk 36)
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    
    // Image Loading
    implementation("io.coil-kt:coil-compose:2.5.0")
    
    // WorkManager
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    
    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.0.0")
}
```

## Multilingual Catalogue and Discovery (Phase 10+)

**Status:** designed 2026-12-06 from `MULTILINGUAL_CATALOGUE_DESIGN.md` (revision 2).
This is the proposed technical strategy, prepared for review; nothing here is
implemented yet. `IMPLEMENTATION_PLAN.md` Phases 10-16 turn it into tasks. The
product document governs desired behaviour, acceptance criteria, and scope
boundaries; this section governs architecture, data, dependencies, and sequence.

### Research findings (verified 2026-12-06)

Two investigations ran against live services. They are recorded here because they
change the design and would otherwise be re-derived.

**Audiobookshelf (server v2.38.0; verified against a source clone matching the
running version plus the live test server):**

- The server computes all Home shelves for a library at
  `GET /api/libraries/:id/personalized`. It returns shelf objects
  `{id, label, labelStringKey, type, entities, total}` with ids
  `continue-listening`, `continue-reading`, `continue-series`, `recently-added`,
  `recent-series`, `discover`, `listen-again`, `read-again`, `newest-authors`.
  The official app makes exactly one request. ReadAloud reuses this for
  server-source shelves instead of reimplementing shelf logic. The `discover`
  shelf is random, not a preference model, so it is a candidate source, never the
  recommendation brain.
- Series are first-class in ABS: a `series` table plus a `bookSeries` join with
  `sequence` (a string, ordered numerically). A book can belong to several
  series. Item JSON carries `media.metadata.series = [{id, name, sequence}]`.
  `GET /api/libraries/:id/series/:seriesId?include=progress` returns ordered
  books plus `progress.libraryItemIdsFinished`, and the server computes the
  "next unfinished book" (`getContinueSeriesLibraryItems`). ReadAloud reuses the
  server for ABS series detail and next-book rather than deriving from metadata
  strings.
- Collections are user-created groupings, separate from series. Not needed for
  series; optional for a curated shelf later.
- `GET /api/libraries/:id/items` supports server-side filtering via `filter`
  (groups: `progress.*`, `series.<id>`, `authors.<id>`, `genres.<g>`,
  `narrators.<n>`, `languages.<l>`, `tags.<t>`, `publishers.<p>`, `missing.<f>`,
  `publishedDecades.<d>`, `recent`, `abridged`) and ordering via `sort` + `desc`.
  Language, narrator, genre, author, and series filtering are all available
  server-side for the ABS source.
- `GET /api/libraries/:id/search?q=` returns entity-grouped results:
  `{book: [{libraryItem}], narrators: [{name, numBooks}], tags, genres, series,
  authors}`. This is the entity search ReadAloud wants, already provided by the
  server for ABS. There is no cross-library search; fan out client-side.
- `GET /api/libraries/:id/filterdata` returns every filterable value for a
  library in one call (authors, genres, tags, series, narrators, languages,
  publishers, publishedDecades, counts). The best single source for ABS
  browse/filter UI.
- Progress: `GET /api/me/progress`, `PATCH /api/me/progress/batch/update`, and
  `GET /api/me/items-in-progress?limit=` (a ready cross-library continue list).
  Current payload fields are `progress` (0-1), `currentTime`, `duration`,
  `isFinished`, `lastUpdate`; the legacy `progressNum`/`progressPercent`/
  `listenTime` do not exist in v2.38.0.
- All discovery endpoints above need only a logged-in user with library access;
  none require admin.

**Public provider APIs (verified with live requests 2026-12-06):**

- **The LibriVox API has no server-side language filter.** `languages`/`language`
  are silently ignored. The only language signal is a book-level `language` field
  (English display names); section-level language is unreliable. There is no
  `section_type` field and no genre-listing endpoint (`/api/feed/genres` returns
  500). `limit` paging caps at 500. What it does provide: `title`/`author`/
  `genre` (exact) /`since` filters, per-section `readers` (narrators), `genres[]`,
  `copyright_year`, and an `authors` feed. Consequence: multilingual browsing
  cannot rest on the LibriVox adapter; it leans on Internet Archive.
- **Internet Archive is the multilingual backbone.** `advancedsearch.php` with
  `q=collection:librivoxaudio AND mediatype:audio AND language:deu` (ISO 639-2)
  gives server-side language filtering across 21,984 LibriVox items. The metadata
  API yields per-chapter download URLs in three quality tiers plus a single-file
  m4b; a `format` field separates real audio from derivatives (ZIP, BitTorrent,
  OCR, cover art). Downloads 302-redirect to nodes with range support and CORS.
  LibriVox mirrors are identified by collection `librivoxaudio` and the
  `_librivox` identifier suffix.
- **Wikimedia Commons is feasible but niche.** MediaWiki API (categorymembers
  capped at 500 with `cmcontinue`, imageinfo with url/mime/extmetadata). Audio is
  small, scattered across subcategories, mostly ogg/opus, and dominated by
  CC BY-SA, so it needs a per-file attribution UI. Best as a supplementary source.
- **Enrichment sources check out.** Open Library search returns work/edition
  identity and first-publish-year unauthenticated. Wikidata resolves author names
  to QIDs with CC0 data and exposes VIAF/GND/LoC identifiers. Both only require
  polite request behaviour (descriptive User-Agent, honour 429).

### Confirmed defects in the shipped ABS integration (v0.0.12)

Two functional defects surfaced during this analysis and were confirmed against
the live test server. Both live in shipped Phase 9 code and are fixed first
(Phase 10, Task 10.1):

1. **Server-source text search returns zero books.** `AbsClient.search` parses the
   `/api/libraries/:id/search` response as `AbsItemsResponse` (which reads
   `results`), but the endpoint returns `{book: [{libraryItem}], narrators,
   genres, series, authors, tags}` with no `results` key. The suite missed it
   because no test typed a query against the server source, and the browse
   fixture used the (correct) items shape. Fix: parse the entity-grouped envelope
   and unwrap `book[].libraryItem`. The grouped shape also gives ABS entity
   search for free.
2. **Server-source sort direction is inverted.** `AbsClient.items` sends
   `sortDesc=true/false`; the server ignores that parameter and reads
   `desc=1/0`. "Newest" (addedAt desc) therefore returns ascending, oldest first.
   Fix: send `desc=1`/`desc=0`.

Both land with regression tests against the real response shape (recorded
fixtures), and the browse/search fixtures are corrected so the bugs cannot recur.

### Domain model extensions

`Book` gains defaulted fields, backward-compatible because old cached search JSON
parses through the defaults and the shared `Json` already uses
`ignoreUnknownKeys`/`coerceInputValues`. The same fields are carried on `BookEntity`
and the Book<->BookEntity mappers, so bookmarked and offline books persist them, not
just the search-cache JSON path:

- `language: LanguageTag?` - carries the normalised tag (e.g. "de") AND the
  source-native raw value (IA ISO 639-2 "deu", LibriVox display name "German", ABS
  filterdata value). Server-side filters always use the native value. null means
  unknown.
- `narrator: String?` - primary narrator display name
- `narrationType: NarrationType` - HUMAN / SYNTHETIC / UNKNOWN (default UNKNOWN)
- `genres: List<String>` - the full genre list (the existing single `genre` stays
  as the primary for backward compatibility; genre following and the favourite-genres
  shelf need all of them, and the ABS mapper currently keeps only the first)
- `seriesName: String?`, `seriesPosition: String?` - preserved as provider labels,
  never coerced to integers
- `publishedYear: Int?` (original literary work), `releaseDate: Long?`
  (recording), `addedAt: Long?` (provider catalogue addition), `firstSeenAt: Long?`
  (personal-library / first-observed-by-ReadAloud) - the four distinct date kinds,
  nullable and source-labelled. `firstSeenAt` is stable; `cached_at` is not (it is
  refreshed on re-cache). "Newly discovered by ReadAloud" labels use `firstSeenAt`,
  never a provider release date.
- `workKey: String?` - stable work identity where known (Open Library work key or
  Wikidata QID); null when unknown. Only opt-in enrichment (Phase 16) supplies it,
  so work-level suppression and cross-source dedup are best-effort without it and
  fall back to recording-id-only suppression, never title/author merging.

**Edition identity is explicit, not inferred.** A recording's `language` is the
text-edition proxy. Equivalence between recordings is never inferred from
title/author (product doc section 7.2). A dedicated `editionKey` is out of scope
until a trusted identifier exists.

New domain types: `Follow`, `SavedSearch`, `Series`, `SeriesBook`, `UpdateEvent`,
`SourceCapabilities`, `Shelf`/`ShelfItem`, `EntityType`, `NarrationType`,
`LanguageTag`.

`LanguageTags.normalize(raw)` maps three-letter codes AND common English display
names (German, French, Russian, Japanese, Spanish, Italian, Portuguese, ...) to the
normalised tag, preserves regional/script subtags, and returns null for unknown
values (never guesses from script). The normalised tag and the source-native value
are both retained on `LanguageTag`. `displayName` comes from `java.util.Locale`.
Unit-tested against an alias table including display names.

### Database migrations (additive only, per phase)

Migration 2 to 3 (Phase 10) is **additive on `books` only**: new nullable columns
(language, language_native, narrator, narration_type, genres, series_name,
series_position, published_year, release_date, added_at, first_seen_at, work_key).
Nothing is dropped or altered; existing rows read back as "unknown".

- **Genres are a JSON list column** on `books`, not a join table. This persists the
  full list (fixing the single-genre data loss) with no invasive change to the
  BookDao hot path. Phase 12's genre following reads the list from there, or
  promotes it to a join table if a query pattern (e.g. "books in genre X") demands
  it; that would be its own migration.
- **Feature tables land in their consuming phase's migration**, not all in 2 to 3:
  `follows`/`saved_searches` in Phase 12, `series`/`series_books` in Phase 13,
  `update_events` in Phase 15, `enrichment`/`work_states`/`rec_feedback` in Phase
  16. Each is additive with the indexes/foreign keys its queries need. This is the
  plan's risk-D5 option ("each consuming phase may need its own migration"), chosen
  over one large migration so Phase 10 does not carry unused entities for features
  that land weeks later.
- `MIGRATION_2_3` is hand-written, schema is exported (3.json), and a
  `MigrationTestHelper` test seeds a **v1** database, runs the full **1->2->3** path
  (real installs may be at v1), and asserts bookmarks, positions, and
  `server_copies` (created by 1->2) survive while the new columns read and write.
  This is the project's first migration test. Queued worker inputs
  (`AbsCopyWorker`, `ChapterDownloadWorker`) are unaffected. `publishedYear` maps
  from the ABS `String?` with a safe parse.
- Downgrade note: an older app cannot open a newer database (Room schema-version
  check); downgrade means reinstall. Documented as a known limitation, consistent
  with the existing `fromStored` leniency for source values.

### Source capabilities

`SourceCapabilities` per `BookSource`: `supportsLanguageFilter`,
`supportsSeries`, `supportsAuthorBrowse`, `supportsNarratorBrowse`,
`supportsGenreBrowse`, `supportsEntitySearch`, `supportsDownload`,
`supportsCopyToServer`, `licenseNote`. A `SourceCapabilityRegistry` is injected
into UI and ViewModels, replacing the hardcoded `serverConfigured` checks. The
destination sheet and search filters query capabilities rather than source names.
New providers declare their capabilities; the eligibility manifest below drives
`supportsCopyToServer` and the license note.

### Language settings and filtering

- `AppSettings.preferredLanguages: List<String>` (normalised tags; empty means all
  languages) plus `narrationPreference: NarrationPreference` (ANY / HUMAN_ONLY).
  `HUMAN_ONLY` hides SYNTHETIC but keeps UNKNOWN with its label; it never silently
  treats UNKNOWN as human. Persisted in DataStore, edited in Settings.
- `SearchQuery` gains `language: String?` and `narrationType` filters. Each source
  builds its filter from the **source-native value** carried on `LanguageTag`, never
  the normalised tag: Internet Archive uses ISO 639-2 (`language:deu`), ABS uses its
  `filterdata` language value (`languages.<native>`), LibriVox filters client-side on
  the raw display name. The ABS `filterdata` language value format is probed
  before implementation (Task 10.7), not assumed. Unsupported filters are never
  presented as effective.

### Home shelves

- `Shelf` model: id, title, `List<ShelfItem>` (a Book plus optional decorations:
  progressFraction, reasonLabel, seriesLabel, isResume), per-lane state
  (Loading/Success/Empty/Error), and an optional See-all route.
- One shared `BookCard` composable (cover-first, progress indicator, explicit
  resume action) serves every lane, personal and public.
- `HomeViewModel` produces `List<Shelf>` with independent per-lane loaders, so a
  failed remote lane never hides personal lanes. Shelves: Continue Listening
  (local positions plus ABS progress merge), Continue Your Series (local series
  state plus ABS continue-series), New From Your Favourites (follows), Recommended
  for You (engine), New in Your Favourite Genres, Recently Available (enabled
  sources plus ABS recently-added), Explore Genres, and pinned saved-search
  shelves.
- Cold start (no history or follows): omit personal lanes, show Recently
  Available, Explore Genres, and curated starter collections. Generic suggestions
  are never labelled personalised.
- Shelf preferences: show/hide/reorder optional shelves, restore defaults
  (DataStore).
- Phase 11 ships a subset of shelves (Continue Listening, Recently Available,
  Explore Genres, cold-start); the full default order completes at Phase 15 as the
  following/recommendation/series shelves land. This incremental delivery is
  intentional.
- The current book folds into the first Continue Listening lane. **The hero card is
  removed (maintainer-approved 2026-12-06) and the mini-player becomes the
  persistent Home control surface, so it is shown on Home** (the current
  `currentRoute != Home` gate is dropped). Full controls (seek/skip/speed) remain on
  the player screen. The shipped `HomeE2ETest.miniPlayerHiddenOnHome` test is
  inverted to assert the mini-player is present and functional on Home.

### Audiobookshelf reuse (private-library scope)

The server's personalised shelves, series, search, filterdata, and progress are
reused for the ABS source rather than reimplemented:

- Server-source Home shelves (Continue Your Series within the server, Recently
  Added, Discover) map from `/personalized`.
- Series detail and next-book come from `/series/:id?include=progress` and the
  continue-series shelf.
- Entity search and browse filters come from `/search`, `/filterdata`, and the
  `filter` params.
- Cross-source personal shelves (Continue Listening across all sources, Your
  Updates, Recommendations) are ReadAloud-level layers over local Room state plus
  ABS progress, because the server shelves are private-library-scoped and must not
  be treated as a complete international catalogue (product doc section 7.3).
  Private metadata never leaves the device except toward the configured server.

**These endpoints and fields are not all in the current code.** `AbsApi` today has
only login, libraries, items, item, progressAll, progressUpdate, downloadItem, and
upload; there is no `/personalized`, `/series`, typed `/search`, `/filterdata`, or
`/items-in-progress`, and `AbsMetadata` carries only a `seriesName` string (not the
real `series: [{id, name, sequence}]`, `language`, or narrator(s)). Task 10.7
extends `AbsApi`/`AbsMetadata` and extracts a shared MockWebServer-based ABS test
harness (the repo has no `FakeAbsServer` class; earlier references to one are
corrected), so Phases 12-15 test against the real response shape from one corrected
fixture source.

### Series (cross-source)

- Local `Series`/`SeriesBook` (Room) cache provider series info and membership
  with position labels. ABS series identity (series id plus sequence) maps for
  follows and cross-source shelves.
- Series detail page: ordered books, completion status, follow/unfollow, Find Book
  for missing instalments (explicit and labelled), and mark-as-read-elsewhere via
  `work_states` (work-level, reversible, never fabricating a playback position).
- Continue Your Series: one eligible next instalment per active series; suppressed
  while an instalment is actively playing; "missing" (known but unavailable, with
  Find Book) kept distinct from "next available"; explicit reversible skip. A
  complete series is never invented from a partial library.

### Following and Your Updates

- `FollowRepository` (Room `follows`): follow/unfollow authors, series, narrators,
  genres. Provider-scoped identity (`source + externalId`) avoids false merges of
  same-name entities. Follow state stays separate from bookmarks and progress;
  unfollowing deletes no books, history, or downloads.
- Follow/Unfollow appears on book detail and entity pages, with a consolidated
  management view in Library.
- Your Updates: `UpdateRepository` plus a periodic WorkManager scan of enabled
  sources for new items matching follows; idempotent events (deduped by bookKey
  plus reason), seen/dismissed state, combined reasons, first-catalogue-scan flood
  suppression, and an in-app feed. Notifications are opt-in with a daily/weekly
  digest. A disconnected private source is never fetched through public services.

### Recommendations

- A pure `RecommendationEngine` (unit-tested, no network inside the engine):
  signals from explicit follows, preferred genres and languages, series
  relationships, completed and saved books, and narrator preferences; candidates
  from accessible catalogues plus already-cached metadata; bounded, cancellable
  fetches.
- Every suggestion carries an intelligible reason grounded in real signals
  ("Next in your series", "Because you follow X", "New in your favourite genre",
  "Narrated by someone you follow"). No fabricated history or explanations.
- Suppression: exclude unavailable items, the current book, completed works, and
  alternate recordings of completed works; enforce diversity (no overconcentration
  on one author or genre); dedupe equivalent recordings. Feedback (dismiss / Not
  interested) suppresses candidates, persists, and offers undo/reset without losing
  playback history.
- The ABS `discover` shelf (random) is a candidate source, not the ranking brain.

### Entity search and saved searches

- `SearchQuery.entityType` (BOOKS/AUTHORS/SERIES/NARRATORS/GENRES/ALL).
  `EntitySearchRepository` fans out per source and merges into grouped results,
  isolating per-source failures.
- ABS reuses `/search` (already grouped) plus `/filterdata`. LibriVox uses the
  `authors` feed. Internet Archive uses faceted search. Entity pages
  (Author/Series/Narrator/Genre) list works and recordings with Follow.
- Saved searches: save a named query plus entity type, filters, sort, and source
  scope; rerun from Library; edit/delete rather than freezing a result list;
  optionally pin as a Home shelf. Unsupported filters are reported accurately and
  never silently broadened.

### New public providers and eligibility

- A committed collection-level eligibility manifest (reviewable JSON): approved
  collections with quoted evidence (for example the IA `librivoxaudio` public-domain
  statement), credits, licence, per-action eligibility (play/download/copy), and
  verification date. Runtime per-file filtering excludes non-audio and derivative
  files and detects LibriVox mirrors. Unknown rights never imply permission.
- `InternetArchiveBookRepository` (`BookSource.INTERNET_ARCHIVE`): advancedsearch
  plus the metadata API; ISO 639-2 language mapping; three quality tiers plus m4b;
  download through the 302-redirect with range support.
- `WikimediaBookRepository` (`BookSource.WIKIMEDIA_COMMONS`): MediaWiki
  categorymembers plus imageinfo; ogg/opus handling; per-file CC BY-SA attribution
  UI.
- New enum names need a compile check (the toolchain previously mis-resolved
  `AUDIOBOOKSHELF`); keep the lenient `fromStored`.
- **Audio-type chips (owner decision 2026-12-06):** IA query mode offers
  All audio / Audiobooks / Podcasts. IA's metadata classifies audio only
  approximately (podcasts carry a reliable subject marker; audiobooks are
  identifiable via known collections - librivoxaudio, folksoundomy_audiobooks -
  or self-tagging; most items carry no marker), so Audiobooks is a ranking
  preference, not a hard filter: tagged hits come first and untagged audio
  follows, served by a duplication-free merged pagination (the tagged/rest
  split is an exact set difference, verified live: 20 + 381 = 401 for one
  term). Podcasts filter on IA's subject marker. Query-mode pagination also
  got its first real implementation: load-more used to append feed pages to
  search results; it now paginates the search itself.
- **Scope decision 2026-12-06 (owner):** the Internet Archive source was expanded
  from the `librivoxaudio`-only manifest entry to ALL archive.org collections
  (wildcard `*` entry, manifest v2), after being shown that most items carry
  unverified rights and that the Hobbit-class recordings in question are
  commercial uploads. Search terms are matched in title/creator/series only:
  IA's default full-text matching returned books whose metadata never contained
  the word (verified live). The LibriVox entry remains as the documented
  public-domain subset; rights for everything else are unverified and labelled
  as such in the manifest and the source licence note.

### Metadata enrichment (opt-in)

- `EnrichmentRepository`: Open Library (work/edition identity, first-publish-year)
  and Wikidata (author QID, VIAF/GND/LoC), under CC0-equivalent data. Opt-in,
  default off. Private titles, server identifiers, follows, and history are never
  sent to public enrichment without an explicit, scoped user choice. Cached with
  provenance (source, confidence, verifiedAt); never overwrites reliable original
  metadata or stable IDs. Ambiguous matches stay unlinked. User corrections take
  local precedence.

### Privacy boundaries

- Private library metadata and credentials stay on the device and the configured
  server. Public enrichment is opt-in and receives no private data by default.
  Public adapters never receive ABS auth. Enrichment and catalogue fetches are
  cached and bounded, never per-card.

### Dependencies

No new third-party dependencies. Retrofit/OkHttp/kotlinx-serialization cover
Internet Archive, Wikimedia, Open Library, and Wikidata; Room covers the new
tables; WorkManager covers the updates scan; DataStore covers settings. Language
normalisation is hand-rolled plus `java.util.Locale`.

### Testing strategy

Each phase lands with unit plus instrumented E2E tests and a control-matrix row in
`docs/e2e-testing.md`. Fixtures use real recorded API shapes; the ABS defect fix
shows why, since a fixture that matches the client's assumption instead of the
live server hid a shipped bug. The existing suite (41 unit, 82 instrumented at the
2026-12-06 baseline) stays green at every phase boundary. Live provider and
device smoke tests are tagged manual.

## Continue Listening removal & trash (0.3.0)

Design source: CONTINUE_LISTING_REMOVAL_DESIGN.md (rev 3, outside the repo);
implementation plan: CONTINUE_LISTING_REMOVAL_PLAN.md (rev 2, phases R0-R6).

**State model.** A removed book is a saved playback position marked with a
removal timestamp (`playback_positions.removed_at`, nullable; NULL = active).
One row per (book, source) keeps the position, the progress and the trash
state together. Removal parks the row with its position; permanent deletion
erases the row (the book then behaves like a never-played one); downloads,
bookmarks and server copies are separate records and survive both.

**Save-path invariant.** Position writes go through a preservation upsert: a
transactional targeted UPDATE of the position fields, with INSERT OR IGNORE
only when the row is absent (SQLite 3.22-safe at minSdk 29 - the
`ON CONFLICT DO UPDATE` syntax is unavailable there). The write is never a
full-row replace and never touches `removed_at`, so the periodic ~5s saves of
an active session cannot silently un-remove a book; only an explicit play
start does.

**Play-start restore and session identity.** The playback service's
`loadAndPlay` is the single play-start choke point: once the queue is
successfully built it clears the removal mark and sets the
`PlaybackSessionHolder` - the book the loaded session holds. A book whose
queue cannot be built (empty chapters, failed load) restores nothing, so a
broken item never masquerades as restored. The block scope of permanent
deletion is the loaded session - playing, paused or ended - until
stop/destroy, because a resume, a replay after natural end or a destroy
re-save would resurrect a purged row.

**Consumer inventory.** The position observations stay UNFILTERED; the list
surfaces filter. Filtering surfaces: the Home continue lane, the Library
continue merge, the trash (removed only), the mini-player fallback identity
and the cold-open restore. Unfiltered by contract (a new consumer must be
classified against this list): the series planner's finished set and
current-book key, the recommendation completed-suppression and last-current
key, the series-detail per-volume state, the discovery listening facet and
the book-detail resume. Recommendation CANDIDATES ride the lane filter (a
removed book is not re-recommended; a removed FINISHED book stays suppressed
through completedKeys - accepted classification).

**Mini-player and cold open.** While a session is live the mini-player shows
the session's book regardless of removal state - the position table's
most-recent row would flip to the second book the moment the session's book
is removed, so the session identity comes from the holder, not the table. The
fallback identity (no live session) is the most recent NON-removed position,
and the resume position comes from that same resolved identity (no
identity/position mix-ups). Cold open takes identity and position from the
one most-recent row and restores NOTHING when that row is removed - the app
never auto-plays the second-most-recent book, which the listener did not pick.

**The trash.** The Library entry row carries a Trash entry with a numeric-only
badge counting position rows (hidden at zero). The trash lists removed books
with title, author, source/recording identity, LIVE progress (a removed book
still playing keeps updating) and removal time; tapping a row opens the book
detail - the play affordance for exactly the books the trash exists for.
Per-book Restore and Delete permanently, plus Empty trash, confirm with the
irreversibility wording; permanent deletion of the session-held book is
blocked with "still loaded in the player", and empty trash deletes every
removed book except the session's and reports what was kept. There is no undo
for permanent deletion; the snackbar undo covers the most recent removal only
(standard Compose replacement), the trash covers the rest.

## Future Enhancements (Out of Scope for MVP)

- Sleep timer
- Book sharing via Android share sheet
- Home screen widgets
- Cross-device sync
- Offline search (cached catalog)
- Playlist creation

Additional audiobook sources and audiobook recommendations were on this list and
are now planned in "Multilingual Catalogue and Discovery" (Phases 10-16).

## Project Setup Steps

1. Create new Android project in Android Studio
2. Configure Gradle with Kotlin DSL
3. Set up Hilt dependency injection
4. Create package structure (data, domain, ui)
5. Implement Room database and entities
6. Build LibriVox API client
7. Build akniga.org scraper and token manager
8. Create repository implementations
9. Build UI screens with Compose
10. Implement Media3 playback service
11. Add download manager with WorkManager
12. Implement localization (en/ru)
13. Add error handling and retry logic
14. Test on devices/emulators
15. Optimize performance and polish UI

## Design Principles

- **Simplicity:** Clean, intuitive UI without clutter
- **Performance:** Fast search results, smooth playback
- **Reliability:** Graceful error handling, offline support
- **Accessibility:** Material 3 theming, proper contrast, talkback support
- **Localization:** Full English and Russian support