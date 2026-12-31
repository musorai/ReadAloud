// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

/**
 * A single audiobook, unified across sources. IDs are only unique within a source,
 * so every query and cache key must carry [source] alongside [id].
 *
 * [Serializable] because search results are cached to Room as JSON (Task 2.3).
 */
@Serializable
enum class BookSource {
    LIBRIVOX,
    AKNINGA,
    // Named ABS_SERVER (not AUDIOBOOKSHELF): the Kotlin toolchain mis-resolves the
    // literal member name on this @Serializable enum; the short name compiles.
    // User-facing name stays "Audiobookshelf".
    ABS_SERVER,
    // Internet Archive curated collections (the multilingual backbone; the
    // LibriVox API has no server-side language filter). Eligibility-gated by the
    // manifest, not an unrestricted Archive browser.
    INTERNET_ARCHIVE,
    // Knigavuhe (Книга в Ухе): Russian-language provider, OPT-IN only - it
    // joins discovery exclusively when explicitly listed in enabledSources
    // (the ABS configured-gate is the same pattern; never part of the
    // empty-list default). Appended last: entry order drives firstEnabled,
    // fan-out order and the round-robin merge position.
    KNIGAVUHE,
    // Яндекс Книги (books.yandex.ru, ex-Bookmate): Russian-language commercial
    // subscription source, OPT-IN only (the KNIGAVUHE pattern). Tiered
    // entitlement (Yandex provider design 2/3): anonymous discovery + the
    // service's own free listening windows inline; full playback for
    // entitled (signed-in) users. Appended after KNIGAVUHE: entry order
    // drives firstEnabled, fan-out order and the round-robin merge position.
    YANDEX_BOOKS,
    // libro.fm (LIBROFM_PROVIDER_DESIGN 4): US commercial DRM-free store,
    // OPT-IN only (the KNIGAVUHE/YANDEX pattern - never part of the
    // empty-list default). Tiered entitlement: anonymous discovery + the
    // store's own anonymous sample inline; owned books download first
    // (ZIP parts, no streaming URLs) and play from local files. Appended
    // after YANDEX_BOOKS: entry order drives firstEnabled, fan-out order
    // and the round-robin merge position.
    LIBRO_FM,
    // Litres (litres.ru, ЛИТРЕС): Russian commercial audiobook store,
    // OPT-IN only (the KNIGAVUHE/YANDEX/LIBRO_FM pattern - never part of
    // the empty-list default). Tiered entitlement (LITRES_PROVIDER_DESIGN
    // 2/3): anonymous discovery over the foundation JSON API + the store's
    // own trial fragment as an ephemeral preview; entitled (purchased or
    // active-subscription) chapter streaming/downloads behind session
    // cookies. Appended after LIBRO_FM: entry order drives firstEnabled,
    // fan-out order and the round-robin merge position.
    LITRES,
    // YouTube audiobook source (anonymous NewPipeExtractor extraction, OPT-IN only):
    // one video = one Book (offset timestamp chapters), one playlist = one Book
    // with chapters. Progressive M4A streaming + on-device downloads; ABS copy
    // only behind its separate opt-in setting. Appended last per source contract.
    YOUTUBE,
    ;

    companion object {
        /** Exact persisted-name decoding; an unknown value is not another provider. */
        fun fromStoredOrNull(value: String): BookSource? = entries.firstOrNull { it.name == value }

        /**
         * Legacy compatibility for callers that still require a non-null value.
         * Persistence boundaries must use [fromStoredOrNull] and skip unknown rows.
         */
        @Deprecated("Use fromStoredOrNull and handle an unknown stored source explicitly")
        fun fromStored(value: String): BookSource = fromStoredOrNull(value) ?: LIBRIVOX
    }
}

/**
 * Phase 0 privacy boundary for the existing nine providers. ABS contains the
 * user's private library; all other current providers are public catalogues.
 * Phase 1A replaces this bounded helper with its instance-aware policy.
 */
