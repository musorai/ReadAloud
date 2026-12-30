<p align="center">
  <img src="docs/logo.png" alt="ReadAloud" width="120" />
</p>

# ReadAloud

An Android audiobook app for public-domain and personal-server sources:
**LibriVox** (English), **akniga.org** and **Knigavuhe** (Russian), the
**Internet Archive**, and your own **Audiobookshelf** server. One federated
search runs across every enabled source; **Open Library** enrichment can link
a book to its work and other recordings. Stream, download, and listen with
full background playback. Light and dark themes follow the system setting.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/07-home-progress.png" width="300" alt="Home screen with a book in progress" /><br /><sub>Home: current book, continue listening, new releases</sub></td>
    <td align="center"><img src="docs/screenshots/dark/02-search.png" width="300" alt="Browse list with covers" /><br /><sub>Browse: source dropdown, genres, new releases</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/03-search-open.png" width="300" alt="Search field open in the top bar" /><br /><sub>The top bar morphs into the search field</sub></td>
    <td align="center"><img src="docs/screenshots/dark/04-sort-menu.png" width="300" alt="Sort menu with newest, title, author" /><br /><sub>Sort: newest first, title, author</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/06-player.png" width="300" alt="Player screen" /><br /><sub>Player with background playback</sub></td>
    <td align="center"><img src="docs/screenshots/dark/10-settings-abs.png" width="300" alt="Audiobookshelf settings section" /><br /><sub>Audiobookshelf: connection, upload folder, Wi-Fi gating</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/11-destination-sheet.png" width="300" alt="Destination sheet with device, server, both" /><br /><sub>Per-download destination: device, server, or both</sub></td>
    <td align="center"><img src="docs/screenshots/dark/12-copy-queue.png" width="300" alt="Copy jobs queue in the library" /><br /><sub>Library: copy jobs queue with cancel</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/13-litres-detail.png" width="300" alt="Litres book page: fragment, price, buy hand-off" /><br /><sub>Litres: fragment + buy rows (anonymous tier)</sub></td>
    <td align="center"><img src="docs/screenshots/dark/14-litres-settings.png" width="300" alt="Litres settings: opt-in toggle and account accordion" /><br /><sub>Litres: opt-in toggle + WebView sign-in accordion</sub></td>
  </tr>
</table>

## Features

- **Home** - shelf lanes built from what you listen to: Continue Listening,
  Recently Available (the federated feed), Continue Your Series,
  Recommended, your pinned saved searches, and an Explore Genres chip lane.
  The mini-player is the persistent control surface for the current book.
- **Discover & search** - one federated query across every enabled source,
  with per-source outcomes (a failing source never blanks the rest). Search
  field, genre chips, and a filter sheet: sources, languages, duration,
  listening status, narration, and sort. Type tabs (books, authors, series,
  narrators) open entity pages; series pages show the ordered instalments.
- **Litres (opt-in store source)** - the Russian audiobook store: search and
  browse the catalogue anonymously, with a dedicated **free-audiobooks
  lane**, Fragment/rating badges on cards, and per-book customer reviews and
  ratings. Every book plays the store's own fragment free; free books play
  in full; sign in via the in-app WebView (the app never sees your password)
  to stream and download your purchased and subscription books - durable
  offline ownership, and copy-to-server for currently-entitled books.
- **Expanded discovery** - opt-in metadata search on Open Library: works
  without recordings in your sources, plus a work page with a "Find
  audiobook" hand-off back into search. Off by default and per query;
  nothing leaves the device while it is off.
- **Player** - background playback, notification & lock-screen controls, seek bar,
  skip intervals (10/30/60s), playback speed (0.5x-3x), chapter list with auto-advance
- **Mini-player** - persistent slim player above the navigation while you browse
- **Resume** - playback position remembered per book, across sessions and app restarts
- **Library** - everything you've touched: bookmarks, in-progress books with progress,
  and downloaded books with storage management
- **Offline** - download books with automatic cache management (size limit + pinning)
- **Audiobookshelf** - connect your own server: browse and stream your library,
  choose per download where a book goes (device, server, or both), copy public-source
  books to the server, cache server books for offline, and resume across devices
- **English & Russian UI**

## Offline playback

What works without a network connection:

- **Downloaded books play.** Downloaded chapters live under the app's private
  storage (`files/downloads/{source}/{bookId}/`) and the player streams them
  from those files. Downloads, playback positions, bookmarks and the library
  are all local, so a downloaded book plays, seeks, resumes and advances
  chapters with every network connection off.
- **Book details come from the local cache.** One fallback in the book
  repository router covers every source: offline, the cached details page
  comes back at once instead of waiting on a network timeout; when an online
  request fails, the cached page stands in and is marked as cached; a book
  that was never cached raises a typed offline error instead of an empty
  result. When a source answers but returns no chapters, only the chapters
  whose files are already downloaded stand in.
