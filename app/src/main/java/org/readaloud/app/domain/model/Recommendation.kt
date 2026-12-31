// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class DiscoveryFavourite(val title: String, val author: String = "") {
    internal val identity: Pair<String, Set<String>>
        get() = WorkIdentity.normalizeTitle(title) to SeriesCrossMatcher.authorTokens(author)
}

/**
 * Why a book is recommended (plan Task 15.1). Every reason is grounded in a
 * real signal the listener produced or chose: a follow, a preferred language.
 * The engine never claims popularity or invented affinity.
 */
sealed interface RecommendationReason {
    /** Key identifying the signal group, used for per-group diversity caps. */
    val groupKey: String

    data class FavouriteAuthor(val name: String, override val groupKey: String = "favourite-author:$name") : RecommendationReason

    data class FollowedAuthor(val name: String, override val groupKey: String = "author:$name") : RecommendationReason
    data class FollowedSeries(val name: String, override val groupKey: String = "series:$name") : RecommendationReason
    data class FollowedNarrator(val name: String, override val groupKey: String = "narrator:$name") : RecommendationReason
    data class FollowedGenre(val genre: String, override val groupKey: String = "genre:$genre") : RecommendationReason
    data class PreferredLanguage(val tag: String, override val groupKey: String = "language:$tag") : RecommendationReason
    /** A selected interest genre matched this candidate (discovery design 1). */
    data class InterestGenre(val genreId: String, override val groupKey: String = "interest:$genreId") :
        RecommendationReason
}

data class Recommendation(
    val book: Book,
    val reason: RecommendationReason,
)

/**
 * The signals the engine reasons over (plan Task 15.1). Everything here is
 * real listener state: follows, chosen language preferences, playback history
 * (completed/current), and explicit dismiss feedback.
 */
data class RecommendationSignals(
    val follows: List<Follow> = emptyList(),
    val preferredLanguages: List<String> = emptyList(),
    /** Recording keys ("SOURCE:id") known finished. */
    val completedKeys: Set<String> = emptySet(),
    /** The currently loaded book, never recommended. */
    val currentBookKey: String? = null,
    /** Explicitly dismissed recommendation keys; suppress and persist. */
    val dismissedKeys: Set<String> = emptySet(),
    /**
     * Selected canonical interest genres (discovery design section 1): a
     * candidate matches when its own source can browse that genre
     * ([DiscoveryGenres.action]) or its published genre list names it.
     */
    val interestGenres: Set<String> = emptySet(),
    val favourites: List<DiscoveryFavourite> = emptyList(),
    /**
     * Feedback group weights from the stored dismissal events
     * ([FeedbackWeights.compute]): a dismissed group ranks below unaffected
     * groups. Missing groups rank at 1.0.
     */
    val feedbackWeights: Map<String, Double> = emptyMap(),
    /**
     * Published rating evidence per candidate key ([RecommendationEngine.key]):
     * an eligible rating breaks ties inside a reason group without changing
     * the taste-match order across groups.
     */
    val ratingEvidence: Map<String, AttributedRating> = emptyMap(),
)

/**
 * Pure local recommendation engine: no network inside, candidates come from
 * the caller (accessible catalogues plus cached metadata). Rules, stated
 * plainly:
 *
 * - A recommendation carries the first matching real signal (followed author,
 *   then narrator, genre, series, preferred language).
 * - Language eligibility mirrors the discovery filter: a non-empty preference
 *   set keeps matching books and books whose language is unknown; it never
 *   guesses from script.
 * - Suppression: the current book, completed recordings, and dismissed books
 *   never come back.
 * - Dedupe is work-level when `workKey` exists, otherwise recording-level.
 *   Without `workKey` the engine never merges on title/author (product doc
 *   section 7.2); the degradation is stated, not hidden.
 * - Diversity: at most [MAX_PER_REASON] results per signal group, bounded
 *   overall.
 */
object RecommendationEngine {

    const val MAX_RESULTS = 20
    const val MAX_PER_REASON = 5

    fun key(book: Book): String = "${book.source.name}:${book.id}"

    /** Canonical work-level identity, falling back to the recording only for a blank/absent work key. */
    fun identityKey(book: Book): String =
        book.workKey?.trim()?.takeIf(String::isNotEmpty)?.let { "work:$it" } ?: "rec:${key(book)}"

    fun identityKey(listing: ExternalListing): String =
        "listing:${listing.provider.name}:${listing.storefront}:${listing.listingId}"

