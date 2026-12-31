// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.remote.audible

import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.data.remote.audible.dto.AudibleProductDto

/**
 * The one Audible DTO -> listing mapping shared by the search adapter and the
 * chart adapter (capability matrix AUDIBLE rows): a listing without a title
 * drops out, ratings map only when published (num_ratings-backed), price is
 * never invented (price response groups unverified anonymously).
 */
internal object AudibleListingMapper {

    fun toListing(dto: AudibleProductDto, provider: ExternalProviderId, storefront: String): ExternalListing? {
        val asin = dto.asin.trim()
        if (asin.isEmpty()) return null
        val title = dto.title?.trim().orEmpty()
        if (title.isEmpty()) return null
        val overall = dto.rating?.overallDistribution
        val audRating = overall?.averageRating?.let { score ->
            AttributedRating(
                provider = "Audible",
                score = score,
                scale = 5.0,
                voteCount = overall.numRatings,
                scope = RatingScope.RECORDING,
                dimension = "overall",
            ).takeIf(AttributedRating::isPublished)
        }
        return ExternalListing(
            provider = provider,
            storefront = storefront,
            listingId = asin,
            title = title,
            author = dto.authors.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name },
            narrator = dto.narrators.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.name },
            coverUrl = dto.productImages?.largestCover(),
            detailUrl = detailUrl(asin, storefront),
            price = null, // price response group unverified anonymously — never invented
            currency = null,
            rating = audRating,
            releaseDate = dto.releaseDate?.let {
                try { java.time.LocalDate.parse(it) } catch (_: java.time.format.DateTimeParseException) { null }
            },
            language = dto.language?.normalizedLanguageTag(),
            series = dto.series.orEmpty().mapNotNull { series ->
                val id = series.asin?.takeIf { it.matches(Regex("[A-Z0-9]{10}")) } ?: return@mapNotNull null
                val name = series.title?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                org.readaloud.app.domain.model.ListingSeries(id, name, series.sequence?.trim()?.ifEmpty { null })
            }.distinctBy { it.id },
            summary = dto.merchandisingSummary?.trim()?.takeIf { it.isNotEmpty() },
            genres = dto.categoryLadders.orEmpty()
                .flatMap { ladder -> ladder.ladder.mapNotNull { node -> node.name?.trim()?.takeIf(String::isNotEmpty) } }
                .distinct(),
        )
    }

    private fun Map<String, String>.largestCover(): String? =
        entries.filter { it.key.toIntOrNull() != null }
            .maxByOrNull { it.key.toInt() }
            ?.value
            ?.takeIf { it.startsWith("https://") }

    private fun detailUrl(asin: String, storefront: String): String =
        if (storefront == "GB") "https://www.audible.co.uk/pd/$asin"
        else "https://www.audible.com/pd/$asin"

    private fun String.normalizedLanguageTag(): String = when (trim().lowercase()) {
        "english" -> "en"
        "german" -> "de"
        "french" -> "fr"
        "spanish" -> "es"
        "italian" -> "it"
        "russian" -> "ru"
        else -> trim().lowercase()
    }
}
