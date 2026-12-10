# Live ABS fixtures (recorded 2026-12-08)

Recorded against a local throwaway Audiobookshelf test server:
Docker image `advplyr/audiobookshelf`, server version **2.38.0**, at
`http://localhost:13378`, library "Audiobooks" (single folder). The login
token, the user id and any secret values in these files are replaced with
`<TOKEN>`, `<USER_ID>` placeholders. All items created by the probes were
deleted afterwards and the deletion was verified.

## Test library used for the probes

Created for this task under the library folder (Author/Series/Title
conventions + `metadata.json`; all deleted from disk after the recording
where they were probe-created, the four books below stayed for reuse):

- `Nora Marshal/Clockwork Hour/` - 3 mp3 tracks, author "Nora Marshal",
  narrator "Marcus Reed", genres "Steampunk" + "Mystery", TWO series via
  `metadata.json` string form: "Saga A" #2 and "Saga B" #5.
  (`metadata.json` object forms for series are IGNORED by the scanner; the
  string form `"series": ["Saga A #2", "Saga B #5"]` works.)
- `Nora Marshal/Saga A/1 - First Frost/` - 1 mp3, series "Saga A" #1 taken
  from the folder structure.
- `Elin Brand/Chaptered Book/` - single m4b with 3 embedded chapters
  (FFMETADATA input to ffmpeg).
- `Анна Ахматова/Белая стая/` - 1 mp3, Cyrillic author, narrator
  "Пётр Ильич Смирнов", genres "Классика" + "Поэзия".

## Files

### Login / library context

- `libraries.json` - `GET /api/libraries`: library list with `folders[]`
  (id + fullPath). Folder id used for uploads is in here.
- `filterdata_live.json` - `GET /api/libraries/:id/filterdata`: authors as
  `{id, name}` objects, series as `{id, name}`, narrators and genres as
  plain strings. This is where filter values come from.

### a. Filter encoding (decides F3.5)

`GET /api/libraries/:id/items?limit=100&filter=<group>.<value>`; each probe
was run with the raw value and with the base64-then-URL-encoded value
(`filter=authors.<b64>`).

- `filter_authors_*_raw.json` / `filter_authors_*_b64.json` - author id,
  ASCII author ("Nora Marshal", 2 books) and Cyrillic author
  ("Анна Ахматова", 1 book).
- `filter_series_*_raw.json` / `filter_series_*_b64.json` - series id
  ("Saga A", 2 books).
- `filter_narrators_marcus_reed_*.json`, `filter_narrators_cyrillic_*.json`
  - narrator NAME.
- `filter_genres_steampunk_*.json`, `filter_genres_cyrillic_b64.json`,
  `filter_genres_cyrillic_raw_crash.json` - genre NAME. (Each `*_b64.json`
  file carries its own raw-vs-b64 probe pair; there is no separate summary
  file.)

**Result:** raw values return HTTP 200 with `total: 0` (empty results) in
EVERY group; base64 values return the correct counts and titles in every
group, ASCII and Cyrillic alike. The base64 value must be URL-encoded
(`=` padding). Raw non-ASCII is worse than "no results":
`filter_genres_cyrillic_raw_crash.json` - the request drops the connection
and the server PROCESS crashes (SQLite "unrecognized token" on the mangled
value; container exits, needs a restart). F3.5 must use base64+URL-encode
for all four groups.

### b. Item detail with/without expanded (decides F3.7)

- `item_multitrack_default.json` / `item_multitrack_expanded.json`
  - 3-track mp3 book, `GET /api/items/:id` without and with `?expanded=1`.
- `item_m4b_default.json` / `item_m4b_expanded.json` - same for the m4b.
- `item_multitrack_default_excluded.json` - SYNTHETIC variant of the
  multitrack default response (not recorded live): one `audioFiles` entry
  carries `exclude: true` and one `invalid: true`, for the A5 chapter-filter
  test; the app must skip both when falling back to audio files.

**Result:** without `expanded=1` there is NO `media.tracks`, but
`media.chapters` IS present (`id`, `title`, `start`, `end` in seconds).
With `?expanded=1`, `media.tracks` appears; track fields include `index`,
`ino`, `title`, `duration`, `startOffset` (seconds), `contentUrl`
(`/api/items/:id/file/<ino>`, no host), `mimeType`, `codec`, `metadata`
(`filename`, `ext`, `path`, `relPath`, `size`, `mtimeMs`, ...). The m4b is
one track (whole duration) with the embedded chapters in `media.chapters`.

### c. Progress shape

- `progress_patch_response.json` - `PATCH /api/me/progress/:id` with
  `{currentTime: 4.2, duration: 24.0}` (seconds): 200, body `"OK"`.
- `progress_get.json` - `GET /api/me/progress/:id`: full record with `id`,
  `userId`, `libraryItemId`, `mediaItemId`, `duration`, `currentTime`,
  `progress`, `isFinished`, `startedAt`, `finishedAt`,
  `hideFromContinueListening`, and **`lastUpdate` (epoch ms)**.
- `progress_get_all.json` - `GET /api/me/progress`: array of the same
  records.

### d. Upload (status codes for duplicates)

All via `POST /api/upload`, multipart fields exactly as `AbsClient.upload`
sends them (`title`, `author`, `library`, `folder`, files under key
`files`):

- `upload_new.json` - new title/author, 2 files: **200**, body `"OK"`;
  the item appears under `<folder>/Probe Writer/Upload Probe/` after a scan.
- `upload_duplicate_title_author.json` - same title/author again: **200**
  `"OK"`; NO error and NO new item - the file is written into the existing
  item folder and joins it on the next scan.
- `upload_duplicate_filenames.json` - two files with the same file name in
  one request: **200** `"OK"`; only ONE file exists on disk afterwards
  (last write wins, silently).
- `delete_probe_item.json` - `DELETE /api/items/:id`: 200 `"OK"`;
  a follow-up `GET` returns **404** (confirmed gone).

### e. Chapters endpoint (D3)

- `chapters_array_body.json` - `POST /api/items/:id/chapters` with a raw
  JSON array of chapters: **400 `"Bad Request"`**.
- `chapters_object_body.json` - with `{"chapters": [{index, start, end,
  title}]}` (start/end in seconds): **200 `{"success": true, "updated":
  true}`**, chapters appear on the item as `media.chapters`.

### f. Series endpoints

- `library_series.json` - `GET /api/libraries/:id/series`: `results[]`,
  each entry has `name` and a full `books[]` array; the "Saga A" entry
  holds both books with their sequences ("First Frost" #1, "Clockwork
  Hour" #2), and "Clockwork Hour" also appears in the "Saga B" entry (#5).
- `series_detail_saga_a.json` - `GET /api/series/:id`: returns ONLY the
  series record (`id`, `name`, `description`, timestamps) - NO books array.
  To get books + sequences, use the library series list.

## Limits

- Probes ran against one server instance of ABS 2.38.0; other versions may
  differ (the raw-filter crash in particular is version-specific).
- The two raw-Cyrillic probes crashed the server twice; the container was
  restarted (same container, no recreation) and verified healthy with the
  library intact afterwards.
- No app code was changed; no gradle/emulator runs.
