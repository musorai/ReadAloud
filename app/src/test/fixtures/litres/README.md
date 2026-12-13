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

The provided `LITRES_USER` does not resolve to an account:
`POST /foundation/api/auth/login` answers 401 `Incorrect user data`, and the
public `POST /foundation/api/auth/login-available` says the login is
AVAILABLE (no account registered for it) - the login identifier looks like a
typo or the account uses a different identifier. The login API shape is
verified and pinned in the plan: `POST /foundation/api/auth/login` with
`{login, password}` -> `payload.data.sid` + session cookie; the auth
endpoint inventory was mined from the site's own bundles
(`/foundation/api/auth/*`, `/foundation/api/users/me*`).

LI4/LI5 stay gated per the plan (default: no split release) until a working
account identifier is provided. Everything through LI3 (the anonymous tier)
is unblocked.
