# Litres Provider - Design

**Status:** Draft rev 2 (2026-12-12): rewritten after the independent Kimi
K3.1 Pro review of rev 1 (22 findings: 2 blockers, 14 majors, 6 minors); all
findings incorporated. Implementation plan: pending.
**Date:** 12 December 2026 (rev 1 and rev 2)
**Basis:** `LITRES_INVESTIGATION.md` (2026-12-07; API surface, entitlement
gating, trial streaming and ratings/reviews verified live, anonymous). This
document follows the `YANDEX_PROVIDER_DESIGN` / `LIBROFM_PROVIDER_DESIGN`
patterns (`DESIGN.md`), per the owner instruction that the Yandex tiered
design is the template. Evidence grading used throughout: **verified** =
observed live and recorded in the investigation/fixtures; **design analysis**
= derived from captured payloads but not yet fixture-pinned; **K0** = unknown,
to be pinned by the fixture phase (section 11). Claims the review found
overstated are re-graded here (open question 10).

## 1. Summary and goals

Add Litres (litres.ru, ЛИТРЕС: the largest Russian audiobook store) as an
**opt-in audiobook source** with a tiered entitlement model:

1. **Anonymous discovery** - search, metadata, chapter listings, genre
   vocabulary and ratings federate into the unified catalogue for everyone
   (verified anonymous JSON API; no scraping anywhere in this design).
   Anonymous calls never carry credentials - signed-in or not (section 5).
2. **Store's own trial tier** - every book with an official fragment streams it
   inline as an ephemeral preview (the libro.fm sample pattern); unentitled
   books deep-link out to purchase. The app never transacts.
3. **Entitled playback** - a signed-in user's purchased and active-subscription
   books get full chapter streaming and downloads through the existing
   player/worker infrastructure with **session-cookie attachment** on the audio
   host (verified 403 anonymous). Entitlement is a per-load computed tier and a
   per-chapter playability predicate (section 3), never a persisted property.

Non-goals and deferrals: section 10.

## 2. Owner decisions (adopted)

| Decision | Adopted | Rationale |
|---|---|---|
| 2.1 Posture | Accepted (mirrors Yandex 6.1 / libro.fm 2.1): user's own account, personal use, entitlements respected, no DRM circumvention, no redistribution, minimal request volume, opt-in only. Litres operates active anti-piracy tooling ("API Антипиратство"); the app renders the store's own boundaries and never extends them. `is_drm=true` books get no inline audio at all. Evidence grade: anonymous denial of chapter audio is **verified**; authenticated success and cookie sufficiency are **K0** (open question 10) | The API is the store's own web-player surface, used anonymously exactly as the site uses it; entitled access is the user's own session only |
| 2.2 Access model | **Tiered** per the Yandex design (owner instruction 2026-12-12): anonymous discovery + trial preview + entitled playback | The owner named the Yandex design as the template; the tiered surface it specifies is already built (Y2) |
| 2.3 Copy-to-server | **Currently entitled at copy time** (owner decision 2026-12-12, **confirmed purchased + active subscription** 2026-12-12): a signed-in user's purchased **or active-subscription**, non-DRM books may be copied to their own ABS server. Rev 1 called this "owned only" - renamed because the copy is entitlement-time-gated, not ownership-gated, and the honest name must not imply otherwise. **Stated plainly: an ABS copy persists.** There is no server-side revocation or purge when a subscription lapses; the gate controls what enters the copy path, not the copied audio's lifetime. Not gated on download-first: unlike libro.fm, Litres chapters have remote per-chapter URLs, so copy staging fetches them directly under the same credential rules as downloads | A server copy is entitlement-blind (an ABS server can host multiple accounts); the gate keeps licensed audio out of the copy path for anonymous/trial/DRM content and requires the user's own live entitlement at the moment of copying. Enforced at four layers against the real control flow (section 7) |
| 2.4 Ratings scope | **Badges + reviews** (owner decision 2026-12-12): star badge (avg + count) on cards and the detail header, plus a cursor-paginated customer-reviews section on the detail screen | Ratings ride existing payloads at zero request cost (investigation 1.4); reviews are one anonymous endpoint |
| 2.5 Offline ownership | **Durable - an explicit owner policy**: downloaded MP3 chapters keep playing after sign-out, session expiry, or a later non-entitled response. Entitlement features (fresh entitled details, new downloads, copy) require a live session; playback-time checks stay out of the player beyond the playability predicate (section 3). This policy does NOT depend on any claim that no revocation surface exists - the investigation does not establish that (rev-2 correction, review finding 22) | Litres chapter files are DRM-free MP3s delivered against the user's own entitlement; the ABS/downloads "your files" mental model applies |

## 3. Settled UX decisions

**The playability predicate (the single entitlement gate; review blocker 1).**
Rev 1's "chapter rows exist only when entitled" invariant is replaced by a
transition-safe predicate, because rows persist across entitlement changes
(durable ownership, decision 2.5) and the generic play/download paths consult
no gate today:

```
LitresPlayback.canPlayRemotely(chapter, tier) = tier.entitledNow   // fresh, this detail load
LitresPlayback.canPlayLocally(chapter)        = chapter.localPath != null && File(localPath).exists()
LitresPlayback.canDownload(chapter, tier)     = tier.entitledNow   // enqueue AND retry AND worker re-assert
```

- `tier.entitledNow` is the freshly computed tier of the CURRENT detail load -
  never a cached or persisted entitlement (the Yandex tier rule).
- Applied at: the detail screen's Play and Download buttons (today
  unconditional - new gating work), `PlaybackService` queue construction (the
  LITRES chapters filter beside the existing librofm predicate; the remote-URL
  fallback is unreachable for unentitled rows - a defensive filter, asserted in
  tests), resume/restore paths, error-driven queue rebuilds, the download
  entry points (whole-book, per-chapter, retry from the library) and the copy
  layers (section 7).
- **Tested states:** signed-out, session-expired, later non-entitled response
  (decision 2.5's durable case), partial download, eviction (file deleted, row
  remains - unplayable honestly, no localPath lie), missing-file (row exists,
  file gone).

**Tier rendering.** Litres' entitlement boundary is per-BOOK. The detail
screen states show five shapes, all designed states - never generic errors.
The tier is recomputed on every detail load; the repository never returns a
cached tier (section 6):

- **Entitled** (signed in; purchased or active subscription; `is_drm=false`):
  ordinary chapter list, streaming playback, download and copy affordances.
