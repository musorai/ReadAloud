# Yandex Books Provider - Design

**Status:** Draft for review - rev 2 (2026-12-09): owner decision 6.3 flipped to
entitled-only copy-to-server; card-level availability and entitlement-enforcement
contracts added after the independent plan review
**Date:** 9 December 2026
**Basis:** `YANDEX_INVESTIGATION.md` (2026-12-07; all API findings verified live,
anonymous). This document turns the investigation into an implementation-ready
design following the KNIGAVUHE_PROVIDER_DESIGN / ABS-integration patterns
(`DESIGN.md`). Structural template: the Knigavuhe integration (BookSource append,
exhaustive `when` registration, opt-in gating, per-source unavailable ladder,
rotation-aware downloads).

## 1. Summary and goals

Add Яндекс Книги (books.yandex.ru, ex-Bookmate) as an **opt-in audiobook source**
with a tiered entitlement model:

1. **Anonymous discovery** - search, genre/author/narrator browse and new-release
   material federate into the unified catalogue for everyone (verified
   anonymous API surface).
2. **Free listening windows** - the service's own anonymous free tier plays
   inline: per-book `availability`/`preview` boundaries are rendered honestly,
   never probed or widened.
3. **Entitled playback** - a signed-in user (Книги subscription / purchase) gets
   full chapter playback and downloads through the existing player/worker
   infrastructure with token attachment.

Non-goals and deferrals: section 10.

## 2. Owner decisions (adopted defaults)

The investigation's recommended positions are adopted as the design baseline;
each is revisitable before implementation starts:

| Decision | Adopted | Rationale |
|---|---|---|
| 6.1 Posture | Accepted: user's own account, personal use, entitlements respected, no DRM/token circumvention, no redistribution, minimal request volume, opt-in only | Mirrors the Litres red lines; signed JWT boundaries are obeyed, never probed |
| 6.2 Access model | **C - tiered** (anonymous discovery + free windows + entitled playback) | Strongest free tier of any commercial candidate; discovery machinery gets real material |
| 6.3 Copy-to-server | **Entitled content only** (owner decision, 2026-12-09): a signed-in user's fully-playable books may be copied to their own ABS server; anonymous and free-window content is never copy-eligible | Copying to the user's own server is personal use, not redistribution - but a server copy is entitlement-blind (it persists after a subscription lapses) and an ABS server can host multiple accounts. The entitled-only gate keeps licensed audio in the copy path exactly while the user's own subscription covers it. Enforced at four layers (section 7) |
| 6.4 Priority vs LitRes | Yandex Books first; LitRes remains at investigation stage | Yandex free tier is far stronger; LitRes needs its own design |

## 3. Settled UX decisions

**Tier rendering (the new UI state).** A book is *partially playable*: the
detail screen shows the chapter list with an explicit entitlement boundary -
chapters inside the free window (or the entitled set) render normally; locked
chapters render with a lock affordance and are never presented as playable.
Playback that reaches the boundary stops cleanly at the end of the last
playable chapter and presents a paywall row: book title + two actions
("Sign in" when no session exists; "Open in Яндекс Книгах" deep link via
`share_link` in both states). Nothing auto-fails mid-queue with a generic
network error - the boundary is a designed state, not an error.

**Card-level availability mapping (reuses the existing two-state model).**
The unified catalogue stays availability-first:

- At least one playable chapter (free window, or entitled session) → **available**
  card in ordinary discovery, with a small "preview" badge when the window does
  not cover the full duration.
- Zero playable chapters (locked-only book for the current session) →
  **metadata-only**: appears exclusively under expanded discovery, exactly like
  other sources' metadata-only works. Nothing in an ordinary lane implies
  playability.

**Source surface.** Settings gains a "Яндекс Книги" toggle row (opt-in, below
Knigavuhe) and an account section (ABS section precedent): sign-in via in-app
WebView, signed-in state, sign-out. Detail screen gains the paywall row and
tier badge; search/following/saved-searches source pickers gain the source
label. No new screens.

