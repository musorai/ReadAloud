# Audible Provider - Design

**Status:** Draft for review - rev 1 (2026-12-11)
**Date:** 11 December 2026
**Basis:** `AUDIBLE_INVESTIGATION.md` (2026-12-07; catalog, sample and
ratings/reviews findings verified live, anonymous; reviews payload re-verified
2026-12-11). This document turns the investigation into an implementation-ready
design following the `YANDEX_PROVIDER_DESIGN.md` structure and the
KNIGAVUHE/ABS-integration patterns (`DESIGN.md`). Structural template: the
Yandex Books integration (BookSource append, exhaustive `when` registration,
opt-in gating, per-source unavailable ladder, option-C settings accordion).

## 1. Summary and goals

Add Audible as an **opt-in discovery + preview source** with a hard, permanent
ceiling:

1. **Anonymous discovery** - search, author browse, genres and the richest
   rating data of any source federate into the unified catalogue (verified
   anonymous API surface; no account, no tokens, no cookies).
2. **Inline sample playback** - the publisher-published DRM-free preview MP3
   plays in the existing player like any other direct URL.
3. **Link-out** - an "Open in Audible" row hands everything beyond the sample
   to the official app (https App Links) or the web page.

**The ceiling:** Audible's audio path is DRM-protected end to end. Playing or
downloading a purchased title requires circumvention (DMCA §1201, Amazon
terms, Play policy, and this project's recorded red line - investigation 1.3,
Option D). No iteration of this design ever lifts that ceiling: there is no
entitled tier to unlock, unlike Yandex.

**Downloads and copy-to-server are enabled** (owner decision 2026-12-11, same
decision as Yandex Books): they apply to the source's *legitimate set* - which
for Audible is exactly the publisher sample. Section 7.

Non-goals and deferrals: section 10.

## 2. Owner decisions (adopted defaults)

| Decision | Adopted | Rationale |
|---|---|---|
| 6.1 Posture | Accepted: public catalog data, personal use, minimal request volume, samples/covers as published by Audible, strictly read-only (nothing ever POSTs to Audible), opt-in only | Milder than the Litres/Yandex posture (no authentication at all), but on Amazon infrastructure; needs the README/license-note wording (section 9) |
| 6.2 Access model | **A - catalog + samples + link-out** (investigation recommendation). Option B (library import) not pursued: device-registration impersonation for metadata-only cards is poor value/risk. Option D stays rejected permanently | The tiered model (Litres/Yandex option C) collapses here: the second tier can never add playback (investigation 1.3) |
| 6.3 Downloads + copy-to-server | **Enabled** (owner decision 2026-12-11: "same decision as with Yandex books") - applied to the legitimate set, which is exactly the publisher sample MP3 (freely published by Audible on their own site). Full-book downloads remain impossible without DRM circumvention and are not designed | The capability decision matches Yandex; the eligible set is smaller because the source's legitimate set is smaller. Enforced honestly: nothing else exists to download |
| 6.4 Virtual Voice (AI-narrated) | Excluded from discovery in iteration 1 (`text_to_speech == "VIRTUAL_VOICE"` or `is_vvab == true`); K0 measures prevalence; revisit | These titles flood recent results (observed in every search sample); they are a distinct product the app's narrator-centric UI presents poorly |
| 6.5 Gating | **Opt-in** (`OPT_IN_SOURCES`), commercial-source precedent (KNIGAVUHE, YANDEX_BOOKS) | A commercial store catalogue never joins the empty-list default |

## 3. Settled UX decisions

**Sample-only book rendering (the new UI state, the Yandex section-3 contract
simplified).** Every Audible book is preview-only by construction:

- The detail screen renders **exactly one chapter - the official sample**
  (chapter title data: `"Sample"`), playable in the ordinary player.
- Below the chapter list (and the attribution card), an **"Open in Audible"
  row** - a sibling of `YandexPaywallRow` (`AudibleLinkRow`, its own composable,
  not a refactor of the entitlement row): book title context + one action,
  opening `url` (https App Links into the official Audible app when installed,
  web page otherwise).
