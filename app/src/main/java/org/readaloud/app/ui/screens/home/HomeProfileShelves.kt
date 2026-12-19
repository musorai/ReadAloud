package org.readaloud.app.ui.screens.home

import org.readaloud.app.R
import org.readaloud.app.domain.model.AccessKind
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryAccess
import org.readaloud.app.domain.model.DiscoveryFavourite
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.domain.model.LanguageTags
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.ProfileAccess
import org.readaloud.app.domain.model.ProfileCandidate
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.ProfileRanking
import org.readaloud.app.domain.model.ProfileReason
import org.readaloud.app.domain.model.RatingScope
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
): Map<String, List<ShelfItem>> {
    val candidates = (inputs.newReleases + inputs.interestCandidates + inputs.continueItems.map { it.book })
        .distinctBy { it.source to it.id }
    val recentCreators = inputs.continueItems.map { it.book.author } + inputs.follows.map { it.displayName }
    val chosenAuthors = (inputs.favourites + positiveAuthors).map { SeriesCrossMatcher.authorTokens(it.author) }
        .filter(Set<String>::isNotEmpty).toSet()
    val familiar = recentCreators.map(SeriesCrossMatcher::authorTokens).filter(Set<String>::isNotEmpty).toSet()
    val activeRecordings = inputs.continueItems.mapTo(hashSetOf()) { it.book.source to it.book.id }
    val owned = candidates.map { book ->
        val tokens = SeriesCrossMatcher.authorTokens(book.author)
        val authorMatch = tokens.isNotEmpty() && tokens in chosenAuthors
        val historyMatch = tokens.isNotEmpty() && tokens in familiar
        val rating = ratings[book.personalRatingKey()]
        ProfileCandidate(
            book = book,
            access = DiscoveryAccess.classify(book, DiscoveryAccess.Inputs(
                reachableServerLibrary = book.source == BookSource.ABS_SERVER && book.source in enabled,
            )).kind,
            rating = book.attributedRating(),
            taste = when {
                rating != null -> (rating - 1) / 4.0
                authorMatch -> 1.0
                historyMatch -> 0.7
                else -> null
            },
            similarity = 0.7.takeIf { authorMatch },
            knownCreator = authorMatch || historyMatch,
            recordedFeedback = inputs.feedbackWeights["author:${book.author}"] ?: 1.0,
            started = (book.source to book.id) in activeRecordings,
            finished = "${book.source.name}:${book.id}" in inputs.finishedKeys,
        )
    }
    return profiles.profiles.associate { profile ->
        val languages = profile.languages.mapNotNull(LanguageTags::primarySubtag).toSet()
        val items = if (profile.kind == ProfileKind.BESTSELLERS) {
            charts.filter {
                (profile.access == ProfileAccess.INCLUDE_EXTERNAL ||
                    (profile.access == ProfileAccess.INHERIT && inputs.includeExternalInRecommendations)) &&
                    profile.maxMinutes == null && it.measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS &&
                    profile.catalogueFilters.copy(languages = emptyList()) ==
                        org.readaloud.app.domain.model.RecordingConstraints() &&
                    org.readaloud.app.domain.model.DiscoveryFilters.matchesLanguage(
                        it.listing.language, profile.catalogueFilters.languages,
                    ) &&
                    (languages.isEmpty() || LanguageTags.primarySubtag(it.listing.language.orEmpty()) in languages) &&
                    profile.matchesTitle(it.listing.title, it.listing.author, it.listing.narrator)
            }.sortedBy { it.feedPosition }.map {
                ShelfItem(book = null, externalListing = it.listing, reasonLabelRes = R.string.popular_measure_audible_best,
                    providerRank = it.feedPosition + 1, chartMeasure = it.measure)
            }
        } else {
            val ranked = ProfileRanking.rank(
                profile, owned, enabled, inputs.includeExternalInRecommendations, inputs.finishedKeys,
                completedWorks, inputs.currentBookKey, inputs.dismissedKeys, now,
            )
            ranked.map { row ->
                ShelfItem(book = row.book, reasonLabelRes = row.reason?.label(),
                    needsAccessCheck = row.access != AccessKind.FULL)
            }
        }
        profile.id to items
    }
}

private fun Book.attributedRating(): AttributedRating? = rating?.takeIf { ratingCount != 0 }?.let { score ->
    AttributedRating(source.name, score, 5.0, ratingCount, RatingScope.RECORDING)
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
