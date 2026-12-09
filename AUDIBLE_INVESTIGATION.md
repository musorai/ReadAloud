# Audible Provider - Investigation

**Date:** 7 December 2026
**Status:** Investigation complete; awaiting owner decisions (section 6) before design.
**Question:** can Audible be added as an audiobook source, and via which access model?

Audible is NOT Litres-like either. Litres at least offers entitled plain-MP3
playback (cookie attachment problem). Audible's audio path is **DRM-protected end
to end** - legacy .aa/.aax and the current AAXC/licensed-streaming flows all
require per-book, per-account, per-device keys from a license endpoint. The
project's own red line ("never circumvent protection", recorded in the Litres and
Yandex investigations) therefore caps this integration below playback: **the app
can never play a purchased Audible title inline, in any option.** The realistic
question is narrower than Litres: is a *catalog discovery + sample preview +
link-out* source worth adding? What the investigation found is that, anonymously,
this is both possible and surprisingly rich (search, authors, genres, ratings,
covers, and publisher-published DRM-free samples).

## 1. Verified live findings (2026-12-07, direct fetches)

### 1.1 The catalog API is a clean, anonymous-accessible JSON API

The Audible apps and site talk to `api.audible.{tld}/1.0/...`. The following were
fetched **anonymously** (no cookies, no tokens, no device registration) and
returned 200:

| Endpoint | Returns |
|---|---|
| `GET https://api.audible.com/1.0/catalog/products/{asin}?response_groups=...` | Full product metadata |
| `GET https://api.audible.com/1.0/catalog/products?keywords={q}&num_results={n}&products_sort_by=Relevance&response_groups=...` | Keyword search (`total_results` present; 70 hits on the sample query) |
| `GET https://api.audible.com/1.0/catalog/products?author={name}&response_groups=...` | Author browse (verified: 414 Stefan Zweig results) |
| `GET https://api.audible.de/1.0/catalog/products?keywords=...` | German marketplace works anonymously too (host pattern `api.audible.{tld}`: .com, .de, .co.uk, .fr, ... - full region set to pin in K0) |