**Copy-to-server (entitled only; decision 6.3).** The Copy affordance on a
Yandex book is enabled only for entitled books (signed in, every chapter fully
available). For anonymous and free-window books it is hidden or disabled with
the reason stated; remembered SERVER/BOTH download destinations never route a
non-entitled Yandex book's copy to the server. Enforcement lives at four
layers - detail button, destination resolver, `enqueueCopy`, and the worker
(asserting again with fresh entitlement data) - because today none of them
consults a capability flag (the detail button's condition is a hardcoded
`source != ABS_SERVER`).

**Ratings/reviews:** out of scope (section 10). The engagement counters
(`listeners_count`, `impressions_count`) are not rendered in iteration 1.

## 4. Source identity and gating

- `BookSource` gains `YANDEX_BOOKS`, **appended after `KNIGAVUHE`** (entry order
  drives firstEnabled, fan-out and round-robin merge position). No Room
  migration: sources persist as strings and `fromStored` is lenient (the
  Knigavuhe rollback lesson applies unchanged: an older client relabels Yandex
  books to LIBRIVOX).
- **Opt-in only:** `DiscoveryScope.OPT_IN_SOURCES` gains `YANDEX_BOOKS` - it
  never joins the empty-list "all enabled" default. Disabling removes new
  discovery results; bookmarks, history, downloads and progress are untouched.
- Tier B/C compose the configured-gate: the entitled tier additionally requires
  a live session (the ABS configured-gate pattern). The anonymous tier follows
  the plain opt-in toggle.

## 5. API surface used (verified live 2026-12-07, anonymous)

All endpoints verified HTTP 200 without credentials unless noted. Full payloads
and JWT/entitlement analysis: `YANDEX_INVESTIGATION.md` section 1.

| Purpose | Call |
|---|---|
| Book metadata | `GET https://api.bookmate.yandex.net/api/v5/audiobooks/{uuid}` |
| Chapter list + audio URLs | `GET https://api.bookmate.yandex.net/api/v5/audiobooks/{uuid}/playlists.json` |
| Search | `POST https://api-gateway.bookmate.yandex.net/graphql` - persisted `Search` query, variables `{cursor, noMisspell, query, types:["AUDIOBOOK"]}` |
| Browse/new releases | Same gateway, persisted `MainShowcaseChildren` / `Showcase($uuid)` queries (K0 pins the showcase uuids) |
| Person books (author/narrator browse) | `GET .../api/v5/authors/{personUuid}/books?role=author|narrator&page=&per_page=` (OSS-client source; live-verify in K0) |
| Library (entitled) | `GET .../api/v5/profile/library_cards` (401 anonymous - the entitlement boundary) |
| Covers | `https://api.bookmate.ru/assets/...` - verified anonymous, Coil-safe, no challenge headers |
| Deep link | `share_link` = `https://books.yandex.ru/audiobooks/{uuid}` |

**Hard rules carried from the investigation:**

- **Persisted-query allow-list.** The GraphQL gateway rejects any query text
  outside the whitelist (`{"errors":[{"message":"Whitelist: query not found"}]}`).
  The client stores the browser's query texts **byte-identically** as constants;
  a unit test asserts they equal the fixture files (never reformatted). The SSR
  page HTML is the recovery source when Yandex re-pins queries.
- **Host pinning.** `api.bookmate.yandex.net` only. The legacy
  `reader.bookmate.com` is Cloudflare-challenge-gated and is never used; a
  challenge-shaped response anywhere degrades to the unavailability ladder.
- **Never mint or widen tokens.** Playlist JWTs are played as issued; a locked
  track (variant playlists 404) is a boundary, not an error to work around.

## 6. Data model mapping

**Book (search/browse/detail):**

