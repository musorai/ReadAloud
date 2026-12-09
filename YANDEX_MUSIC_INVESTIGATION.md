# Yandex Music (audiobooks) Provider - Investigation

**Date:** 8 December 2026
**Status:** Investigation complete; awaiting owner decisions (section 6) before any
design. Recommended outcome: **defer** - feasible and well-documented, but dominated
by the Yandex Books source for the audiobook use case (section 2/6).
**Question:** can music.yandex.ru (Яндекс Музыка) be added as an audiobook source,
and via which access model?

Yandex Music carries an audiobook catalogue ("Книги" section) beside music and
podcasts. Its API (`api.music.yandex.net`, unofficial but **stable and
well-documented** by a large OSS ecosystem - `MarshalX/yandex-music-api` SDK,
Music Assistant's production provider, swagger mirrors) is a different stack from
Yandex Books (Bookmate) with a **different entitlement product**: audiobooks play
under Яндекс Плюс (Music), not under the Книги subscription. Both are
entitlement-based commercial services → the same red lines as the Litres/Yandex
Books posture apply. Yandex officially points users from Music to Yandex Books
when an audio version is missing there; the two catalogues overlap heavily
(same publishers, e.g. Эксмо) but share **no identifiers** (numeric album ids vs
Bookmate uuids).

## 1. Verified live findings (2026-12-08, direct anonymous fetches)

### 1.1 API surface and anonymous accessibility

| Endpoint | Anonymous result |
|---|---|
| `GET https://api.music.yandex.net/albums/{id}` | 200 - full album metadata |
| `GET https://api.music.yandex.net/albums/{id}/with-tracks` | 200 - album + all chapter tracks (49.5 KB sample) |
| `GET https://api.music.yandex.net/search?text={q}&type=album&page=0` | 200 - search works (`type` and `page` are REQUIRED; omitting → 400 validate) |
| `POST https://api.music.yandex.net/albums` (batch by ids) | Exists (swagger/OSS reference; for classification batches) |
| `GET https://api.music.yandex.net/account/status` | 200 anonymous - permissions `["landing-play","feed-play","mix-play"]` only |
| `GET https://api.music.yandex.net/tracks/{id}/download-info` | **403** `{"name":"track-download-info-error","message":"no-rights"}` - the entitlement wall |
| `GET /landings/{audiobooks,books,podcasts}`, `/audiobooks/landing`, `/books/landing` | **404** - no books-landing endpoint in the public API |

The `download-info` → `storage.yandex.net/get-mp3/...` signed-URL chain (MP3/AAC,
standard quality) and the `POST /play-audio` play-reporting call come from the OSS
ecosystem (Music Assistant production provider); not re-verified live here because
they require an entitled session (K0 item 1).

### 1.2 The audiobook model (sample: 19787298, «Хроники Нарнии. Лев, колдунья…»)

- An audiobook is an **album** with `type: "audiobook"` and `metaType: "podcast"`
  (both fields observed; Music Assistant's `classify_album` checks both -
  "audiobook" wins over "podcast"). Music albums carry `metaType: "music"`
  (verified on a false-positive «Дюна» soundtrack), podcasts carry plain
  `metaType: "podcast"`.
- Chapters are the album's **tracks**, grouped in `volumes[]` (discs; 1 volume ×
  17 chapter tracks on the sample). Track: `id`, `title` ("Глава 1. …"),
  `durationMs`, `fileSize`, `previewDurationMs`, `available*` flags,
  `rememberPosition`, `storageDir`, `albums[]` (embedding `metaType` again).
- Album metadata: `title`, `version`, `description` (HTML-escaped text),
  `artists[]` (the book author; `composer` flag), `labels[]` (publisher),
  `genre` (single string, e.g. `fantasyliterature`), `year`/`releaseDate`,
  `coverUri`/`ogImage` (`%%`-sized templates on `avatars.yandex.net`),
  `likesCount`, `trackCount`, `durationSec`, `childContent`, `disclaimers`,
  `bests`, `derivedColors`, and entitlement flags `available`,
  `availableForPremiumUsers`, `availableForMobile`, `availablePartially`,
  `availableForOptions`, `buy[]` prices.
