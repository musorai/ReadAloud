package org.readaloud.app.domain.model

/**
 * Why a book is recommended (plan Task 15.1). Every reason is grounded in a
 * real signal the listener produced or chose: a follow, a preferred language.
 * The engine never claims popularity or invented affinity.
 */
sealed interface RecommendationReason {
    /** Key identifying the signal group, used for per-group diversity caps. */
    val groupKey: String

    data class FollowedAuthor(val name: String, override val groupKey: String = "author:$name") : RecommendationReason
    data class FollowedSeries(val name: String, override val groupKey: String = "series:$name") : RecommendationReason
    data class FollowedNarrator(val name: String, override val groupKey: String = "narrator:$name") : RecommendationReason
    data class FollowedGenre(val genre: String, override val groupKey: String = "genre:$genre") : RecommendationReason
    data class PreferredLanguage(val tag: String, override val groupKey: String = "language:$tag") : RecommendationReason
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
            val dedupeKey = book.workKey ?: bookKey
            if (!seen.add(dedupeKey)) continue

            val reason = reasonFor(book, authors, narrators, series, genres, signals.preferredLanguages)
                ?: continue
            val count = perGroup[reason.groupKey] ?: 0
            if (count >= MAX_PER_REASON) continue
            perGroup[reason.groupKey] = count + 1
            results.add(Recommendation(book, reason))
        }
        return results.take(MAX_RESULTS)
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