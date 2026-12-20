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
 *
 * English popularity (capability matrix AUDIBLE rows, verified 2026-12-14):
 * Audible's own catalog API exposes `products_sort_by=BestSellers` and
 * `products_sort_by=AvgRating` chart sorts on the SAME anonymous endpoint the
 * search adapter already uses. They enter the lane as FEED-LEVEL measures:
 * the provider's listing order is the published popularity signal, exactly
 * the Litres FEED_POPULARITY precedent. A chart row's placement score stays
 * feed-level (never its rating value) — re-scoring by rating would silently
 * reorder the provider's own ranking. The row's published rating still shows
 * on the card as evidence.
 */
object PopularRanking {

    enum class Measure { LISTENERS, RATING, FEED_POPULARITY, AUDIBLE_BESTSELLERS, AUDIBLE_TOP_RATED }

    /** A measure that places a FEED-LEVEL entry (provider-declared ordering). */
    val FEED_LEVEL_MEASURES: Set<Measure> = setOf(Measure.FEED_POPULARITY, Measure.AUDIBLE_BESTSELLERS, Measure.AUDIBLE_TOP_RATED)

    sealed interface Ranked {
        val measure: Measure?
        /** The published value behind the placement (raw, display as published). */
        val publishedValue: Double?

        /** The provider's own position within its chart feed; null for catalogue books. */
        val feedPosition: Int?

        /** The display title, whichever payload carries it. */
        fun displayTitle(): String

        /** A playable-catalogue book placed by its own published proof. */
        data class BookRanked(
            val book: Book,
            override val measure: Measure?,
            override val publishedValue: Double?,
        ) : Ranked {
            override val feedPosition: Int? = null
            override fun displayTitle(): String = book.title
        }

        /** One provider-published chart row (external listing, never a [Book]). */
        data class ChartRanked(
            val listing: ExternalListing,
            override val measure: Measure,
            /** Position within the composed chart entries: the provider's order. */
            override val feedPosition: Int,
            val observedAt: Long? = null,
        ) : Ranked {
            override val publishedValue: Double? = null
            override fun displayTitle(): String = listing.title
        }
    }

    /** Ratings below this vote count cannot influence popularity order. */
    const val MIN_VOTES = 20

    fun rank(
        candidates: List<Book>,
        chartEntries: List<Ranked.ChartRanked> = emptyList(),
    ): List<Ranked> =
        (candidates.map { it.toRanked() } + chartEntries)
            .sortedWith(
                compareByDescending<Ranked> { it.placementScore() }
                    .thenBy<Ranked> { it.feedPosition ?: Int.MAX_VALUE }
                    .thenBy { it.displayTitle().lowercase() },
            )

    private fun Book.toRanked(): Ranked = when {
        listenersCount != null && listenersCount > 0 ->
            Ranked.BookRanked(this, Measure.LISTENERS, listenersCount.toDouble())
        rating != null && rating > 0 && rating <= 5 && (ratingCount ?: 0) >= MIN_VOTES ->
            Ranked.BookRanked(this, Measure.RATING, rating)
        // The Litres free-collection feed is POPULARITY-SORTED by the
        // provider itself (LI0.4 addendum, verified live): the feed
        // position is the published popularity signal. Declared as a
        // feed-level measure, never a per-title score.
        source == BookSource.LITRES ->
            Ranked.BookRanked(this, Measure.FEED_POPULARITY, null)
        else -> Ranked.BookRanked(this, null, null)
    }

    private fun Ranked.placementScore(): Double = when (measure) {
        Measure.LISTENERS -> publishedValue ?: 0.0
        Measure.RATING -> publishedValue ?: 0.0
        // Provider-declared popularity feeds: placed above unproved items.
        Measure.FEED_POPULARITY, Measure.AUDIBLE_BESTSELLERS, Measure.AUDIBLE_TOP_RATED -> 1.0
        null -> 0.0
    }
}