fun BookSource.isPrivateSource(): Boolean = this == BookSource.ABS_SERVER

/** Private metadata may leave its source only after explicit per-book consent. */
fun BookSource.allowsExternalLookup(explicitConsent: Boolean): Boolean =
    !isPrivateSource() || explicitConsent

/**
 * A stable, length-delimited account partition for the existing providers.
 * Public catalogues share `public`; ABS requires a URL and username and returns
 * null when either is absent. This key contains no secrets; callers may digest
 * it before persistence. Trailing URL slashes and surrounding whitespace do
 * not create another account, while case remains significant.
 */
fun BookSource.normalizedAccountKey(serverUrl: String, username: String, libraryId: String): String? {
    if (!isPrivateSource()) return "public"
    val normalizedUrl = serverUrl.trim().trimEnd('/')
    val normalizedUsername = username.trim()
    if (normalizedUrl.isEmpty() || normalizedUsername.isEmpty()) return null
    return listOf(normalizedUrl, normalizedUsername, libraryId.trim())
        .joinToString("") { "${it.length}:$it" }
}

@Serializable
data class Book(
    val id: String,
    val source: BookSource,
    val title: String,
    val author: String,
    val genre: String? = null,
    val description: String? = null,
    val coverUrl: String? = null,
    val durationMs: Long? = null,
    /** Source page URL (akniga slug page); used to re-fetch metadata and as Referer. */
    val url: String? = null,

    // --- Phase 10 discovery extensions. All defaulted so old cached search JSON
    // (search_cache.results_json) and pre-extension BookEntity rows keep parsing.
    // See DESIGN.md "Domain model extensions". ---

    /** Normalised language tag (e.g. "de"); null means unknown. */
    val language: String? = null,
    /** The source's own language representation ("German", "deu"); server-side
     *  filters must use this native value, client-side filtering uses [language]. */
    val languageNative: String? = null,
    val narrator: String? = null,
    val narrationType: NarrationType = NarrationType.UNKNOWN,
    /** Full genre list; [genre] above is kept as the primary for backward
     *  compatibility. Genre following and the favourite-genres shelf need all. */
    val genres: List<String> = emptyList(),
    /** Series label preserved as the provider gives it; never coerced to an int. */
    val seriesName: String? = null,
    /** Provider series identity (e.g. the ABS series id) when the source exposes one. */
    val seriesId: String? = null,
    val seriesPosition: String? = null,
    /** Original literary publication year (distinct from recording/catalogue dates). */
    val publishedYear: Int? = null,
    /** The store's own DRM flag when the source publishes it (Litres carries
     *  `is_drm` on search cards, LI0 1/30): true = no inline audio anywhere
     *  (card + link-out only). Null = the source does not publish it or it
     *  was not captured - NEVER proof of non-DRM (design 3, review finding 11). */
    val requiresDrm: Boolean? = null,
    /** Recording release date, epoch millis, when known. */
    val releaseDate: Long? = null,
    /** Provider catalogue addition date, epoch millis. */
    val addedAt: Long? = null,
    /** Stable first-observed / personal-library addition date. Unlike BookEntity
     *  cachedAt (refreshed on re-cache) this is never overwritten once set. */
    val firstSeenAt: Long? = null,
    /** Stable work identity (Open Library work key / Wikidata QID) when known;
     *  only opt-in enrichment supplies it, so cross-source dedup is best-effort
     *  without it and never merges on title/author. */
    val workKey: String? = null,

    // --- Social proof (detail-page attribution card, plan R-review): all
    // nullable, source-dependent, never persisted to Room (the detail fetch
    // refreshes them; cached reads just hide the rows). ---

    /** Star rating when the source publishes one (akniga/Knigavuhe sites, ABS
     *  server). Yandex has no rating by design (Y0-verified) - null there. */
    val rating: Double? = null,
    /** Number of ratings behind [rating], when the source exposes it. */
    val ratingCount: Int? = null,
    /** Listener/reader count (Yandex: listeners_count). */
    val listenersCount: Long? = null,
    /** Review/impression count (Yandex: impressions_count). */
    val reviewCount: Long? = null,
    /** Local catalogue metadata alone cannot establish live listening access. */
    val offlineMetadata: Boolean = false,
)