Metadata payload highlights (sampled ASIN B002V02KPU, "The Master and
Margarita"; search cards carry the same shape):

- `authors[]` with author **ASINs** (entity/browse material) and `narrators[]`
  (plain names, no ASINs at catalog level).
- `product_images` (e.g. `.../51-kXV1XUNL._SL500_.jpg` on `m.media-amazon.com`;
  anonymous, Coil-friendly) plus pre-baked `social_media_images`.
- `merchandising_summary` (short plain-text description), `publisher_name`,
  `release_date` / `issue_date` / `publication_datetime`, `runtime_length_min`,
  `format_type` (unabridged/abridged), `language`, `content_delivery_type`
  (SinglePartBook / MultiPartBook), `has_children` (multi-part books carry child
  ASINs).
- `subtitle` frequently encodes series identity ("Aubrey/Maturin Series, Book 1");
  `publication_name` carries the series name on some cards. The `series` response
  group is the structured variant - it produced nothing on the sampled
  non-series title; pin its shape on a real series in K0.
- Response groups verified anonymously: `sample` -> `sample_url`
  (`https://samples.audible.com/bk/naxo/000533/bk_naxo_000533_sample.mp3`, with
  `is_preview_enabled` flag) and `rating` -> `overall_distribution` /
  `performance_distribution` / `story_distribution` (average + per-star counts) -
  richer than Litres, and `category_ladders` -> full genre taxonomy
  (Literature & Fiction > Classics, etc.).
- AI-narrated titles are identifiable: `text_to_speech: "VIRTUAL_VOICE"`,
  `is_vvab: true` (Virtual Voice; these flood recent search results - a filter or
  badge decision, 6.4).
- **No entitlement data at all** (no Litres-style `is_free`/`is_drm`/
  `purchased_at`): this is a store catalog, not a library. `price` and plan
  response groups were not tested anonymously - K0 item, needed for an honest
  "buy" row.
- Search: `num_results` (5-50), `products_sort_by=Relevance` verified.
  `products_sort_by=ReleaseDate` returned **oldest-first** titles (1998) - the
  newest-first value is unpinned (K0); "new releases" lanes may need a fallback.

### 1.2 Ratings and reviews (verified 2026-12-07)

**Aggregate ratings** come free with every product payload:

- The `rating` object is present on BOTH search cards and the detail endpoint
  (anonymous): `overall_distribution` / `performance_distribution` /
  `story_distribution`, each with `average_rating`, `display_average_rating`,
  `display_stars` and per-star counts, plus a top-level `num_reviews`. No extra
  request is needed for list badges. The story/performance split (a separate
  narration score) is richer than anything the app's other sources expose, and
  maps naturally onto the app's narrator-centric presentation.
- The `rating` object is returned even when only `reviews` is requested.

**Review texts** ride the same product endpoint as a response group:

- `GET https://api.audible.com/1.0/catalog/products/{asin}?response_groups=reviews`
  returns `customer_reviews[]` anonymously (verified on two books): `title`,
  `body` (light HTML inside, e.g. `<br />` - sanitize with Jsoup before
  rendering, the Litres reviews precedent), `author_name`, per-review
  `ratings` (overall/performance/story), `num_helpful_votes` /
  `num_unhelpful_votes` plus a `content_quality` score, `submission_date`, and
  a stable review `id`.
- The payload self-documents the sort options: `sort_options_for_reviews` =
  MostRelevant (default), MostHelpful, MostRecent, MostPositive, MostCritical.
  The query parameter and any pagination parameter are UNPINNED: the sample
  returned only the top slice (3 reviews) of a 254-review book - K0 records how
  (and whether) the list pages, and whether search cards tolerate the group
  without bloat (recommendation: detail endpoint only).
- The response also echoes `reasons_for_reporting_review` (moderation report
  options). The app never posts anything to Audible; this is read-only
  material.
- App-side reality check (mirrors Litres doc §1.4): the `Book` model has NO
  rating fields today. Two natural levels: list-level star badge (additive
  defaulted fields, free with existing calls) and a detail-level reviews
  section fetched lazily, TTL-cached, HTML-sanitized. Audible's version is
  strictly richer than Litres' (story/performance split, helpful votes) and
  strictly simpler (one endpoint, no cursor chain).

### 1.3 The audio path is DRM-protected - the hard difference vs Litres

- The catalog itself lists the codecs (`available_codecs`: `aax`,
  `aax_22_64`, `format4`, ...). Every purchasable codec is encrypted.
- Entitled playback in the official apps works via a license request returning
  an encrypted voucher; thevoucher decrypts (derived from device serial +
  customer id + ASIN) into per-book AES key/IV for AAXC files, or licensed
  streaming segments. Community tooling (mkb79/Audible, Libation) reproduces
  this; that is **DRM circumvention** - DMCA §1201 anti-circumvention exposure,
  against Audible/Amazon terms, against Google Play IP policy, and a direct
  contradiction of this project's recorded red line. Independently, the main
  reference client is AGPL-3.0: copying its auth/license code into this app
  would be a license problem on top of the legal one.
- Therefore **no option in section 2 includes playback of purchased content**.
  What CAN play inline: the publisher-published samples. `sample_url` is a plain
  public MP3 on `samples.audible.com` - Audible distributes these freely on the
  web itself (the Litres "trial fragment" analogue, but sessionless). Direct
  playback (Range behaviour, duration discovery) is a K0 verification.

### 1.4 Authentication surface (relevant only if the optional library tier is chosen)

- The internal API supports two modes: **bearer** (`x-amz-access-token`, ~1 h
  expiry, refreshed via a device registration's refresh token) and **signed
  requests** (`adp_token` + RSA private key, what the first-party apps use).
  Both begin with a **device registration** against Amazon's auth endpoints -
  i.e. the client impersonates an Audible device. For community desktop tools
  that is accepted personal use; for a distributed app it is a takedown/legal
  risk surface and needs explicit owner sign-off (6.2).
- There is no ABS-like shortcut: a WebView sign-in alone does not yield API
  tokens; the registration step is unavoidable. Tokens would be stored with the
  existing SecureSecretStore/AndroidKeyStore pattern; requests would be
  host-scoped to `api.audible.*` (the `AbsAuthInterceptor` precedent).
- The tempting payload is `GET /1.0/library` - owned titles with
  `last_position_heard` progress. But note the ceiling: even with library
  access, playback stays link-out (1.3). B audits as "import your Audible
  library as cards", nothing more.

### 1.5 Official channels that DO exist

- Web product pages: `https://www.audible.com/pd/{slug}/{ASIN}` - canonical,
  ASIN-only path also resolves. If the Audible app is installed, these https
  links open it via App Links; otherwise they open the web page - a natural
  degradation ladder with no Play Store dispatch needed. A native `audible://`
  scheme exists but is undocumented; pin the exact host/path with a device test
  in K0 (or commit to https-only).
- Amazon Associates / PA-API 5.0 cover audiobook ASINs (affiliate product data +
  tagged links) - business terms, sales-eligibility gates; out of scope for a
  personal open-source app, recorded here as the boundary of the legal
  landscape (same role as the Litres partner-API section).

### 1.6 What Audible is NOT

- No public developer API. No anonymous chapter listing (chapters are
  entitlement-side `content_metadata`).
- Audnexus (`audnex.us`), the community metadata aggregator, exists but proved
  unreliable in this session (ASIN lookup 404'd on a valid ASIN; its search
  endpoint is not deployed on the public host; the README points to a successor
  project). Do not build on it; the direct anonymous catalog API is primary.

## 2. Access-model options

### Option A - Catalog discovery + samples + link-out (anonymous) - recommended

Search/browse Audible's catalog anonymously; render ratings, genres, covers;
play the publisher sample inline; an "Open in Audible" row (https link, App
Links into the official app when installed) handles everything beyond the
sample.

- Pros: no account surface, no tokens, no cookie storage; the lowest legal
  exposure available for Audible (public catalog facts + Audible's own freely
  published samples); the largest modern commercial catalog there is - a
  genuine complement to LibriVox's classics-only catalog; structured authors /
  genres / ratings the existing sources mostly lack.
- Cons: ~everything beyond the ~5-minute sample is "preview only" - the Litres
  Option A concern magnified; undocumented API drift; "new releases" lane
  depends on pinning a newest-first sort.

### Option B - Option A + opt-in library import (authenticated, metadata-only)

The user explicitly opts in; the app performs device registration and lists the
user's `/1.0/library` as cards with progress ("continue in Audible" links).
Still NO inline playback (1.3).

- Pros: personal utility (one place to see the Audible library + federated
  Home/search gain personal material); smallest catalog footprint per user.
- Cons: device-registration impersonation (ToS violation) with 1 h token
  refresh cycles and breakage risk; credentials-adjacent code with no playback
  payoff; AGPL contamination risk if reference implementations are consulted
  too closely - the client must be written from protocol documentation. Poor
  value/risk ratio; gated on owner sign-off.

### Option C - Tiered - collapses into B for Audible

For Litres, the tiered model added playback for entitlements. Here the second
tier cannot add playback ever (1.3), so C adds nothing except B's risks. Kept
in this list only so the decision map matches the Litres/Yandex documents.

### Option D - In-app playback of purchased Audible content - rejected

Requires DRM key extraction/voucher decryption or licensed-stream replay:
circumvention under DMCA §1201, Amazon terms and Play policy, and against the
project's own red lines. Not a candidate in any future revision of this
document.

## 3. Codebase integration surface (verified against the code)

The Knigavuhe integration is the structural template (compile-broken safety
nets) plus the spots the compiler does NOT cover:

| Touchpoint | Work |
|---|---|
| `BookSource` (Book.kt) | Append `AUDIBLE` after `KNIGAVUHE` (entry order drives firstEnabled/fan-out/merge) |
| `BookRepositoryRouter` | Exhaustive `when` - new branch |
| `SourceCapabilityRegistry` | Exhaustive `when` - declare honestly: download false (samples are not download content), copy-to-server false, author browse true (`author=` verified), entity search true, series/genre/language filter per K0 pins; **licenseNote required** ("catalog metadata and publisher samples from audible.com; full titles play in the official Audible app; content remains © Audible and publishers") |
| `DiscoveryScope.OPT_IN_SOURCES` | Decision: anonymous + low-volume API argues for enabled-by-default (unlike KNIGAVUHE); the preview-only UX argues for opt-in (6.3) |
| `SearchScreen.sourceLabelRes`, `FollowingScreen.labelRes`, `SavedSearchesScreen.labelRes`, `EntitySearchRepositoryImpl.genreSuggestions` | The compiler does NOT cover these - add explicit branches (Knigavuhe finding 4 lesson) |
| `SettingsScreen` | Toggle row only in Option A; no account section (that is Option B) |
| New `data/remote/audible/` | `AudibleApi` on the shared OkHttp + Retrofit (JSON, anonymous - strictly simpler than Litres: no cookie jar, no serial mutex, no scraping), kotlinx.serialization DTOs, per-region base URL |
| New `AudibleBookRepository` | search (catalog -> `Book`: id = ASIN, url = `audible.com/pd/{asin}`, narrator join, genres from `category_ladders`, description from `merchandising_summary`); getBookDetails (product call; `sample_url` becomes a **single sample chapter** with namespaced id `"audible-{asin}-sample"` - chapter ids are PK alone in Room; akniga single-file precedent covers offset behaviour; sample duration arrives with playback, not from the API); getNewReleases (browse pending the sort pin, else search/Relevance fallback) |
| Reviews (detail screen) | Same detail call, `response_groups=reviews`: `customer_reviews[]` rendered as a lazy-loaded, TTL-cached section; `body` sanitized with Jsoup (already a dependency); sort order from the self-documented options once K0 pins the parameter; list-level star badges only if the additive `ratingAvg`/`ratingCount` fields are approved (same deferral Litres made) |
| `ChapterDownloadWorker` | NO new branch - nothing is downloadable |
| Player data source | NO new plumbing - sample MP3s are plain https, like akniga/knigavuhe URLs |
| `BookDetailViewModel` degradation ladder | New state, not an error ladder: **preview-only book** - sample plays inline; body replaced by "Open in Audible" CTA (web + app link). The "partially playable book" UI state flagged in the Litres doc is genuinely new here too - the largest design item |
| `Book` model gap | No rating fields (Litres doc §1.4 finding applies verbatim); additive defaulted `ratingAvg`/`ratingCount` if wanted, else defer like Knigavuhe did |
| `SeriesCrossResolver` | Audible series identity is weak at catalog level (subtitle strings; structured series unverified) - keep cross-source matching separate unless evidence is strong (same rule as Litres) |
| `eligibility-manifest.json` | Not needed (copy-to-server false) |

No Room migration: sources persist as strings; `fromStored` is lenient (the
Knigavuhe rollback finding applies unchanged: an old client relabels Audible
books to LIBRIVOX). Federated discovery (`UnifiedDiscoveryRepository`) needs no
changes - Audible search is cheap and anonymous, a good fan-out citizen.

## 4. Risks

- **Terms-of-service posture.** The catalog API is Audible's internal interface,
  not a published contract. Positioning (README + license note + in-app
  wording): public catalog data, personal use, minimal request volume, no
  redistribution beyond what Audible itself publishes (covers, samples),
  link-out respects the store boundary. Owner sign-off required (6.1) - a
  milder version of the Litres posture question, but on Amazon infrastructure.
- **API drift.** Anonymous catalog access could gain an auth requirement at any
  time (the first-party apps authenticate). Malformed/401 responses degrade to
  the unavailability ladder, never a crash (design 5 precedent). Fixtures pin
  observed shapes.
- **Preview-only UX.** The app has never shown books whose body cannot play.
  Honest rendering (sample badge, CTA row) is mandatory - the project rule is
  never to silently mislead. Card-level clarity ("Sample" vs "Full book") is
  the core design problem of Option A.
- **Virtual Voice flood.** AI-narrated titles are prominent in recent results;
  include/exclude/badge decision (6.4).
- **Regional marketplaces.** ASINs are region-scoped; a .com ASIN may not exist
  on .de. The app's language filter must map to a region policy (K0).
- **Deep-link drift.** `audible://` is undocumented; https App Links are the
  robust default (device test in K0 if the native scheme is wanted).

## 5. Recommended next step

Proceed to the design phase (the KNIGAVUHE_PROVIDER_DESIGN pattern) for
**Option A** once decisions 6.1-6.4 are made, with a K0-style fixture phase
first; the remaining unknowns are small and enumerable:

1. Newest-first catalog sort value (`ReleaseDate` verified oldest-first), or
   accept the Relevance/search fallback for release lanes.
2. `series` response-group shape on an actual series title (ASIN, position).
3. `page` pagination parameter for `catalog/products` (assumed; verify).
4. `language` filter parameter + region-to-language mapping policy.
5. Genre/category browse (`/1.0/catalog/categories`) if genre lanes are wanted.
6. `samples.audible.com` direct-play verification (Range, no auth) and cover
   loading from `m.media-amazon.com` via Coil without challenge headers.
7. `audible://` deep-link host/path via device test, or commit to https only.
8. Whether `price`/plan response groups return anything anonymously (for the
   "buy" row), and the catalog shape for trial/free titles (Audible Plus
   included books) - affects honest presentation only.
9. Rate-limit/429 response shape from `api.audible.com` under modest polling
   (none observed in this session; record what a block looks like).
10. Review pagination and sort parameter for the `reviews` response group
    (top slice only on the 254-review sample; sort options are
    self-documented - MostRelevant/MostHelpful/MostRecent/MostPositive/
    MostCritical), and whether search cards tolerate the group.

## 6. Owner decisions needed

1. **Legal/product posture sign-off:** use Audible's undocumented catalog API
   anonymously under the rules in section 4 (yes/no).
2. **Access model:** A (catalog + samples + link-out - recommended), or A+B
   (add opt-in library import, accepting the device-registration posture).
   Confirm Option D (playback of purchased content) stays rejected.
3. **Presentation:** Audible enabled by default vs opt-in source; and the
   preview-only card/detail rendering (badge + CTA) design direction.
4. **Virtual Voice (AI-narrated) titles:** include, exclude, or badge.
