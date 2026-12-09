# Yandex Books (audiobooks) Provider - Investigation

**Date:** 7 December 2026
**Status:** Investigation complete; awaiting owner decisions (section 6) before design.
**Question:** can books.yandex.ru/audiobooks (Яндекс Книги) be added as an audiobook
source, and via which access model?

Yandex Books is NOT akniga/Knigavuhe-like, and its API shares nothing with LitRes:
it is the former **Bookmate platform** (Yandex operates Bookmate's technology and
brand for RU/CIS; the Android package is `ru.plus.bookmate`, covers are served from
`api.bookmate.ru`). It is Russia's largest book-subscription service (~48% of
subscription-segment revenue; LitRes Group is its competitor, not its owner).
Content is entitlement-based (Книги subscription or per-item purchase), so the same
red lines as the LitRes posture apply: the app never exposes audio the signed-in
user is not entitled to, never redistributes content, never circumvents protection.

The distinctive property vs LitRes: **the service itself streams a free anonymous
listening window per audiobook** (this is its own consumer model on the web). The
free portion is served with per-request signed URLs; beyond the window a paywall
applies. A tiered design is therefore possible where the free tier is the service's
own free tier, not a manufactured trial.

Open-source precedents (evidence the flows work; several target text books or the
legacy host, so they are references, not blueprints): `ykmn/MyBooksMate` (desktop +
Calibre plugin; documents the GraphQL allow-list), `stepan163s/yandex-book-api`
(Python REST+GraphQL client; endpoint catalogue and OAuth flow),
`dvorobiev/yandex-books-downloader` (Chrome extension; audiobook playlist + track
download), `Rennats/YaBooks_downloader`, `kettle017/RU_Bookmate_downloader`.

## 1. Verified live findings (2026-12-07, direct anonymous fetches)

### 1.1 API surface: three hosts, two protocols

| Endpoint (all verified HTTP 200 **anonymously** unless noted) | Returns |
|---|---|
| `GET https://api.bookmate.yandex.net/api/v5/audiobooks/{uuid}` | Full audiobook metadata (~18 KB sample) |
| `GET https://api.bookmate.yandex.net/api/v5/audiobooks/{uuid}/playlists.json` | Track/chapter list **with signed playable audio URLs** |
| `GET https://api.bookmate.yandex.net/api/v5/books/{uuid}` | Same stack for text books |
| `POST https://api-gateway.bookmate.yandex.net/graphql` | Search (verified with the exact browser query; see 1.4) |
| `POST https://books.yandex.ru/node-api/p-graphql/` | The site's own GraphQL proxy; same behaviour, verified with the same query |
| `GET https://api.bookmate.ru/assets/...` (covers) | 200 `image/jpeg` anonymous - Coil-safe, no challenge headers |
| `GET .../api/v5/profile`, `.../profile/library_cards`, `.../users/{login}/audiobooks` | **401 anonymous** (entitlement boundary), clean JSON shape (1.5) |

