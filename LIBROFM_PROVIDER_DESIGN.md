# libro.fm Provider - Design

**Status:** Accepted for implementation - rev 2 (2026-12-12): rewritten after
the independent Kimi K3.1 Pro review of rev 1 (24 findings: 6 blockers, 18
majors); all findings addressed. Mockup layouts settled (option A on both
surfaces, 2026-12-12); implementation plan: `LIBROFM_IMPLEMENTATION_PLAN.md`.
**Date:** 11 December 2026 (rev 1) / 12 December 2026 (rev 2)
**Basis:** `LIBROFM_INVESTIGATION.md` (2026-12-07; the anonymous surface
verified live, extended 2026-12-11 with the ratings/reviews findings and the
deep-link check). This document follows the YANDEX_PROVIDER_DESIGN pattern,
with the settings accordion from `settings-source-ux option C` (commit bf53f2a).

## 1. Summary and goals

Add libro.fm as an **opt-in audiobook source** with a tiered entitlement model:

1. **Anonymous discovery** - search, curated-playlist material and details
   federate into the unified catalogue for everyone (all verified live
   anonymously).
2. **Store's own sample tier** - every details page can stream the store's
   anonymous sample inline (S3/CloudFront, Range verified 206) and render
   bookseller reviews + merchandising rank. Unowned books deep-link out to
   purchase; the app never transacts.
3. **Owned playback** - a signed-in user's purchased books are **downloaded
   first** (DRM-free MP3 ZIP parts -> extracted per-chapter files) and then
   play through the existing local-file player path. Downloads work locally,
   and owned, fully downloaded books copy to the user's ABS server (owner
   decision 2.3, same position as Yandex decision 6.3).

The defining difference vs every current source: libro.fm exposes **no
per-chapter streaming URLs**. Audio arrives as signed-expiring ZIP parts (or a
single M4B, deferred). Owned-book playback is download-first; the sample is
the only inline-streaming audio, played through a dedicated ephemeral preview
path (section 3). Chapter rows for this source **exist only while their local
audio exists** (section 6) - the whole download/copy/cache surface is designed
around that invariant.

Non-goals and deferrals: section 10.

## 2. Owner decisions (adopted)

| Decision | Adopted | Rationale |
|---|---|---|
| 2.1 Posture | Accepted (mirrors Yandex 6.1): user's own account, personal use, entitlements respected, no DRM/token circumvention, no redistribution, minimal request volume, opt-in only. Audio is DRM-free **by the store's own design** | The API is undocumented but is the same surface the official Android app uses; the app identifies itself honestly (real UA + AppVer header) and stays low-volume |
| 2.2 Access model | **C - tiered** (anonymous discovery + sample + owned playback/download) | Same shape as Yandex; the anonymous tier here is simpler (sample + metadata, no free windows) |
| 2.3 Copy-to-server | **Owned AND fully downloaded only** (owner decision 2026-12-11, refined rev 2): a signed-in user's owned books may be copied to their own ABS server once their audio is fully on the device; anonymous/sample content and not-yet-downloaded books are never copy-eligible. Same decision as Yandex | DRM-free files make it technically trivial, but a server copy is entitlement-blind; the owned gate keeps licensed audio in the copy path only while the user's own purchase covers it. The downloaded gate (rev 2) removes the unspecified download->copy dependency chain the review flagged. Enforced at four layers (section 7) |
| 2.4 Download format | **MP3 ZIP parts** for iteration 1 (extract -> per-chapter files); M4B single-file deferred (section 10) | Matches the app's per-chapter chapter model after extraction |
| 2.5 Offline ownership | **Durable**: extracted files keep playing after sign-out, session expiry, or a later `owned=false` response (owner decision 2026-12-12) | The download unit is the store's own DRM-free file, delivered against a purchase; the ABS/downloads mental model ("your files") applies. The store exposes no revocation API (K0 records whether one exists); entitlement features (re-fetch manifest, new downloads, copy) still require a live owned session.Playback-time checks stay out of the player |
| 2.6 Unowned track list | **`track_count` only** for unowned/signed-out books (owner decision 2026-12-12); the track-level list comes from the download manifest, which is 401-gated | The anonymous details payload exposes `track_count`, not `tracks[]` (verified); rendering an unowned track list would require an endpoint the evidence does not have |

## 3. Settled UX decisions

**Settled layouts (owner decision 2026-12-12, mockups option A).** The visual
options were mocked up in `docs/mockups/librofm-detail-options.html` and
`docs/mockups/librofm-settings-options.html`; the owner picked **option A on
both**: the detail screen renders the sample/buy/download rows at the
Yandex paywall seam (below the chapter area), and settings uses the exact
Yandex-accordion skeleton (`LibroFmSourceBlock` beside
`YandexSourceBlock`/`AbsSourceBlock`) with the inline email/password form.
The tier rendering contract:

- **Unowned / signed out**: sample row (streams `sample_url` inline, badge
  "Sample"), a track-count line ("52 chapters"), and a buy row where
  `purchase_info.for_sale` - price in USD + "Buy at libro.fm" deep link
  (`https://libro.fm/audiobooks/{isbn}`, verified 200 with a browser UA;
  canonical slug redirect fixture-pinned in K0). The buy row is the
  paywall-state analogue of `YandexPaywallRow`: a designed state below the
  chapter area, never a generic error. No track list is rendered for unowned
  books (decision 2.6).
- **Owned, not downloaded** (signed in, `owned=true`): the manifest track list
  renders as metadata (no play affordances - the playability predicate of
  section 7 excludes rows without local audio) plus a "Download to play" row
  (whole-book job, N chapters / size from the manifest parts). Per-chapter
  download toggles are hidden for this source - the manifest delivers
  whole-part ZIPs, so the download unit is the book.
- **Owned and downloaded**: ordinary chapter playback from local files, plus
  the copy-to-server affordance (section 7).
- **`requires_drm=true`** (flag exists, never observed true in the wild): no
  inline audio handling at all - card + link-out only, stated in the license
  note. Policy, not speculation. Cards cannot pre-classify DRM (the flag is
  details-only); the state renders on the detail screen.

