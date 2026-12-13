# Litres fixtures - LI0 capture record (2026-12-13)

Captured live, anonymous, with the repo's capture driver (not committed; the
README is the source of truth). All bodies pinned verbatim. No credentials,
cookies or sids anywhere in these files (the entitlement session stage is
pending - see "Blocked" below).

## Recorded decisions (LI0.2/LI0.3/LI0.5)

- **Card-level static default: ALL-AVAILABLE.** 30/30 corpus audio books
  carry a trial fragment (`preview_file_id`) -> cards render available in
  ordinary federation with the new "Fragment" badge; the no-trial minority
  renders honestly at detail (buy row only). The conditional metadata-only
  routing task is N/A.
- **Duration: `durationMs` = Σ `standard_quality_mp3[].seconds` × 1000.**
  Verified 10/10 on the corpus cross-check: the detail payload's
  `additional_info.current_pages_or_seconds` equals the chapter-seconds sum.
  The aggregate field is DETAIL-ONLY (search cards do not carry
  `additional_info`) - card duration comes from the card payload's own
  seconds field when present, else null. The trial file's `seconds` = full
  book duration (the trap is real; never mapped as a trial length).
- **`supportsLanguageFilter=false`:** `language_code` is `ru` on every
  corpus book (30/30).
- **`is_drm`:** 1/30 corpus books flag true ON CARDS -> mapped with
  absence-as-UNKNOWN; the DRM detail fixture is a real draft audio
  (`meta_drm_draft.json`).
- **"Литрес Авточтец" marker:** 0/30 in this corpus - the SYNTHETIC mapping
  ships as defensive fixture-constructed coverage (no live fixture).
- **Search pagination NEVER signals exhaustion:** `offset=1000` returns a
  full 10-item page with `next_page: offset=1010`
  (`search_offset_1000.json`). The repository therefore bounds the browse
  depth itself (the LibriVox newest-first-window precedent) and treats
  `fullPage` as "the raw page returned exactly 10 items".
- **Review cursor resolution:** `pagination.next_page` paths are relative
  (`/api/arts/{id}/reviews?after=...`, WITHOUT `/foundation`) and 404 at
  `api.litres.ru/api/...` - the `/api` prefix is an alias for
  `/foundation/api`: resolve by replacing the prefix on the same origin
  (`reviews_next.json`, `reviews_next2.json` prove the chain works).
  Whitespace-only search queries still return full pages
  (`search_whitespace_query.json`) - empty search results were never
  observed; the honest empty page comes from the repository's own bounds.
- **Covers are anonymous and Coil-safe:** `cv.litres.ru`, `cv8.litres.ru`
  AND `www.litres.ru/pub/...` all answer 206 image/jpeg without cookies -
  the repository pins `cv.litres.ru`; no client injection needed.
- **Trial:** `get_mp3_trial/{id}.mp3` answers 206 `audio/mpeg`,
  `Accept-Ranges: bytes` anonymously (headers recorded in
  `/tmp` capture headers, shape in the README row above).
- **Budgets:** cold search = 1 request per raw page (10 items); details = 2
  (metadata + files/grouped); review page = 1. Latencies 0.3-1.2 s observed;
  no challenge/rate-limit response ever observed at this volume.

## Files

