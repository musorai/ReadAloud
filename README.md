<p align="center">
  <img src="docs/logo.png" alt="ReadAloud" width="120" />
</p>

# ReadAloud

An Android audiobook app for public-domain sources: **LibriVox** (English) and
**akniga.org** (Russian), plus your own **Audiobookshelf** server. Search,
stream, download, and listen with full background playback. Light and dark
themes follow the system setting.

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
    <td align="center"><img src="docs/screenshots/dark/05-detail.png" width="300" alt="Book detail with chapter list" /><br /><sub>Book detail with per-chapter play and download</sub></td>
    <td align="center"><img src="docs/screenshots/dark/06-player.png" width="300" alt="Player screen" /><br /><sub>Player with background playback</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/08-library.png" width="300" alt="Library screen" /><br /><sub>Library: bookmarks, in-progress, downloads</sub></td>
    <td align="center"><img src="docs/screenshots/dark/09-settings.png" width="300" alt="Settings screen" /><br /><sub>Settings</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/10-settings-abs.png" width="300" alt="Audiobookshelf settings section" /><br /><sub>Audiobookshelf: connection, upload folder, Wi-Fi gating</sub></td>
    <td align="center"><img src="docs/screenshots/dark/11-destination-sheet.png" width="300" alt="Destination sheet with device, server, both" /><br /><sub>Per-download destination: device, server, or both</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/dark/12-copy-queue.png" width="300" alt="Copy jobs queue" /><br /><sub>Copy jobs queue with cancel</sub></td>
    <td></td>
  </tr>
</table>

## Features

- **Home** - current book at a glance with lock-screen-style controls, a
  "Continue listening" list of unfinished books, and new releases
- **Search & browse** - compact top bar with a source dropdown (LibriVox /
  akniga / your Audiobookshelf), a search field that morphs open from the
  title, and a sort menu (newest first, title A-Z, author A-Z); browse new
  releases and genres (LibriVox) or sections (akniga)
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

## Install

- **Obtainium:** add `https://github.com/musorai/ReadAloud` and track releases
- **Manual:** download the APK from [Releases](https://github.com/musorai/ReadAloud/releases)
  and sideload it (APKs are signed with the debug key until a release keystore is set up)

Requires Android 10+ (minSdk 29).

## Build from source

Requirements: JDK 17, Android SDK with platform 37.2 (Android Studio installs these).

```bash
./gradlew assembleDebug            # debug APK
./gradlew assembleRelease          # R8-minified release APK (unsigned)
./gradlew testDebugUnitTest        # unit tests
./gradlew connectedDebugAndroidTest # instrumented tests (needs a device/emulator)
```

## Tech stack

Kotlin, Jetpack Compose (Material 3, dynamic color), Hilt, Room, Media3/ExoPlayer,
WorkManager, Retrofit/OkHttp, Coil, Jsoup. Architecture: MVVM + Repository with
per-source data implementations behind a router.

## Data sources

- **LibriVox** - official REST API (`librivox.org/api/feed/audiobooks`), audio hosted
  on archive.org. Search uses anchored title/author prefix queries; see the Phase 2
  notes in `IMPLEMENTATION_PLAN.md` for verified API quirks.
- **akniga.org** - no public API. The app uses the site's own player token flow
  (session cookies + security key + encrypted URL blob), implemented from reverse
  engineering - see `docs/akniga-token-flow.md`. Personal use only, minimal request
  volume, no content redistribution. The site can rotate its keys; when that happens
  the app falls back to opening the book in a browser.
- **Audiobookshelf** - your own self-hosted server, optional. The app speaks its
  REST API (login, libraries, items, covers, progress, upload). The server password
  is stored encrypted with an AndroidKeyStore key; the auth header is only sent to
  the host you configured. See `DESIGN.md` ("Audiobookshelf Integration").

## Project docs

| File | Contents |
|---|---|
| `DESIGN.md` | Architecture, data models, screen designs |
| `IMPLEMENTATION_PLAN.md` | Phase-by-phase plan, status, risks |
| `docs/akniga-token-flow.md` | Reverse-engineered akniga audio access flow |
| `docs/e2e-testing.md` | Test guide, control matrix, release verification procedure |