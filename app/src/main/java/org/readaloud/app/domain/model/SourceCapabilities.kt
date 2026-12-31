// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

/**
 * What a source supports, so UI and routing query capabilities instead of
 * hardcoding source names (DESIGN.md "Source capabilities", plan Task 10.4).
 *
 * New providers declare their capabilities when registered (Phase 14); the
 * eligibility manifest drives [supportsCopyToServer] and [licenseNote] for
 * public-source additions. Capability differences are explicit, never simulated
 * with unreliable defaults: an unsupported filter is not presented as effective.
 *
 * Note the distinction the product doc draws between "unsupported" and
 * "temporarily unavailable": these flags are static per source; live availability
 * (e.g. a disconnected server) is a separate runtime state.
 */
data class SourceCapabilities(
    val source: BookSource,
    /** Language filtering is possible for this source (server-side or client-side). */
    val supportsLanguageFilter: Boolean,
    val supportsSeries: Boolean,
    val supportsAuthorBrowse: Boolean,
    val supportsNarratorBrowse: Boolean,
    val supportsGenreBrowse: Boolean,
    /** The source provides entity-grouped search results (authors/series/etc.). */
    val supportsEntitySearch: Boolean,
    val supportsDownload: Boolean,
    /** Public-source recordings may be copied to the user's server. */
    val supportsCopyToServer: Boolean,
    /** Shown on book details so source and licence stay accessible. */
    val licenseNote: String? = null,
)

object SourceCapabilityRegistry {

    private val bySource: Map<BookSource, SourceCapabilities> =
        BookSource.entries.associateWith { capabilitiesFor(it) }

    fun of(source: BookSource): SourceCapabilities = bySource.getValue(source)