- The legacy host `reader.bookmate.com` (used by the OSS Chrome extension, with the
  user's browser cookies) is **Cloudflare-challenge-gated anonymously** (403 "Just
  a moment…"). It is not needed: the same `/api/v5` paths on
  `api.bookmate.yandex.net` answer without any challenge. The app pins the api host
  and does not adopt the extension's reader paths.
- `GET https://api.bookmate.yandex.net/api/v5/authors/{person_uuid}/books?role=author|narrator|...`
  (person books by role) and `GET /popular_searches/{lang}` come from the OSS Python
  client source; consistent with the verified surface but not re-verified live in
  this session (K0 item 5).

### 1.2 Metadata payload (sample VTVT8GzC, "Мастер и Маргарита" аудиоспектакль)

- Identity: `uuid` / `init_uuid` (different recordings of the same work keep
  different uuids; `variants_count` = 16 on the sample), `share_link`
  (`https://books.yandex.ru/audiobooks/{uuid}`), `document_uuid`,
  `linked_book_uuids` (audio↔text edition linking - enrichment material, recorded
  not scoped), `language`, `age_restriction`.
- Content: `title`, `annotation`, `editor_annotation`, `publication_date`,
  `owner_catalog_title` + structured `publishers[]` (uuid, works_count).
- People: `authors[]` and **`narrators[]` as structured Person objects**
  (`uuid`, `name`, `works_count`, `image.small/large`) - narrator browse material
  with no string splitting.
- Genres: `topics[]` (`uuid`, `slug`, `title`, `parent_slug`, e.g. "Фэнтези" under
  "Художественная литература"; a "Бесплатно" free topic exists) - genre browse
  material with hierarchy.
- Series: `series_list[]` with `uuid`, `title`, `position`, `position_label`,
  and `next_part { resource { uuid }, position }` (sample "Расследования графа
  Аверина", position 1 → next audiobook uuid) - **full series identity + position
  + next link; the strongest series data of any current source.**
- Covers: `cover.small/large` on `api.bookmate.ru` (verified anonymous 200),
  inline `placeholder`, `background_color_hex`.
- Engagement: `listeners_count` (914k sample), `impressions_count`,
  `bookshelves_count`.
- Entitlement/availability: `subscription_level` / GraphQL `subscriptionLevels`
  (`['bookmate']` = in subscription), `can_be_listened`, `duration`.

### 1.3 Playlist and the audio path (the entitlement model)

`playlists.json` returns `book { sha256, duration, preview { enabled, duration },
media { profiles } }` and `tracks[]`:

- Track: `uuid`, `number`, `availability` (`available` / `partial-available`
  observed), `duration { seconds, offset, preview }`, `url.m3u8`,
  `offline.min_bit_rate / max_bit_rate { bytes_size, url, master_url }`.
- Audio is served from `https://audio.bookmate.ru/v2/media/t/{trackUuid}/{JWT}/play.m3u8`.
  The path segment is an **ES256-signed JWT** (anonymous sample payload:
  `{"uid":"...","ps":"300/1","fa":true}`); every playlist fetch yields fresh signed
  URLs → treat as rotating (the Knigavuhe rotated-URL lesson: re-fetch before
  download; never persist URLs).
- Verified serving behaviour: master m3u8 → variant playlists (VOD, single
  byte-range-addressed `play.m4a`); Range requests answered with `206`; the
  progressive `.m4a` is directly fetchable. ExoPlayer HLS or progressive both fit;
  no auth headers are needed on the audio host (entitlement is bound inside the
  signed JWT).
- **Anonymous free window, verified across four books (four distinct shapes):**
  - VTVT8GzC: track 1 fully playable (1914 s; 192 segments served), other tracks
    return master 200 but variant playlists **404**.
  - ifc2HPy6 ("Четвертое крыло"): `preview { enabled: true, duration: 7894 }` -
    tracks 1-2 full, track 3 `partial-available` (2600 of 2939 s).
  - bo20PxBv: single track, `partial-available` 340 of 3323 s.
  - zbmJIHiX ("Граф Аверин", "Бесплатно" topic): all 31 tracks `available` with
    URLs; per-track previews mixed.
  - The `availability` and `duration.preview` fields state the exact boundary -
    the app can render it honestly without probing.
- Entitled (subscription) playback shape is NOT yet verified - K0 item 1 needs one
  real subscription session.

### 1.4 Search and discovery

- GraphQL search verified anonymously on both GraphQL hosts with the exact browser
  query text. **The gateway enforces a persisted-query allow-list**: any other
  query text returns `{"errors":[{"message":"Whitelist: query not found"}]}` (the
  Calibre plugin documents the same for the site proxy; queries must stay
  byte-identical to what the web app sends).
- Search input: `SearchParamsInput { cursor, noMisspell, query, types }`; the app
  uses `types: ["AUDIOBOOK"]`. Verified result: 13 audiobook recordings of the
  queried work; snippet carries book uuid/name/annotation/cover/authors/topics/
  tags/subscriptionLevels, `narrators`, `listenersCount`, `progress`, plus
  `misspell { correctedText }` and `rankedFilter`.
- Pagination cursor came back **empty in all samples** - search depth/sort
  parameters are unknown (K0 item 3).
- Browse/showcase material: the audiobooks page renders **anonymously** via SSR
  with a showcase tree (root `EKSEfw9w`; "Аудио" `m5LGEf7H` with genre children
  Классика / Фантастика / Детективы / …, each with uuid + SEO slug) and a whitelisted
  `Showcase($uuid…)` query - the same shape akniga/Knigavuhe lanes feed on. A
  "Бесплатно" showcase (`QObTXZ74`) exists.

### 1.5 Authentication surface

- Yandex OAuth, implicit flow (`response_type=token`), Bookmate's OAuth client
  `client_id=4483e97bab6e486a9822973109a14d05` (the flow the OSS Python client
  automates; token form `y0_…`), token sent as an `Auth-Token` header, API hosts
  only (the client re-checks every redirect host before attaching it).
- Unauthenticated shape verified: `GET /api/v5/profile` → **401**
  `{"error":"not_authenticated","error_description":"User is not authenticated"}`
  - a clean machine-readable stale-session shape for the degradation ladder.
- For the app the robust path stays the in-app **WebView sign-in** (ABS
  precedent): the user only ever enters credentials into the real Yandex page; the
  app captures the resulting OAuth token (redirect) or session cookies, stored
  encrypted with the AndroidKeyStore pattern used for the ABS password. Whether
  `Auth-Token` alone unlocks the *entitled* playlist audio, vs. requiring web
  session cookies, is K0 item 1.
- Privacy posture (mirrors the existing rules): the token/cookies are sent ONLY to
  `*.bookmate.yandex.net` / `books.yandex.ru` / `api.bookmate.ru` hosts;
  anonymous discovery requests carry only the query text and page URLs.

### 1.6 What Yandex Books is NOT

- **No published or partner API exists** for third-party apps (unlike Litres'
  contractual partner program). Everything above is the web/mobile app's own
  internal API: undocumented, changeable without notice; fixtures pin observed
  shapes, and the SSR page HTML is the recovery source for re-pinned whitelisted
  queries.
- **Not related to LitRes.** No acquisition: Яндекс Книги (ex-Bookmate) and ЛитРес
  are competing services that together lead the RU digital-book market. Their APIs
  are entirely different stacks; the two integrations, if both land, stay
  independent.
- **Sibling investigation:** Яндекс Музыка also carries audiobooks under a
  different API (`api.music.yandex.net`) and a different entitlement (Плюс) -
  investigated separately in YANDEX_MUSIC_INVESTIGATION.md (2026-12-08). Their
  catalogues overlap but share no identifiers; that doc recommends deferring
  Music in favour of this source.

### 1.7 Reviews ("impressions") - verified; no star ratings exist

- **Reviews are fully public** (verified anonymously):
  `GET https://api.bookmate.yandex.net/api/v5/audiobooks/{uuid}/impressions`
  returned 200 with 6,458 available reviews for the sample (279 KB default page).
  The same path exists for text books (`/books/{uuid}/impressions`, per the OSS
  client). `impressions_count` in the metadata is the total.
- Review object (`impression`): `uuid`, `state` ("published"), `content` (review
  text), `created_at`, `likes_count` + `liked`, `comments_count` + `comments[]`
  (each with text and date), `emotions[]` (structured emoji reactions: name,
  label e.g. "Worth reading", unicode, colour), `creator { id, name, login,
  avatar }`, and `liker_users[]`.
- Pagination works: `?page=2&per_page=5` honoured (default page = 20).
- **Payload weight caveat:** every impression embeds the FULL book object in
  `resource` (the default 20-review page is ~280 KB). Small `per_page` values are
  the mitigation; whether the API honours a slimmer projection is K0 item 9.
- **There is no aggregate star rating.** The web book page carries no rating UI
  (no rating keys in the SSR payload beyond `contentRating` = age restriction; no
  star glyphs), the GraphQL fragments expose no rating field, and the OSS client
  models have none. The service's social proof is: `listeners_count`,
  `impressions_count`, `bookshelves_count`, and per-review likes/emoji. Any
  "rating" shown for a Yandex book would have to be derived (e.g. a like-weighted
  review score), clearly labelled as derived - or not shown at all.
- Reaction vocabulary endpoint (`/a/4/d/impressions/emotions`, from the OSS
  client) enumerates the reaction set; not re-verified live.
- App-side: `BookDetails` is `(book, chapters)` and no domain/UI surface for
  ratings or reviews exists today - reviews would be a new, optional extension
  (owner decision), not a free by-product.

## 2. Access-model options

### Option A - Catalogue discovery + the service's free windows (anonymous)

Search/browse the catalogue anonymously; each book plays exactly the free window
Yandex itself serves; beyond the window, an honest paywall row + deep link
(`share_link`).

- Pros: no account surface at all, no credential storage, lowest legal exposure;
  the playable portion is the service's own free tier and is generous on some
  bestsellers (2h+ observed).
- Cons: most long books cut mid-way; needs the new "partially playable book" UI
  state; no subscriber value.

### Option B - Personal library only (authenticated, ABS-like)

The user signs in; the app lists their library ("Моя библиотека", library_cards)
and plays/downloads those. No catalogue discovery.

- Pros: everything shown is fully playable; closest to the ABS mental model;
  smallest request volume.
- Cons: no discovery (search/Home lanes have nothing to federate); library
  endpoints not yet pinned live (K0); value depends on the user being a
  Книги-subscription customer.

### Option C - Tiered: anonymous discovery + free windows for everyone, full playback for entitlements (recommended candidate)

Option A + Option B in one source (the Litres Option C shape, with a much stronger
free tier):

1. **Entitled (subscription / purchased)** - full track playback and downloads
   through the existing player/worker infrastructure (token/cookie-attached).
2. **Free window** - inline playback up to the `availability`/`preview` boundary;
   paywall row + "open in Яндекс Книгах" beyond.
3. **Locked** - card + link-out only.

- Pros: discovery machinery (facets, genre lanes, series, Home) gets real material
  for everyone; subscribers get a first-class player; the free tier is honest,
  large, and is the service's own behaviour.
- Cons: new capability state ("partially playable book") again; per-request signed
  URLs complicate the download flow; biggest design surface of the three.

### Option D - Official partner integration - does not exist

No partner API to license. Out of scope by absence (Litres 1.4 contrast).

## 3. Codebase integration surface (verified against the code)

The Knigavuhe integration is the structural template; the Litres table applies
almost wholesale, with the Yandex-specific differences below:

| Touchpoint | Work |
|---|---|
| `BookSource` (Book.kt) | Append `YANDEX_BOOKS` after `KNIGAVUHE` (after `LITRES` if both land; entry order drives firstEnabled/fan-out/merge) |
| `BookRepositoryRouter` | Exhaustive `when` - new branch |
| `SourceCapabilityRegistry` | Exhaustive `when` - declare honestly: language filter **false** (ru-first catalogue); series **true** (structured `series_list` with position + next_part - the first source with native series position); author browse **true** (`authors/{uuid}/books?role=author`); narrator browse **true** (structured narrators + `role=narrator`); genre browse **true** (topics + showcases); entity search **true** (the search page returns persons/series/topics beside books - needs a handler); download **true within entitlement**; copy-to-server = owner decision, default OFF recommended (licensed subscription content); license note required |
| `DiscoveryScope.OPT_IN_SOURCES` | Yandex is opt-in; tier C additionally composes the configured-gate for the authenticated tier (ABS pattern) |
| `SearchScreen.sourceLabelRes`, `FollowingScreen.labelRes`, `SavedSearchesScreen.labelRes`, `EntitySearchRepositoryImpl.genreSuggestions` | Compiler does NOT cover these - explicit branches (Knigavuhe finding 4 lesson) |
| `SettingsScreen` | Toggle row + account/sign-in section (ABS section precedent) |
| New `data/remote/yandex/` | `YandexHttpClient` (shared OkHttp; `Auth-Token`/cookie injection only when a session exists; NO akniga-style global serial mutex), `YandexApi` - kotlinx.serialization REST DTOs (metadata + playlists) **and a GraphQL client whose query texts are stored byte-identical to the web app's** (persisted-query allow-list; never reformat - fixture them verbatim) |
| New `YandexBookRepository` | search (`types=[AUDIOBOOK]`; cursor semantics K0, cache reuse), getBookDetails (metadata + playlist; **namespaced chapter ids** `"yx-{bookUuid}-t{trackUuid}"` - chapter ids PK alone in Room; chapter duration from `track.duration.seconds`), getNewReleases (showcase uuid or search-sorted fallback, K0) |
| `ChapterDownloadWorker` / `AbsCopyWorker` | Source-specific header injection branch exists (`KNIGAVUHE` special cases) - extend for Yandex when entitlement needs headers; **always re-fetch the playlist before download** (signed rotating URLs) |
| Player data source | `audio.bookmate.ru` needs no auth headers for the signed URLs (HLS + byte-ranged m4a verified); if entitled playback requires headers, extend the cookie-aware DataSource (Litres-pattern plumbing) |
| `BookDetailViewModel` degradation ladder | YANDEX branch: 401/403-with-session → re-login; no-session beyond the free window → sign-in/paywall row; Cloudflare-challenge response shape → treat as unavailable (legacy host only); `detail_error_yandex` strings both locales |
| `SeriesCrossResolver` | Yandex series carry uuid + position + next_part natively (like Litres); cross-provider matching akniga↔yandex stays absent (different recordings) |
| `eligibility-manifest.json` | Only if copy-to-server is ever enabled |

No Room migration: sources persist as strings; `fromStored` is lenient (the
Knigavuhe rollback finding applies unchanged).

## 4. Risks

- **Undocumented internal API + persisted-query allow-list.** The gateway rejects
  any query text outside the whitelist (verified). Whitelist membership can change
  silently; the SSR HTML is the recovery source for re-pinning. Fixtures pin the
  observed shapes; malformed responses degrade to the unavailability ladder, never
  a crash (design 5 precedent).
- **Terms-of-service posture.** A commercial subscription service with licensed
  content. Positioning (README + license note + in-app wording): the user's own
  account, personal use, entitlements respected, no DRM circumvention (the signed
  JWT boundaries are respected, never probed), no redistribution, minimal request
  volume, opt-in only. Owner sign-off required (decision 6.1).
- **Signed rotating audio URLs.** ES256 JWT per playlist fetch; TTL unknown; any
  persisted URL will rot. The download flow re-fetches the playlist; K0 records
  the staleness behaviour. The app never attempts to mint or widen tokens.
- **Legacy-host Cloudflare.** `reader.bookmate.com` is challenge-gated; the api
  host is not (verified). Pin `api.bookmate.yandex.net`; a challenge shape in any
  response degrades to "temporarily unavailable".
- **Partial-book UX.** "Playable to 40% then paywall" is a UI state the app has
  never shown (badge + boundary marker + paywall row) - the largest design item,
  same as Litres Option C but reachable anonymously.
- **Catalogue is ru-first.** `supportsLanguageFilter=false` mirrors
  akniga/Knigavuhe; topic slugs are `-ru` suffixed.
- **Search pagination unknown.** Cursor came back empty in samples; depth and sort
  parameters unverified (K0 item 3).
- **Cover host.** `api.bookmate.ru` covers verified anonymous Coil-safe; pin the
  absolute host anyway (Litres K0 pattern).

## 5. Recommended next step

Proceed to the design phase (the KNIGAVUHE_PROVIDER_DESIGN pattern) once decisions
6.1-6.4 are made, with a K0-style fixture phase first. The remaining unknowns are
small and enumerable:

1. **Entitled playback shape** - with one real subscription session: playlist
   availability fields, whether `Auth-Token` alone unlocks full tracks vs. cookies,
   signed-URL TTL/staleness behaviour.
2. **Auth durability** - `y0_` OAuth token lifetime/refresh vs. web-session
   cookies; stale-session shape on each endpoint (401 JSON already verified
   anonymously).
3. **Search pagination** - cursor semantics, page size, sort/order parameters.
4. **New-releases/browse** - pick showcase uuids (via the whitelisted
   `MainShowcaseChildren`/`Showcase` queries) or accept a search-sorted fallback.
5. **Live-verify** `authors/{uuid}/books` by role (author/narrator) and
   `popular_searches` (from the OSS client source; not re-verified).
6. **Free-window boundary semantics** across a 20-book sample - enumerate the full
   `availability` value set and how `preview { enabled, duration }` maps onto it.
7. **Request-volume safety** - `api.bookmate.yandex.net` WAF/anti-bot behaviour
   under modest polling (none observed this session; record what a block looks
   like).
8. **Web player runtime check** (DevTools) - confirm which endpoints the browser
   actually uses for playback and progress sync (this investigation used direct
   API fetches; the Next.js app may proxy some calls via `node-api`).
9. **Reviews payload slimming** (if the reviews extension is wanted) - whether the
   impressions endpoint honours a slimmer projection or smaller per_page floors,
   and pagination depth limits (1.7).

## 6. Owner decisions needed

1. **Legal/product posture sign-off:** add a second commercial entitlement source
   under the strict rules in section 4 (yes/no).
2. **Access model:** A (catalogue + free windows), B (library only), or C (tiered,
   recommended). This decides most of the scope.
3. **Copy-to-server for entitled Yandex tracks:** allowed or gated off (recommend
   OFF initially - licensed subscription content; the ABS-copy flow was built for
   public-source books).
4. **Priority vs LitRes** (if both proceed): which lands first; they are
   independent stacks with no shared code beyond the generic source plumbing.