/**
 * [startOffsetMs] is the chapter's BOOK-ABSOLUTE start within the book
 * (0 for one-file-per-chapter sources; non-zero when chapters share one audio
 * file — ABS tracks, akniga's offset chapters). Players seek/clip to this
 * offset when starting the chapter. A 0 offset on a NON-FIRST chapter means
 * UNKNOWN (no known durations before it — ABS mapper/reporter convention,
 * F3.7); a duration past it is unknown too.
 */
data class Chapter(
    val id: String,
    val bookId: String,
    val bookSource: BookSource,
    val position: Int,
    val title: String,
    val audioUrl: String,
    val durationMs: Long? = null,
    val startOffsetMs: Long = 0,
    /**
     * Entitlement boundary (Yandex provider design 6/7, plan R2): a locked
     * chapter exists in the source's track list but its audio is outside the
     * current session's entitlement (anonymous free window exhausted). Locked
     * rows render the lock affordance and are NEVER playable, enqueueable for
     * download, or copy-eligible; the player queue stops before them.
     */
    val locked: Boolean = false,
    /**
     * The source's full track duration when [durationMs] is a capped preview
     * (`partial-available` tracks): the lock/paywall UI shows the real length.
     * Null when [durationMs] is already the full duration.
     */
    val fullDurationMs: Long? = null,
    /**
     * Local file of a downloaded chapter (review remediation plan F2.1):
     * network mappers leave it null; the download worker writes it to the
     * chapter row and `getBookDetails` returns it back through the BookCache
     * read-back (F1.3). The player prefers it over [audioUrl] when the file
     * exists.
     */
    val localPath: String? = null,
)

data class BookDetails(
    val book: Book,
    val chapters: List<Chapter>,
    /**
     * True when the details came from the local cache rather than the source
     * (review remediation plan F2.2: the router's offline / failure fallback).
     * Detail and player surfaces may hint at it; playback treats a cached
     * chapter list like a fresh one because downloaded chapters carry their
     * [Chapter.localPath].
     */
    val fromCache: Boolean = false,

    // --- libro.fm entitlement/detail extensions (LIBROFM provider design 6,
    // defaulted so every other source keeps constructing BookDetails
    // unchanged; never Room-persisted - recomputed per detail load) ---

    /** The store's anonymous sample (S3/CloudFront, Range-verified). Null
     *  when the title has none (L0: 1/30 corpus) or the payload lacked it. */
    val sampleUrl: String? = null,
    /** Libro.fm ownership confirmed by the library and manifest on this detail load. */
    val owned: Boolean? = null,
    val forSale: Boolean? = null,
    /** Policy: true = no inline audio at all, card + link-out only (design 3;
     *  never observed true in the wild, L0 0/30 - defensive). */
    val requiresDrm: Boolean? = null,
    /** Formatted USD price from purchase_info.price; the buy row renders it
     *  and deep-links out - the app never transacts. */
    val priceText: String? = null,
    /** Merchandising rank line, e.g. "Ranked #16 in Science Fiction"
     *  (best_genre_rank/bestseller_rank). Null when absent. */
    val rankText: String? = null,
    /** Bookseller reviews (recommendations[]): 0..5 observed per title
     *  (investigation 1.5). HTML stripped in the mapper. */
    val reviews: List<SourceReview> = emptyList(),
    /** The store's track list changed since this book was downloaded
     *  (derived per detail load, design 3) - "re-download recommended". */
    val tracksStale: Boolean = false,
    /** Chapter count carrier for unowned books (design 2.6): the manifest is
     *  401-gated, so the count comes from details, never chapters.size
     *  (which is 0 pre-download). */
    val trackCount: Int? = null,
    /** Download size estimate = sum(manifest parts[].size_bytes) - the
     *  download-to-play row and the free-space pre-check input (design 7). */
    val downloadSizeBytes: Long? = null,

    // --- Litres entitlement extensions (LITRES_PROVIDER_DESIGN 6, rev 2;
    // defaulted so every other source keeps constructing BookDetails
    // unchanged; never Room-persisted - recomputed per detail load) ---
    /** Purchased or active subscription, non-DRM, live session (the full
     *  audio gate; null: not a Litres detail load). */
    val litresEntitled: Boolean? = null,
    /** The store's own anonymous fragment (`get_mp3_trial`) when one exists. */
    val trialUrl: String? = null,
    /** The DRM policy boundary: no inline audio at all (design 3). */
    val litresIsDrm: Boolean? = null,
    /** A stale session on an entitled flow -> the re-login row, distinct
     *  from unentitled (design 3; review finding 4). */
    val litresSessionExpired: Boolean? = null,
    /** `availability == 1`: gates the buy row honestly (design 6). */
    val litresForSale: Boolean? = null,
)