- **Unentitled / signed out with a trial** (`preview_file_id` present): a
  chapter-count line rendered from the anonymous `files/grouped` listing
  (carried in `trackCount`), a **trial row** ("Listen to the fragment")
  streaming `get_mp3_trial/{bookId}.mp3`, and a **buy row** - RUB price
  (`prices.final_price`) + "Open in Litres" deep link to the book's `url`.
  The anonymous tier persists no chapter rows (section 6); nothing
  locked-looking is maintained.
- **Unentitled without a trial**: buy row only; the trial row does not render.
  K0's corpus sweep records how common this is (expected rare).
- **Session expired** (a stale-session response on an entitled flow): the
  "Session expired, sign in again" row (the Yandex Expired state) - distinct
  from unentitled, which never prompts re-login (review finding 4). The
  expired state is carried on the returned details (`litresSessionExpired`),
  not as a swallowed cached read (section 6); the player and mini-player gain
  the same re-login affordance for auth-shaped playback failures (section 7).
- **`is_drm=true`**: no inline audio handling at all - card + link-out only,
  stated in the licence line (section 9). Policy, not speculation. Cards
  **do** carry `is_drm` (observed in search results, investigation 1.1) - it is
  mapped at card level, with absence meaning UNKNOWN, never proof of non-DRM
  (rev-2 correction, review finding 11).

**Trial playback = the ephemeral preview mode (libro.fm pattern).** The trial
is **never a chapter**: one-item queue carrying `EXTRA_PREVIEW`, no progress
rows, never in Continue Listening, no bookmark/download/copy affordances.
Rev 2 plumbing corrections (review finding 6) - this is measured new work, not
a free reuse:

- `PlaybackCommands.sendPlayPreview` currently carries only
  title/author/URL/artwork: it gains **source and book id** (identity for the
  preview media id and queue rebuilds) and a **notification label** ("Sample"
  for LIBRO_FM, "Fragment" for LITRES - the service's hardcoded "Sample -"
  label generalises).
- `BookDetailViewModel`'s preview method and its held-controller logic are
  LIBRO_FM-specific today; they generalise to a per-source preview path that
  the Litres trial action calls.
- Replacement: `setMediaItem` already replaces preview A with preview B - the
  per-book preview id (`litres-preview-{bookId}`) is for identity and
  rebuild correctness, NOT the replacement mechanism (rev-1 claim dropped).
  Starting a preview cancels any in-flight real-book load/rebuild, and starting
  a book cancels an in-flight preview - specified and tested in both
  directions (preview A -> preview B, preview -> book, book -> preview).

**Session boundary.** A stale session (K0 pins the exact shape; anonymous
`download_book_subscr` verified 403) maps to `Expired` via the auth manager.
The repository returns the fresh expired-tier details (section 6) - the router
never hides it behind a cached read (review finding 3). Sign-in opens the
WebView flow (section 7); nothing auto-retries an expired session against the
store.

**Card-level availability (rev-2 corrections; review finding 11).** Cards
carry entitlement flags, `preview_file_id` and `is_drm` anonymously, so cards
know their shape. The source ships a **single static default** decided by the
K0 corpus (30-book sweep), the librofm rule: if essentially all corpus books
carry a trial fragment (expected), Litres books render **available** in
ordinary federation - as source-backed recordings, exactly like other sources'
search results (rev-1's "metadata-only under expanded discovery" wording is
dropped: expanded discovery is the Open Library work lane, not a source-backed
fallback; review finding 11). A **preview badge is new card UI** ("Fragment"
chip on the search/browse row, with a11y strings) - it does not exist today
and is specified here, not inherited. The no-trial minority renders honestly
at detail (buy row only). One static default, fixture-pinned - never per-card
guessing. Ratings render on cards in both states (decision 2.4).

**Source surface.** Settings gains a "Литрес" toggle row (opt-in, below
libro.fm) and a **Litres account accordion** (`LitresSourceBlock` beside
`LibroFmSourceBlock`/`YandexSourceBlock`, the settings accordion pattern):
"Sign in" opens the in-app WebView, expanded while signed out / connecting /
expired, collapsed to a state chip ("Signed in ▸") that re-opens for sign-out.
`LitresAuthDialog` lives under `ui/components` beside `YandexAuthDialog`
(review note). Detail screen gains the trial row, buy row, rating line,
reviews section and licence line; search/following/saved-searches pickers gain
the source label. No new screens.

**Ratings and reviews (decision 2.4; rev-2 corrections per findings 7 and
15).** Aggregates: `rating.rated_avg` -> `Book.rating`,
`rating.rated_total_count` -> `Book.ratingCount` on cards and details.
`reviews_count` is a **detail-path** field (the investigation verified it
there; a card fixture must prove it on cards before it is mapped there) ->
`Book.reviewCount` on details, null on cards until proven. **The cache
read-back loses these fields today**: `BookEntity` has no rating/review
columns and `cache()`/`cacheMetadataOnly()` return the persisted book - so the
repository applies the **fresh-field overlay** after every cache interaction
(the `YandexBookRepository` overlay precedent): online details always carry
fresh rating values; offline cached reads render null. LiveLib aggregates
(`livelib_rated_*`) stay fixtures-only (section 10).

**Customer reviews** render in the detail screen's source-attribution area as
a collapsible "Reviews" block: reviewer display name, avatar, star rating
(1-5), date, like count, text (Jsoup-stripped). This needs a real seam
(review finding 7):

- `BookDetailUiState` gains `litresReviews: List<SourceReview>`,
  `litresReviewsCursor: String?`, `litresReviewsLoading: Boolean`,
  `litresReviewsExhausted: Boolean`, `litresReviewsError: Boolean` - plus
  `expandReviews()` / `loadMoreReviews()` actions.
- The ViewModel injects the qualified `LitresBookRepository` beside the
  generic `BookRepository` (the per-source qualifier pattern); the repository
  exposes the review-page operation (the generic interface is untouched).
- Fetch on first expand: initial page of 10, explicit "load more" following
  the cursor verbatim; **bounded at 5 pages per session** (a real limit, not a
  vibe); nothing persisted to Room.
- **Cursor resolution:** the API's `pagination.next_page` is a relative path
  (`/api/arts/{id}/reviews?after={cursor}` - observed WITHOUT the
  `/foundation` prefix); it is resolved against the API origin exactly as
  issued, never re-joined onto the repository's base path. Fixture-pinned
  (first/next/empty pages).