| Book field | Yandex payload |
|---|---|
| `id` | `uuid` (init_uuid kept out; each recording is its own book, akniga-style) |
| `title` | `title` |
| `author` | `authors[].name` joined (usually one) |
| `narrator` | `narrators[].name` joined - structured, no string splitting |
| `description` | `annotation` (plain text; strip `\r\n` runs) |
| `coverUrl` | `cover.large` (api.bookmate.ru - verified Coil-safe) |
| `durationMs` | `duration` × 1000 |
| `language` | `"ru"` (catalogue is ru-first; `supportsLanguageFilter=false`) |
| `genres` / `genre` | `topics[].title` / first main topic |
| `seriesName` / `seriesId` / `seriesPosition` | `series_list[0].title` / `.uuid` / `.position_label` (first source with a native, provider-authored position string) |
| `releaseDate` | `publication_date` × 1000 |
| `url` | `share_link` |
| `workKey` | not set - Yandex has no cross-provider work id; enrichment stays Open Library only. `linked_book_uuids` (audio↔text) is recorded, not scoped |

**Chapter (detail = metadata + playlist):**

- One `Chapter` per `tracks[]` entry, position = index+1, across volumes
  flattened in order (Bookmate playlists are flat; `duration.offset` is
  informational).
- `id = "{bookId}-t{track.uuid}"` - the Knigavuhe namespacing pattern
  (`"{bookId}-tr{id}"`); track uuids are globally unique so no cross-book
  collision exists. Chapter id is the Room PK alone.
- `title` = track-level title if the payload carries one, else "Chapter N".
- `durationMs` = `track.duration.seconds × 1000`.
- `audioUrl` = **`offline.max_bit_rate.url` with the `.m3u8` suffix replaced by
  `.m4a`** (min_bit_rate fallback): the byte-range-addressable progressive file.
  Verified live (HTTP 206, real AAC bytes, full 1914 s served). This keeps the
  existing progressive player path - **no media3-exoplayer-hls dependency**.
  K0 verifies the transform across a sample; if flaky, the design falls back to
  HLS via the same URL (new dependency, one-line player change) - decide on
  evidence, not preference.

**Entitlement metadata (new, per book, not persisted as JSON schema change):**
`YandexBookRepository` computes a tier from the playlist:

- `playableCount` = tracks with `availability == "available"` and full
  `preview` coverage, plus partially-available tracks capped at their
  `duration.preview` (a partial track yields one playable chapter whose
  `durationMs` is the preview length - the boundary is intra-chapter, rendered
  by the player stopping at chapter end).
- `entitled` = session present AND every track `available` with full preview.
- The tier drives UI (section 3) and download eligibility (section 7). It is
  recomputed on every detail load, never cached as truth (signed URLs and
  entitlements rotate).

## 7. Playback and download plumbing

- **Playback (free window and entitled).** ExoPlayer streams the progressive
  `.m4a` chapter URLs; entitlement is bound in the signed URL path, so **no
  auth headers on the audio host**. Range requests verified (206). Existing
  media-queue and position machinery unchanged; the queue is simply truncated
  at the boundary for anonymous sessions.
- **Downloads.** `ChapterDownloadWorker` gains a `YANDEX_BOOKS` branch beside
  the `KNIGAVUHE` special case (lines ~101): playlist-signed URLs are
  **rotating** - on any 4xx, refresh once via the repository
  (`refreshChapterUrls` pattern, re-fetch `playlists.json`, replace chapter
  rows, re-enqueue with a `rotation-refreshed` flag) and fail on the second
  4xx. Downloads are allowed only for chapters inside the entitlement; a
  locked chapter is never enqueueable (UI prevents it; worker asserts it).