- **Availability flags are session-relative**: anonymous, the audiobook album
  shows `available/ForPremiumUsers/ForMobile = false` and its tracks
  `available: false`, while a music album in the same session shows `true`.
  The flags therefore encode entitlement for the current session - useful for
  honest UI, but the anonymous "shape" must be pinned as fixtures baseline.
- **Metadata gaps vs Yandex Books:** no series data at all, no structured
  narrators (track artists carry the author only; the narrator appears at best in
  free-text `description`), single flat `genre` string, no topics hierarchy, no
  age_restriction value (only `childContent` flag), no listener counts (only
  `likesCount`).

### 1.3 Search and discovery

- Anonymous search verified: "нарния" → 238 album results. BUT search-result
  album objects **omit `type`/`metaType`** - they are indistinguishable from
  music albums/soundtracks/singles until a follow-up album fetch. The Music
  Assistant pattern is exactly this: search `type=album`, then batch-load albums
  and classify; "AUDIOBOOK has no dedicated Yandex type - it maps to album and is
  filtered by classify_album". A "мастер и маргарита аудиокнига" query returned
  zero albums (the phrasing matters); plain "мастер и маргарита" returned 68
  albums of mixed kinds.
- No books landing/browse endpoint exists in the public API (verified 404s) - the
  mobile app's "Книги" tab uses a surface outside this API. Discovery material is
  therefore: search + classification, and (entitled) the user's library: Music
  Assistant derives "library audiobooks" from **liked albums** filtered by
  `classify_album`.
- `GET /genres` exists in the ecosystem for the genre vocabulary; genre browsing
  for audiobooks specifically is unproven (K0 item 4).

### 1.4 Playback and the entitlement model

- **There is no anonymous playback for audiobooks.** Anonymous permissions are
  `landing-play / feed-play / mix-play` (landing/feed/mix content only);
  audiobook tracks are `available: false` and `download-info` answers 403
  `no-rights`. Unlike Yandex Books, there is **no free listening window** to
  expose (track `previewDurationMs` = 30000 exists on music tracks; whether it
  yields any playable audiobook preview anonymously is K0 item 5 - expectation:
  no).
- Entitled playback (OSS-verified pattern): with an OAuth token carrying Плюс
  rights, `download-info` returns storage host + signed path per chapter;
  the audio is plain MP3/AAC (no DRM at standard quality). Music Assistant
  builds a CUSTOM stream concatenating chapter files and translates seeks into
  `(chapter, offset)` - the same shape the app's chapter player already has.
- Progress: Yandex syncs audiobook position across devices and even audio↔text
  (`rememberPosition` flag); the app keeps its own progress store and would
  simply ignore server-side progress (or read it later - not scoped).
- `POST /play-audio` reports listening state to Yandex; Music Assistant calls it.
  For the app this is telemetry sent to Yandex - owner-decision material, default
  recommendation: do not send (privacy posture; playback works without it per
  OSS evidence).

### 1.5 Authentication surface

- `Authorization: OAuth {token}` on `api.music.yandex.net`. Tokens are Yandex
  OAuth tokens issued for the Music client (the ecosystem's widely-known client
  id/secret pair is embedded in every OSS client); obtainable via the real
  Yandex login (WebView flow, ABS precedent) or scraped from a web session.
- Anonymous shape verified: `account/status` 200 with the limited permission set;
  entitlement failure shape verified: 403 `no-rights` on `download-info`. Token
  expiry shape (401) and refresh behaviour: K0 item 2.
- Privacy posture unchanged: the token is sent ONLY to `api.music.yandex.net`
  (+ redirect-checked storage hosts for audio).

## 2. Access-model options

### Option A - Catalogue discovery + free windows (anonymous) - effectively unavailable

Discovery metadata works anonymously, but **no audiobook audio is playable
anonymously** (no free window, previews unproven). Option A collapses to
"cards + paywall links only" - the "preview-only source" anti-pattern the Litres
investigation already rejected, without even trial fragments.

### Option B - Personal library only (authenticated)

Sign in; list liked albums classified as audiobooks (Music Assistant's library
approach) or the user's book library; play those chapters.

- Pros: everything shown is fully playable; smallest surface; stable documented
  API; the ABS mental model.