**Track-list staleness.** The manifest carries `version_num` and
`tracks_updated_at` (verified on the details payload). At each owned detail
load the repository derives staleness by comparing the manifest track set
(ids, count, per-track durations) against the persisted downloaded rows; a
mismatch sets `BookDetails.tracksStale` and the detail screen shows "This
audiobook's audio was updated - re-download recommended". Persisted rows,
progress and files are never remapped onto new track content automatically
(section 6); re-download is explicit.

**Card-level availability.** Search cards carry neither `sample_url` nor
`requires_drm`, so per-card classification is impossible. The source ships a
**single static default** decided by the K0 corpus (30-book sweep): if every
corpus book has `sample_url`, cards render **available** (metadata card,
sample playable on details) in ordinary discovery; otherwise cards render
**metadata-only under expanded discovery**. One static default for the whole
source, fixture-pinned - never per-card guessing.

**Sample playback semantics (new playback state).** The sample is an
**ephemeral preview**, never a chapter: `PlaybackService` gains a preview
playback mode - a single-item queue whose media item carries a
`EXTRA_PREVIEW` flag. Preview playback writes **no** progress rows, never
appears in Continue Listening, has no bookmark/download/copy affordances, and
is replaced wholesale when a real book starts (the existing queue-replacement
behaviour). Audio focus, notification and session handling reuse the existing
machinery; the notification renders "Sample - {book title}". This keeps
sample-only books out of every progress/state surface (the review's finding
on progress pollution).

**Source surface.** Settings gains a "libro.fm" toggle row (opt-in, below
Yandex Books) and, per the accordion pattern of commit bf53f2a, a
**libro.fm account accordion** right under the toggle: expanded while signed
out / connecting / bad-credentials / expired showing the email+password form,
an inline error row for bad credentials, and the sign-in action; collapsed to
a state chip ("Signed in ▸") that re-opens the block for sign-out / re-auth;
visible while signed in even when discovery is off. Detail screen gains the
sample row, buy row and download-to-play row; search/following/saved-searches
pickers gain the source label. No new screens.

**Ratings and reviews (investigation 1.5).** The store has **no customer
ratings** (verified: no average/score/count fields anywhere) - the Book
model's `rating`/`ratingCount` stay null. What exists is rendered on the
detail screen, at zero extra request cost (it rides the details payload):

- **Bookseller reviews** (`audiobook.recommendations[]`): a collapsible
  "Bookseller reviews" block in the source-attribution card area - review text
  (HTML stripped), reviewer first name, bookstore org, org logo. Absent-state:
  the block does not render (0..5 entries observed per title).
- **Rank line**: `best_genre_rank {name, rank}` renders as "Ranked #16 in
  Science Fiction" when present; `bestseller_rank` likewise when present.
- **`ai_narrated`** maps onto `NarrationType.SYNTHETIC` **on the detail
  path only**. Search cards do not carry the flag (verified card shape), so
  card-level `narrationType` stays UNKNOWN - and the unified discovery's
  human-only filter deliberately keeps UNKNOWN results (design 5.3). The
  honest consequence, stated here as a limitation: narration filtering for
  libro.fm works only after a detail load, never at the card level.

## 4. Source identity and gating

- `BookSource` gains `LIBRO_FM`, **appended after `YANDEX_BOOKS`** (entry order
  drives firstEnabled, fan-out and round-robin merge position). No Room
  migration: sources persist as strings and `fromStored` is lenient (an older
  client relabels libro.fm books to LIBRIVOX - the Knigavuhe rollback lesson).
- **Opt-in only:** `DiscoveryScope.OPT_IN_SOURCES` gains `LIBRO_FM` (currently
  Knigavuhe + Yandex Books) - it never joins the empty-list "all enabled"
  default. Disabling removes new discovery results; bookmarks, history,
  downloads and progress are untouched.
- **Gate composition (decision 2.5):** the toggle gates *discovery*. The
  *entitlement* features (manifest fetch, new downloads, copy) additionally
  require a live owned session (the ABS configured-gate pattern over the
  opt-in toggle). Playback of already-extracted files does **not** require a
  session - durable offline ownership. The bookkeeping distinction: session
  checks run where libro.fm API calls run, never inside the player.

## 5. API surface used (verified live 2026-12-07 / 2026-12-11, anonymous)

All paths on `https://libro.fm` (no separate API host). Version pinned:
**v10** (verified live; community clients run v10 and v12 side by side). Full
payloads: `LIBROFM_INVESTIGATION.md` section 1.

| Purpose | Call |
|---|---|
| Search (paginated: `page`, `total_pages`) | `GET /api/v10/explore/search?q={q}&page={n}` - first page observed at `page=1` |
| Details (+ tier, reviews, rank, sample) | `GET /api/v10/explore/audiobook_details/{isbn}` - **requires `X-LibroFm-AppVer`** (verified 404 without) |
| Owned library (401 anonymous) | `GET /api/v10/library?page={n}` |
| Download manifest (401 anonymous) | `GET /api/v10/download-manifest?isbn={isbn}` (`format=m4b` variant deferred) |
| Single-file M4B (deferred) | `GET /api/v10/audiobooks/{isbn}/packaged_m4b` |
| Login | `POST /oauth/token` - JSON password grant; verified failure shape: HTTP **400** with body `{"status_code":401,"status":"unauthorized"}` |
| Covers | `https://covers.libro.fm/{isbn}_1120.jpg` - verified Coil-safe |
| Sample audio | `https://samples.libro.fm/{isbn}_sample.m4a` - verified 200/206 Range |
| Deep link (buy row) | `https://libro.fm/audiobooks/{isbn}` - verified 200 with a browser UA (2026-12-11); bare-ISBN and `{isbn}-{slug}` forms both answer |

**Hard rules carried from the investigation:**

- **Header contract.** `X-LibroFm-AppVer` (constant, trivially updatable;
  current `7.38.2`; a new 404-shape on details is the update trigger),
  `X-LibroFm-Device`, `X-LibroFm-OsVer`, and the real OkHttp User-Agent (the
  official app is an OkHttp client; no spoofing beyond the version header).
