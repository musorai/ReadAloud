// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import java.math.BigDecimal
import java.math.RoundingMode

val ALLOWED_RATING_PROVIDER_IDS: Set<String> = setOf(
    ExternalProviderId.AUDIBLE.name,
    ExternalProviderId.APPLE_BOOKS.name,
    BookSource.LITRES.name,
    BookSource.KNIGAVUHE.name,
    BookSource.AKNINGA.name,
)

const val RANK_SNAPSHOT_DEFAULT: Int = 10
const val RANK_POOL: Int = 20
const val RANK_DETAIL: Int = 30

data class SourceRatingEntry(
    val providerId: String,
    val storefront: String,
    val label: String,
    val rating: AttributedRating,
    val title: String = "",
    val author: String? = null,
    val language: String? = null,
    val source: BookSource? = null,
    val workKey: String? = null,
    val detailUrl: String? = null,
    val narrator: String? = null,
    val listingId: String? = null,
    val observedAtEpochMs: Long = 0L,
    val rankFreshness: Int = RANK_SNAPSHOT_DEFAULT,
) {
    fun isPublished(): Boolean = providerId in ALLOWED_RATING_PROVIDER_IDS && rating.isPublished()
}

data class RatingMatchTarget(
    val title: String,
    val author: String?,
    val narrator: String?,
    val language: String?,
    val source: BookSource?,
    val workKey: String?,
    val storefront: String? = null,
    val providerId: String? = null,
    val listingId: String? = null,
)

data class CombinedRatingGroup(
    val scope: RatingScope,
    val score: Double,
    val rawMean: Double?,
    val votes: Int?,
    val mode: Mode,
    val contributors: List<SourceRatingEntry>,
    val weightedSourceCount: Int,
) {
    enum class Mode { SINGLE, SCORE_ONLY, WEIGHTED }
}

data class ResolvedCardRating(
    val group: CombinedRatingGroup,
    val isCombined: Boolean = group.weightedSourceCount >= 2,
) {
    val contributors: List<SourceRatingEntry> get() = group.contributors
    val scope: RatingScope get() = group.scope
    val display: AttributedRating
        get() = AttributedRating(
            provider = group.contributors.first().label,
            score = group.score,
            scale = 5.0,
            voteCount = group.votes,
            scope = group.scope,
        )
}

fun defaultProviderBrandLabel(providerId: String, storefront: String): String = when (providerId) {
    ExternalProviderId.AUDIBLE.name -> "Audible $storefront"
    ExternalProviderId.APPLE_BOOKS.name -> "Apple Books $storefront"
    BookSource.LITRES.name -> "Litres"
    BookSource.KNIGAVUHE.name -> "Knigavuhe"
    BookSource.AKNINGA.name -> "akniga"
    ExternalProviderId.GOODREADS.name -> "Goodreads"
    else -> providerId
}

fun resolveExternalMarketCode(discoveryStorefront: String, deviceCountry: String): String {
    val resolved = Storefronts.resolve(discoveryStorefront, deviceCountry).code.uppercase()
    return if (resolved == "GB") "GB" else "US"
}

internal fun normalizeUsGb(code: String): String = if (code.uppercase() == "GB") "GB" else "US"

/**
 * Keeps one published observation per provider and storefront. Storefront preference
 * is applied within each provider before freshness, so a fresher other-market row
 * cannot displace a row from the requested market.
 */
internal fun dedupeSourceEntries(
    entries: List<SourceRatingEntry>,
    preferredStorefront: String? = null,
    whitelistOnly: Boolean = true,
): List<SourceRatingEntry> {
    val published = entries.filter { entry ->
        entry.rating.isPublished() && (!whitelistOnly || entry.isPublished())
    }
    return published
        .groupBy { it.providerId }
        .flatMap { (_, providerEntries) ->
            if (preferredStorefront != null && providerEntries.any { it.storefront == preferredStorefront }) {
                providerEntries.filter { it.storefront == preferredStorefront }
            } else {
                providerEntries
            }
        }
        .sortedWith(
            compareBy<SourceRatingEntry>({ it.providerId }, { it.storefront })
                .thenByDescending { it.rankFreshness }
                .thenByDescending { it.observedAtEpochMs }
                .thenByDescending { it.rating.voteCount ?: 0 }
                .thenBy { it.listingId.orEmpty() },
        )
        .distinctBy { it.providerId to it.storefront }
}

/** Resolves the recording group first, then the work group, without mixing scopes. */
fun combineSourceRatings(
    rawEntries: List<SourceRatingEntry>,
    preferredStorefront: String? = null,
): CombinedRatingGroup? {
    val entries = dedupeSourceEntries(
        rawEntries,
        preferredStorefront = preferredStorefront,
        whitelistOnly = true,
    )
    return buildScopeGroup(entries.filter { it.rating.scope == RatingScope.RECORDING }, RatingScope.RECORDING)
        ?: buildScopeGroup(entries.filter { it.rating.scope == RatingScope.WORK }, RatingScope.WORK)
}

fun combineScopeGroup(
    scopeEntries: List<SourceRatingEntry>,
    scope: RatingScope,
    preferredStorefront: String? = null,
): CombinedRatingGroup? {
    val entries = dedupeSourceEntries(
        scopeEntries.filter { it.rating.scope == scope },
        preferredStorefront = preferredStorefront,
        whitelistOnly = true,
    )
    return buildScopeGroup(entries, scope)
}

private fun buildScopeGroup(
    entries: List<SourceRatingEntry>,
    scope: RatingScope,
): CombinedRatingGroup? {
    if (entries.isEmpty()) return null
    val weighted = entries.filter { (it.rating.voteCount ?: 0) > 0 }

    if (weighted.isEmpty()) {
        if (entries.size > 1) return null
        return CombinedRatingGroup(
            scope = scope,
            score = roundHalfUp2(entries.single().rating.score5()),
            rawMean = null,
            votes = null,
            mode = CombinedRatingGroup.Mode.SCORE_ONLY,
            contributors = entries,
            weightedSourceCount = 0,
        )
    }

    if (weighted.size == 1) {
        val single = weighted.single()
        return CombinedRatingGroup(
            scope = scope,
            score = roundHalfUp2(single.rating.score5()),
            rawMean = null,
            votes = single.rating.voteCount,
            mode = if (entries.size == 1) {
                CombinedRatingGroup.Mode.SINGLE
            } else {
                CombinedRatingGroup.Mode.WEIGHTED
            },
            contributors = entries,
            weightedSourceCount = 1,
        )
    }

    val totalVotes = weighted.sumOf { checkNotNull(it.rating.voteCount) }
    val rawMean = weighted.sumOf { entry ->
        checkNotNull(entry.rating.voteCount).toDouble() * entry.rating.score5()
    } / totalVotes.toDouble()
    return CombinedRatingGroup(
        scope = scope,
        score = roundHalfUp2(rawMean),
        rawMean = rawMean,
        votes = totalVotes,
        mode = CombinedRatingGroup.Mode.WEIGHTED,
        contributors = entries,
        weightedSourceCount = weighted.size,
    )
}

private fun roundHalfUp2(value: Double): Double =
    BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toDouble()
