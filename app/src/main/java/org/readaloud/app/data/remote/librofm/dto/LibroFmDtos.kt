// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.librofm.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * DTOs for the libro.fm app API - LIBROFM provider design 5-6.
 *
 * Shapes are pinned by the L0 fixtures (`app/src/test/fixtures/librofm/`);
 * the shared Json provider ignores unknown fields, so catalogue/API drift
 * degrades gracefully (design 13). Observed payload facts encoded here:
 * - Search wraps results: `{"user_info": ..., "audiobook_collection":
 *   {"audiobooks": [...], "page": 1, "total_pages": N}}`; the observed page
 *   size is 24 (L0 pagination probe).
 * - Details wrap: `{"user_info": ..., "data": {"audiobook": {...},
 *   "sample_url": ..., "playlists": [...], "related_audiobooks": [...],
 *   "purchase_info": {...}, "gift_info": ...}}`.
 * - `isbn` is a numeric field on cards AND details (13 digits - Long).
 * - Ratings do NOT exist anywhere in the payloads (L0 full-payload scan) -
 *   the store publishes bookseller reviews (`recommendations[]`) and
 *   merchandising ranks instead (investigation 1.5).
 * - Search cards carry no language / `ai_narrated` / `sample_url` /
 *   `requires_drm` (L0 corpus) - those are details-level facts only.
 */
@Serializable
data class LibroFmSearchResponse(
    @SerialName("user_info") val userInfo: LibroFmUserInfo? = null,
    @SerialName("audiobook_collection") val audiobookCollection: LibroFmAudiobookCollection? = null,
)

@Serializable
data class LibroFmUserInfo(
    @SerialName("signed_in") val signedIn: Boolean? = null,
)

@Serializable
data class LibroFmAudiobookCollection(
    val audiobooks: List<LibroFmSearchCard> = emptyList(),
    val page: Int? = null,
    @SerialName("total_pages") val totalPages: Int? = null,
)

/** A search/browse card: lean (L0) - title, isbn, authors, cover, narrators. */
@Serializable
data class LibroFmSearchCard(
    val title: String,
    val isbn: Long,
    val authors: List<String> = emptyList(),
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("catalog_info") val catalogInfo: LibroFmCatalogInfo? = null,
    @SerialName("audiobook_info") val audiobookInfo: LibroFmCardAudioInfo? = null,
)

@Serializable
data class LibroFmCatalogInfo(
    @SerialName("bookseller_pick") val booksellerPick: Boolean? = null,
    @SerialName("new_release") val newRelease: Boolean? = null,
    @SerialName("coming_soon") val comingSoon: Boolean? = null,
)

@Serializable
data class LibroFmCardAudioInfo(
    val narrators: List<String> = emptyList(),
)

@Serializable
data class LibroFmDetailsResponse(
    @SerialName("user_info") val userInfo: LibroFmUserInfo? = null,
    val data: LibroFmDetailsData? = null,
)

@Serializable
data class LibroFmDetailsData(
    val audiobook: LibroFmAudiobook? = null,
    @SerialName("sample_url") val sampleUrl: String? = null,
    val playlists: List<LibroFmPlaylistRef> = emptyList(),
    @SerialName("related_audiobooks") val relatedAudiobooks: List<LibroFmSearchCard> = emptyList(),
    @SerialName("purchase_info") val purchaseInfo: LibroFmPurchaseInfo? = null,
)

@Serializable
data class LibroFmAudiobook(
    val title: String,
    val isbn: Long,
    val authors: List<String> = emptyList(),
    @SerialName("cover_url") val coverUrl: String? = null,
    val subtitle: String? = null,
    val publisher: String? = null,
    /** ISO-8601 observed ("2007-05-29T00:00:00.000Z") - parsed in the mapper. */
    @SerialName("publication_date") val publicationDate: String? = null,
    /** HTML - stripped in the mapper (design 6). */
    val description: String? = null,
    val genres: List<LibroFmGenre> = emptyList(),
    val series: String? = null,
    @SerialName("series_num") val seriesNum: Int? = null,
    val abridged: Boolean? = null,
    /** Catalogue addition timestamp (observed ISO-8601) - not mapped until
     *  new releases ships (design 6: addedAt deferred). */
    @SerialName("created_at") val createdAt: String? = null,
    /** Bookseller reviews (investigation 1.5): 0..5 observed per title. */
    val recommendations: List<LibroFmReview> = emptyList(),
    @SerialName("audiobook_info") val audiobookInfo: LibroFmDetailsAudioInfo? = null,
)