- **Browsing degrades to cached pages.** Search and the federated feed serve
  their cached pages and mark them as cached; with no cache at all they show
  a typed offline error rather than an empty list. The Downloaded tab in the
  library lists your downloaded books regardless of connectivity.

What still needs a network connection: browsing uncached catalogues, server
streaming and progress sync, copy jobs, the updates scan, and expanded
discovery. Offline, playback of a partially downloaded book stops at the
first chapter that is not downloaded.

## Release signing

Release builds are signed with a pinned release key. It is the former debug
key copied to its own keystore with new passwords, and its certificate is
kept, so existing installs update in place - no reinstall, no lost data.
The key must be backed up off the machine: without the backup a lost or
regenerated keystore means a different certificate and a fresh install for
every user. Note that Android Studio silently regenerates a missing debug
keystore, which is exactly why the release key is pinned outside
`~/.android`.

The signing properties are read from `local.properties` (never committed)
or, when absent there, from the environment:

    release.storeFile       (RELEASE_STORE_FILE)
    release.storePassword   (RELEASE_STORE_PASSWORD)
    release.keyAlias        (RELEASE_KEY_ALIAS)
    release.keyPassword     (RELEASE_KEY_PASSWORD)

With no key configured, debug builds, unit tests, lint and
`assembleDebugAndroidTest` keep working, and `assembleRelease` fails with a
message naming the missing properties - it never produces an unsigned APK.

## Install

