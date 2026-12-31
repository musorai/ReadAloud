// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.home

import org.readaloud.app.R
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.byPublishedRating
import org.readaloud.app.domain.model.qualifiesForTopRated
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.DiscoveryFavourite
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.ProfileCandidate
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.ProfileRanking
import org.readaloud.app.domain.model.ProfileReason
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.Recommendation
import org.readaloud.app.domain.model.RecommendationReason
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.personalRatingKey

internal fun buildProfileItems(
    inputs: HomeShelfInputs,
    profiles: DiscoveryProfiles,
    enabled: Set<BookSource>,
    ratings: Map<String, Int>,
    positiveAuthors: List<DiscoveryFavourite>,
    completedWorks: Set<String>,
    charts: List<PopularRanking.Ranked.ChartRanked>,
    now: Long,
    recommendations: List<Recommendation> = emptyList(),
    label: (RecommendationReason) -> Int? = { null },
    possibleCopies: Set<org.readaloud.app.domain.model.ExternalListing> = emptySet(),
): Map<String, List<ShelfItem>> {
    val candidates = (inputs.newReleases + inputs.interestCandidates + inputs.downloads + inputs.broaderCatalogue + inputs.continueItems.map { it.book })
        .distinctBy { it.source to it.id }
    val reasons = recommendations.associate { (it.book.source to it.book.id) to it.reason }
    // A start or an abandoned session alone says nothing about affinity.
    // An explicit low rating also overrides the implicit completion signal.
    val history = (inputs.completedBooks + candidates).filter { it.source in enabled }.distinctBy { it.personalRatingKey() }
    val rated = history.mapNotNull { book ->
        ratings[book.personalRatingKey()]?.let { SeriesCrossMatcher.authorTokens(book.author) to it }
    }.filter { it.first.isNotEmpty() }.groupBy({ it.first }, { it.second })
    val chosenAuthors = (inputs.favourites + positiveAuthors).map { SeriesCrossMatcher.authorTokens(it.author) }
        .filter(Set<String>::isNotEmpty).toSet()
    val familiar = inputs.completedBooks.filter { it.source in enabled }
        .map { SeriesCrossMatcher.authorTokens(it.author) }.filter(Set<String>::isNotEmpty).toSet()
    val activeRecordings = inputs.continueItems.mapTo(hashSetOf()) { it.book.source to it.book.id }
    val downloads = inputs.downloads.mapTo(hashSetOf()) { it.source to it.id }
    // A public chart can be a popularity clue for an accessible recording.
    // Title/author agreement never transfers a score, identity or entitlement.
    val chartByTitle = charts.filter { it.measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS &&
        !it.listing.author.isNullOrBlank() }.groupBy { org.readaloud.app.domain.model.WorkIdentity.normalizeTitle(it.listing.title) }
    val owned = candidates.map { book ->
        val tokens = SeriesCrossMatcher.authorTokens(book.author)
        val authorStars = rated[tokens]?.average()
        val authorMatch = tokens in chosenAuthors || (authorStars ?: 0.0) >= 4.0
        val reason = reasons[book.source to book.id]
        val historyMatch = tokens.isNotEmpty() && tokens in familiar
        val followed = reason is RecommendationReason.FollowedAuthor || reason is RecommendationReason.FollowedNarrator
        val rating = ratings[book.personalRatingKey()]
        ProfileCandidate(
            book = book,
            access = DiscoveryAccess.classify(book, DiscoveryAccess.Inputs(
                completeLocalDownload = (book.source to book.id) in downloads,
                reachableServerLibrary = book.source == BookSource.ABS_SERVER && book.id in inputs.liveServerIds,
            )).kind,
            localCopy = (book.source to book.id) in downloads,
            chartPosition = chartByTitle[org.readaloud.app.domain.model.WorkIdentity.normalizeTitle(book.title)]
                ?.firstOrNull { tokens.isNotEmpty() && tokens == SeriesCrossMatcher.authorTokens(it.listing.author) }
                ?.feedPosition,
            rating = book.attributedRating(),
            taste = when {
                rating != null -> (rating - 1) / 4.0
                authorStars != null && authorStars <= 2.0 -> 0.15
                authorMatch -> 1.0
                followed -> 0.95
                reason != null && reason !is RecommendationReason.PreferredLanguage -> 0.85
                historyMatch -> 0.7
                else -> null
            },
            similarity = 0.7.takeIf { authorMatch },
            knownCreator = (authorMatch || historyMatch || followed) && (authorStars == null || authorStars > 2.0),
            recordedFeedback = inputs.feedbackWeights[reason?.groupKey ?: "author:${book.author}"] ?: 1.0,
            started = (book.source to book.id) in activeRecordings,
            finished = "${book.source.name}:${book.id}" in inputs.finishedKeys,
        )
    }
    return profiles.profiles.associate { profile ->
        val languages = profile.languages.mapNotNull(LanguageTags::primarySubtag).toSet()
        val isTop = profile.kind == ProfileKind.TOP_RATED
        val external = if (isTop || profile.kind == ProfileKind.BESTSELLERS) {
            charts.filter {
                ShelfItem(book = null, externalListing = it.listing).feedbackKey() !in inputs.dismissedKeys &&
                profile.allowsExternal(inputs.includeExternalInRecommendations) &&
                    profile.maxMinutes == null &&
                    (if (isTop) {
                        it.measure in setOf(PopularRanking.Measure.AUDIBLE_TOP_RATED, PopularRanking.Measure.RATING) &&
                            it.listing.provider in profile.ratingProviders && it.listing.rating?.qualifiesForTopRated() == true
                    } else it.measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS) &&
                    profile.catalogueFilters.copy(languages = emptyList()) ==
                        org.readaloud.app.domain.model.RecordingConstraints() &&
                    org.readaloud.app.domain.model.DiscoveryFilters.matchesLanguage(
                        it.listing.language, profile.catalogueFilters.languages,
                    ) &&
                    (languages.isEmpty() || LanguageTags.primarySubtag(it.listing.language.orEmpty()) in languages) &&
                    profile.matchesTitle(it.listing.title, it.listing.author, it.listing.narrator)
            }.map {
                ShelfItem(book = null, externalListing = it.listing, possibleCopy = it.listing in possibleCopies,
                    reasonLabelRes = if (isTop) null else R.string.popular_measure_audible_best,
                    providerRank = if (isTop) null else it.feedPosition + 1, chartMeasure = it.measure)
            }
        } else emptyList()
        val topExternal = if (isTop && inputs.interestGenres.isNotEmpty()) {
            external.filter { item ->
                item.externalListing?.let {
                    org.readaloud.app.domain.model.InterestGenreMatcher.matchesListing(it, inputs.interestGenres)
                } == true
            }
        } else external
        val topOwned = if (isTop && inputs.interestGenres.isNotEmpty()) {
            owned.filter { org.readaloud.app.domain.model.InterestGenreMatcher.matchesBook(it.book, inputs.interestGenres) }
        } else owned
        val items = if (profile.kind == ProfileKind.BESTSELLERS) external else {
            val ranked = ProfileRanking.rank(
                profile, topOwned, enabled, inputs.includeExternalInRecommendations, inputs.finishedKeys,
                completedWorks, inputs.currentBookKey, inputs.dismissedKeys, now,
                limit = if (isTop) Int.MAX_VALUE else 30,
            )
            val catalogue = ranked.map { row ->
                ShelfItem(book = row.book, access = row.access, reasonLabelRes =
                    if (row.reason == ProfileReason.POPULARITY && row.chartSignal) R.string.chart_similar_title
                    else if (row.reason == ProfileReason.TASTE || row.reason == ProfileReason.CREATOR)
                        reasons[row.book.source to row.book.id]?.let(label) ?: row.reason.label()
                    else row.reason?.label(),
                    needsAccessCheck = row.access != AccessKind.FULL)
            }
            if (!isTop) catalogue else {
                val merged = (catalogue + topExternal).distinctBy { it.profileIdentityKey() }
                val itemRating: (ShelfItem) -> AttributedRating = {
                    checkNotNull(it.externalListing?.rating ?: it.book?.attributedRating())
                }
                merged.sortedWith(byPublishedRating(itemRating).thenBy { it.profileIdentityKey() })
            }
        }
        profile.id to items
    }
}

private fun Book.attributedRating(): AttributedRating? = rating?.takeIf { ratingCount != 0 }?.let { score ->
    AttributedRating(source.name, score, 5.0, ratingCount, RatingScope.RECORDING)
}

private fun ShelfItem.profileIdentityKey(): String = book?.let {
    org.readaloud.app.domain.model.RecommendationEngine.identityKey(it)
} ?: checkNotNull(externalListing).let {
    org.readaloud.app.domain.model.RecommendationEngine.identityKey(it)
}

private fun ProfileReason.label() = when (this) {
    ProfileReason.TASTE -> R.string.profile_reason_taste
    ProfileReason.SIMILARITY -> R.string.profile_reason_similarity
    ProfileReason.CREATOR -> R.string.profile_reason_creator
    ProfileReason.POPULARITY -> R.string.profile_reason_popularity
    ProfileReason.QUALITY -> R.string.profile_reason_quality
    ProfileReason.ACCESS -> R.string.profile_reason_access
    ProfileReason.RECENCY -> R.string.profile_reason_recency
}