| File | Shape |
|---|---|
| `search_offset0.json` / `search_offset10.json` | search pages (`searches=фитцек&types=1`); contains text-edition contamination (`art_type: 0`) |
| `search_whitespace_query.json` | whitespace query still returns full pages |
| `search_offset_1000.json` | far-offset page: still full, `next_page` keeps counting - **no exhaustion signal** |
| `meta_trial_book.json` | the 60-chapter subscription-candidate book (54990486): trial present, series `art_order: null`, rating, price, synced text version |
| `meta_drm_draft.json` | `is_drm: true` draft audio (75081471) |
| `meta_no_series.json` | audio book with empty `series[]` (75090982) |
| `meta_multi_author.json` | two `role: author` persons (75127101) |
| `files_grouped_multi.json` | `standard_quality_mp3` (60 files: id/filename/size/seconds) + `introductory_fragment_mp3` (`Sample.mp3`, **seconds = full book duration**) + `mobile_version_mp4` + `zip_with_mp3` |
| `reviews_first.json` / `reviews_next.json` / `reviews_next2.json` | review pages with relative cursor chains |
| `reviews_cursor_bogus.json` | bogus `after` cursor: still 200 with items (the cursor is not an exhaustion oracle either - pages end when the cursor chain stops advancing or a page returns 0 items; K0 pins the terminal shape on a real account's pagination) |
| `genres_tree.xml` | the static display vocabulary source (partnersdnld) |
| `corpus_sweep.json` | the 30-book sweep records per book |

## Blocked (LI0.4 - entitlement session captures)

### Captured (2026-12-13, real-browser session)

- **Login contract (browser-verified):** `POST api.litres.ru/foundation/api/auth/login`
  with `{login, password}` -> `payload.data.sid` + session cookies
  (`SID`, `domain_sid`, `auth_type`, `was_authorized`,
  `__Secure-session_context`). **A real browser engine passes; the plain
  HTTP client gets a bogus 401 `Incorrect user data` on the SAME
  credentials** - the anti-bot edge fingerprints the client. Consequence:
  the app's WebView sign-in flow (design 7) is not just the robust choice,
  it is the ONLY working choice; scripted non-browser logins are rejected.
  The auth endpoint inventory (mined from the site's own bundles):
  `/foundation/api/auth/{login, login-available, authentication-method,
  captcha-check, send-otp, logout, socials, ...}`.
- **Session metadata diff (unentitled account):** for a book the account
  does not own, the session-scoped metadata differs from anonymous in
  essentially nothing entitlement-relevant (only the `alisa_url` sharing
  signature). Entitlement flags do NOT flip without an entitlement - the
  tier function's session branch can only be pinned on an entitled account.
- **Account state shapes:** `users/me/subscriptions/detailed` ->
  `is_active` / `is_trial_available` / `is_ever_subscribed` /
  `tokens_left` / `token_max_price` / `token_refresh_at` (the subscription
  is TOKEN-BASED: N books per period up to a price cap) /
  `auto_renew_status`; `users/me/abonement/detailed` -> `is_active` /
  `active_subscription` / `available_plans`. `users/me` answered 403 on the
  browser session (different guard) - recorded, unused.
- **Stale-session shape (the failure matrix input):** an invalid `SID`
  cookie on the AUDIO host answers **403 text/html** (never a JSON error,
  never a redirect) while metadata endpoints stay anonymously usable - the
  worker/ladder distinguishes session-expiry from unentitled by HOST + the
  session context, per design 7.
- **The test account owns NOTHING:** `/my-books/` renders its empty state
  (no purchases, no subscription - `is_active: false`,
  `is_ever_subscribed: false`, trial only AVAILABLE). 

### Still unknown (requires entitlements on the account)

- The purchased/active-subscription flag conjunction against actual audio
  success (the LI4 gate's core input) - PARTIALLY RESOLVED below.
- The purchased-book download URL variant.
- Subscription-token consumption behaviour (`tokens_left` decrements).

### ADDENDUM 2026-12-13 (later the same day): the audio delivery contract
### and free books - fully pinned

The owner added free books to the test account and identified the free
collection. Fresh captures complete the contract:

- **The chapter streaming endpoint** (what the web player calls, captured
  live during a real play):
  `GET api.litres.ru/foundation/api/arts/files/{fileId}/link` -> 
  `{link: "https://content.litres.ru/download_book?real_url=/mp3/.../{fileId}/{fileId}.bin&expires=...&art_id=...&file_id=...&md5=...&mimetype=audio/mpeg&fname=01.mp3"}`
  - The link endpoint **requires the `session-id` HEADER** (the `data.sid`
    from login; the SPA sends it on every API call) - cookies alone answer
    401. **The session credential is the sid HEADER, not (only) cookies** -
    design 7's "cookie attachment" is corrected: the entitled player data
    source attaches the `session-id` header.
  - The signed URL serves **206 audio/mpeg with `Accept-Ranges: bytes`**
    (ExoPlayer-ready) and expires in **~19 minutes** - the per-chapter link
    is fetched per play, and a stale link refreshes by re-fetching the link
    endpoint (the rotation model, the Yandex signed-URL shape).
  - Entitlement boundary VERIFIED: an anonymous/unentitled `link` fetch on a
    paid chapter answers **401 with detail "Anonymous user can access to
    fragment file_id=..."** - fragments are the anonymous offer.
  - **FREE books play through the same endpoint with the session** (the
    owner's free books streamed this way live). Free books are ACQUIRED
    (added to my-books with `purchased_at` set, price 0) - the app's free
    tier acquires then plays, or streams after acquisition.
- **The trial has a second, session-shaped endpoint**:
  `GET /foundation/api/arts/{bookId}/files/trial-link` -> `{link: signed
  trial URL}` (the anonymous `get_mp3_trial` also still works - verified
  206; iteration 1 keeps `get_mp3_trial` for the anonymous tier).
- **FREE-BOOKS DISCOVERY (the owner's feature request):** the free
  collection's API is a clean anonymous JSON endpoint:
  `GET api.litres.ru/foundation/api/collections/collections/besplatnie-knigi/arts/facets?art_types=audiobook&limit=24&o=popular&offset=N`
  -> 24 items per page, **every item `is_free: true`, `art_type: 1`,
  trial present** (fixture `collection_free_audiobooks_offset0.json`), the
  same relative `next_page` cursor pattern (the `/api` alias rule applies).
  This drives a "Бесплатные аудиокниги" browse lane and the free-filter
  feature. The SEARCH endpoint has NO free filter (`is_free=true`,
  `price_max=0`, `collections=` params are ignored - probed); plain search
  does not surface free books organically (0 in classic-author samples).
- **Card/detail series drift recorded:** 75090982's search card carried
  `series: []` while its detail payload carries a full series block -
  cards and details disagree; the mapper never invents series identity on
  a card.
- **The my-books listing endpoint** (evidence-only, deferred):
  `GET /foundation/api/users/me/arts?limit=24` (the page's own call; a
  same-origin CORS-fenced fetch 403s from a script - the app reads the
  entitled tier per book through the session-scoped metadata instead).

Activating the subscription trial or buying a PAID book remains an owner
action (the free-book captures above already pin the session->link->signed
-URL->Range flow end to end on a real entitlement).