- **Obtainium:** add `https://github.com/musorai/ReadAloud` and track releases
- **Manual:** download the APK from [Releases](https://github.com/musorai/ReadAloud/releases)
  and sideload it (release APKs are signed with the pinned release key -
  see "Release signing" above)

Requires Android 10+ (minSdk 29).

### Android developer verification and sideloading

Google's [developer-verification protections](https://developer.android.com/developer-verification)
are rolling out globally through 2027 and beyond on certified Android 8+
devices. This is a platform-installation requirement, not a change to how the
app runs.

On an enforced device, installing an unregistered APK without ADB uses Google's
one-time **Advanced Flow** setup: enable **Developer Mode**, confirm that you
are not being coached, restart and re-authenticate, return after the one-time
**24-hour** protective wait, then confirm with biometrics or your device PIN.
You can enable unverified installs for **7 days or indefinitely**. The 7-day
choice expires and must be renewed for later non-ADB installs or updates;
the indefinite choice does not expire. When Advanced Flow is disabled,
unregistered installs and updates fail. Existing installations continue to
run, but updating them still requires Advanced Flow or ADB. See the [official
Advanced Flow FAQ](https://developer.android.com/developer-verification/guides/faq)
for the current steps and warnings.

`adb install` is permanently exempt from developer verification and the 24-hour
wait, so the manual APK can always be installed with:

```bash
adb install -r app-release.apk
```

Google also says verification checks do not run on non-certified/AOSP devices,
on GMS-free devices without the Google Play services verifier, or in
comprehensively sanctioned countries or regions. These are qualified Google
platform policies and may change; they are not ReadAloud-specific guarantees.

## Build from source

Requirements: JDK 17, Android SDK with platform 37.2 (Android Studio installs these).

```bash
./gradlew assembleDebug            # debug APK
./gradlew assembleRelease          # R8-minified, signed release APK (needs the pinned key configured)
./gradlew testDebugUnitTest        # unit tests
./gradlew connectedDebugAndroidTest # instrumented tests (needs a device/emulator)
```

## Tech stack

Kotlin, Jetpack Compose (Material 3, dynamic color), Hilt, Room, Media3/ExoPlayer,
WorkManager, Retrofit/OkHttp, Coil, Jsoup, NewPipeExtractor (YouTube source only).
Architecture: MVVM + Repository with per-source data implementations behind a router.

## Data sources

Sources are managed in Settings ("Audiobook sources"); one federated query
composes every enabled source, and per-source outcomes keep one failing
source from hiding the others.

- **LibriVox** - official REST API (`librivox.org/api/feed/audiobooks`), audio hosted
  on archive.org.
- **akniga.org** - no public API. The app uses the site's own player token flow
  (session cookies + security key + encrypted URL blob), implemented from reverse
  engineering - see `docs/akniga-token-flow.md`. Personal use only, minimal request
  volume, no content redistribution. The site can rotate its keys; when that happens
  the app falls back to opening the book in a browser.
- **Litres** (`litres.ru`) - the Russian commercial store, opt-in: anonymous
  discovery over the store's own JSON API (search, the free-audiobooks
  collection lane, ratings and reviews), every book plays the store's own
  anonymous fragment, free books (400k+ titles) play in full after the free
  acquisition, and purchased/subscription books stream and download with the
  account session. Sign-in is an in-app WebView (the app never sees the
  password; session cookies never leave the Litres domain). Personal use
  only, entitlements re-verified at every load, no redistribution.
- **Knigavuhe** (`knigavuhe.org`) - Russian catalogue, opt-in: it joins
  discovery only when explicitly enabled in Settings. Search, series pages and
  entity pages are scraped and validated against the live site within a
  per-source time budget.
- **Internet Archive** - search restricted to manifest-approved collections
  (the LibriVox `librivoxaudio` subset and an owner-approved wildcard entry,
  recorded in `app/src/main/assets/eligibility-manifest.json`). Language
  filtering is server-side using ISO 639-2 codes.
- **libro.fm** - the US audiobook store (independent-bookstore aligned), opt-in:
  anonymous discovery + the store's own free sample play inline; your purchased
  books download (DRM-free ZIP parts -> local chapters) and play offline, and can
  be copied to your own Audiobookshelf server. Sign-in (email+password) sends the
  password once - only the access token is stored on the device. Purchases happen
  in libro.fm's own apps; the app deep-links out and never transacts.
- **Audiobookshelf** - your own self-hosted server, optional. The app speaks its
  REST API (login, libraries, items, covers, progress, upload). The server password
  is stored encrypted with an AndroidKeyStore key; the auth header is only sent to
  the host you configured.
- **YouTube** - free audiobook videos and playlists on YouTube, **opt-in** (off by
  default in Settings). Anonymous extraction via [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor)
  (no Google account, no cookies): a single long video becomes one book (using the
  uploader's YouTube chapter markers when present), a playlist representing a book
  becomes one book with its videos as chapters, and pasting a YouTube video or
  playlist URL into source search resolves it directly. Streams and downloads use
  progressive M4A audio only (itag 140 preferred, 139 fallback — never a dubbed
  auto-audio track when an original track exists); downloads write `.m4a` files in
  bounded byte ranges and play offline. Playback, downloads and background listening
  require a public, playable upload (age-restricted, removed or bot-blocked uploads
  offer an "open in browser" link-out). YouTube Terms apply: personal use only, and
  rights on free uploads vary by uploader. Copying to an Audiobookshelf server is
  **disabled by default** behind its own separate opt-in switch in the YouTube
  settings block (enable only for audio you have rights to upload).
- **Open Library** - enrichment, not a source: an opt-in metadata lookup that
  links a book to its work and surfaces other recordings of the same work.
  With the setting off (default) no request is ever made; when on, only the
  bibliographic query (title, author) leaves the device.

## License

ReadAloud original source code is licensed under the GNU Affero General Public License v3.0 only (`AGPL-3.0-only`), unless a file's SPDX header states otherwise. Bundled third-party components remain under their respective licenses listed in `VENDORED_SOURCES.md` and `app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt`.

The complete root grant is in [`LICENSE`](LICENSE). The sole-holder decision and
copyright `Copyright (c) 2026 Yury Yudin` are recorded in
[`LICENSING_DECISION.md`](LICENSING_DECISION.md). Upstream GPL, MIT, BSD, OFL,
and Absorb section 7 texts are preserved under [`LICENSES/`](LICENSES/).

ReadAloud extends the additional permission in
`LICENSES/ABSORB_ADDITIONAL_PERMISSION.txt` **project-wide to all recipients
in respect of ReadAloud modifications**, including modifications to
Absorb-derived files. This permission does not waive any Corresponding Source,
notice, or other GPL obligation.

BookOrbit integration is clean-room: no BookOrbit server, web-client, plugin,
or shared-type source is copied. The approved account statements are:

- “Works with BookOrbit servers — independent open-source client, not affiliated with or endorsed by BookOrbit”
- “Работает с серверами BookOrbit — независимый открытый клиент, не аффилирован с BookOrbit”

The approved general non-affiliation text is:

- “ReadAloud is an independent app, not affiliated with BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre, or Kobo.”
- “ReadAloud — независимое приложение, не связанное с BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre и Kobo.”

Each release's Corresponding Source archive is linked from About using the
exact-tag convention in `LICENSING_DECISION.md`, never a mutable branch URL.

## Project docs

| File | Contents |
|---|---|
| `AGENTS.md` | Working guide for AI sessions: architecture contracts, per-source rules, build/release flow |
| `LICENSING_DECISION.md` | Sole-holder grant, upstream exceptions, and exact-source-offer rules |
| `VENDORED_SOURCES.md` | Component pins and verified license-text hashes |
| `REUSE.toml` | Machine-readable JS, font, and license-text annotations |
| `docs/akniga-token-flow.md` | Reverse-engineered akniga audio access flow |
| `docs/e2e-testing.md` | Test guide, control matrix, release verification procedure |