- **Copy-to-server (entitled only; decision 6.3).** `supportsCopyToServer=true`
  with a runtime entitlement gate enforced at four layers: the detail button
  (enabled only for entitled books), the destination resolver (remembered
  SERVER/BOTH never routes a non-entitled Yandex book to the server),
  `enqueueCopy` (asserts entitlement), and `AbsCopyWorker` (asserts again with
  fresh entitlement data, gains the YANDEX rotation-refresh branch beside
  KNIGAVUHE's, and stages `.m4a` files with the correct extension). Copy
  staging fetches carry the same host-scoped token/cookie rules as downloads.
  Free-window chapters are never copy-eligible.
- **Session attachment (entitled tier).** `YandexHttpClient` (shared OkHttp)
  injects the stored token as `Auth-Token` on `api.bookmate.yandex.net` /
  `books.yandex.ru` requests only - the ABS credential-scoping rule, applied to
  a header. Audio-host requests carry nothing. K0 verifies whether entitled
  playback needs the header on the playlist call only (expected) or also on the
  audio host (would require the cookie-aware DataSource plumbing - same shape
  the Litres design anticipated).

## 8. Search, discovery and new releases

- **Search:** the persisted `Search` GraphQL query with `types: ["AUDIOBOOK"]`
  - audiobooks only, **no classification burden** (contrast: Yandex Music).
  Result snippet maps onto `Book` (uuid, name, annotation, cover, authors,
  narrators, listeners, subscriptionLevels). Pagination cursor semantics are
  unresolved (K0 item 3); iteration 1 ships single-page search (20 results)
  with the cursor plumbed but unexercised, matching the honest-capability rule
  (no fake pagination).
- **Federation:** the repository participates in the standard fan-out with
  per-source outcomes; malformed/whitelist-rejected GraphQL degrades to
  `FAILED`, never a crash, and partial results name the source (existing
  merge behaviour).
- **New releases:** the whitelisted showcase queries against the "Аудио"
  showcase tree (`m5LGEf7H` + children verified in SSR). K0 pins the
  new-releases child uuid; accepted fallback until then: `getNewReleases`
  returns an empty page (the shelf collapses gracefully - existing behaviour
  for empty pages), never a fabricated list.
- **Genre/author/narrator browse:** topics (genre lanes) and
  `authors/{uuid}/books?role=` (author and narrator pages) - capability flags
  in `SourceCapabilityRegistry` (section 9) declare exactly what ships;
  unverified endpoints stay behind K0.

## 9. Architecture changes

New package `data/remote/yandex/`:

| File | Role |
|---|---|
| `YandexHttpClient.kt` | Shared OkHttp client (KnigavuheHttpClient pattern, no global serial mutex); token injection scoped to Yandex API hosts; exposes typed exceptions `YandexUnavailableException` / `YandexUnauthorizedException` / `YandexEntitlementException` |
| `YandexGraphQlClient.kt` | POSTs the persisted queries (byte-identical constants + fixture-equality unit test); parses `search`/`showcase` responses via kotlinx.serialization DTOs |
| `YandexApi.kt` | REST DTOs + calls: audiobook metadata, playlists, person books, library cards |
| `YandexBookRepository.kt` | The `BookRepository` delegate: search, getBookDetails (metadata + playlist + tier), getNewReleases, Room cache reuse (KnigavuheBookRepository pattern), `refreshChapterUrls` |
| `YandexAuthManager.kt` | WebView sign-in flow: loads the OAuth authorize page (Bookmate client `4483e97bab6e486a9822973109a14d05`, implicit flow), captures the `access_token` redirect, stores via `SecureSecretStore` (AndroidKeyStore pattern used for the ABS password); exposes session state; sign-out clears |
| `dto/` | kotlinx.serialization DTOs for metadata/playlist/search/showcase payloads (fixtures pin the observed shapes) |

Registration touchpoints (the compiler covers most; the labelRes surfaces are
the known gap - Knigavuhe finding 4):

- `BookRepositoryRouter` - exhaustive `when`: new branch.
- `SourceCapabilityRegistry` - exhaustive `when`:
  `supportsLanguageFilter=false` (ru-first catalogue),
  `supportsSeries=true` (native position),
  `supportsAuthorBrowse=false` (the role endpoint returns text editions -
  Y0.5), `supportsNarratorBrowse=false` (the narrator route returns empty -
  Y0.5), `supportsGenreBrowse=false` for iteration 1 (showcase queries
  unresolved - Y0 items 4/8; topics still map onto `Book.genres` for
  display),
  `supportsEntitySearch=false` for iteration 1 (search returns persons/
  series/topics but entity pages lack audiobook listings - Y0.5/Y0.11; the
  handler is deferred; when it lands, flip the flag in the same commit -
  declared honestly),
  `supportsDownload=true` (entitled/boundary), `supportsCopyToServer=true`
  with the entitled-only runtime gate (decision 6.3, section 7 - the static
  flag alone enforces nothing),
  `licenseNote` = personal use / entitlements respected / no redistribution.
- `DiscoveryScope.OPT_IN_SOURCES` - add `YANDEX_BOOKS`.
- `SearchScreen.sourceLabelRes`, `FollowingScreen.labelRes`,
  `SavedSearchesScreen.labelRes` - already exhaustive after the Knigavuhe fix
  (compile-broken on a new source): just add the YANDEX_BOOKS branches.
  `EntitySearchRepositoryImpl.genreSuggestions` keeps an `else -> emptyList()`
  fallback the compiler does NOT cover - add the explicit branch.
- `SettingsScreen` - toggle row + account/sign-in section.
- `BookDetailViewModel` / `DetailErrorKind` - `YANDEX_BOOKS_UNAVAILABLE`
  (malformed/challenge → browser fallback via `share_link`, existing ladder
  shape) plus the new **boundary states** that are not errors: no-session
  beyond the free window → paywall row; session present but 401/403 →
  "session expired, sign in again" row. New strings both locales
  (`detail_error_yandex`, paywall/tier/sign-in strings).
- `ChapterDownloadWorker` - YANDEX_BOOKS rotation/entitlement branch
  (section 7).
- `eligibility-manifest.json` - gains the Yandex entitled-copy entry
  (evidence-linked: entitled-only gate, signed-URL source, personal server).

## 10. Non-goals (iteration 1)

- Copy-to-server for non-entitled content: anonymous and free-window Yandex
  books never copy (decision 6.3, section 7).
- Ratings/reviews UI - Yandex has no aggregate ratings; review text exists but
  the surface is deferred (investigation 1.7).
- Progress sync to Yandex (the app keeps its own progress; server-side
  `rememberPosition` sync is a future enrichment).
- Text books / comics / serials (audiobooks only, `types:["AUDIOBOOK"]`).
- Search pagination beyond page 1 (cursor semantics K0).
- LitRes integration (separate investigation, no shared code beyond generic
  source plumbing).
- DRM-flagged or paid-only content beyond the free window for anonymous users -
  link-out only, by policy and by entitlement.

## 11. Verification plan

1. **K0 spike (fixture phase, before repository code):** pinned-live payloads
   into `app/src/test/fixtures/yandex/` - metadata, playlist (all four
   entitlement shapes from the investigation), search GraphQL response,
   showcase response, 401/403 shapes; plus the enumerable unknowns:
   entitled-playback shape (one real Книги session: does `Auth-Token` alone
   unlock full tracks; signed-URL TTL), token durability (y0_ lifetime,
   stale-session shape), search cursor, new-releases showcase uuid,
   person-books endpoint live check, `.m4a` transform sample (20 books),
   free-window boundary semantics sweep, WAF behaviour under modest polling.
2. **Unit tests:** mapper tests (metadata→Book, playlist→Chapters+tier,
   search snippet→Book), persisted-query byte-identity test, entitlement-boundary
   tests (partial track capping, locked chapters never enqueueable),
   rotation-refresh worker branch, auth manager token capture/scoping (host
   allow-list), unavailability ladder mapping. All against fixtures - no live
   network in tests.
3. **E2E:** extend the existing suite patterns (KnigavuheSeriesE2ETest shape):
   source toggle off by default; enable → search federates; detail shows tier
   badge + boundary; free window plays; locked chapter shows paywall row;
   sign-in flow mocked at the WebView seam; downloads respect the boundary;
   entitled copy succeeds end to end (mocked ABS), anonymous/free-window copy
   is refused at every layer (button, destination resolver, enqueue, worker);
   a 302 from the API host to another host never carries the token header.
4. **Privacy test:** extends the existing capture pattern - the token reaches
   only `*.bookmate.yandex.net` / `books.yandex.ru` hosts; anonymous discovery
   sends query text only; no catalogue data, history or progress leaves the
   device to Yandex beyond the query.

## 12. Open questions (status after Y0, 2026-12-09)

1. **Entitled playback shape** - still open (needs one real Книги session;
   Y0.3 not yet run). Blocks Y2 only. Sanitized fixtures to be captured then.
2. **Auth durability** - still open for the same reason (401 JSON shape
   verified anonymously; token lifetime not yet observable).
3. **Search pagination** - ANSWERED: every observed response carries
   `cursor: ""` and a synthetic cursor returns GraphQL INTERNAL_ERROR; search
   ships single-page (page 0 truncated to `pageSize-1` so the federation's
   `fullPage` heuristic never fabricates a page - plan R8).
4. **New-releases/browse showcases** - UNRESOLVED this session: the SSR-
   extracted showcase queries are REJECTED by the persisted-query whitelist
   (the whitelisted text is the runtime printer's output of the Apollo AST in
   the JS chunks; capturable only from a live browser network log - browser
   pane was not attached during Y0). Consequence (pre-designed fallback):
   `getNewReleases` ships the honest empty page; `supportsGenreBrowse=false`
   for iteration 1. Follow-up: browser capture → fixtures → capability flip.
5. **Person-books live check** - ANSWERED: `role=author` returns TEXT
   editions (no audio uuids); `role=narrator` returns an empty list even for
   a known narrator. `supportsAuthorBrowse=false`,
   `supportsNarratorBrowse=false`; entity pages lack audiobook listings →
   `supportsEntitySearch=false` for iteration 1 (search itself works and
   remains the discovery mechanism).
6. **Free-window boundary semantics** - ANSWERED (28-book corpus, see
   `app/src/test/fixtures/yandex/README.md`): availability enum =
   `available` / `partial-available` / `unavailable`; `available` tracks
   serve FULL duration regardless of the `preview` field (the field is not
   the playable-length oracle); `partial-available` tracks are
   server-truncated to ≈preview + one HLS segment; **0 of 28 books are
   locked-only** - the card-level default-preview rule (Branch B) is
   corpus-justified; the dominant shape is N full + 1 partial + rest
   unavailable.
7. **WAF/anti-bot behaviour** - ANSWERED (low-rate): 10 requests @ 1/s all
   200, no challenge. Budget inputs recorded for Y4.2: cold search = 1
   request (0.62s), details = 2 requests (~1.3s), warm search = 0 network.
8. **Web player runtime check** - NOT PERFORMED (browser pane unattached);
   the SSR HTML fixture (`audiobooks_page.html`) is pinned as the recovery
   source; the browser capture doubles as the showcase follow-up (item 4).
9. **Reviews payload slimming** - N/A (reviews are a design non-goal;
   recorded for the deferred extension).

## 13. Risks

From the investigation (section 4), restated as design obligations: the
persisted-query allow-list can change silently (fixtures + recovery source +
degrade-never-crash); signed rotating URLs (never persist as truth; refresh
ladder); Cloudflare on the legacy host only (host pinning); partial-book UX is
the largest new UI surface (section 3 is the contract); ru-first catalogue
(`supportsLanguageFilter=false`); ToS posture as in owner decision 6.1 - the
app renders the service's own entitlement boundaries and never attempts to
extend them.
