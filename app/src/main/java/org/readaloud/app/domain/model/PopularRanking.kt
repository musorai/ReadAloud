package org.readaloud.app.domain.model

/**
 * Popular across services ranking (discovery design section 6, P0 matrix):
 * ordering by PUBLISHED social proof only — listener counts and attributed
 * ratings with their vote counts. Nothing is derived, blended or invented:
 * a book without published proof keeps a null measure and sorts last, and
 * the measure shown on a card is the one that placed it.
 *
 * The 20-vote eligibility boundary applies (design section 2): a rating with
 * fewer votes cannot place a book; listener counts are a labeled popularity
 * slice, never a sales claim.
 */
object PopularRanking {

    enum class Measure { LISTENERS, RATING, FEED_POPULARITY }

    data class Ranked(
        val book: Book,
        /** The published measure that placed this book; null = no published proof. */
        val measure: Measure?,
        /** The published value behind the placement (raw, display as published). */
        val publishedValue: Double?,
    )

    /** Ratings below this vote count cannot influence popularity order. */
    const val MIN_VOTES = 20

    fun rank(candidates: List<Book>): List<Ranked> =
        candidates.map { it.toRanked() }
            .sortedWith(
                compareByDescending<Ranked> { it.placementScore() }
                    .thenBy { it.book.title.lowercase() },
            )

    private fun Book.toRanked(): Ranked = when {
        listenersCount != null && listenersCount > 0 ->
            Ranked(this, Measure.LISTENERS, listenersCount.toDouble())
        rating != null && (ratingCount ?: 0) >= MIN_VOTES ->
            Ranked(this, Measure.RATING, rating)
        // The Litres free-collection feed is POPULARITY-SORTED by the
        // provider itself (LI0.4 addendum, verified live): the feed
        // position is the published popularity signal. Declared as a
        // feed-level measure, never a per-title score.
        source == BookSource.LITRES ->
            Ranked(this, Measure.FEED_POPULARITY, null)
        else -> Ranked(this, null, null)
    }

    private fun Ranked.placementScore(): Double = when (measure) {
        Measure.LISTENERS -> publishedValue ?: 0.0
        Measure.RATING -> publishedValue ?: 0.0
        // Provider-declared popularity feed: placed above unproved items.
        Measure.FEED_POPULARITY -> 1.0
        null -> 0.0
    }
}