/**
 * A bookseller review (libro.fm `recommendations[]`; investigation 1.5).
 * Editorial content from independent bookstores - not user-generated reviews.
 * Source-agnostic name: other stores may carry the same shape later.
 */
data class SourceReview(
    val reviewer: String,
    val org: String?,
    val orgLogoUrl: String?,
    /** Review text, inline HTML stripped by the mapper. */
    val text: String,
    // --- Litres customer-review extensions (LITRES_PROVIDER_DESIGN 3,
    // decision 2.4; defaulted so other sources construct unchanged) ---
    /** The reviewer's own star rating (item_rating, 1-5). */
    val rating: Int? = null,
    /** Helpful-vote count (likes_count). */
    val likesCount: Int? = null,
    /** Creation timestamp (epoch millis). */
    val createdAt: Long? = null,
    /** Avatar URL (absolutised by the mapper). */
    val avatarUrl: String? = null,
)

/**
 * [genre] when set triggers a genre browse query (verified-working genre names only -
 * see plan Phase 2). When null, [query] is a text search (title/author prefix merge).
 */
/**
 * Internet Archive audio-type preference (owner decision 2026-12-06).
 *
 * IA's metadata classifies audio only approximately: podcasts carry a
 * reliable subject marker, audiobooks are identifiable through known
 * collections or self-tagging, and most items carry no marker at all.
 * [AUDIOBOOKS] is therefore a ranking preference, not a hard filter:
 * tagged audiobooks come first, untagged audio follows.
 */
enum class IaAudioType {
    ALL,
    AUDIOBOOKS,
    PODCASTS,
    ;

    companion object {
        fun fromStored(value: String?): IaAudioType =
            entries.firstOrNull { it.name == value } ?: ALL
    }
}

data class SearchQuery(
    val query: String,
    val source: BookSource,
    val genre: String? = null,
    val page: Int = 0,
    val pageSize: Int = 20,
    /** IA only; other sources ignore it. */
    val audioType: IaAudioType = IaAudioType.ALL,
    /**
     * Language facet override (unified catalogue design 5.3): null = the
     * source default (preferred listening languages); empty = all languages;
     * non-empty = these normalised tags. IA enforces natively (639-2); other
     * sources post-filter locally where their metadata is reliable.
     */
    val languageOverride: List<String>? = null,
    /**
     * Wall-clock deadline for candidate validation (review remediation M13):
     * the federation sets ONE deadline across every genre a query selects, so
     * Knigavuhe's shared budget cannot multiply per genre. Null (the default)
     * = the source applies its own per-call budget. Other sources ignore it.
     */
    val deadlineAt: Long? = null,
    /** Private lookups never share a query cache with normal Discover searches. */
    val useQueryCache: Boolean = true,
)