- Moderation-removed entries (`is_removed_by_moderator`) are dropped in the
  mapper. Replies (`replies[]`, `replies_count`) are fixtures-only (section
  10).

**Copy UX (review finding 9).** The destination sheet always offers SERVER
and BOTH today; for Litres both options render gated with the reason when the
book is not currently entitled. Remembered SERVER/BOTH destinations and the
BOTH copy-after chain (which enqueues `AbsCopyWorker` from the download
worker, outside the sheet) are gated in the resolver and at chain time -
section 7 enumerates all four layers against this real control flow.

## 4. Source identity and gating

- `BookSource` gains `LITRES`, **appended after `LIBRO_FM`** (entry order
  drives firstEnabled, fan-out and round-robin merge position). No Room
  migration: sources persist as strings and `fromStored` is lenient (an older
  client relabels Litres books to LIBRIVOX).
- **Opt-in only:** `DiscoveryScope.OPT_IN_SOURCES` gains `LITRES` - it never
  joins the empty-list default. Disabling removes new discovery results;
  bookmarks, history, downloads and progress are untouched.
- **Test churn declared up front (review finding 19):** `DiscoveryScopeTest`
  asserts the opt-in set literally in four expectations - amended in the same
  commit plus a new Litres opt-in test; `EligibilityManifestTest` asserts the
  shipped entry count - amended when the LITRES entry lands (section 7).
- **Gate composition (decision 2.5):** the toggle gates *discovery*. The
  *entitlement* features (fresh entitled details, new downloads, copy)
  additionally require a live session (the ABS configured-gate composed over
  the opt-in toggle). Session checks run where Litres API/audio calls run,
  never inside the player beyond the predicate.

## 5. API surface used (verified live 2026-12-07, anonymous unless noted)

| Purpose | Call | Credentials |
|---|---|---|
| Search (paginated) | `GET https://api.litres.ru/foundation/api/arts?searches={q}&types=1&offset={n}` | never |
| Book metadata (+ tier flags, rating, price, series, genres) | `GET .../foundation/api/arts/{id}` | anonymous tier: never; entitled tier: session (user-scoped flags; K0 pins which flags require it) |
| Chapter/file listing | `GET .../foundation/api/arts/{id}/files/grouped` | never (verified anonymous) |
| Trial fragment | `GET https://partnersdnld.litres.ru/get_mp3_trial/{bookId}.mp3` - verified `206 audio/mpeg`, Range-supported | never |
| Entitled chapter audio | `GET https://www.litres.ru/download_book_subscr/{bookId}/{fileId}/{filename}` - **403 anonymous (the entitlement boundary)** | session, always |
| Customer reviews | `GET https://api.litres.ru/foundation/api/arts/{id}/reviews` (+ `?after={cursor}`) | never |
| Genre tree (static vocabulary) | `GET https://partnersdnld.litres.ru/genres_list_2/` - XML, verified 200 anonymous; captured into fixtures, never fetched at runtime | never |
| Auth | WebView sign-in on `https://www.litres.ru`; result = litres.ru session cookies | capture only |
| Library ("Мои книги", entitled) | K0 with one real session | session |
| Covers | `cover_url` is relative (`/pub/c/cover/{id}.jpg`); `cv*.litres.ru` hosts - K0 pins the host + Coil-safety | never (rev 2: removed from credential scope; the rev-1 "cookies if K0 says so" line is dropped) |
| Deep link (buy row) | the metadata `url` field | n/a (browser Intent) |

**Hard rules carried from the investigation (rev-2 tightening per blocker 2):**

- **Two request policies, one host family.** `LitresHttpClient` exposes an
  **anonymous client** (structurally incapable of carrying cookies) and a
  **session client** (cookie jar). Anonymous calls - search, reviews, trial,
  covers, anonymous-tier metadata/files - are credential-free BY CONSTRUCTION,
  signed-in or not; the stated privacy contract holds by architecture, not by
  discipline. Session calls attach cookies only on `https://*.litres.ru`
  authorities and are used only where entitlement requires them.
- **JSON API only, never HTML.** Every call is the web player's own surface.
  An HTML/challenge-shaped response from an API host degrades to the
  unavailability ladder.
- **art_type filter.** Search returns text editions (`art_type: 0`)
  interleaved even with `types=1` (verified) - filtered client-side; K0
  records whether a stricter parameter exists.
- **Entitlements respected.** Chapter audio is fetched only with the user's
  own session; the trial is the store's own anonymous offer. The client never
  probes whether an unentitled book's audio URL "really" 403s - and the
  reconciler branch (section 7) is designed so recovery never becomes an
  unentitled audio probe (review finding 10).
- **Redirects are manual on the session client.** Auto-follow is disabled; a
  3xx targeting a different authority - or a login/auth page - is never
  followed with credentials and maps per the failure matrix (section 7).
  The existing `ScraperCookieJar` (exact-host keys, no domain matching, no
  persistence) is explicitly NOT reused.
- **`is_drm=true` is a hard boundary** - no inline audio, no download, no
  copy (decision 2.1); mapped on cards and details (absence = UNKNOWN).
- **Trial `seconds` is not the trial length.** The fragment file's `seconds`
  carries the FULL book duration (design analysis from the captured payload;
  fixture-pinned in K0 before anything maps it). It is never mapped as a
  duration; the preview plays to its natural end.
- **Evidence grading.** Anonymous denial of chapter audio is verified;
  authenticated playback success, cookie sufficiency and URL stability are
  K0 (open question 10) - no claim in this design may cite them as proven.

## 6. Data model mapping

**Book (search/browse/detail):**