- **No fabricated chapter list and no locked rows.** Chapter counts are
  entitlement-side data Audible does not publish anonymously; inventing locked
  rows would violate the honesty rules. The sample is the whole playable truth.
- This is a designed state, not an error and not the paywall ladder: no
  session exists, so no sign-in action ever appears.

**Card-level availability (reuses the existing two-state model).** A book with
a published sample has >= 1 playable chapter, so its card enters ordinary
discovery (the Yandex Branch-B logic). Because a normal-looking card that
plays only a sample would be a silent mislead, cards gain one small new
element: a **"Sample" badge** (new string, `card_sample_badge`, rendered for
Audible cards from a per-source rule - the badge mechanism itself is new
here; the Yandex design sketched one but it did not ship). A book with **no
sample** (`is_preview_enabled == false` or no `sample_url`) has zero
chapters -> **metadata-only** card under expanded discovery, exactly like
other sources' metadata-only works; its detail screen shows the attribution
card + link-out row only.

**Ratings (the attribution card works unchanged).** Audible maps
`rating = overall_distribution.average_rating`, `ratingCount =
overall_distribution.num_ratings`, `reviewCount = num_reviews`;
`listenersCount` stays null (Audible publishes none). The `rating` object is
requested in the search response groups too, so list-level and detail-level
social proof come free with existing calls (investigation 1.2). Reviews
(texts) are verified but deferred - section 10.

**Source surface (settings-source-ux option C).** Settings gains an
"Audible" toggle row (opt-in, below Yandex Books) and an `AudibleSourceBlock`
accordion directly under the toggle: a collapsed state chip
("Store: audible.com - expand") that expands a **marketplace picker**
(US/UK/DE/FR/ES/IT/CA/AU/IN/JP chips) plus the one-line explainer (samples
play here; full titles open in the official Audible app). No setup is ever
"needed", so the block auto-state is collapsed - it expands on tap only
(no Yandex-style needsSetup expansion). New `AppSettings.audibleMarket`
(default `"com"`), persisted like `enabledSources`.

## 4. Source identity and gating

- `BookSource` gains `AUDIBLE`, **appended after `YANDEX_BOOKS`** (entry order
  drives firstEnabled, fan-out and round-robin merge position). No Room
  migration: sources persist as strings and `fromStored` is lenient (the
  Knigavuhe rollback lesson: an older client relabels Audible books to
  LIBRIVOX).
- **Opt-in only:** `DiscoveryScope.OPT_IN_SOURCES` gains `AUDIBLE` - it never
  joins the empty-list "all enabled" default. Disabling removes new discovery
  results; bookmarks, history, downloads and progress are untouched.
- No configured-gate composition: there is no account and no server to
  configure. The marketplace setting changes *which* host is queried, not
  whether the source is enabled.

## 5. API surface used (verified live 2026-12-07 + 2026-12-11, anonymous)

| Purpose | Call |
|---|---|
| Product metadata + sample + ratings | `GET https://api.audible.{tld}/1.0/catalog/products/{asin}?response_groups=product_desc,media,product_attrs,contributors,category_ladders,rating,sample` |
| Search | `GET .../1.0/catalog/products?keywords={q}&num_results=50&products_sort_by=Relevance&response_groups=...(+rating)` |
| Author browse | `GET .../1.0/catalog/products?author={name}&response_groups=...` (verified: 414 Zweig results) |
| Reviews (deferred surface) | Same product call + `response_groups=reviews` (verified 2026-12-11: `customer_reviews[]`) |
| Deep link | `https://www.audible.{tld}/pd/{asin}` - canonical; App Links into the official app, web fallback |
| Covers / samples | `m.media-amazon.com` (product_images) / `samples.audible.com` (sample_url) - public, no challenge headers observed; Coil/direct-play verification in K0 |