- Cons: no anonymous discovery to federate (Home/search lanes contribute
  nothing); needs a Плюс subscription on the account; weak metadata (no series/
  narrators/topics) limits shelf quality.

### Option C - Tiered (the Yandex Books C shape) - degenerate here

Anonymous discovery + entitlement playback + paywall rows is possible, but the
free tier is empty and search classification adds a fetch per result. Compared to
the Yandex Books source, every tier is strictly weaker.

### Recommendation: defer

For ReadAloud's use case the Yandex Books source dominates Yandex Music on every
axis that matters: real free windows (anonymous playback), structured narrators/
series/topics, richer discovery (showcases), cleaner previews. Yandex Music's
advantages - a long-stable documented API and a huge OSS reference (Music
Assistant proves the whole path in production) - are engineering conveniences,
not user value. It becomes interesting only if the owner's own entitlement is
Плюс-without-Книги, or as a later "same ecosystem, second entitlement" source.

## 3. Codebase integration surface (if pursued later)

Identical skeleton to the Yandex Books table (router/capabilities/labels/
settings/worker/ladder), with the deltas:

| Touchpoint | Work |
|---|---|
| `BookSource` | Append `YANDEX_MUSIC` after `YANDEX_BOOKS` |
| `SourceCapabilityRegistry` | language filter false; series **false** (no series data); author browse true (`/artists/{id}` surface); narrator browse **false** (no structured field); genre browse weak (single string genre); entity search false; download true (entitled); copy-to-server OFF (licensed) |
| New `data/remote/yandexmusic/` | `YandexMusicApi` (plain JSON REST, no query whitelist, no scraping); classification step (`type=="audiobook" || metaType=="podcast"` + `classify` fixtures) after search; chapter ids `"yam-{albumId}-tr{trackId}"`; volumes flatten = chapter list |
| `ChapterDownloadWorker` / player | Per-chapter signed storage URLs from `download-info`; re-fetch before download (signed URLs); no auth headers needed on the audio host itself; optional `play-audio` reporting (owner decision, default OFF) |
| Degradation ladder | 403 `no-rights` → not entitled (paywall row); 401 → re-login; `availablePartially` → partial tier rendering |

No Room migration (sources are strings; lenient `fromStored`).

## 4. Risks

- **Product overlap / split entitlement.** Two Yandex sources with different
  subscriptions (Плюс vs Книги) risks user confusion ("why is this book playable
  there but not here"); the catalogues overlap but share no identifiers, so
  cross-source dedup/linking would be title/author heuristics at best.
- **Search classification cost.** One extra album fetch per candidate result;
  Yandex's batch `POST /albums` mitigates; result quality depends on query
  phrasing (verified miss above).
- **Metadata gaps.** No series/narrator/topic data → shelves and the entity
  surfaces (narrator browse, series) get nothing; `SourceCapabilityRegistry`
  must declare false, not simulate.
- **Same undocumented-API caveat as always**, but materially milder: the
  contract is stable across a decade of OSS clients, no query whitelist, no
  Cloudflare observed on the API host.
- **ToS posture:** unchanged red lines; audio beyond entitlement is 403'd by the
  service itself, and the app must keep it that way (no DRM circumvention; hi-fi
  HLS variants out of scope).

## 5. Recommended next step

If the owner opts in (decision 6.1), a small K0 phase: (1) one entitled session
- verify `download-info` payload, signed-URL TTL, Range behaviour on
`storage.yandex.net`; (2) token acquisition via WebView (what the redirect looks
like, expiry shape); (3) library listing (liked albums vs a books-specific
endpoint); (4) genre/landing surface; (5) whether track previews yield anonymous
audio. Otherwise: file the findings and revisit only if the Yandex Books source
proves insufficient.

## 6. Owner decisions needed

1. **Pursue or defer** - recommendation: defer in favour of Yandex Books
   (section 2); revisit on demand.
2. If pursued: access model is effectively **B (library, authenticated)** or C
   with an empty free tier - pick B vs C.
3. `play-audio` telemetry: send or suppress (recommend suppress).
4. Copy-to-server: OFF (licensed content, same as the other commercial sources).