| Book field | Litres payload |
|---|---|
| `id` | the audio art's numeric `id` (`art_type == 1`; text editions are separate arts linked via `synchronizations` - recorded, unused) |
| `title` | `title` (+ `subtitle` appended for display, akniga pattern) |
| `author` | `persons[]` where `role == "author"`, `full_name` joined - structured, no splitting |
| `narrator` | `persons[]` where `role == "reader"`, joined |
| `narrationType` | `SYNTHETIC` when the "Литрес Авточтец" marker person is present (cards carry `persons[]` - verified), else `HUMAN`; stated interaction: the human-only discovery filter excludes SYNTHETIC results honestly (review finding 18) |
| `description` | `html_annotation` (HTML stripped) |
| `coverUrl` | `cover_url` absolutised against the K0-pinned cover host |
| `durationMs` | **Σ `standard_quality_mp3[].seconds` × 1000 - the primary, honest source** (the listing is anonymous and complete). `additional_info.current_pages_or_seconds` is a **K0 cross-check only**: it appears in the captured sample payload but the committed investigation does not pin its audio semantics - never the settled mapping (rev-2 correction, review finding 13). Disagreement or absence -> null, never a guess |
| `language` | `LanguageTags.normalize(language_code)` - "ru" expected, null for anything unnormalisable; ru-first does not mean every recording is Russian (review finding 18) |
| `genres` / `genre` | `genres[].name` / the `is_main` entry - display only until genre lanes ship (section 8) |
| `seriesName` / `seriesPosition` | `series[0].name` / `series[0].art_order?.toString()` - **display-only: the series label renders as text**. `seriesId` is deliberately NOT mapped in iteration 1: the detail screen makes a series clickable whenever `seriesId != null` and `SeriesDetailViewModel` rejects sources without entity support - mapping it would ship a dead link (review finding 17). `seriesId` maps in the same commit a verified series listing lands |
| `releaseDate` | `last_released_at` (ISO-8601 -> epoch) |
| `publishedYear` | `date_written_at` year when present (often null - the no-invention rule) |
| `rating` / `ratingCount` | `rating.rated_avg` / `rating.rated_total_count` (verified cards and details; **fresh-field overlay** required after every cache read-back - review finding 15) |
| `reviewCount` | `reviews_count` on the DETAIL path only (null on cards until a fixture proves card presence) |
| `url` | the metadata `url` (deep link / browser fallback) |
| `workKey` | not set - no cross-provider work id; enrichment stays Open Library only |

**Chapters - the transition-safe model (replaces rev 1's invariant; review
blocker 1).** `files/grouped` `standard_quality_mp3[]` yields, per entry,
position = index+1:

- `id = "litres-{bookId}-f{fileId}"` (the namespacing pattern; the Room PK
  stands alone). `title` = the filename verbatim ("01.mp3", the Knigavuhe
  precedent; K0 records whether a real title source exists).
  `durationMs` = `seconds` × 1000 (per-chapter, meaningful).
- `audioUrl` = the constructed entitled URL: subscription books
  `download_book_subscr/{bookId}/{fileId}/{filename}`; the purchased variant
  from K0. The URL is **built, not returned by the API** - the builder is
  fixture-tested per entitlement kind; a wrong construction fails to a 4xx
  into the failure matrix (section 7), never silently plays the wrong thing.
- `locked`: **never set for LITRES**; `startOffsetMs` stays 0.
- **Rows exist only for entitled loads, and the repository never returns a
  cache read-back verbatim.** The returned `BookDetails` is CONSTRUCTED per
  tier:
  1. *Entitled load:* fresh tier + fresh rows (normal cache write/read-back,
     then the rating overlay, section 3).
  2. *Unentitled online load over cached downloaded rows (the
     entitled->unentitled transition; decision 2.5):* fresh tier +
     `chapters = persisted rows filtered to `canPlayLocally` (existing
     files)` - the metadata-only read-back's un-downloaded rows are
     explicitly discarded, never returned as playable-looking (review
     blocker 1); `tracksStale`-style staleness does not apply (no manifest
     revision surface observed).
  3. *Anonymous/metadata-only load:* fresh tier, `chapters = empty`,
     `trackCount` carrier set; **`cacheMetadataOnly` writes the book row
     only** - its row read-back is never returned.
  4. *Offline failure:* the existing cached fallback (which may carry
     downloaded rows - playable under `canPlayLocally`, decision 2.5).
- The router gains the LITRES merge branch beside the LIBRO_FM one: online
  success + empty chapter list + existing cached rows -> **fresh online
  details with the downloaded chapters merged in**
  (`online.copy(chapters = filteredRows)`, `fromCache=false`); the cached
  details object is never returned for an online success. Auth-shaped online
  failures do not reach this fallback at all - the repository converts them
  to the expired-tier result inside its own algorithm (section 3), so the
  router cannot swallow `Expired` behind cache (review finding 3).

**Entitlement carrier.** `BookDetails` gains defaulted fields beside the
libro.fm block (defaulted-extension precedent; never Room-persisted;
recomputed per detail load):

```kotlin
// --- Litres entitlement extensions (LITRES_PROVIDER_DESIGN 6, rev 2) ---
val litresEntitled: Boolean? = null,      // purchased or active subscription, !is_drm, live session
val trialUrl: String? = null,             // get_mp3_trial URL when a fragment exists (any tier)
val litresIsDrm: Boolean? = null,         // policy boundary: no inline audio at all
val litresSessionExpired: Boolean? = null,// stale session on an entitled flow -> re-login row
val litresForSale: Boolean? = null,       // availability == 1; gates the buy row honestly
```

`priceText` (existing field) carries the formatted RUB price;
`trackCount` (existing carrier) carries the anonymous chapter count.
`SourceReview` gains defaulted nullable fields: `rating: Int? = null`
(`item_rating`, 1-5), `likesCount: Int? = null`, `createdAt: Long? = null`,
`avatarUrl: String? = null` (absolutised). `reviewer` =
`user_display_name`; `org`/`orgLogoUrl` stay null for Litres.

**The tier (`LitresEntitlement`, one function; rev-2 corrections per review
finding 14).** Computed on every detail load from the current payload + live
session state - never cached as truth:

- `is_drm` -> the DRM boundary (no inline audio), regardless of everything
  else.