Marketplaces: `api.audible.{tld}` per `audibleMarket` - `.com` and `.de`
verified anonymously this session; `.co.uk/.fr/.es/.it/.ca/.com.au/.in/.co.jp`
assumed same pattern, K0 sweeps before the flag ships.

**Hard rules carried from the investigation:**

- **Anonymous only.** The app never registers a device, never authenticates,
  never touches `/1.0/library` or any entitlement endpoint. A 401/403 from the
  catalog (Audible tightening anonymous access) degrades to the unavailability
  ladder - never a token-minting workaround.
- **Host pinning.** `api.audible.{tld}` (per marketplace), `m.media-amazon.com`,
  `samples.audible.com` - nothing else.
- **Read-only.** Nothing ever POSTs to Audible; the reviews payload's
  `reasons_for_reporting_review` is parsed as unknown and ignored.
- **Samples exactly as published.** `sample_url` is played and downloaded as
  issued - no URL derivation, no probing, no range games.
- **New releases:** `products_sort_by=ReleaseDate` verified **oldest-first**
  (1998 titles returned). Until K0 pins the newest-first value,
  `getNewReleases` ships the honest empty page (the Yandex section-8
  precedent) - never a fabricated or mis-sorted list.

## 6. Data model mapping

**Book (search/browse/detail):**

| Book field | Audible payload |
|---|---|
| `id` | `asin` |
| `title` | `title` (fallback `subtitle`? no - title only; blank title filters the item out) |
| `author` | `authors[].name` joined (structured; translator suffixes like "Diana Burgin - Translator - translator" cleaned by the mapper: strip trailing " - <role> - <role>" runs, K0 corpus) |
| `narrator` | `narrators[].name` joined |
| `description` | `merchandising_summary` (plain text; strip residual HTML tags, Jsoup) |
| `coverUrl` | `product_images["500"]` (m.media-amazon.com) |
| `durationMs` | `runtime_length_min` x 60_000 (full-book runtime - card-consistent with Yandex; the playable truth is the sample chapter) |
| `language` | `language` mapped through the existing `LanguageTags` name->tag table ("english"->"en", "german"->"de", ... already present); unmapped values pass through verbatim, K0 corpus-sweeps |
| `genres` / `genre` | `category_ladders` leaf names, deduped, order preserved / first ladder leaf |
| `seriesName` / `seriesId` / `seriesPosition` | null in iteration 1 (subtitle strings like "Aubrey/Maturin Series, Book 1" are display-only; parsing them into structured series is fragile). `supportsSeries=false` until K0 pins the `series` response group on a real series - flip in the same commit if it lands |
| `releaseDate` | `release_date` -> epoch millis |
| `url` | `https://www.audible.{tld}/pd/{asin}` |
| `workKey` | null - no cross-provider work id; enrichment stays Open Library only |
| `rating` / `ratingCount` / `reviewCount` | `overall_distribution.average_rating` / `.num_ratings` / `num_reviews` (section 3) |
| `listenersCount` | null (not published) |

**Chapter (detail = one product call):**

