package org.readaloud.app.ui.screens.home

import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.ContinueItem
import org.readaloud.app.domain.model.ContinueSeriesPlanner
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.Recommendation
import org.readaloud.app.domain.model.RecommendationEngine
import org.readaloud.app.domain.model.RecommendationReason
import org.readaloud.app.domain.model.RecommendationSignals
import org.readaloud.app.domain.model.SavedSearch
import org.readaloud.app.domain.model.Shelf
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.ShelfState
import org.readaloud.app.domain.model.ShelfType
import org.readaloud.app.R

/**
 * One pinned saved search and its rerun preview (text + source scope).
 * Top level (F7.0 review): JVM tests of the pure builder must not depend on
 * the ViewModel file.
 */
data class PinnedShelfState(
    val search: SavedSearch,
    val books: List<Book> = emptyList(),
    val loading: Boolean = true,
    val error: Boolean = false,
)

/**
 * Everything the pure shelf builder reads, gathered from [HomeViewModel]
 * state and its signal caches. No repositories, no Context: the reason
 * labels arrive as a function so JVM tests can exercise the builder.
 */
internal data class HomeShelfInputs(
    val continueItems: List<ContinueItem>,
    val newReleases: List<Book>,
    val newReleasesLoading: Boolean,
    val newReleasesError: Boolean,
    val pinnedShelves: List<PinnedShelfState>,
    val continueSeries: List<ContinueSeriesPlanner.Planned>,
    val continueSeriesLoading: Boolean,
    val continueSeriesError: Boolean,
    // Recommendation signals (plan Task 15.2): all follow kinds, finished
    // recordings, the current book, and the listener's own preferences.
    val follows: List<Follow>,
    val preferredLanguages: List<String>,
    val finishedKeys: Set<String>,
    val currentBookKey: String?,
    val dismissedKeys: Set<String>,
    val hiddenShelves: List<String>,
    val shelfOrder: List<String>,
    /** Selected canonical interest genre IDs (discovery design section 1). */
    val interestGenres: Set<String> = emptySet(),
    val favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite> = emptyList(),
    /** Dismissal group weights (discovery design section 2). */
    val feedbackWeights: Map<String, Double> = emptyMap(),
    /**
     * Genre-browsed candidates (discovery design section 2: "genre browse
     * where supported"): real books fetched from each enabled source's own
     * genre sections for the selected interests — the For-you lane is not a
     * filter over the news feed.
     */
    val interestCandidates: List<Book> = emptyList(),
    /** Mixed mode (design section 1): the For-you lane may append external. */
    val includeExternalInRecommendations: Boolean = false,
    /** Retained verified external listings (mixed-mode For-you cards). */
    val externalForYou: List<org.readaloud.app.domain.model.ExternalListing> = emptyList(),
    /**
     * Provider-published chart rows (capability matrix chart rows): the
     * Popular lane's external entries, composed and positioned by the
     * charts loader.
     */
    val externalPopular: List<org.readaloud.app.domain.model.PopularRanking.Ranked.ChartRanked> = emptyList(),
)

/**
 * Pure Home shelf builder: rebuilds the lanes from the current continue list
 * and new-releases feed. Phase 11 ships Continue Listening and Recently
 * Available; the series, following, recommendation, and saved-search lanes
 * arrive with their phases. Each lane carries independent state so one
 * failed remote lane never hides the others (product doc section 3.4).
 * Returns the ordered shelves and the recommendation list (the state keeps
 * both).
 */