- **API only, never HTML.** The website is bot-gated (verified 403 to
  non-browser UAs); a challenge-shaped or 403 HTML response from the API host
  degrades to the unavailability ladder.
- **Signed manifest URLs are never persisted as truth.** The ISBN is the
  durable key; manifest URLs live for the duration of one download job.
- **Entitlements respected.** Library/manifest endpoints 401 without a
  session; the client never probes beyond what the session unlocks. The
  sample is the store's own anonymous offer - playing it is not a boundary
  extension.
- **Failure matrix (transport-level, replaces rev 1's "any 401"):** an API
  host 401 means session expired (`Expired` state, ladder prompts re-login);
  a **CDN** host 403/404 on a signed URL means that URL generation expired -
  refresh the manifest once (which itself needs a valid session: if the
  refresh also 401s, the job fails as `Expired`). The two failures are
  different states with different recoveries; the worker distinguishes them
  by host, never by status alone.

## 6. Data model mapping

**Book (search/browse/detail):**

| Book field | libro.fm payload |
|---|---|
| `id` | `isbn` (string; source-scoped ids make the namespacing question moot) |
| `title` | `title` (+ `subtitle` appended for display, akniga pattern) |
| `author` | `authors[]` joined |
| `narrator` | `audiobook_info.narrators[]` joined - structured, no string splitting |
| `description` | `description` (HTML stripped) |
| `coverUrl` | `cover_url` absolutised (`https:` prefix; `covers.libro.fm` verified Coil-safe) |
| `durationMs` | `audiobook_info.duration` (seconds) × 1000 |
| `language` / `languageNative` | `audiobook_info.audio_language` normalised through `LanguageTags` ("eng" -> "en") / `audio_language_display`. **Details only**; search cards carry no language, so `supportsLanguageFilter=false` (per-book detail fetches for filtering would be request-volume hostile). The normalisation is a fixture-tested mapping (ISO 639-2 "eng" -> 639-1 "en"), not a raw copy - the preference system matches on "en" |
| `narrationType` | detail path: `ai_narrated ? SYNTHETIC : HUMAN`; search cards: UNKNOWN (flag absent; section 3 states the filtering limitation) |
| `genres` / `genre` | `genres[].name` / first |
| `seriesName` / `seriesId` / `seriesPosition` | `series` / null (no series id) / `series_num?.toString()` - display and future matching material only; `SeriesCrossResolver` is **not** touched (it implements the Knigavuhe<->akniga pair only) |
| `releaseDate` | `publication_date` - observed ISO-8601 ("2007-05-29T00:00:00.000Z"), parsed to epoch millis |
| `addedAt` | **not mapped in iteration 1.** `created_at` exists on the details payload (observed) but the mapping's consumer (`UpdateScanner` scan windows) has nothing to scan while new releases ship the honest empty page; the exhaustive `UpdateScanner.addedAtPrecision` when gains the LIBRO_FM branch mapping to `AddedAtPrecision.NONE`, revisited with the new-releases playlist (K0) |
| `url` | `https://libro.fm/audiobooks/{isbn}` (deep link, section 5) |
| `rating` / `ratingCount` / `listenersCount` / `reviewCount` | null (section 3: the store publishes none; reviews are the bookseller block instead) |
| `workKey` | not set - no cross-provider work id; enrichment stays Open Library only |

**Entitlement carrier (review blocker: no model carried the tier).**
`BookDetails` gains defaulted, nullable fields - the same defaulted-extension
precedent as Book's Phase 10 block; every other source leaves them null/empty:

```kotlin
data class BookDetails(
    val book: Book,
    val chapters: List<Chapter>,
    val fromCache: Boolean = false,
    // --- libro.fm entitlement/detail extensions (rev 2) ---
    val sampleUrl: String? = null,
    val owned: Boolean? = null,          // purchase_info.owned (null: not a libro.fm detail)
    val forSale: Boolean? = null,
    val requiresDrm: Boolean? = null,
    val priceText: String? = null,       // formatted USD from purchase_info.price
    val rankText: String? = null,        // "Ranked #16 in Science Fiction"
    val reviews: List<SourceReview> = emptyList(),
    val tracksStale: Boolean = false,    // section 3 staleness
    // Carriers the UI cannot derive (plan review): the unowned count line and
    // the download row's size come from these, never from chapters.size
    // (which is 0 pre-download) or parts summation in the UI.
    val trackCount: Int? = null,         // details track_count / manifest tracks
    val downloadSizeBytes: Long? = null, // sum(manifest parts[].size_bytes)
)

data class SourceReview(               // domain/model, source-agnostic name
    val reviewer: String,
    val org: String?,
    val orgLogoUrl: String?,
    val text: String,                  // HTML stripped
)
```

The tier (`owned`/`forSale`/`requiresDrm`) is **recomputed on every detail
load** from `purchase_info` + session state, never cached as truth - the
Yandex tier rule. The offline cached read returns whatever was last persisted
in these columns' JSON-free path: `BookDetails` is never Room-persisted, so a
cached read simply carries nulls and the detail screen renders the offline
degradation (existing fromCache affordances).

**Chapters - the row-existence invariant.** `manifest.tracks[]` yields
`number` + `chapter_title` (+ per-track durations where the pinned version
carries them - v10 field presence is K0 item 2; `durationMs` may be null,
the model allows it).

- Chapter `id = "librofm-{isbn}-t{number}"` - the namespacing pattern; chapter
  id is the Room PK alone. K0 validates number uniqueness and completeness
  across the corpus; a manifest with duplicate or missing numbers is invalid
  and degrades to the unavailability ladder (fixture-pinned), never written.
- **`audioUrl = ""` persisted, by design, with consumers fixed (rev 2).** No
  remote per-chapter URL exists; the empty string is honest. Every consumer
  that rev 1 assumed was safe is instead explicitly handled:
  - *Row existence:* chapter rows are written **only** by
    `LibroFmDownloadWorker` after extraction, atomically, with `localPath`
    set. No code path writes LIBRO_FM chapter rows before their audio exists
    (section 7).
  - *Playability predicate (single source of truth):*
    `LibroFmPlayback.isPlayable(chapter) = chapter.localPath != null &&
    File(chapter.localPath).exists() && chapter.localPath.isNotBlank()`.
    Applied at: detail-screen play/download buttons, queue construction
    (`PlaybackService.queueItems` filters LIBRO_FM chapters through it -
    the locked-based truncation branch is untouched for other sources),
    resume/restore paths, error-driven queue rebuilds, and copy staging. For
    LIBRO_FM the player never enqueues an unplayable row, and `chapterUri`'s
    remote-URL fallback is unreachable for this source (a defensive filter,
    not a new fallback).
  - *Copy staging identity:* `AbsCopyWorker`'s `seenUrls` URL-deduplication
    groups all empty-URL rows into one. The LIBRO_FM branch stages by
    **distinct existing local files** (`localPath` identity) and asserts the
    staged count equals the visible chapter count (section 7).
  - *Generic download units:* `downloadUnits()` groups by `audioUrl` - all
    empty URLs would collapse into one unit. LIBRO_FM books **never enter**
    the generic unit path: `DownloadRepositoryImpl` branches by source before
    grouping and enqueues `LibroFmDownloadWorker` instead (section 7).
  - *`locked`:* never set for LIBRO_FM (no partial entitlement exists);
    `startOffsetMs` stays 0 (one file per chapter).
- **Un-downloaded books carry no Room chapter rows.** The manifest-derived
  track list for an owned book is held in the returned `BookDetails` only
  (section 7's cache algorithm). Offline reads of an un-downloaded book
  return book metadata without chapters - correct: nothing was playable
  offline anyway.

**Deletion policy (rev 2; the shared repository retains rows by design -
LIBRO_FM cannot).** `DownloadRepositoryImpl.deleteDownload` gains a LIBRO_FM
branch: cancel the book's work (existing double-cancel ordering), delete the
files, then **delete the chapter rows** (not `clearDownloadState` - rows must
not survive their audio under the row-existence invariant) and delete the
chapter-scoped progress rows for those ids. **The automatic eviction path
routes through the same source-aware deletion helper** - eviction is
documented as "an automatic deleteDownload" and retains rows today, which
would leave empty-URL rows and Continue Listening state behind evicted
libro.fm audio. Consequences, stated: the book
leaves Continue Listening (its progress is chapter-scoped and the rows are
gone); re-download starts progress from zero. An actively playing queue is
not force-stopped - matching the existing delete-while-playing behaviour of
other sources; the deleted file fails at the player with the existing
playback-error UI. This branch is fixture- and e2e-tested (section 11).

## 7. Playback and download plumbing

**Playability predicate** (section 6) is the only gate; it is a pure function
in the librofm package with unit tests for the stale-file case (row exists,
file deleted -> not playable).

**Sample playback.** The ephemeral preview mode of section 3 streams
`sample_url` over the existing OkHttp data source (Range verified 206; the
sample host is public - no credentials). Preview items carry `EXTRA_PREVIEW`;
the position-save path skips flagged items; Continue Listening aggregates are
unaffected because no progress rows are written.

**Owned playback.** Download-first. When chapter rows carry existing
`localPath` files, playback flows through the existing local-file path
(queue, bookmarks, progress unchanged). Post-sign-out playback keeps working
(decision 2.5): no session check exists in the player.

**`LibroFmDownloadWorker` - integrated with the shared download lifecycle.**
Rev 1's standalone-worker framing is corrected: `DownloadRepositoryImpl`
owns enqueue/observe/retry/cancel/delete/eviction for every source, and its
surfaces key on `ChapterDownloadWorker` tags. Rev 2 specifies the branch:

- `enqueueDownload` branches by source **before** `downloadUnits()` grouping:
  LIBRO_FM -> one whole-book unit keyed by ISBN, enqueued as
  `LibroFmDownloadWorker` with the same root-tag convention
  (`WORK_TAG_ROOT:{bookId}:{source}`), so observation, retry, cancel,
  failed-unit reporting and eviction protection work unchanged off the
  existing WorkManager-tag plumbing.
- Per-chapter `isDownloaded` flags are written by the worker after extraction
  (same column semantics as other sources), so `deleteDownload`'s path
  collection and the eviction protection see real per-file sizes (extracted
  MP3 lengths, not compressed parts).
- The generic `ChapterDownloadWorker` is untouched (its per-chapter URL
  semantics do not fit ZIP parts; the rev-1 contradiction with the
  registration list is resolved by this branch).

**Worker internals (new capability - ZIP download + extraction):**

1. Bootstrap the session (`LibroFmSessionBootstrap`, section 9), then fetch
   the manifest with the bearer token. API 401 -> fail the job as
   session-expired (ladder), never a retry loop.
2. Download each `parts[].url` as `{part}.zip.partial` with Range resume.
   Staging identity: record per-part `Content-Length` at start; on resume
   after a manifest refresh, require a length match (and an ETag match when
   the CDN serves one - K0 item) or restart the part from zero: bytes from
   different manifest generations are never spliced. A CDN that ignores
   Range gets a single no-resume full download (bounded by the free-space
   check), recorded in K0.
3. Free-space pre-check before extraction: extracted-size estimate =
   `audiobook_info.size_bytes` (observed 600 MB scale) + the app's free-space
   reserve, evaluated **before extraction starts**; insufficient space fails
   the book (staging cleaned) before any extraction work. All staging lives
   in the book's download directory with a **suffix-final `.part` name** -
   `{name}.zip.part`, `{name}.mp3.part` - because the startup
   `DownloadReconciler` preserves exactly `file.name.endsWith(".part")`
   (verified, line ~139): rev 1's `.part.zip` ordering fails that test and
   would be orphan-deleted on first restart. Finalisation protocol: extracted
   MP3s are renamed to their final chapter-id stems only **after** the
   completeness gate, and the ZIP parts are deleted only **after** the
   chapter-row commit. Recovery windows: crash mid-download leaves `.part`
   files (reconciler-safe, resume); crash after finalisation but before the
   commit may let the reconciler delete final-named MP3s that no row yet
   references - the surviving `.zip.part` files are the recovery source and
   the next worker run re-extracts and commits idempotently (no re-download);
   crash after the commit leaves only the ZIP cleanup, done immediately by
   the commit step's tail. The reconciler stays unmodified.
4. Extract with guards: entry-name sanitisation (no traversal, OperaLibre's
   rejected-shapes list), duplicate-name policy (numbered suffix; the
   tracks-number mapping, not raw names, assigns chapters), **entry-count cap
   and expansion-ratio cap** (fixture-pinned constants; a violation fails the
   book), corrupt-ZIP -> book-level failure with staging cleanup (never a
   crash, never a partial mark), and a **completeness gate**: extracted
   track count must equal the manifest track count before anything is
   committed - missing/extra tracks fail the book with a specific error.
5. Commit atomically: write the chapter rows (audioUrl="", localPath, titles
   from `tracks[]`, durations where present) in one Room transaction, then
   set the per-chapter `isDownloaded` flags. Crash between extraction and
   commit is recovered by the next worker run: the extracted files are
   present, the rows are not, the completeness gate re-verifies and the
   commit re-executes idempotently (the reconciler never touches these files
   - step 3's naming).
6. Failure mapping: manifest refresh 4xx-once (`rotation-refreshed` flag,
   the Knigavuhe rotation lesson) then fail; session-expired at any stage
   fails the job into the Expired ladder; disk-full fails the book and
   cleans staging.

**Copy-to-server (owned AND downloaded only; decisions 2.3/2.5).** Rev 1's
implicit download-then-copy chain is removed. The copy affordance is enabled
only when the book is **fully downloaded** (every visible chapter passes the
playability predicate) **and** the session is live and owned; otherwise it is
disabled with the reason stated. No hidden WorkManager chaining - the user
downloads first, then copies. Enforcement layers:

1. *Detail button:* enabled only on the owned+downloaded state (fresh tier).
2. *Destination resolver:* remembered SERVER/BOTH never routes a libro.fm
   book that is not owned+downloaded to the server (falls back to LOCAL with
   the reason recorded).
3. *`enqueueCopy`:* asserts owned + all-visible-chapters-downloaded before
   enqueueing.
4. *`AbsCopyWorker` LIBRO_FM branch:* runs `LibroFmSessionBootstrap` (a
   background-started process must not assume any UI ran - the review's
   finding), re-fetches the entitlement fresh (a copy may be enqueued long
   before), asserts owned again, re-verifies every visible chapter's local
   file, then stages **by distinct `localPath`** (the `seenUrls` URL-dedup is
   skipped for this source - all URLs are empty; rev 1 would have uploaded
   exactly one file), names staged files from chapter position+title, and
   asserts the staged count equals the visible chapter count before upload.
   Uploads carry per-chapter MP3s with manifest chapter titles.
   `eligibility-manifest.json` gains the LIBRO_FM entry (licensed-DRM-free,
   owned+downloaded gate, personal server, evidence-linked).

**The entitlement/DRM gate (one function, every audio affordance).**
`LibroFmEntitlement` is the single gate: the sample affordance requires
`!requiresDrm` (a DRM-flagged title gets no inline audio at all - design 3);
manifest fetch, download, play and copy require `owned && !requiresDrm`
(with the live session where the call needs one); copy additionally requires
fully-downloaded. The gate lands with the affordances it protects and the
copy entry points are **default-deny from the anonymous tier** (the existing
detail button shows copy for every non-ABS source - an ungated LIBRO_FM book
would expose copy before the owned gate exists).

**Session attachment.** `LibroFmHttpClient` (shared OkHttp) injects
`Authorization: Bearer` on `libro.fm` API paths only (host + path scoped;
stripped on any cross-host redirect - the ABS/Yandex credential-scoping
rule). Audio hosts (samples/covers/CDN) carry nothing. The password travels
exactly once, in the TLS-protected `POST /oauth/token`, and is never
persisted - only the token is (next key).

## 8. Search, discovery and new releases

- **Search:** `explore/search` with the pagination contract pinned by L0:
  API pages are **1-based** and the server clamps `page=0` to the first page
  (verified: identical content); the app's zero-based `SearchQuery.page`
  converts as `apiPage = query.page + 1` and therefore never sends 0. The
  **observed page size is 24** ("dune": 24/38 pages; "love": 24/367) - a
  source page is **full** when the returned count equals 24 AND
  `page < total_pages`; exhaustion is `page >= total_pages`. Out-of-range
  pages return the honest empty page (verified: 200, empty list, `page`
  echoed, `total_pages` preserved); duplicate books across page boundaries
  fall through the existing merge dedup by source-scoped id.
- **Federation:** standard fan-out participation; malformed payloads or
  bot-gate responses degrade to `FAILED`, never a crash, and partial results
  name the source (existing merge behaviour).
- **New releases:** K0 pins a curated "new releases" playlist id and
  `getNewReleases` serves that collection (`explore/playlists/{id}` verified
  anonymous). Fallback until pinned: honest empty page (shelf collapses, the
  Yandex precedent), never a fabricated list; `UpdateScanner.addedAtPrecision`
  maps LIBRO_FM to `NONE` for exactly as long (section 6).
- **Genre browse: deferred (rev 2 correction).** Rev 1 declared
  `supportsGenreBrowse=true` on an unpinned list. Iteration 1 ships
  `supportsGenreBrowse=false` - exactly the Yandex iteration-1 precedent for
  an unresolved browse surface. When K0 pins the label->playlist mapping
  (every entry fixture-tested), `LIBROFM_GENRES` lands **in the same commit
  that flips the capability flag** - a declared capability is always a
  verified one. `EntitySearchRepositoryImpl.genreSuggestions` still gains
  the explicit LIBRO_FM branch (the compiler does not cover the suggestions
  fallback); `SearchViewModel`/`HomeViewModel` genre options need no branch
  while `CatalogGenres` has no LIBROFM_GENRES list.

## 9. Architecture changes

New package `data/remote/librofm/`:

| File | Role |
|---|---|
| `LibroFmHttpClient.kt` | Shared OkHttp (KnigavuheHttpClient pattern, no global serial mutex); bearer injection scoped to libro.fm API paths + AppVer/Device/OsVer headers; typed exceptions `LibroFmUnavailableException` / `LibroFmUnauthorizedException` / `LibroFmForbiddenException` (bot-gate shape) |
| `LibroFmApi.kt` | Calls + kotlinx.serialization DTOs: search, details, playlists, library, manifest, oauth token; `@SerialName` snake_case (R8 keeps like the Yandex DTOs); **tolerant of additive fields** (v10/v12 drift, open question 6) |
| `LibroFmAuthManager.kt` | State machine `SignedOut / Connecting / BadCredentials / SignedIn / Expired` (rev 2: the verified login failure is **HTTP 400 with a 401 body** - bad credentials at sign-in map to `BadCredentials` with the password field cleared, never to `Expired`; network/5xx during sign-in stays `SignedOut` with a generic error; a 401 on an authenticated call maps to `Expired`). Email/password -> `POST /oauth/token` -> token stored via `SecureSecretStore` under a new `SecretKey.LIBRO_FM_TOKEN` (namespaced, never the ABS/Yandex slots); silent restore at startup; **no WebView** - the password grant is a single POST (ABS in-app-form precedent) |
| `LibroFmSessionBootstrap.kt` | Idempotent session restore (the `AbsSessionBootstrap` pattern) awaited by `LibroFmBookRepository` owned paths, `LibroFmDownloadWorker` and the `AbsCopyWorker` LIBRO_FM branch before any session inspection - a WorkManager-started process cannot rely on a settings screen having run (the review's cold-worker finding) |
| `LibroFmPlayback.kt` | The playability predicate (section 6) - the single gate for detail buttons, queue construction, resume/rebuild, copy staging |
| `LibroFmBookRepository.kt` | The `BookRepository` delegate: paginated search (section 8 contract), getBookDetails (details + fresh tier + manifest track list for owned + staleness derivation + the cache algorithm below), getNewReleases (pinned playlist / honest empty) |
| `LibroFmDownloadWorker.kt` | Whole-book ZIP download + extraction (section 7), integrated into the shared download lifecycle via the `DownloadRepositoryImpl` source branch |
| `dto/` | DTOs pinning the observed shapes; fixtures under `app/src/test/fixtures/librofm/` |

**The details cache algorithm (review blocker: the shared cache contract).
`RoomBookCache.cache` writes every incoming chapter list and returns
persisted rows - both directions of rev 1's deferred-row idea were broken
against it. Rev 2 specifies the LIBRO_FM algorithm explicitly:**

1. *Owned, manifest fetched:* compute the ephemeral track list. If persisted
   downloaded rows exist: derive staleness (section 3); if unchanged, return
   the **persisted rows** (localPath intact - never let a fresh manifest
   response bypass the read-back and lose downloads); if changed, return the
   persisted rows plus `tracksStale=true`. If no persisted rows exist,
   return the ephemeral list and **cache book metadata only** - a new
   `BookCache.cacheMetadataOnly(book)` method (transaction over the book row,
   chapter rows untouched); the generic `cache()` is never called with
   LIBRO_FM chapters that lack audio.
2. *Unowned / signed out / expired / DRM:* return the fresh tier with an
   empty chapter list (decision 2.6), metadata cached only. Persisted
   downloaded rows (a previously owned book, decision 2.5) are deliberately
   left in place: the offline read-path and the router's downloaded-fallback
   then serve them - correct under durable offline ownership, and the fresh
   book metadata fields stand wherever the online response succeeded.
3. *Router interaction (rev 2.1 correction):* the router's empty-success
   fallback returns `cached.copy(chapters = filtered)` - the cached object,
   which carries none of the fresh entitlement fields. Under durable
   offline ownership substituting the *chapters* is desired, but
   substituting the *details object* would discard the fresh tier on an
   owned->unowned transition (stale buy/price/review state). The router
   therefore gains a LIBRO_FM merge branch: on an online success with an
   empty chapter list and existing cached downloaded rows, return the
   **fresh online details with the downloaded chapters merged in**
   (`online.copy(chapters = downloadedRows)`, `fromCache=false` - fresh
   metadata, playable local chapters); the cached details object is never
   returned for an online LIBRO_FM success. Offline failures keep the
   existing cached fallback. The repository guarantees the router never
   sees an owned-but-un-downloaded empty list (step 1 returns the ephemeral
   list, non-empty by the manifest-completeness gate). Owned->unowned and
   unowned->owned transitions are tested through `BookRepositoryRouter`.

Registration touchpoints (verified end-to-end against the code during the
rev-2 rewrite; the compiler covers most, the rest is listed because it does
not):

- `BookSource` (Book.kt) - append `LIBRO_FM`.
- `BookRepositoryRouter` - exhaustive `when` **and constructor**: new
  `LibroFmRepository`-qualified parameter; the LIBRO_FM merge branch in
  `getBookDetails` (section 9 step 3 - fresh details with downloaded
  chapters merged in, never the cached object for an online success).
- `RepositoryModule` - new `@Qualifier annotation class LibroFmRepository`
  + `@Binds` (the per-source qualifier pattern exists for every delegate).
- `SourceCapabilityRegistry` - exhaustive `when`:
  `supportsLanguageFilter=false`, `supportsSeries=false` (fields on details,
  no browse endpoint), `supportsAuthorBrowse=false`,
  `supportsNarratorBrowse=false`, `supportsGenreBrowse=false` for iteration 1
  (section 8), `supportsEntitySearch=false`, `supportsDownload=true`
  (whole-book, owned only), `supportsCopyToServer=true` with the
  owned+downloaded runtime gate (decision 2.3 - the static flag alone
  enforces nothing), `licenseNote` = commercial store, personal use,
  entitlements respected, no redistribution, DRM-free by the store's own
  design.
- `DiscoveryScope.OPT_IN_SOURCES` - add `LIBRO_FM`.
- `SearchScreen` / `FollowingScreen` / `SavedSearchesScreen` source labels -
  exhaustive `when`s: add the branches.
- `EntitySearchRepositoryImpl` - the `source == LIBRO_FM` branches beside the
  Knigavuhe special cases, plus the explicit `genreSuggestions` branch.
- `SearchViewModel` / `HomeViewModel` - genre options stay untouched until
  genre browse ships (no LIBROFM_GENRES in iteration 1).
- `SettingsScreen` - toggle row + the account accordion (`LibroFmSourceBlock`
  beside `YandexSourceBlock`/`AbsSourceBlock`; expanded while
  SignedOut/Connecting/BadCredentials/Expired, state chip once SignedIn;
  test tags `LIBROFM_ACCOUNT_STATE` / `LIBROFM_SIGN_IN` / `LIBROFM_SIGN_OUT`
  beside the YANDEX_* ones).
- `SettingsViewModel` - `libroFmState: StateFlow<LibroFmAuthManager.State>`
  beside `yandexState` (the inject-and-expose precedent, SettingsViewModel
  line 22/26).
- `BookDetailViewModel` / `DetailErrorKind` - `LIBROFM_UNAVAILABLE` +
  `LIBROFM_SESSION_EXPIRED` (the Yandex pair shape); the sample/buy/download
  rows are states, not errors (section 3). New strings both locales
  (`search_source_librofm`, `settings_librofm_*`, `detail_error_librofm`,
  `detail_librofm_sample/buy/download/stale` strings).
- `BookDetailScreen` - `SourceAttributionCard` gains the reviews block +
  rank line; the sample/buy/download rows render beside the existing
  YandexPaywallRow seam.
- `PlaybackService` - `queueItems` LIBRO_FM filter through the playability
  predicate; the error-driven rebuild resolves the current chapter against
  the **filtered** media ids (raw-list indexes diverge once a stale row is
  filtered out); the preview mode (section 3) end to end: `PlaybackCommands`
  gains the preview command, the detail screen routes it, and the service
  branch bypasses the real-book bookkeeping (session holder, Continue
  Listening restore, `lastPlayed`); `chapterUri` gains no new fallback
  (unreachable by construction, asserted in tests).
- `DownloadRepositoryImpl` - the LIBRO_FM entry path returns **at function
  entry** (before the chapter inserts - the generic path persists every
  supplied row before grouping); `retryUnit` gains the whole-book
  re-enqueue branch (a pre-commit failure has no rows, so the generic
  unit lookup no-ops); the post-commit cache-limit invocation; the
  source-aware deletion helper shared by `deleteDownload` **and the
  automatic eviction path** (section 6).
- `DownloadReconciler` - **no change** (the `.part` staging-naming rule of
  section 7 step 3 keeps it correct).
- `AbsCopyWorker` - LIBRO_FM branch: bootstrap, fresh owned re-check,
  playability re-verify, distinct-localPath staging, staged-count assert.
  (Rev 1's "extend the Yandex branch" was false - no Yandex branch exists;
  the KNIGAVUHE URL-refresh branch is the only precedent and does not apply
  here.)
- `UpdateScanner.addedAtPrecision` - exhaustive `when`: LIBRO_FM ->
  `AddedAtPrecision.NONE` (compile break without it; revisit with new
  releases).
- `ChapterDownloadWorker` - untouched.
- `SeriesCrossResolver` - untouched.
- DI modules - `LibroFmHttpClient`/`LibroFmApi`/`LibroFmAuthManager`/
  `LibroFmSessionBootstrap` singletons beside the Yandex providers;
  startup restore call site = the `AbsSessionBootstrap` call site.
- `eligibility-manifest.json` - the LIBRO_FM entry (section 7).
- R8 keep rules for the librofm DTOs (the Y4 Yandex precedent).

## 10. Non-goals (iteration 1)

- **M4B single-file playback** (decision 2.4): no chapter-mark story yet.
- **Streaming endpoints**: none known; if K0 captures per-track streaming
  URLs from the official app's online mode, a follow-up design change flips
  owned playback to streaming. Until then the app never invents stream URLs.
- **Genre browse** (section 8: deferred until the mapping is pinned;
  capability stays false).
- **Wishlist sync**, **listening-position sync back** (`library/sync_library`),
  **PDF extras** - payloads recorded in K0, features deferred.
- **Purchase/credit flows** - deep-link out only; the app never transacts.
- **Ratings** - impossible from the store (no such fields); Open Library
  ratings via enrichment remain a separate future item (investigation 1.5).
- **`format=m4b` manifest variant** - recorded, unused until the M4B
  decision.
- **`addedAt` mapping** - deferred with new releases (section 6).
- **Narration filtering at card level** - impossible without the flag on
  cards; stated limitation (section 3), not silently claimed.
- **Regional mirrors** - community tools all use `https://libro.fm`.

## 11. Verification plan

1. **K0 spike (fixture phase, before repository code).** Anonymous shapes are
   capturable today into `app/src/test/fixtures/librofm/`: search (multiple
   pages + empty result + out-of-range page), details (unowned, `for_sale`
   false, reviews 0/1/5, `ai_narrated` true, `sample_url` absent search),
   playlists, covers, sample headers, deep-link URL. Behind one real account
   (blocks the owned tier only): successful `oauth/token` response
   (access_token only? refresh_token? lifetime) and the stale-token shape;
   `library` payload + pagination; `download-manifest` full shape
   (`expires_at`, CDN host, Range on CDN URLs, ETag presence, no-Range
   behaviour, per-track durations in v10, parts<->tracks mapping evidence
   from ZIP listings, duplicate/missing track numbers); the official app's
   online-mode behaviour (streaming endpoint or download-first
   confirmation); new-releases playlist id; canonical deep-link URL; the
   **corpus sweeps** (30 books): `sample_url` presence (decides the
   card-level default, section 3), `requires_drm` prevalence,
   `audio_language` values for the LanguageTags map, track-number
   uniqueness, `tracks_updated_at` stability. Low-rate budget recording
   (the bot-gated homepage sets the tone; record what an API rate-limit
   looks like).
2. **Unit tests (all fixture-based, no live network):** mappers (search
   card -> Book, details -> Book + tier, manifest tracks -> chapters,
   `ai_narrated` -> SYNTHETIC detail-only, language normalisation
   "eng"->"en", the `trackCount`/`downloadSizeBytes` carriers); the
   playability predicate (missing/deleted/blank localPath); the
   entitlement/DRM gate (sample, manifest, download, play, copy refusals);
   ZIP extraction (sanitisation, duplicate names, entry-count/expansion
   caps, corrupt archive, count mismatch, disk-full) and the atomic commit +
   idempotent re-commit; the **free-space pre-check** (estimate =
   `audiobook_info.size_bytes` + reserve; insufficient space -> no
   extraction, staging cleaned); manifest refresh identity (length/ETag
   mismatch -> restart; splice prevention); failure matrix (API 401 vs CDN
   4xx vs bot-gate 403); auth manager (400-body -> BadCredentials, network ->
   SignedOut, 401 -> Expired, token scoping host allow-list, corrupt read ->
   sign-out); pagination (1-based conversion, fullPage at page size,
   total_pages exhaustion, out-of-range); staleness derivation
   (unchanged/changed track sets); details cache algorithm (all three
   paths); the deletion helper (rows + progress + files) **including the
   automatic eviction path**; copy staging (distinct files, count assert);
   the reconciler interaction tested against the real `DownloadReconciler`
   rules with suffix-final `.part` staging.
3. **E2E** (named suites: `SettingsE2ETest` / `BookDetailE2ETest` /
   `SearchE2ETest` extensions plus new `LibroFmDownloadE2ETest` and
   `LibroFmCopyE2ETest` created beside the `LibraryAbsE2ETest` harness;
   per-source `FAILED` isolation in `DiscoveryFederationTest` extensions):
   toggle off by default; enable -> search federates; anonymous detail shows
   sample row + buy row + track-count line (no track list) and the sample
   plays via the preview mode (**no progress rows written, no Continue
   Listening entry, no `lastPlayed` change**); owned detail (mocked session)
   shows the track list + download-to-play; download -> extract -> chapters
   play from local files; **process death at each phase** (mid-download,
   post-download/pre-extraction, post-extraction/pre-commit) resumes or
   recovers via the reconciler-safe staging and the idempotent commit;
   stale-manifest flow shows the re-download row; copy succeeds end to end
   for an owned+downloaded book (mocked ABS) **asserting every expected
   file, title and byte count reaches the server**; copy is refused at
   every layer for anonymous, **signed-in `owned=false`**, unowned,
   un-downloaded, signed-out and DRM books (button, destination resolver,
   enqueue, worker); owned->unowned transition keeps downloaded files
   playable (decision 2.5) **with the fresh tier rendered (asserted through
   `BookRepositoryRouter`)**; sign-out mid-download fails the job into the
   Expired ladder; a **cold-started worker** (no UI this process)
   authenticates via the bootstrap and executes; the **error-driven rebuild
   resolves against the filtered media ids** when an earlier unplayable row
   is filtered out; a 30x from the API host never carries the bearer header.
4. **Privacy test:** extends the existing capture pattern - the bearer token
   reaches only `libro.fm` API paths; the password is sent exactly once to
   `/oauth/token` and never at rest outside the Keystore-backed store;
   anonymous discovery sends query text and page numbers only; sample/cover
   requests carry no credentials.

## 12. Open questions (K0; none blocks the anonymous tier)

1. **Token durability** - ANSWERED (L0.4, 2026-12-12): the password grant
   returns `{access_token, created_at, token_type}` - **no refresh_token,
   no expires_in**; a garbage bearer answers the plain 401 shape. The
   401->Expired ladder is therefore THE lifetime mechanism by design; L2's
    auth manager needs no refresh flow.
2. **Manifest details** - ANSWERED (L0.4, 2026-12-12; one owned title,
   1 part / 12 tracks): CDN host `assets.libro.fm` with CloudFront signed
   URLs (Expires/Key-Pair-Id/Signature), **TTL ~45 min** (top-level
   `expires_at`), `Range` -> 206 with **ETag present**,
   `parts[].size_bytes` present, **per-track durations present at v10**
   (`length_msec`/`length_sec`), and the ZIP central directory lists
   **entries 1:1 ordered with `tracks[]`** (all `.mp3`) - the extraction
   mapping is confirmed end to end.
3. **Online-mode streaming** - ANSWERED (L0.4): the guessed per-track
   endpoints all 404 for an owned book - **download-first is the only
   delivery model**, as the design ships.
4. **New-releases playlist id** - pins `getNewReleases` (and lifts the
   `addedAt`/genre-browse deferrals); honest-empty until then.
5. **Deep-link canonical URL** - ANSWERED (L0): both `/audiobooks/{isbn}`
   and `/audiobooks/{isbn}-{slug}` return 200 **with a browser UA**; with
   the app UA the same URLs 403 (the bot gate). The deep link is
   browser-only - the buy row opens an Intent; the app's HTTP client never
   fetches product pages.
6. **Version pin drift** - v10 vs v12 shape differences (per-track
   durations); pin v10, DTOs tolerant of additive fields.
7. **Corpus decisions** - ANSWERED (L0, `fixtures/librofm/README.md`):
   `sample_url` 29/30 -> card-level default **all-available** (per-book
   classification impossible; absent-sample minority renders honestly at
   detail; L1.9 routing stays N/A unless revisited); `requires_drm` and
   `ai_narrated` 0/30 observed -> defensive unit-test shapes, no synthetic
   fixture files; `audio_language` = `eng` only -> "eng"->"en" map;
   `tracks_updated_at` stable 5/5 -> staleness derivation viable.

## 13. Risks

From the investigation (section 4), restated as design obligations: the
undocumented API and the AppVer requirement can change silently (constant +
fixtures + degrade-never-crash; the bot-gated website shows libro.fm gates
non-app traffic when it chooses to - honest identification and minimal volume
are the posture); signed expiring URLs (never persisted; the failure matrix
separates session expiry from URL refresh); download-first is a real UX
difference from every other source (the download-to-play row and the track
count line are the contract, not an error path); the chapter row-existence
invariant touches shared plumbing (cache, router, worker, reconciler, copy) -
every consumer is enumerated in sections 6/7/9 and tested in section 11;
ZIP extraction edge cases are guarded with caps, completeness gates and
crash-safe staging; the store publishes no ratings (the reviews block is the
honest substitute) and no card-level narration/DRM/sample facts (static
corpus-derived defaults, never per-card guessing); ToS posture per owner
decision 2.1 - the app renders the store's own entitlement boundaries and
never attempts to extend them.
