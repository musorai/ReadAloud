// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Audible anonymous catalog DTOs, decoded from the live shape pinned 2026-12-13
 * (`response_groups=product_attrs,contributors,media,rating`; capability
 * matrix in ../readaloud-internal-docs/PROVIDER_CAPABILITY_MATRIX.md). Every
 * field is optional except the ASIN: an absent field is unavailable data,
 * never a guess.
 */
@Serializable
data class AudibleSearchResponseDto(
    val products: List<AudibleProductDto> = emptyList(),
    @SerialName("total_results") val totalResults: Int? = null,
)

@Serializable
data class AudibleProductDto(
    val asin: String,
    val title: String? = null,
    val series: List<AudibleSeriesDto>? = null,
    val subtitle: String? = null,
    val authors: List<AudibleContributorDto> = emptyList(),
    val narrators: List<AudibleNarratorDto> = emptyList(),
    @SerialName("product_images") val productImages: Map<String, String>? = null,
    @SerialName("merchandising_summary") val merchandisingSummary: String? = null,
    @SerialName("publisher_name") val publisherName: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("runtime_length_min") val runtimeLengthMin: Int? = null,
    @SerialName("format_type") val formatType: String? = null,
    val language: String? = null,
    val rating: AudibleRatingDto? = null,
    @SerialName("is_adult_product") val isAdultProduct: Boolean? = null,
    @SerialName("category_ladders") val categoryLadders: List<AudibleCategoryLadderDto>? = null,
)

@Serializable
data class AudibleCategoryLadderDto(
    val ladder: List<AudibleCategoryNodeDto> = emptyList(),
)

@Serializable
data class AudibleCategoryNodeDto(
    val id: String? = null,
    val name: String? = null,
)

@Serializable
data class AudibleContributorDto(
    val asin: String? = null,
    val name: String,
)

@Serializable
data class AudibleNarratorDto(
    val name: String,
)

@Serializable
data class AudibleRatingDto(
    @SerialName("overall_distribution") val overallDistribution: AudibleDistributionDto? = null,
    @SerialName("performance_distribution") val performanceDistribution: AudibleDistributionDto? = null,
    @SerialName("story_distribution") val storyDistribution: AudibleDistributionDto? = null,
)

@Serializable
data class AudibleDistributionDto(
    @SerialName("average_rating") val averageRating: Double? = null,
    @SerialName("num_ratings") val numRatings: Int? = null,
)

@Serializable
data class AudibleSeriesDto(val asin: String? = null, val title: String? = null, val sequence: String? = null)

@Serializable
data class AudibleSeriesResponse(val product: AudibleSeriesProduct)

@Serializable
data class AudibleSeriesProduct(val asin: String, val relationships: List<AudibleRelation> = emptyList())

@Serializable
data class AudibleRelation(
    val asin: String? = null,
    @SerialName("relationship_to_product") val direction: String? = null,
    @SerialName("relationship_type") val type: String? = null,
    val sort: String? = null,
)