    fun plan(candidates: List<Book>, signals: RecommendationSignals): List<Recommendation> {
        val authors = signals.follows
            .filter { it.type == FollowEntityType.AUTHOR }
            .groupBy({ it.source }, { it.displayName })
        val narrators = signals.follows
            .filter { it.type == FollowEntityType.NARRATOR }
            .groupBy({ it.source }, { it.displayName })
        val series = signals.follows
            .filter { it.type == FollowEntityType.SERIES }
            .groupBy({ it.source }, { it.displayName })
        val genres = signals.follows
            .filter { it.type == FollowEntityType.GENRE }
            .map { it.displayName }
            .toSet()

        val results = mutableListOf<Recommendation>()
        val perGroup = mutableMapOf<String, Int>()
        val seen = mutableSetOf<String>()

        // Design section 1: selected interests REPLACE the language fallback
        // as a taste signal — a language-only match is the weakest reason and
        // must not fill the For-you lane once the listener picked genres
        // (language filtering itself stays as an eligibility rule).
        val favouriteWorks = signals.favourites.groupBy { SeriesCrossMatcher.authorTokens(it.author) }
            .filterKeys(Set<String>::isNotEmpty)
        val reasonLanguages = if (signals.interestGenres.isEmpty()) signals.preferredLanguages else emptyList()

        for (book in candidates) {
            val bookKey = key(book)
            if (bookKey == signals.currentBookKey) continue
            if (bookKey in signals.completedKeys) continue
            if (bookKey in signals.dismissedKeys) continue

            // Language eligibility: matching or unknown stays; a known language
            // outside the preference set does not.
            val language = book.language
            if (signals.preferredLanguages.isNotEmpty() &&
                language != null &&
                language !in signals.preferredLanguages
            ) {
                continue
            }

            // Work-level dedupe when the identity exists, recording-level otherwise.
            val dedupeKey = identityKey(book)
            if (!seen.add(dedupeKey)) continue

            val booksByAuthor = favouriteWorks[SeriesCrossMatcher.authorTokens(book.author)].orEmpty()
            val favouriteReason = booksByAuthor.firstOrNull {
                WorkIdentity.normalizeTitle(it.title) != WorkIdentity.normalizeTitle(book.title)
            }?.let { RecommendationReason.FavouriteAuthor(it.author) }
            val reason = favouriteReason ?: reasonFor(book, authors, narrators, series, genres, reasonLanguages)
                ?: interestReasonFor(book, signals.interestGenres)
                ?: continue
            val count = perGroup[reason.groupKey] ?: 0
            if (count >= MAX_PER_REASON) continue
            perGroup[reason.groupKey] = count + 1
            results.add(Recommendation(book, reason))
        }
        val ordered = orderWithRatingTieBreak(results, signals.ratingEvidence)
        return orderWithFeedbackWeights(ordered, signals.feedbackWeights).take(MAX_RESULTS)
    }

    /**
     * Rating tie-break (discovery design section 2): an ELIGIBLE published
     * rating orders candidates WITHIN a reason group — a 20-vote rating (with
     * a baseline) breaks relevance ties, a sub-threshold or missing count
     * never does. Stable: equal/absent ratings keep the taste-match order,
     * and the group order itself never changes here.
     */
    private fun orderWithRatingTieBreak(
        results: List<Recommendation>,
        ratingEvidence: Map<String, AttributedRating>,
    ): List<Recommendation> {
        if (ratingEvidence.isEmpty()) return results
        val byGroup = results.groupBy { it.reason.groupKey }
        return byGroup.flatMap { (_, recs) ->
            recs.sortedByDescending { rec ->
                val rating = ratingEvidence[key(rec.book)]
                if (rating != null && RatingEligibility.canInfluence(rating, RatingEligibility.hasBaseline(rating.provider))) {
                    rating.score
                } else {
                    Double.NEGATIVE_INFINITY // no eligible rating: keep the relevance order
                }
            }
        }
    }

    /**
     * Selected interest genres (discovery design section 1): a candidate
     * matches when its PUBLISHED genre names the genre — through the source's
     * own catalogue vocabulary (the P0-evidence action token's label), the
     * canonical ID, or the published name itself. A source merely being ABLE
     * to browse a genre never matches a book from it (that would make every
     * book of the source an interest match).
     */
    private fun interestReasonFor(book: Book, interestGenres: Set<String>): RecommendationReason? {
        val genreId = interestGenres.firstOrNull {
            InterestGenreMatcher.matchesBook(book, listOf(it))
        }
        return genreId?.let(RecommendationReason::InterestGenre)
    }

    /**
     * Feedback weighting (discovery design section 2): groups reordered by
     * their dismissal weight — unaffected groups (1.0) rank above dismissed
     * ones (0.75 per distinct target, floored 0.5). Stable within equal
     * weights; the group's internal order (and the taste-match order across
     * UNWEIGHTED groups) never changes.
     */
    private fun orderWithFeedbackWeights(
        results: List<Recommendation>,
        weights: Map<String, Double>,
    ): List<Recommendation> {
        if (weights.isEmpty()) return results
        val groupOrder = results.map { it.reason.groupKey }.distinct()
        val sorted = groupOrder
            .mapIndexed { index, group -> Triple(group, weights[group] ?: 1.0, index) }
            .sortedWith(compareByDescending<Triple<String, Double, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
        val byGroup = results.groupBy { it.reason.groupKey }
        return sorted.flatMap { byGroup[it].orEmpty() }
    }

    private fun reasonFor(
        book: Book,
        authors: Map<BookSource, List<String>>,
        narrators: Map<BookSource, List<String>>,
        series: Map<BookSource, List<String>>,
        genres: Set<String>,
        preferredLanguages: List<String>,
    ): RecommendationReason? {
        authors[book.source]
            ?.firstOrNull { it == book.author && it.isNotBlank() }
            ?.let { return RecommendationReason.FollowedAuthor(it) }
        book.narrator
            ?.let { narrator ->
                narrators[book.source]
                    ?.firstOrNull { it == narrator && it.isNotBlank() }
                    ?.let { return RecommendationReason.FollowedNarrator(it) }
            }
        book.genres
            .firstOrNull { it in genres }
            ?.let { return RecommendationReason.FollowedGenre(it) }
        series[book.source]
            ?.firstOrNull { it == book.seriesName && it.isNotBlank() }
            ?.let { return RecommendationReason.FollowedSeries(it) }
        book.language
            ?.let { language ->
                if (language in preferredLanguages) {
                    return RecommendationReason.PreferredLanguage(language)
                }
            }
        return null
    }
}