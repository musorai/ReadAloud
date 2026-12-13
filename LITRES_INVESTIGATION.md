# Litres Provider - Investigation

**Date:** 7 December 2026
**Status:** Investigation complete; design written - `LITRES_PROVIDER_DESIGN.md`
(2026-12-12; owner decisions 2.1-2.5 adopted there, supersedes section 6 below).
**Question:** can litres.ru (ЛитРес) be added as an audiobook source, and via which
access model?

Litres is NOT akniga/Knigavuhe-like: it is Russia's largest **commercial** ebook and
audiobook store. Content is entitlement-based (purchased, subscription "Литрес
Подписка", or abonement). Any integration must be strictly entitlement-respecting:
the app never exposes audio the signed-in user is not entitled to, never
redistributes content, and never circumvents protection. That is a harder red line
than the akniga posture, because the whole catalogue is paid - the Knigavuhe
"paid books are excluded" decision cannot carry over naively (it would exclude
everything).

## 1. Verified live findings (2026-12-07, direct fetches)

### 1.1 The web API is a clean, anonymous-accessible JSON API

The Litres web player talks to `api.litres.ru/foundation/api/...`. The following
were fetched **anonymously** (no cookies, no tokens) and returned 200:

| Endpoint | Returns |
|---|---|
| `GET https://api.litres.ru/foundation/api/arts/{id}` | Full book metadata |
| `GET https://api.litres.ru/foundation/api/arts/{id}/files/grouped` | Chapter/file list |
| `GET https://api.litres.ru/foundation/api/arts?searches={q}&types=1&offset={n}` | Search (paginated; `pagination.next_page` carries `offset`) |
| `GET https://partnersdnld.litres.ru/get_mp3_trial/{bookId}.mp3` | Trial fragment, Range-supported (verified `206 audio/mpeg`) |
| `GET https://partnersdnld.litres.ru/genres_list_2/` | Full genre tree (XML) |

Metadata payload highlights (sampled book 54990486, "Пациент особой клиники"):

- `persons[]` with `role` = `author` / `reader` / `translator`, `full_name`, `url`,
  `image_url` - author and narrator come structured, no string splitting needed.
- `series[]` with `id`, `name`, `url`, `arts_count`, `art_order` (instalment
  position; null possible) - series identity AND position, better than akniga
  exposes today.
- `genres[]` with `id`, `name`, `url`, `is_main` - genre browse material.
- `cover_url` (relative, e.g. `/pub/c/cover/54990486.jpg`; the site serves covers
  from `cv*.litres.ru` - absolute host to be pinned in K0).
- `html_annotation` (description), `isbn`, `publication_date`,
  `date_written_at`, `last_released_at`, `available_from` (catalogue dates),
  `rating` (rated_avg, counts), `language_code`, `min_age`.
- **Entitlement flags** (the core of the tiered design):
  `is_free`, `is_drm` (false on the sample; true observed on one draft audio in
  search results), `availability` (1 = for sale), `preview_file_id` (trial exists),
  `is_available_with_subscription`, `is_abonement_art`, `my_art_status`,
  `purchased_at`, `in_user_cart_status`.
- `synchronizations` link text and audio versions of the same work (useful later
  for cross-provider work identity, same role as OL enrichment).
- `prices.final_price` etc. - needed for an honest "buy" row in the UI.

`files/grouped` payload highlights:

- `standard_quality_mp3`: per-chapter MP3s with `id`, `filename`, `size`,
  `seconds` (60 chapters on the sample; sizes 3.8-53 MB). This is the chapter
  model - maps 1:1 onto the app's chapter table.
- `introductory_fragment_mp3`: one `Sample.mp3` (the trial).
- `mobile_version_mp4`: single M4B; `zip_with_mp3`: whole-book ZIP.
- Anonymous access lists the file METADATA only; downloading file bytes requires
  entitlement (verified: `download_book_subscr` returns **403** without session).

Search notes:

- Default page size 10; paginate via the `offset` in `pagination.next_page`.
- With `types=1` the anonymous result still contained `art_type: 0` (text) books
  interleaved - the repository must filter `art_type == 1` client-side (or K0
  finds a stricter parameter).
- Result cards carry the same metadata shape as the detail endpoint.

### 1.2 Entitled playback: session cookies, MP3, no DRM on the audio path

- The site (and the working open-source downloader
  `rdavydov/litres_audiobooks_downloader`) downloads entitled chapters as plain
  MP3s from `https://www.litres.ru/download_book_subscr/{bookId}/{fileId}/{filename}`
  using only **litres.ru session cookies**. Purchased (non-subscription) books use
  the analogous purchased-book download path on the site.
- ExoPlayer streaming is therefore a cookie-attachment problem, not a
  crypto problem: an OkHttp `DataSource` that injects the stored session cookies
  for `litres.ru` hosts, with Range support (the same range behaviour the app
  already relies on for akniga/Knigavuhe).
- Downloaded files are local MP3s and unaffected by any URL rotation concern; the
  `download_book_subscr` URL is stable per file id (verify staleness behaviour in
  K0 - the Knigavuhe rotated-URL lesson applies to VERIFY, not to assume).

### 1.3 Authentication surface

- Login state is browser session cookies on `litres.ru`. The downloader proves
  login+password cookie creation works programmatically, but for the app the
  robust path is an in-app **WebView sign-in** (ABS precedent: the user only ever
  enters credentials into the real service; the app captures the resulting
  cookies), stored encrypted with the AndroidKeyStore pattern already used for
  the ABS password.
- Cookie lifetime and refresh behaviour are UNKNOWN - K0 must record how long a
  session survives and what a stale session looks like (403 shape), so the
  degradation ladder can send the user back to re-login instead of failing
  silently.
- Privacy posture (mirrors the existing rules): session cookies are sent ONLY to
  `litres.ru`/`api.litres.ru` hosts; anonymous discovery requests carry only the
  search text and page URLs. Privacy test extends the existing capture pattern.

### 1.4 Ratings and reviews (verified 2026-12-07)

**Aggregate ratings** come free with every payload:

- The `rating` object is present on BOTH search cards and the detail endpoint
  (anonymous): `rated_avg` (0-5 float), `rated_1_count`..`rated_5_count`,
  `rated_total_count`, `user_rating` (null anonymous; the signed-in user's own
  score when authed). No extra request is needed for list badges.
- The detail payload additionally carries `reviews_count`, `quotes_count`, and a
  LiveLib aggregate (`livelib_rated_avg`, `livelib_rated_count`,
  `livelib_ratings`) - a second, independent rating source on the same card.

**Review texts** have their own anonymous endpoint:

- `GET https://api.litres.ru/foundation/api/arts/{id}/reviews` returns full
  reviews: `text` (HTML body - sanitize with Jsoup before rendering), per-review
  `item_rating` (1-5), `likes_count`/`dislikes_count`/`likes_rating`,
  `user_display_name`, `user_avatar_url` (relative), `created_at`,
  `is_removed_by_moderator` (filter these), and nested `replies[]` with
  `replies_count` (sampled book: 35 reviews).
- Pagination is a CURSOR, not an offset: `pagination.next_page` =
  `/api/arts/{id}/reviews?after={cursor}`. Follow the cursor until null.
- Sort/order parameters are not yet pinned (the anonymous default ordering was
  likes-weighted in the sample); K0 records whether a `sort` parameter exists.
- `min_review_length` (50 on the sample) is a Litres-side posting rule, useful
  only for context.

App-side reality check: the `Book` model has NO rating fields today, and the
Knigavuhe project explicitly deferred "ratings/popularity UI". So this is a
small scope addition with two natural levels:

1. **List level (cheap):** additive defaulted `ratingAvg`/`ratingCount` fields
   on `Book` (the Phase-10 extension pattern - old cached JSON keeps parsing),
   rendered as a small star badge. Free with existing search calls.
2. **Detail level (moderate):** a per-book reviews section, cursor-paginated,
   fetched lazily on the detail screen, cached with TTL, HTML-sanitized
   (Jsoup is already a dependency). Anonymous requests; only the book id leaves
   the app.

### 1.5 What the partner API is (and why it is not the path)

Litres publishes contractual partner documentation (`docs.litres.ru`, CataLit
2.0): partner id + secret key + SHA-256 request signing, billing on the partner
side, mandatory content takedown flows, and multimedia delivery either from
Litres servers or signed URLs (`dnlbook.bobook.ru/get_litres_mm_file/...`).
Multimedia (audio) is explicitly excluded from the self-hosted partner scheme.
This is a business-to-business track requiring a signed agreement - out of scope
for a personal open-source app, and recorded here only as the boundary of the
legal landscape (the app uses the public web endpoints the Litres web player
itself uses, for the user's own entitlements, personal use, minimal volume).

## 2. Access-model options

### Option A - Catalogue discovery + trials only (anonymous)

Search/browse Litres' catalogue (anonymously), stream the free trial fragment
inline, deep-link to the book page for purchase/play in official apps.

- Pros: no account surface, no cookie storage, lowest legal exposure, full
  discovery value (Litres has ~1.6M titles incl. 400k free items).
- Cons: for paid books the app can offer only a ~10-25% fragment - a whole source
  where most books are "preview only". Conflicts with the app's "everything a
  card shows is playable" intuition unless the preview state is rendered
  explicitly.

### Option B - Personal library only (authenticated, ABS-like)

The user signs in; the app lists their "Мои книги" (purchased + subscription
shelves) and plays/downloads those. No Litres catalogue discovery.

- Pros: everything shown is fully playable; closest to the ABS mental model the
  app already has ("your content, your server"); smallest catalogue (low request
  volume).
- Cons: no discovery (search/browse/Home lanes have nothing to federate); needs
  the authenticated "my library" endpoint to be pinned in K0 (the web app calls
  one - the exact foundation API path is not yet recorded); value depends on the
  user being a Litres customer.

### Option C - Tiered: discovery for everyone, full playback for entitlements (recommended candidate)

Option A + Option B in one source: anonymous search/browse discovers the
catalogue; each book renders its entitlement tier honestly:

1. **Owned / in subscription** - full chapter playback and downloads through the
   existing player/worker infrastructure (cookie-attached).
2. **Trial available** - inline trial streaming, plus "open in Litres" buy row.
3. **DRM-flagged (`is_drm` true)** - no inline audio at all; card + link-out only.

- Pros: the discovery machinery (facets, genre lanes, series, Home) gets real
  material; entitled users get a first-class player; the preview tier is honest
  and useful (audiobooks are bought after sampling).
- Cons: new capability state ("partially playable book") does not exist today;
  ChapterDownloadWorker/ExoPlayer plumbing needs per-source cookie injection;
  the biggest design surface of the three.

### Option D - Partner API - rejected for now

Contractual B2B integration (section 1.5). Requires an agreement; out of scope.

## 3. Codebase integration surface (verified against the code)

The Knigavuhe integration is the structural template; the same compile-broken
safety nets plus the sites the compiler does NOT cover:

| Touchpoint | Work |
|---|---|
| `BookSource` (Book.kt) | Append `LITRES` after `KNIGAVUHE` (entry order drives firstEnabled/fan-out/merge) |
| `BookRepositoryRouter` | Exhaustive `when` - new branch |
| `SourceCapabilityRegistry` | Exhaustive `when` - declare honestly (language filter false - ru catalogue; download true for entitled; copy-to-server = owner decision, default OFF recommended; license note required) |
| `DiscoveryScope.OPT_IN_SOURCES` | Litres is opt-in AND (for tiers B/C) additionally gated on a live session - the ABS configured-gate composes with the opt-in gate |
| `SearchScreen.sourceLabelRes`, `FollowingScreen.labelRes`, `SavedSearchesScreen.labelRes`, `EntitySearchRepositoryImpl.genreSuggestions` | The compiler does NOT cover these - add explicit branches (Knigavuhe finding 4 lesson) |
| `SettingsScreen` | Toggle row (hardcoded rows) + account/sign-in section (ABS section precedent) |
| New `data/remote/litres/` | `LitresHttpClient` (shared OkHttp, cookie jar + injected session, NO akniga-style global serial mutex; concurrency-capped), `LitresApi` (foundation endpoints, kotlinx.serialization DTOs - JSON, not scraping) |
| New `LitresBookRepository` | search (client-side `art_type==1` filter, cache reuse), getBookDetails (arts + files/grouped; **namespaced chapter ids** `"litres-{bookId}-f{fileId}"` - chapter ids PK alone in Room), getNewReleases (endpoint TBD in K0) |
| `ChapterDownloadWorker` / `AbsCopyWorker` | Cookie/header injection point already exists as a source-specific branch (`KNIGAVUHE` special cases at lines 101/86) - extend for LITRES session cookies; copy-to-server per owner decision |
| Player data source | Cookie-aware DataSource for `litres.ru` audio hosts (new plumbing; akniga/KNIGAVUHE URLs need no auth) |
| `BookDetailViewModel` degradation ladder | LITRES branch: 403-with-session -> re-login; no-session -> sign-in prompt; trial-only -> preview UI; `detail_error_litres` strings both locales |
| `SeriesCrossResolver` | Litres series carry id + art_order natively; partner-source mapping decision (akniga↔litres matching is NOT automatic - different recordings; keep separate unless the matcher evidence is strong) |
| `eligibility-manifest.json` | If copy-to-server is ever enabled, this manifest needs the evidence entry |

No Room migration: sources persist as strings; `fromStored` is lenient (the
Knigavuhe rollback finding applies unchanged: an old client relabels Litres
books to LIBRIVOX).

## 4. Risks

- **Terms-of-service posture.** Litres operates anti-piracy tooling and sells
  DRM-flagged content. The integration must be positioned (README + license
  note + in-app wording) as: the user's own account, personal use, entitlements
  respected, no DRM circumvention, no redistribution, minimal request volume,
  opt-in only. This is a stricter stance than akniga/Knigavuhe and needs the
  owner's explicit sign-off (decision 6.1).
- **Cookie/session fragility.** Sessions expire on an unknown clock; K0 records
  the stale-session shape and the ladder degrades to re-login. Never store or
  transmit credentials outside the WebView flow.
- **Catalogue drift / undocumented API.** `foundation/api` is the site's own
  internal API, not a published contract for third parties: endpoints can change
  without notice. Malformed responses degrade to the unavailability ladder,
  never a crash (design 5 precedent). Fixtures pin the observed shapes.
- **Paid-card UX mismatch.** The app has never shown "preview-only" books. The
  tier rendering (badge, buy row, trial player) is genuinely new UI - the largest
  design item in Option C.
- **is_drm flag.** Observed false on regular audio and true on at least one
  draft; policy: DRM-flagged books get no inline audio handling at all.
- **Cover hosts.** `cover_url` is relative; the absolute cover host
  (`cv*.litres.ru`) must be verified to serve Coil without challenge headers,
  else covers route through LitresHttpClient (Knigavuhe finding 19 pattern).

## 5. Recommended next step

Proceed to the design phase (the KNIGAVUHE_PROVIDER_DESIGN pattern) once
decisions 6.1-6.4 are made. The design doc should drive a K0-style fixture
phase first; the remaining unknowns are small and enumerable:

1. "My books" authenticated listing endpoint (exact path + payload).
2. Stale-session response shape + cookie lifetime.
3. Purchased-vs-subscription download URL pair (subscr path verified; purchased
   path from the site's own links).
4. New-releases/browse anonymous endpoint (or accept search-sorted fallback).
5. Absolute cover host + anonymous Coil load.
6. Whether a stricter `types` search parameter exists (avoid client-side
   `art_type` filtering), and any sort/order parameters.
7. Request-volume safety: litres.ru WAF/anti-bot behaviour under modest polling
   (none observed in this session; record what a block looks like).

## 6. Owner decisions needed

1. **Legal/product posture sign-off:** add a commercial entitlement source under
   the strict rules in section 4 (yes/no).
2. **Access model:** A (catalogue + trials), B (library only), or C (tiered,
   recommended). This decides most of the scope.
3. **Copy-to-server for owned Litres MP3s:** allowed or gated off (recommend
   OFF initially: the content is licensed, not public-domain; the app's ABS-copy
   flow was built for public-source books).
4. **Paid-card presentation** (if C): full catalogue visible with honest tiers,
   vs. hiding never-entitled books behind a filter (the Knigavuhe "paid books
   never appear" instinct, applied to a source where that hides 90%+ of the
   catalogue).
