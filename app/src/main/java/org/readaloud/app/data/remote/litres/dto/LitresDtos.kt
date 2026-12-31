// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.litres.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Litres foundation-API DTOs (LITRES_PROVIDER_DESIGN 5/6, plan LI1.4),
 * pinned to the LI0 fixtures. Every list/optional field tolerates additive
 * drift: the store's own docs treat payloads as extensible, so unknown
 * fields are ignored (the Json instance in DI) and missing optional fields
 * default. `@SerialName` snake_case throughout (the Y4 R8-keep precedent
 * applies - keep rules in app/proguard-rules.pro).
 */

@Serializable
data class LitresEnvelope(
    val status: Int? = null,
    val error: LitresError? = null,
    val payload: LitresPayload? = null,
)

@Serializable
data class LitresError(
    val type: String? = null,
    val title: String? = null,
)

@Serializable
data class LitresPayload(
    val data: kotlinx.serialization.json.JsonElement? = null,
    val pagination: LitresPagination? = null,
)

/** Search pagination: relative paths (the `/api` prefix aliases `/foundation/api`). */
@Serializable
data class LitresPagination(
    @SerialName("next_page") val nextPage: String? = null,
    @SerialName("previous_page") val previousPage: String? = null,
)

@Serializable
data class LitresSearchPage(
    val data: List<LitresArt> = emptyList(),
    val pagination: LitresPagination? = null,
)

/** One art entry - a search card or (embedded alone) a detail payload. */
@Serializable
data class LitresArt(
    val id: Long,
    val uuid: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    val url: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    /** 1 = audiobook; 0 = text edition (the search filter is client-side). */
    @SerialName("art_type") val artType: Int? = null,
    @SerialName("is_free") val isFree: Boolean? = null,
    @SerialName("is_drm") val isDrm: Boolean? = null,
    val availability: Int? = null,
    @SerialName("preview_file_id") val previewFileId: Long? = null,
    @SerialName("is_available_with_subscription") val availableWithSubscription: Boolean? = null,
    @SerialName("is_abonement_art") val abonementArt: Boolean? = null,
    @SerialName("my_art_status") val myArtStatus: Int? = null,
    @SerialName("purchased_at") val purchasedAt: String? = null,
    @SerialName("language_code") val languageCode: String? = null,
    val prices: LitresPrices? = null,
    val rating: LitresRating? = null,
    @SerialName("reviews_count") val reviewsCount: Long? = null,
    val persons: List<LitresPerson> = emptyList(),
    val series: List<LitresSeries> = emptyList(),
    val genres: List<LitresGenre> = emptyList(),
    @SerialName("html_annotation") val htmlAnnotation: String? = null,
    @SerialName("date_written_at") val dateWrittenAt: String? = null,
    @SerialName("last_released_at") val lastReleasedAt: String? = null,
    @SerialName("available_from") val availableFrom: String? = null,
    @SerialName("additional_info") val additionalInfo: LitresAdditionalInfo? = null,
    val isbn: String? = null,
    @SerialName("min_age") val minAge: Int? = null,
)

@Serializable
data class LitresPrices(
    @SerialName("final_price") val finalPrice: Double? = null,
    val currency: String? = null,
)

@Serializable
data class LitresRating(
    @SerialName("rated_avg") val ratedAvg: Double? = null,
    @SerialName("rated_total_count") val ratedTotalCount: Int? = null,
)

@Serializable
data class LitresPerson(
    val id: Long? = null,
    @SerialName("full_name") val fullName: String? = null,
    val role: String? = null,
    val url: String? = null,
)

@Serializable
data class LitresSeries(
    val id: Long? = null,
    val name: String? = null,
    @SerialName("arts_count") val artsCount: Int? = null,
    @SerialName("art_order") val artOrder: Int? = null,
    val url: String? = null,
)

@Serializable
data class LitresGenre(
    val id: Long? = null,
    val name: String? = null,
    @SerialName("is_main") val isMain: Boolean? = null,
    val url: String? = null,
)

@Serializable
data class LitresAdditionalInfo(
    @SerialName("current_pages_or_seconds") val currentPagesOrSeconds: Long? = null,
)

/** `files/grouped`: chapter groups by quality tier (design 5/6). */
@Serializable
data class LitresFilesGrouped(
    val data: List<LitresFileGroup> = emptyList(),
)

@Serializable
data class LitresFileGroup(
    @SerialName("file_type") val fileType: String? = null,
    val files: List<LitresFile> = emptyList(),
)

@Serializable
data class LitresFile(
    val id: Long,
    val filename: String? = null,
    val size: Long? = null,
    val seconds: Long? = null,
    val mime: String? = null,
)

@Serializable
data class LitresReviewsPage(
    val data: List<LitresReview> = emptyList(),
    val pagination: LitresPagination? = null,
)

@Serializable
data class LitresReview(
    val id: Long,
    val text: String? = null,
    @SerialName("item_rating") val itemRating: Int? = null,
    @SerialName("likes_count") val likesCount: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("user_display_name") val userDisplayName: String? = null,
    @SerialName("user_avatar_url") val userAvatarUrl: String? = null,
    @SerialName("is_removed_by_moderator") val isRemovedByModerator: Boolean? = null,
    @SerialName("replies_count") val repliesCount: Int? = null,
)