@Serializable
data class LibroFmReview(
    /** Free text, may contain inline HTML (`<em>` etc.) - stripped in the mapper. */
    val review: String? = null,
    /** Staff first name ("Giovanna"). */
    val reviewer: String? = null,
    /** Bookstore name ("Good Company"). */
    val org: String? = null,
    @SerialName("org_logo_url") val orgLogoUrl: String? = null,
)

@Serializable
data class LibroFmDetailsAudioInfo(
    val narrators: List<String> = emptyList(),
    /** Total duration in SECONDS (design 6: x1000 for durationMs). */
    val duration: Long? = null,
    /** Audio total (L0: ~600 MB scale) - the extraction size estimate. */
    @SerialName("size_bytes") val sizeBytes: Long? = null,
    @SerialName("track_count") val trackCount: Int? = null,
    @SerialName("parts_count") val partsCount: Int? = null,
    /** ISO 639-2 ("eng") - normalised "eng"->"en" via LanguageTags in the mapper. */
    @SerialName("audio_language") val audioLanguage: String? = null,
    @SerialName("audio_language_display") val audioLanguageDisplay: String? = null,
    /** Detail-path only (cards never carry it, L0) - SYNTHETIC narration. */
    @SerialName("ai_narrated") val aiNarrated: Boolean? = null,
    @SerialName("version_num") val versionNum: Int? = null,
    @SerialName("tracks_updated_at") val tracksUpdatedAt: String? = null,
)

@Serializable
data class LibroFmGenre(
    val id: Int? = null,
    val name: String,
    @SerialName("html_name") val htmlName: String? = null,
)

/**
 * The entitlement tier (design 6: recomputed on every detail load, never
 * cached as truth). `requires_drm` was never observed true (L0 corpus) - the
 * defensive link-out-only policy is unit-tested with constructed shapes.
 */
@Serializable
data class LibroFmPurchaseInfo(
    val price: Double? = null,
    @SerialName("for_sale") val forSale: Boolean? = null,
    @SerialName("requires_drm") val requiresDrm: Boolean? = null,
    val owned: Boolean? = null,
    @SerialName("purchase_available") val purchaseAvailable: Boolean? = null,
    @SerialName("credit_restricted") val creditRestricted: Boolean? = null,
    @SerialName("pending_preorder") val pendingPreorder: Boolean? = null,
    /** Merchandising rank (L0: "Ranked #16 in Science Fiction" material). */
    @SerialName("best_genre_rank") val bestGenreRank: LibroFmRank? = null,
    @SerialName("bestseller_rank") val bestsellerRank: Int? = null,
)

@Serializable
data class LibroFmRank(
    val name: String? = null,
    val rank: Int? = null,
)

/** Curated browse collections (design 8: genre browse material, deferred). */
@Serializable
data class LibroFmPlaylistRef(
    val id: Long? = null,
    val name: String? = null,
    @SerialName("html_name") val htmlName: String? = null,
)

// --- owned surface (L2.4; shapes pinned by entitlement_* L0.4 captures) ---

/** The owned library: entries share the details-audiobook shape (L0.4 keys),
 *  so decoding as [LibroFmAudiobook] covers them; `id`/`lead`/`updated_at`
 *  are tolerated-ignored extras. */
@Serializable
data class LibroFmLibraryResponse(
    val audiobooks: List<LibroFmAudiobook> = emptyList(),
    val page: Int? = null,
    @SerialName("total_pages") val totalPages: Int? = null,
)

@Serializable
data class LibroFmManifestResponse(
    val isbn: Long? = null,
    /** Top-level ISO-8601; L0.4 observed TTL ~45 min - re-fetch per job. */
    @SerialName("expires_at") val expiresAt: String? = null,
    val parts: List<LibroFmManifestPart> = emptyList(),
    val tracks: List<LibroFmManifestTrack> = emptyList(),
)

@Serializable
data class LibroFmManifestPart(
    val url: String,
    @SerialName("size_bytes") val sizeBytes: Long? = null,
)

/** L0.4: `length_msec` AND `length_sec` are present at v10 - durations come
 *  free (no M4B parsing). `number` is 1-based and unique per book. */
@Serializable
data class LibroFmManifestTrack(
    val number: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("length_msec") val lengthMsec: Long? = null,
    @SerialName("length_sec") val lengthSec: Long? = null,
)