- `is_free` -> plays without purchase - K0 must additionally pin whether FREE
  books serve chapter audio anonymously (the investigation confirms a large
  free catalogue exists but not how its audio is delivered; the tier
  function's free branch is settled only then).
- `availability != 1` -> not currently for sale: no buy row (a "not currently
  available" state rather than a purchase CTA - review finding 14; the exact
  copy is K0'd with the availability enum values).
- `entitled = live session && !is_drm && (purchased || active subscription)`,
  where the flag conjunction is K0-pinned with one real account against
  actual audio success for a PURCHASED book and a SUBSCRIPTION book
  (`my_art_status`, `purchased_at`, `is_available_with_subscription`,
  `is_abonement_art` are candidates - `art_subscription_status_for_user` was
  claimed in rev 1 but is NOT in the committed investigation's observed
  fields; it re-enters only with a fixture, review finding 14).
- K0 fixture set: purchased, active subscription, inactive subscription,
  free, not-for-sale, DRM.
- The gate lands with the affordances it protects; copy/play/download entry
  points are **default-deny from the anonymous tier** (the detail button
  shows copy for every non-ABS source today - an ungated Litres book would
  expose copy before the gate exists).

## 7. Playback and download plumbing

**Cookie architecture (rev-2 redesign; review blocker 2).**
`LitresHttpClient` owns two OkHttp clients:

- **Anonymous client** - no cookie jar attached at all; used for search,
  reviews, trial, covers and anonymous-tier metadata/files calls. Anonymity
  holds by construction, signed-in or not.
- **Session client** - the cookie jar; used only for entitled-tier metadata
  confirmation, entitled audio, library and any other entitlement-gated call.
  Cookies attach only on `https://*.litres.ru` authorities; auto-redirect is
  disabled - a 3xx is returned to the caller and mapped by the failure matrix
  (never followed with credentials).

Cookie persistence: a **versioned JSON document** (per cookie: name, value,
domain, path, expiresAt, secure/hostOnly flags) in `SecureSecretStore` under
`SecretKey.LITRES_COOKIES` (namespaced, never the ABS/Yandex/librofm slots);
a corrupt read discards the blob and yields SignedOut. The jar performs
proper domain-suffix matching for the litres.ru subdomains (NOT the exact-host
`ScraperCookieJar`). **Sign-out clears all three stores**: the secure blob,
the in-memory jar, and the WebView's cookies for litres.ru hosts (explicit
per-host expiry in `CookieManager` - never `removeAllCookies`, which would
sign out Yandex too). Capture-time hygiene: the WebView's copy of the session
cookies is cleared immediately after capture, so the Keystore-backed store is
the only at-rest copy (the stock WebView retains its own cookies otherwise -
review blocker 2).

**Streaming (entitled).** `ReadAloudDataSourceFactory` (the existing per-URI
dispatch) gains the LITRES branches routed **by URL kind, not by host**
(rev-2 correction: a host-only rule would attach signed-in cookies to the
anonymous trial, which lives on the same `litres.ru` family): the
constructed entitled chapter URLs (the `www.litres.ru` download paths) route
to an OkHttp data source built on the **session client** (cookie jar, Range
verified on the download host pattern - full Range behaviour on
`download_book_subscr` is K0); the trial (`partnersdnld.litres.ru`
`get_mp3_trial`) routes to the **anonymous client** - credential-free by
construction even when signed in, asserted by a request-level test (the
preview request carries no `Cookie` header). The ABS interceptor never sees
Litres hosts and vice versa. Queue construction filters LITRES chapters
through the predicate (section 3) - unentitled rows are never enqueued and
the remote-URL fallback is unreachable for them.

**Downloads.** `ChapterDownloadWorker` gains a `LITRES` branch beside the
KNIGAVUHE/YANDEX special cases: entitled chapters fetch through the session
client, `.mp3` extension, Range resume as usual.

- **Every entry point gates on the fresh tier**: enqueue (whole-book and
  per-chapter), retry from the library, and a worker-side re-assert before
  the first request of any unit (review blocker 1).
- **Failure matrix (rev 2; review finding 4) - four distinct outcomes:**
  1. *Anonymous/signed-out request* (should never happen past the gates): 403
     is expected - fail the unit as entitlement-refused, no retry.
  2. *Signed-in 403 on a chapter URL*: refresh the entitlement ONCE via the
     repository (re-fetch metadata with the session; the single-retry flag).
     Flags now say unentitled -> the job fails as **entitlement-refused**
     (buy/trial state downstream - NOT Expired; a signed-in unentitled user
     must never be sent through re-login). Flags still say entitled ->
     **Expired** (session invalid -> re-login).
  3. *Login redirect*: a 3xx whose target is a login/auth page (same or
     foreign host) -> **Expired**. K0 pins the exact shape; the manual-redirect
     rule (section 5) is what makes this detectable at all - today the worker
     would follow a login redirect to a 200 HTML portal and retry it as if it
     were audio.
  4. *Refresh with an unchanged URL*: still retried once - the refresh
     re-validates ENTITLEMENT, not URL novelty (rev 1 tied the retry to a URL
     change, which is not the existing rotation-flag semantics; corrected).
  Worker failure output gains an explicit **failure-kind field**
  (entitlement-refused / session-expired / transport) so the library queue and
  detail screen can render the right message - today generic failure output
  carries no such marker.

**Trial playback.** The ephemeral preview mode (section 3) streams
`get_mp3_trial` over the anonymous client (verified 206; no credentials).

**Copy-to-server (currently entitled at copy time; decision 2.3).** The four
layers, enumerated against the REAL control flow (rev-2 corrections per
review findings 8 and 9 - the "landed Yandex precedent" claim is withdrawn:
`AbsCopyWorker` has no Yandex branch and the manifest has no Yandex entry;
these are NEW Litres surfaces built on the existing librofm/Knigavuhe seams):

1. *Detail copy button:* enabled only on the entitled state (fresh tier).
2. *Destination sheet:* SERVER and BOTH render gated with the reason for
   non-entitled Litres books (the sheet offers both unconditionally today).
3. *Destination resolution:* remembered SERVER/BOTH and `applyDestination`'s
   SERVER path degrade to LOCAL with the reason recorded; the BOTH
   copy-after chain checks entitlement at chain time, before the download
   worker enqueues `AbsCopyWorker`.
4. *`AbsCopyWorker` LITRES branch:* **marker-first ordering** - read
   `UPLOAD_SENT`/`FAILED_PENDING_SCAN` BEFORE the Litres entitlement check,
   so poll-only retries of previously copied content work with an expired
   session and a Litres auth failure can never overwrite a marker row (the
   librofm gate placement today runs before the marker read; rev 1 would have
   copied that bug). Then: `LitresSessionBootstrap` (a background-started
   process must not assume any UI ran), fresh tier re-fetch + entitlement
   assert, staging of per-chapter MP3s through the session client (distinct
   real URLs - the librofm empty-URL staging does not apply), staged-file
   names from chapter position + title, staged-count assert.
   `eligibility-manifest.json` gains the LITRES entry (currently-entitled
   gate, cookie-scoped source, personal server, evidence-linked).

**DownloadReconciler (review finding 10).** The startup reconciler issues its
own ranged GET through a non-cookie client when recovering an unflagged file -
for Litres that would 403 AND constitute an unentitled audio probe. The
LITRES branch: verify fresh entitlement first; entitled -> re-verify through
the session client; no live session or unentitled -> **skip remote
verification and preserve the file unlinked** (durable ownership; no probe).
Registered and tested as a consumer.

**Session and auth.** `LitresAuthManager`: `SignedOut / Connecting / SignedIn
/ Expired` (no BadCredentials state - credentials are never handled by the
app). `LitresAuthDialog` under `ui/components` beside `YandexAuthDialog` - but
its contract is **new work, not the Yandex behaviour**: non-litres.ru
navigations are cancelled (the Yandex dialog returns false for ordinary
foreign HTTP(S) navigations and continues; review finding 8), the K0-pinned
success signal hands the captured cookies to the manager, and the WebView's
cookie copy is wiped on capture (blocker 2). `LitresSessionBootstrap` follows
the `AbsSessionBootstrap` mutex/one-shot structure (the stronger precedent -
review note), awaited by the repository's entitled paths, the download
worker, the copy worker and the reconciler's entitled branch. The "logged in"
detection signal is K0, fixture-pinned.

## 8. Search, discovery and new releases

- **Search and the pagination contract (rev-2 rewrite; review finding 5).**
  `searches={q}&types=1`, client-side `art_type == 1` filter. Observed page
  size 10; the UI requests `SearchQuery.pageSize` (default 20) - so one app
  page consumes a variable number of API pages. The contract:
  - The repository follows `pagination.next_page` offsets within ONE
    `search()` call, over-fetching until `pageSize` audio books are collected,
    the source is exhausted, or a **bounded budget of 4 API pages** is spent.
  - The continuation handed to the federation is the **next unread raw
    offset** (or exhaustion) - never `page × 10`, which would duplicate or
    skip once over-fetch consumed pages. `SourcePage.fullPage` is the
    RAW-page verdict (per its definition): true only when the last fetched
    API page was full (10 items) AND the fetch ended for a reason that
    leaves more pages (never on exhaustion or budget-cap).
  - Collected books are never truncated to force the page size; the existing
    merge dedup handles boundary duplicates.
  - Fixture tests: contaminated page (text editions interleaved), budget cap,
    exhaustion, exact-`pageSize` boundary, continuation correctness across
    two calls.
  - **Corrected request budget:** cold search up to 4 requests (bounded
    over-fetch; rev 1's "1 request" ignored the UI page size), details = 2
    (metadata + files/grouped), review page = 1. Recorded against the live
    site in K0 with the rate-limit/challenge shape.
- **Federation:** standard fan-out participation; malformed payloads or
  bot-gate responses degrade to `FAILED`, never a crash; partial results name
  the source.
- **New releases:** no anonymous new-releases endpoint is verified. K0 probes
  the foundation catalogue/collection surface; until pinned,
  `getNewReleases` returns the honest empty page and
  `UpdateScanner.addedAtPrecision` maps LITRES to `AddedAtPrecision.NONE`
  (exhaustive `when`).
- **Genre/entity browse - deferred.** The genre tree is a static display
  vocabulary (fixtures); `genres[]` maps for display; lane routing, author/
  narrator/series pages and entity search need verified endpoints - none
  exist. Iteration 1 ships `supportsGenreBrowse=false`,
  `supportsAuthorBrowse=false`, `supportsNarratorBrowse=false`,
  `supportsEntitySearch=false` (the Yandex iteration-1 precedent).
  `EntitySearchRepositoryImpl` gains the explicit LITRES branch + the
  `genreSuggestions` branch (the compiler does not cover the fallback). When
  K0 pins a surface, its flag flips in the same commit as the verified
  mapping.

## 9. Architecture changes

New package `data/remote/litres/`:

| File | Role |
|---|---|
| `LitresHttpClient.kt` | Shared OkHttp (Knigavuhe pattern, no global serial mutex; bounded retries with backoff on 429/5xx, never HEAD); **anonymous + session clients** (section 7); domain-suffix cookie jar with versioned `SecureSecretStore` persistence; manual redirects on the session client; typed exceptions `LitresUnavailableException` / `LitresUnauthorizedException` (the stale-session shape) / `LitresEntitlementRefusedException` (signed-in but unentitled) |
| `LitresApi.kt` | Calls + kotlinx.serialization DTOs: search, arts metadata, files/grouped, reviews (+cursor), library (K0); `@SerialName` snake_case; tolerant of additive fields (the store's own docs treat payloads as extensible) |
| `LitresAuthManager.kt` | `SignedOut / Connecting / SignedIn / Expired`; cookie capture via the dialog; versioned restore; sign-out clears secure blob + jar + WebView litres.ru cookies |
| `LitresSessionBootstrap.kt` | Idempotent session restore, the `AbsSessionBootstrap` mutex/one-shot structure, for repository entitled paths, download/copy workers and the reconciler branch |
| `LitresEntitlement.kt` | The single tier function (section 6): free/for-sale/DRM/entitled/expired predicates |
| `LitresPlayback.kt` | The playability predicate (section 3) - the single gate for detail buttons, queue construction, resume/rebuild, download entries, copy staging |
| `LitresBookRepository.kt` | The `BookRepository` delegate: search with the cursor contract (section 8), getBookDetails (tier + constructed results per tier, section 6; rating overlay; expired-tier conversion inside the algorithm), getNewReleases (honest empty until pinned), review pages + cursor carry, Room cache reuse incl. `cacheMetadataOnly` |
| `dto/` | DTOs pinning the observed shapes; fixtures under `app/src/test/fixtures/litres/` |

Registration touchpoints (the compiler covers most; the rest is listed
because it does not - review finding 16 is the standing warning):

- `BookSource` (Book.kt) - append `LITRES` after `LIBRO_FM`.
- `BookRepositoryRouter` - exhaustive `when` **and constructor**: new
  qualified parameter; the LITRES merge branch (section 6) built on the
  LIBRO_FM branch's shape. `RepositoryModule`: `@Qualifier annotation class
  LitresRepository` + `@Binds`; DI providers for the client/api/auth/
  bootstrap singletons beside the Yandex/librofm ones; startup restore call
  site beside the existing bootstrap call sites.
- `SourceCapabilityRegistry` - exhaustive `when`:
  `supportsLanguageFilter=true` (per-book language via LanguageTags;
  K0 confirms catalogue language spread), `supportsSeries=false` for
  iteration 1 (fields are display-only - section 6; flips with a verified
  listing), `supportsAuthorBrowse=false`, `supportsNarratorBrowse=false`,
  `supportsGenreBrowse=false`, `supportsEntitySearch=false`,
  `supportsDownload=true` (fresh-entitlement runtime gate),
  `supportsCopyToServer=true` with the currently-entitled gate,
  `licenseNote` = commercial store, personal use, entitlements respected, no
  redistribution, DRM books link-out only.
- `DiscoveryScope.OPT_IN_SOURCES` - add `LITRES`; **`DiscoveryScopeTest`
  amendments** (four literal expectations + the new opt-in test) in the same
  commit.
- `SearchScreen` / `FollowingScreen` / `SavedSearchesScreen` source labels -
  exhaustive `when`s: add the branches.
- `EntitySearchRepositoryImpl` - the `source == LITRES` branches beside the
  Knigavuhe/librofm special cases + the explicit `genreSuggestions` branch.
- `SettingsScreen` - toggle row + `LitresSourceBlock` accordion (test tags
  `LITRES_ACCOUNT_STATE` / `LITRES_SIGN_IN` / `LITRES_SIGN_OUT` beside the
  YANDEX_*/LIBROFM_* ones) + the licence/policy line in the accordion footer
  (the registry's `licenseNote` has **no UI consumer today** - this line is
  its Litres consumer; review finding 21).
- `SettingsViewModel` - `litresState: StateFlow<LitresAuthManager.State>`
  beside `yandexState`/`libroFmState`.
- `BookDetailViewModel` / `DetailErrorKind` - `LITRES_UNAVAILABLE` +
  `LITRES_SESSION_EXPIRED`; **explicit registration of every consumer** (no
  `else` reliance): the screen's error `when` gains the LITRES branches
  (its current `else -> generic` silently absorbs new kinds), the
  browser-fallback condition gains the LITRES branch beside
  AKNINGA/KNIGAVUHE/YANDEX (today the list is hardcoded), Litres auth
  state/pending-dialog state beside the Yandex-specific fields, sign-in /
  redirect / sign-out actions and the post-auth reload. Tests drive each
  typed error through the real ViewModel mapping (review finding 16).
- `BookDetailScreen` - trial row + buy row at the paywall seam; rating line
  in the header; the reviews block + "load more" (state from section 3); the
  new card preview badge ("Fragment") on book-card rows; **Play/Download
  button gating** through the predicate.
- `DestinationSheet` + destination resolution - SERVER/BOTH gated with the
  reason for non-entitled Litres books (sheet + remembered + `applyDestination`).
- `PlaybackService` - `ReadAloudDataSourceFactory` LITRES branches routed by
  URL kind (session client for the entitled download paths; anonymous client
  for the trial - section 7); the LITRES queue filter through the predicate; the LITRES queue filter through the predicate; the preview
  command/label generalisation (section 3); per-book preview media id.
- `PlaybackCommands` - `sendPlayPreview` gains source, book id and label.
- `ChapterDownloadWorker` - LITRES branch (session client; entry gates;
  failure matrix with the failure-kind output; section 7).
- `AbsCopyWorker` - LITRES branch (marker-first ordering, bootstrap, fresh
  entitlement assert, session-client staging, count assert).
- `DownloadReconciler` - LITRES branch (section 7).
- `UpdateScanner.addedAtPrecision` - exhaustive `when`: LITRES ->
  `AddedAtPrecision.NONE` (revisit with new releases).
- `eligibility-manifest.json` - the LITRES entry; **`EligibilityManifestTest`
  count assertion amended** in the same commit.
- R8 keep rules for the litres DTOs in **`app/proguard-rules.pro`** (the
  actual rule file; review finding 19), verified by a release minification
  build.
- Strings both locales: `search_source_litres`, `settings_litres_*`,
  `detail_error_litres`, trial/buy/reviews/rating/licence strings, the
  worker failure-kind messages.

## 10. Non-goals (iteration 1)

- **Purchase flows** - the buy row deep-links out; the app never transacts.
- **Review replies** (`replies[]`, `replies_count`) - fixtures only; posting
  reviews/likes is out of scope (read-only surfaces).
- **LiveLib aggregate ratings** - fixtures only.
- **M4B / ZIP download formats** - per-chapter MP3 only;
  `mobile_version_mp4` / `zip_with_mp3` recorded, unused.
- **Text books, serials, podcasts, webtoons** - `art_type == 1` audiobooks
  only; `synchronizations` recorded, unused.
- **Progress/position sync back to Litres** - the app keeps its own progress.
- **Regional mirrors** (litres.com / litres.de / litres.uz ...) - `litres.ru`
  only.
- **Genre lanes, author/narrator/series/entity browse** - deferred until
  verified (section 8; series fields stay display-only, section 6).
- **Wishlist, cart, subscription management** - entitlement consumption only.
- **Ratings schema persistence** - ratings are fresh-overlay fields; no
  Room migration in iteration 1.

## 11. Verification plan

1. **K0 spike (fixture phase, before repository code).** Anonymous shapes
   into `app/src/test/fixtures/litres/`: search (multiple offsets,
   text-contaminated page, empty result, card `is_drm`/`persons`/rating
   presence), metadata (trial/no-trial, `is_drm=true`, series `art_order`
   null vs int, no-series book, multi-author, "Литрес Авточтец" marker,
   free book, `availability != 1`), files/grouped (multi-chapter,
   single-file), reviews (first/next/empty pages + the exact relative
   `next_page` path shape for the resolution rule), trial headers
   (Range -> 206) + the trial-`seconds` trap fixture, genre tree, covers
   host + Coil-safety, deep link. Behind one real account (blocks the
   entitled tier only): the entitlement-flag conjunction against actual
   audio success for a PURCHASED book and a SUBSCRIPTION book (incl. which
   flags require the session cookie at all), the purchased download URL
   variant, the "Мои книги" listing path + payload, the logged-in detection
   signal, the stale-session shape (403 body vs 302-to-login), cookie
   lifetime, audio URL stability across sessions, Range on
   `download_book_subscr`, the WebView login capture (sanitized fixtures),
   FREE-book audio delivery (anonymous or entitled).
   Corpus sweeps (30 books): trial presence rate (the card-level default),
   `is_drm` prevalence ON CARDS, `art_type` contamination rate (the
   over-fetch bound), `art_order` nullability, chapter title availability,
   duration cross-check (Σ chapter seconds vs the aggregate field).
   Rate-limit/challenge shape recording (never provoked).
2. **Unit tests (all fixture-based, no live network):** mappers (search card
   -> Book incl. card `is_drm`/rating/SYNTHETIC marker, metadata -> Book +
   tier incl. free/for-sale/expired, files/grouped -> chapters with
   constructed URLs per entitlement kind, review pages incl. moderation
   filtering + HTML stripping + cursor resolution); the predicate matrix
   (fresh-entitled / durable / missing file / evicted file / partial
   download / signed-out / expired); the entitlement gate at every
   affordance; the failure matrix (anonymous 403, signed-in 403 ->
   unentitled vs Expired, login-redirect 3xx, unchanged-URL refresh,
   failure-kind output); cookie serialization (versioned format, corrupt
   read -> SignedOut, host matching, sign-out clearing all three stores);
   pagination (offset continuation across calls, budget cap, exhaustion,
   contaminated-page honesty); rating overlay after cache read-back;
   preview transitions (A->B, preview->book, book->preview) with the
   command's new fields; the reconciler branch (entitled re-verify vs
   skip-and-preserve); marker-first copy ordering (a Litres auth failure
   never overwrites `UPLOAD_SENT`/`FAILED_PENDING_SCAN`); the cache
   algorithm's four return shapes.
3. **E2E** (`SettingsE2ETest` / `BookDetailE2ETest` / `SearchE2ETest`
   extensions plus `LitresCopyE2ETest` beside the `LibraryAbsE2ETest`
   harness; per-source `FAILED` isolation in `DiscoveryFederationTest`
   extensions): toggle off by default; enable -> search federates with
   rating badges and the preview chip; anonymous detail shows count line +
   trial + buy rows, the trial plays via the preview mode (no progress
   rows, no Continue Listening, no `lastPlayed` change, label "Fragment");
   entitled detail (mocked session) shows the chapter list and streams with
   cookies on `www.litres.ru` only; download -> local playback survives
   sign-out (decision 2.5); the entitled->unentitled transition renders the
   fresh tier while downloaded chapters stay playable and un-downloaded rows
   disappear from the playable set (asserted through `BookRepositoryRouter`);
   **the cached-book expiry path shows the sign-in row, not stale cached
   content** (review finding 3); destination sheet + remembered + BOTH
   copy-after gating; copy succeeds end to end for an entitled book (mocked
   ABS) and is refused at every layer for anonymous, trial,
   unentitled-signed-in and DRM books; **poll-only marker retries work with
   an expired session and are never overwritten**; a cold-started worker
   authenticates via the bootstrap and executes; a 3xx to a foreign host
   never carries cookies; the player/mini-player re-login affordance on an
   auth-shaped playback failure.
4. **Privacy test:** extends the existing capture pattern - the ANONYMOUS
   client carries no cookies even when signed in (search, reviews, trial,
   covers, anonymous-tier metadata); the session client's cookies reach only
   `https://*.litres.ru` authorities and never survive a redirect to another
   authority; cookies at rest exist only in the Keystore-backed store (the
   WebView copy wiped at capture; all three stores cleared on sign-out);
   anonymous discovery sends query text and page offsets only; review
   fetches carry the book id only.

## 12. Open questions (K0; none blocks the anonymous tier)

1. **Entitlement-flag conjunction** - the purchased-vs-subscription mapping
   against real audio success for each kind, including which flags require
   the session cookie (gates the entitled tier only; the Y0.3 precedent).
2. **Purchased download path** - `download_book_subscr` is verified for
   subscription-shaped access (anonymous denial verified; authenticated
   success K0); the purchased variant pins in K0.
3. **"Мои книги" listing** - exact foundation path + payload.
4. **Session durability** - cookie lifetime and the stale-session shape
   (403 body vs 302-to-login); the Expired ladder is THE mechanism by design.
5. **Audio URL stability** - expected stable per file id; the section-7
   refresh branch covers rotation if K0 proves it.
6. **FREE-book audio delivery** - anonymous or entitled; settles the tier
   function's free branch (section 6).
7. **Availability enum values** - the not-for-sale/"coming soon" copy states.
8. **New releases** - the honest-empty fallback ships until a verified
   anonymous surface exists.
9. **Genre/entity/series browse** - deferred (section 8; series fields
   display-only, section 6).
10. **Evidence grade for entitled playback** - anonymous denial verified;
    authenticated success and cookie sufficiency confirmed by the K0 real
    session (review finding 22; the rev-1 wording is withdrawn).
11. **Cover host + Coil-safety** - else covers render the honest placeholder
    (no client-injection fallback is claimed: Coil loads are direct
    `AsyncImage` calls today; a custom fetcher would be new work - review
    finding 20).
12. **Chapter titles** - filenames verbatim unless K0 finds a real title
    source.
13. **Duration aggregate semantics** - `additional_info.current_pages_or_seconds`
    cross-checked against Σ chapter seconds before it is ever mapped
    (section 6; rev 1's settled mapping is withdrawn).

## 13. Risks

From the investigation (section 4), restated as design obligations: the
foundation API is the store's internal surface and can change silently
(fixtures + degrade-never-crash; additive-field-tolerant DTOs); the store
runs anti-piracy tooling and may gate non-app traffic when it chooses
(honest identification, minimal volume, the recorded block shape ->
unavailability ladder); cookie/session fragility with a THREE-store cleanup
surface (secure blob, jar, WebView - sign-out is specified and tested, not
assumed); the entitlement boundary now spans persisted rows, generic
download entries, the player queue and the reconciler - the predicate is the
single gate and every consumer is enumerated (sections 3/7/9) and tested
(section 11); the failure matrix must keep signed-in-unentitled distinct
from session-expired or the store's own customers get re-login loops; the
per-BOOK entitlement UX (trial/buy rows are the contract, never error
paths); the cookie-aware DataSource is new player plumbing (host-scoped
branch, privacy-tested, the ABS-interceptor precedent limits blast radius);
DRM-flagged books are a policy boundary; the ru-first catalogue with honest
language normalisation; ratings/reviews payload drift (cursor semantics,
additive fields); copy decisions persist on the server by design - the gate
is at copy time, stated plainly (decision 2.3); ToS posture per owner
decision 2.1 - the app renders the store's own entitlement boundaries and
never attempts to extend them.