- Exactly one chapter when a sample is published:
  `id = "{asin}-sample"` (namespaced, the Knigavuhe/Yandex pattern; the
  chapter id is the Room PK alone), `title = "Sample"` (data-level, like
  Yandex's "Chapter N"), `position = 1`, `audioUrl = sample_url`,
  `durationMs = null` (the MP3's real length arrives with playback; the field
  is nullable), `startOffsetMs = 0`, `locked = false`,
  `fullDurationMs = null` (the sample is not a truncation of a chapter we
  know - there is no "full" to reference).
- No sample published (`is_preview_enabled == false` / no `sample_url`):
  **zero chapters** - the metadata-only path; `getBookDetails` still caches
  the book row so bookmarks and the link-out work offline.

No Room migration. Search cache TTL: 1 hour (akniga/Knigavuhe/Yandex parity).

## 7. Playback and download plumbing

- **Playback.** ExoPlayer streams the sample MP3 exactly like akniga/Knigavuhe
  direct URLs - no auth headers, **no DataSource changes, no new media
  dependencies**. Queue and position machinery work unchanged; the queue is
  one chapter long.
- **Downloads (decision 6.3).** `ChapterDownloadWorker` needs **no new
  branch**: sample URLs are static published assets (no signed rotation
  expected - the KNIGAVUHE/YANDEX refresh branches have nothing to refresh).
  The existing locked-row guard is vacuously safe (no locked rows exist).
  K0 verifies sample URLs are stable and Range-capable (206); if they ever
  4xx, the pre-designed fallback is the refresh-once branch beside
  KNIGAVUHE/YANDEX via `AudibleBookRepository.refreshChapterUrls` (same
  shape) - decide on evidence, not preference.
- **Copy-to-server (decision 6.3).** `AbsCopyWorker` copies the downloaded
  sample through the existing flow (`.mp3` staging is proven by akniga).
  `supportsCopyToServer=true` with the runtime gate in the detail view model,
  mirroring `yandexCopyAllowed()`'s shape: `audibleCopyAllowed()` = the book
  has at least one non-locked chapter - true exactly when the sample exists.
  **No eligibility-manifest entry**: the manifest gates public-source
  collections (IA); commercial sources gate at runtime (the shipped Yandex
  precedent - manifest v2 carries no Yandex entry).
- **No session plumbing.** No `SecureSecretStore` use, no interceptor, no
  host-scoped tokens, no auth manager. The source has no credentials to
  store, leak, or refresh.

## 8. Search, discovery and new releases

- **Search:** catalog keyword search, `num_results` capped at 50. Pagination:
  a `page` parameter is assumed but UNPINNED (K0 item 3). Until pinned, the
  **single-page honesty rule** applies verbatim from the Yandex plan (R8):
  page 0 truncated to `pageSize-1`, `fullPage=false` in the cache envelope
  (the federation's fullPage heuristic never advertises a page this source
  cannot fill), `page > 0` returns empty.
- **Federation:** the repository participates in the standard fan-out;
  malformed JSON / 401 / network failure raise `AudibleUnavailableException`
  (IOException) - the source reports FAILED and other sources survive
  (existing merge behaviour, never a crash).
- **Language filter:** client-side on the mapped tag (the LibriVox pattern);
  `supportsLanguageFilter=true`. K0 checks whether the catalog accepts a
  server-side `language` param - if it does, flip the comment, not the flag
  semantics (filtering must actually work as presented).
- **Author browse:** the `author=` filter is verified - author pages work via
  the repository query. The entity-search handler (author/series cards inside
  search results) is deferred: `supportsEntitySearch=false` for iteration 1
  (the LibriVox flag combo: browse without entity-grouped results).
- **New releases:** honest empty page until K0 pins the newest-first sort
  (section 5 rule). The shelf collapses gracefully (existing empty-page
  behaviour).
- **Virtual Voice filter:** items with `text_to_speech == "VIRTUAL_VOICE"`
  or `is_vvab == true` are dropped in the mapper (decision 6.4); unit-tested
  against the fixture corpus.

## 9. Architecture changes

New package `data/remote/audible/`:

| File | Role |
|---|---|
| `AudibleHttpClient.kt` | Plain GET through the shared OkHttp (the `YandexHttpClient` shape minus everything auth: no header injection, no mutex - nothing to scope or serialize); typed `AudibleUnavailableException` / `AudibleUnauthorizedException` (the 401 ladder) |
| `AudibleApi.kt` | Catalog URL building: marketplace host table (`"com" -> api.audible.com`, ...), response-group constants, query assembly |
| `dto/` | kotlinx.serialization DTOs: product, search page, rating distributions, category ladders, sample; lenient defaults (unknown fields ignored - the report-options echo is never modeled) |
| `AudibleBookRepository.kt` | The `BookRepository`: search (single-page honesty + cache), getBookDetails (product call -> book + at most one sample chapter; social-proof carry-over over the persisted row - the Yandex `getBookDetails` pattern verbatim), getNewReleases (honest empty), `refreshChapterUrls` (pre-designed for the download fallback), bookmark/cached paths |

Registration touchpoints (the compiler covers most; the labelRes surfaces and
the genreSuggestions else-branch are the known gap):

- `BookRepositoryRouter` - exhaustive `when`: AUDIBLE branch.
- `SourceCapabilityRegistry` - exhaustive `when`:
  `supportsLanguageFilter=true` (client-side),
  `supportsSeries=false` (until the K0 series pin),
  `supportsAuthorBrowse=true` (`author=` verified),
  `supportsNarratorBrowse=false` (no verified narrator filter),
  `supportsGenreBrowse=false` (categories endpoint unpinned; ladders still
  map onto `Book.genres` for display),
  `supportsEntitySearch=false` (handler deferred),
  `supportsDownload=true` (sample only),
  `supportsCopyToServer=true` (sample only, runtime gate - section 7),
  `licenseNote` = "Audible catalog metadata and publisher samples from
  audible.com; full titles play in the official Audible app; content remains
  (c) Audible and publishers." (exact wording at implementation, both locales)
- `DiscoveryScope.OPT_IN_SOURCES` - add `AUDIBLE`.
- `SearchScreen.sourceLabelRes`, `FollowingScreen.labelRes`,
  `SavedSearchesScreen.labelRes` - exhaustive, add the AUDIBLE branches.
  `EntitySearchRepositoryImpl.genreSuggestions` keeps an `else -> emptyList()`
  fallback the compiler does NOT cover - add the explicit branch.
- `SettingsScreen` - AUDIBLE `SourceToggleRow` (below Yandex Books) +
  `AudibleSourceBlock` accordion (marketplace chips + explainer, state chip
  pattern); new `AppSettings.audibleMarket: String = "com"` (+ Settings
  repository persistence, defaulted - no migration).
- `BookDetailViewModel` / `DetailErrorKind` - `AUDIBLE_UNAVAILABLE`
  (malformed/401 -> browser fallback via the cached `url`, the existing
  ladder shape). No session/paywall states exist for this source.
- `BookDetailScreen` - `AudibleLinkRow` (sibling of `YandexPaywallRow`,
  single action, tag `detail.audibleLink`), rendered for Audible books when
  details are loaded; the attribution card needs **no changes** (section 3).
- `ChapterDownloadWorker` / `AbsCopyWorker` - no new branches (section 7).
- `strings.xml` both locales: `search_source_audible`,
  `settings_source_audible_note`, `settings_source_audible_store`,
  `detail_audible_open` ("Listen with Audible" / "Слушать в Audible"),
  `settings_source_audible_explainer` (samples-only wording),
  `card_sample_badge` ("Sample").
- Book-card UI - the "Sample" badge element (section 3): per-source rule,
  Audible only, tested with the card snapshot/E2E tags.
- R8: keep rules for the audible DTOs (the Yandex R18 precedent).
- `README.md` data-sources section + `DESIGN.md` provider section (the Y4
  release-prep precedent).

## 10. Non-goals (iteration 1)

- **Playback/download of purchased Audible content - permanent** (decision
  6.2; the ceiling of section 1). Any future request to lift it reopens
  Option D, which is rejected on legal grounds, not technical ones.
- Library import (investigation Option B): device-registration posture
  rejected for now; revisit only with explicit owner sign-off.
- Reviews UI: payload verified (investigation 1.2), detail surface deferred -
  the attribution card's `reviewCount` ships first.
- Series mapping: until the `series` response group is pinned on a real
  series (K0).
- Narrator browse and genre browse lanes: unverified endpoints stay behind
  K0; genres remain display-only via ladders.
- Search pagination beyond page 1: until the `page` parameter is pinned.
- Progress sync to Audible: never - the posture is strictly read-only.
- Marketplace auto-detection from device locale: manual picker only.

## 11. Verification plan

1. **K0 spike (fixture phase, before repository code):** pinned live payloads
   into `app/src/test/fixtures/audible/` - product metadata with sample,
   product without sample (`is_preview_enabled=false`), search page,
   author-filtered page, Virtual Voice items, ratings distributions, reviews
   payload (for the deferred surface), 401/malformed shapes. The enumerable
   unknowns: newest-first sort value; `page` param; `series` response-group
   shape on a real series; `narrator=` filter existence; marketplace host
   sweep (.co.uk/.fr/.es/.it/.ca/.com.au/.in/.co.jp); sample URL stability +
   Range (206) + direct play; cover host via Coil; Virtual Voice prevalence;
   rate-limit/429 shape; `audible://` deep-link device test (else commit to
   https-only); author-name cleanup corpus (translator suffixes).
2. **Unit tests:** mapper tests (product -> Book + sample chapter;
   no-sample -> metadata-only; search snippet -> card; Virtual Voice filter;
   language mapping; ratings mapping; author cleanup), single-page honesty
   test (truncation + fullPage=false + page>0 empty), social-proof
   carry-over test (Yandex pattern), unavailability ladder mapping,
   marketplace host table, `audibleCopyAllowed` gate. All against fixtures -
   no live network in tests.
3. **E2E:** extend the existing suite patterns (Yandex E2E shape): source
   toggle off by default (opt-in); enable -> search federates; detail renders
   the sample chapter + Open-in-Audible row; sample plays; download enqueues
   the sample; copy succeeds end to end (mocked ABS); no-sample book renders
   metadata-only and never enters ordinary lanes; attribution card shows
   stars + count; marketplace picker persists; a 401 from the API host
   degrades to the unavailability ladder with the browser fallback.
4. **Privacy test:** extends the existing capture pattern - requests reach
   only `api.audible.{tld}`, `samples.audible.com`, `m.media-amazon.com`;
   the search text is the only user data sent; nothing authenticates,
   nothing POSTs, no catalogue data leaves the device to Audible beyond the
   query.

## 12. Open questions (K0; investigation section 5 restated)

1. Newest-first catalog sort value (verified: `ReleaseDate` is oldest-first).
2. `page` pagination parameter for `catalog/products`.
3. `series` response-group shape on an actual series title.
4. `narrator=` filter existence; `language` server-side param.
5. Marketplace host sweep beyond `.com`/`.de`.
6. Sample URL stability + Range + direct play; cover Coil check.
7. `audible://` deep-link host/path (device test) or https-only commitment.
8. `price`/plan response groups anonymously (honest "buy" row pricing) -
   presentation-only, deferrable.
9. Rate-limit/429 shape under modest polling.
10. Virtual Voice prevalence (informs whether 6.4 exclusion stays).

## 13. Risks

From the investigation (section 4), restated as design obligations:

- **Anonymous access is not a contract.** Audible can require authentication
  for the catalog at any time (the first-party apps authenticate). Degrade to
  the unavailability ladder, never a crash, never a workaround; fixtures pin
  the observed shapes.
- **Preview-only UX honesty.** The app has never shown books whose body
  cannot play. Section 3 is the contract: sample chapter + link-out row +
  badge, no fabricated lists, no silent misleads.
- **ToS posture.** Undocumented internal API used anonymously, on Amazon
  infrastructure: strictly read-only, minimal volume, opt-in, link-out
  respects the store boundary (decision 6.1 wording ships in the license
  note and README).
- **Deep-link drift.** `audible://` is undocumented; https App Links are the
  primary and sufficient path.
- **Regional marketplaces.** ASINs are region-scoped; the picker changes the
  queried store, and cross-marketplace ASIN absence is a normal empty result,
  not an error.
- **Virtual Voice flood.** Filtered at the mapper (decision 6.4) - unfiltered
  results would drown human-narrated books.