internal fun buildHomeShelves(
    inputs: HomeShelfInputs,
    reasonLabel: (RecommendationReason) -> Int,
): Pair<List<Shelf>, List<Recommendation>> {
    // Recommendation candidates: the accessible catalogue already in
    // state (new releases feed + personal history). The engine is pure;
    // no fetch happens per render.
    // Design 4.2 classification (ACCEPTED, plan review finding 12):
    // candidates ride the lane collector's removal filter, so a removed
    // book is not re-recommended; the completedKeys/lastCurrentKey
    // suppression is unchanged (a removed FINISHED book stays
    // suppressed through it).
    val recCandidates = (inputs.newReleases + inputs.continueItems.map { it.book } + inputs.interestCandidates)
        .distinctBy { RecommendationEngine.key(it) }
    // Published rating evidence per candidate (discovery design section 2):
    // the candidate's own published rating (akniga/Litres/ABS/libro.fm expose
    // one) becomes the tie-breaker input; eligibility (20/25/50 votes) is
    // decided by RatingEligibility inside the engine.
    val ratingEvidence = recCandidates.mapNotNull { book ->
        book.rating?.let { score ->
            RecommendationEngine.key(book) to AttributedRating(
                provider = book.source.name,
                score = score,
                scale = 5.0,
                voteCount = book.ratingCount,
                scope = RatingScope.RECORDING,
            )
        }
    }.toMap()
    val recommendations = if (recCandidates.isEmpty()) {
        emptyList()
    } else {
        RecommendationEngine.plan(
            recCandidates,
            RecommendationSignals(
                follows = inputs.follows,
                preferredLanguages = inputs.preferredLanguages,
                completedKeys = inputs.finishedKeys,
                currentBookKey = inputs.currentBookKey,
                dismissedKeys = inputs.dismissedKeys,
                interestGenres = inputs.interestGenres,
                favourites = inputs.favourites,
                feedbackWeights = inputs.feedbackWeights,
                ratingEvidence = ratingEvidence,
            ),
        )
    }
    val shelves = buildList {
        // Construction order = the discovery design's DEFAULT Home order
        // (design section 1): Continue listening, For you (RECOMMENDED),
        // Popular across services, Continue your series, Recently available,
        // Saved searches. The settings' explicit order (or hidden shelves)
        // re-sorts/filters BELOW; an empty stored order keeps THIS sequence.
        if (inputs.continueItems.isNotEmpty()) {
            add(
                Shelf(
                    type = ShelfType.CONTINUE_LISTENING,
                    items = inputs.continueItems.map { ci ->
                        ShelfItem(
                            book = ci.book,
                            progressFraction = ci.progressFraction,
                            isResume = true,
                        )
                    },
                    state = ShelfState.SUCCESS,
                ),
            )
        }
        if (recommendations.isNotEmpty() || (inputs.includeExternalInRecommendations && inputs.externalForYou.isNotEmpty())) {
            add(
                Shelf(
                    type = ShelfType.RECOMMENDED,
                    items = recommendations.map { rec ->
                        ShelfItem(
                            book = rec.book,
                            reasonLabelRes = reasonLabel(rec.reason),
                        )
                    } + inputs.externalForYou.map { listing ->
                        // Mixed mode (discovery design section 1): verified
                        // offers that cannot start in ReadAloud yet, labeled
                        // as an external listing action, opening the shared
                        // book view.
                        ShelfItem(
                            book = null,
                            externalListing = listing,
                        )
                    },
                    state = ShelfState.SUCCESS,
                ),
            )
        }
        // Popular across services (discovery design sections 1/6): the
        // accessible catalogue ordered by PUBLISHED social proof only
        // (listener counts, attributed ratings with votes), joined by the
        // provider-published chart rows (AUDIBLE_BESTSELLERS/AUDIBLE_TOP_RATED,
        // feed-level measures, the provider's own order). A book without
        // published proof keeps a null measure and sorts last; the measure
        // label shows what placed the card.
        val popular = PopularRanking.rank(recCandidates, inputs.externalPopular)
        if (popular.any { it.measure != null }) {
            add(
                Shelf(
                    type = ShelfType.POPULAR,
                    items = popular.map { ranked ->
                        when (ranked) {
                            is PopularRanking.Ranked.BookRanked -> ShelfItem(
                                book = ranked.book,
                                reasonLabelRes = when (ranked.measure) {
                                    PopularRanking.Measure.LISTENERS -> R.string.popular_measure_listeners
                                    PopularRanking.Measure.RATING -> R.string.popular_measure_rating
                                    PopularRanking.Measure.FEED_POPULARITY ->
                                        if (ranked.book.source == BookSource.LITRES) {
                                            R.string.popular_measure_litres
                                        } else {
                                            R.string.popular_measure_rating
                                        }
                                    // Chart measures never place a catalogue book.
                                    PopularRanking.Measure.AUDIBLE_BESTSELLERS,
                                    PopularRanking.Measure.AUDIBLE_TOP_RATED,
                                    -> null
                                    // Unproved book inside the shown window: no label.
                                    null -> null
                                },
                            )
                            is PopularRanking.Ranked.ChartRanked -> ShelfItem(
                                book = null,
                                externalListing = ranked.listing,
                                chartMeasure = ranked.measure,
                                providerRank = ranked.feedPosition + 1,
                                reasonLabelRes = when (ranked.measure) {
                                    PopularRanking.Measure.AUDIBLE_BESTSELLERS ->
                                        R.string.popular_measure_audible_best
                                    PopularRanking.Measure.AUDIBLE_TOP_RATED ->
                                        R.string.popular_measure_audible_top
                                    // Chart rows only ever carry chart measures.
                                    else -> null
                                },
                            )
                        }
                    },
                    state = ShelfState.SUCCESS,
                    seeAll = true,
                ),
            )
        }
        if (inputs.continueSeries.isNotEmpty() || inputs.continueSeriesLoading || inputs.continueSeriesError) {
            add(
                Shelf(
                    type = ShelfType.CONTINUE_SERIES,
                    items = inputs.continueSeries.map { planned ->
                        ShelfItem(
                            book = planned.book,
                            seriesLabel = planned.seriesName,
                            seriesId = planned.seriesId,
                            missingSeriesVolume = planned.missingVolume,
                            reasonLabelRes = R.string.series_fill_gap.takeIf { planned.missingVolume != null },
                        )
                    },
                    state = when {
                        inputs.continueSeries.isNotEmpty() -> ShelfState.SUCCESS
                        inputs.continueSeriesError -> ShelfState.ERROR
                        else -> ShelfState.LOADING
                    },
                ),
            )
        }
        val recentState = when {
            inputs.newReleases.isNotEmpty() -> ShelfState.SUCCESS
            inputs.newReleasesError -> ShelfState.ERROR
            inputs.newReleasesLoading -> ShelfState.LOADING
            else -> ShelfState.EMPTY
        }
        // Show the lane while loading/errored/empty too, so its state is
        // visible and retryable; hide only a genuinely empty success.
        if (inputs.newReleases.isNotEmpty() || inputs.newReleasesLoading || inputs.newReleasesError) {
            add(
                Shelf(
                    type = ShelfType.RECENTLY_AVAILABLE,
                    items = inputs.newReleases.map { ShelfItem(book = it) },
                    state = recentState,
                    // The feed is paginated; the lane shows a bounded
                    // page, so it is the one lane with a See all target.
                    seeAll = true,
                ),
            )
        }
        inputs.pinnedShelves.forEach { pinned ->
            add(
                Shelf(
                    type = ShelfType.SAVED_SEARCH,
                    items = pinned.books.map { ShelfItem(book = it) },
                    state = when {
                        pinned.books.isNotEmpty() -> ShelfState.SUCCESS
                        pinned.error -> ShelfState.ERROR
                        pinned.loading -> ShelfState.LOADING
                        else -> ShelfState.EMPTY
                    },
                    savedSearchId = pinned.search.id,
                    titleOverride = pinned.search.name,
                ),
            )
        }
    }
    // Shelf preferences (show/hide/reorder): hidden types drop out,
    // an explicit order re-sorts the lanes; both never touch data.
    var ordered = shelves
    if (inputs.shelfOrder.isNotEmpty()) {
        val rank: (ShelfType) -> Int = { type ->
            val i = inputs.shelfOrder.indexOf(type.name)
            if (i < 0) Int.MAX_VALUE else i
        }
        ordered = ordered.sortedBy { rank(it.type) }
    }
    if (inputs.hiddenShelves.isNotEmpty()) {
        ordered = ordered.filterNot { it.type.name in inputs.hiddenShelves }
    }
    return ordered to recommendations
}

/** The Home shelf shows a bounded page; See all opens the ranked list. */