    /**
     * Exhaustive over [BookSource]; adding a source breaks compilation here until
     * its capabilities are declared, the same safety net as BookRepositoryRouter.
     */
    private fun capabilitiesFor(source: BookSource): SourceCapabilities = when (source) {
        BookSource.LIBRIVOX -> SourceCapabilities(
            source = source,
            // No server-side language filter (verified 2026-12-06); filtering is
            // client-side on the book-level language field.
            supportsLanguageFilter = true,
            supportsSeries = false,
            supportsAuthorBrowse = true,
            supportsNarratorBrowse = true,
            supportsGenreBrowse = true,
            supportsEntitySearch = false,
            supportsDownload = true,
            supportsCopyToServer = true,
            licenseNote = "LibriVox recordings are US public domain; per-item rights vary outside the US.",
        )
        BookSource.AKNINGA -> SourceCapabilities(
            source = source,
            supportsLanguageFilter = false, // Russian-only catalogue
            supportsSeries = false,
            supportsAuthorBrowse = false,
            supportsNarratorBrowse = false,
            supportsGenreBrowse = true, // site sections
            supportsEntitySearch = false,
            supportsDownload = true,
            supportsCopyToServer = true,
            licenseNote = "akniga.org; personal use, minimal request volume, no content redistribution.",
        )
        BookSource.ABS_SERVER -> SourceCapabilities(
            source = source,
            supportsLanguageFilter = true, // server-side languages filter
            supportsSeries = true,
            supportsAuthorBrowse = true,
            supportsNarratorBrowse = true,
            supportsGenreBrowse = true,
            supportsEntitySearch = true, // /search is entity-grouped
            supportsDownload = true,
            supportsCopyToServer = false, // already on the server
            licenseNote = "Your Audiobookshelf server; private library.",
        )
        BookSource.KNIGAVUHE -> SourceCapabilities(
            source = source,
            supportsLanguageFilter = false, // Russian-only catalogue (akniga pattern)
            supportsSeries = true, // /series/<slug>/ pages with bookitem_serie_index labels
            supportsAuthorBrowse = true, // /author/<slug>/ pages
            supportsNarratorBrowse = true, // /reader/<slug>/ pages
            supportsGenreBrowse = true, // /genre/<slug>/ pages + /genres/ index
            // K2: the per-source entity dispatch landed (KnigavuheEntityHandler);
            // refs are card-derived with slug identities (finding 22).
            supportsEntitySearch = true,
            supportsDownload = true, // per-chapter CDN MP3s, range requests verified 2026-12-07
            supportsCopyToServer = true, // MP3 files through the existing copy flow (K4 verifies)
            licenseNote = "knigavuhe.org (Книга в Ухе); personal use, minimal " +
                "request volume, no content redistribution.",
        )
        BookSource.YANDEX_BOOKS -> SourceCapabilities(
            source = source,
            supportsLanguageFilter = false, // ru-first catalogue (Y0 corpus)
            supportsSeries = true, // native series_list with position labels (strongest series data)
            // Y0.5/Y0.11 evidence: the author route returns TEXT editions, the
            // narrator route returns empty, series endpoints carry no item
            // lists - declared honestly, never aspirationally (plan Y1.7).
            supportsAuthorBrowse = false,
            supportsNarratorBrowse = false,
            supportsGenreBrowse = false, // showcase queries unresolved (Y0 items 4/8)
            supportsEntitySearch = false, // entity pages lack audiobook listings (Y0.5/Y0.11)
            // Fully-available chapters only for the current session; partial
            // chapters are stream-only (plan R3), entitled = all chapters (Y2).
            supportsDownload = true,
            supportsCopyToServer = true, // entitled-only runtime gate (decision 6.3, design 7; Y2.4)
            licenseNote = "Яндекс Книги (books.yandex.ru); the user's own " +
                "account, entitlements respected, personal use, no content " +
                "redistribution.",
        )
        BookSource.LITRES -> SourceCapabilities(
            source = source,
            // LI0 corpus: language_code is ru on every sampled book - the
            // catalogue is ru-first; per-book language still normalises.
            supportsLanguageFilter = false,
            // Series name/position are display-only (design 6: seriesId is
            // not mapped - a dead link until a verified listing lands).
            supportsSeries = false,
            supportsAuthorBrowse = false,
            supportsNarratorBrowse = false,
            supportsGenreBrowse = false,
            supportsEntitySearch = false,
            // Downloads and copy exist only for currently-entitled books -
            // the runtime gates live in LitresEntitlement/LitresPlayback
            // (the static flag alone enforces nothing).
            supportsDownload = true,
            supportsCopyToServer = true,
            licenseNote = "Litres (litres.ru): commercial store; personal " +
                "use, entitlements respected at every load, no redistribution.",
        )
        BookSource.LIBRO_FM -> SourceCapabilities(
            source = source,
            // Search cards carry no language; only details does (L0 corpus) -
            // per-book detail fetches for filtering are request-volume hostile.
            supportsLanguageFilter = false,
            // series/series_num exist on the details payload but there is no
            // series-browse endpoint - the data feeds display, not browse.
            supportsSeries = false,
            supportsAuthorBrowse = false,
            supportsNarratorBrowse = false,
            // Curated playlists (explore/playlists/{id}) exist, but the
            // label->playlist mapping is unpinned (design 8/10) - deferred,
            // declared honestly until the mapping lands fixture-tested.
            supportsGenreBrowse = false,
            supportsEntitySearch = false,
            // Whole-book ZIP download for owned books (no streaming URLs).
            supportsDownload = true,
            // Owned+downloaded books only, runtime-gated at four layers
            // (design 2.3/7) - the static flag alone enforces nothing.
            supportsCopyToServer = true,
            licenseNote = "libro.fm; commercial DRM-free store. Personal use, " +
                "entitlements respected, no redistribution; audio is DRM-free " +
                "by the store's own design.",
        )
        BookSource.INTERNET_ARCHIVE -> SourceCapabilities(
            source = source,
            // Server-side language filter (IA indexes ISO 639-2).
            supportsLanguageFilter = true,
            supportsSeries = false,
            supportsAuthorBrowse = false,
            supportsNarratorBrowse = false,
            supportsGenreBrowse = false,
            supportsEntitySearch = false,
            supportsDownload = true,
            // The manifest approves all collections (owner decision 2026-12-06);
            // the LibriVox subset remains the documented public-domain entry.
            supportsCopyToServer = true,
            licenseNote = "Internet Archive items are user uploads; rights are " +
                "unverified outside the documented LibriVox public-domain subset. " +
                "See the eligibility manifest for evidence and scope.",
        )
        BookSource.YOUTUBE -> SourceCapabilities(
            source = source,
            // StreamInfo language/audioLocale fields are often null and YouTube search
            // `hl` is a UI locale, not a strict language filter — never simulated.
            supportsLanguageFilter = false,
            supportsSeries = false,
            supportsAuthorBrowse = false, // uploader channel != author browse
            supportsNarratorBrowse = false,
            supportsGenreBrowse = false,
            supportsEntitySearch = false,
            supportsDownload = true, // progressive M4A only; runtime gate in DetailAudio/DownloadRepositoryImpl
            // Static capability only: runtime gate is youtubeCopyToServerEnabled
            // (default OFF) in BookDetailViewModel.copyAllowed and AbsCopyWorker.
            supportsCopyToServer = true,
            licenseNote = "YouTube (youtube.com): personal use subject to YouTube Terms; " +
                "uploader rights vary by video, anonymous streaming via NewPipeExtractor, no redistribution.",
        )
    }
}