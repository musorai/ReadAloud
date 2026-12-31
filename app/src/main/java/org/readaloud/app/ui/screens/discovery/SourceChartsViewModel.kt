// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExternalListing
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.Storefronts
import org.readaloud.app.domain.model.byPublishedRating
import org.readaloud.app.domain.model.qualifiesForTopRated
import org.readaloud.app.domain.repository.SettingsRepository

enum class ShelfSource(val key: String) {
    AUDIBLE("audible"),
    APPLE("apple"),
    LITRES("litres"),
}

enum class ShelfMeasure { POPULAR, TOP_RATED }

data class SourceChartsUiState(
    val availableSources: List<ShelfSource> = listOf(ShelfSource.AUDIBLE, ShelfSource.APPLE),
    val selectedSource: ShelfSource = ShelfSource.AUDIBLE,
    val market: String = "US",
    val manualMarket: Boolean = false,
    val measure: ShelfMeasure = ShelfMeasure.TOP_RATED,
    val loading: Boolean = true,
    val error: Boolean = false,
    val items: List<SourceShelfItem> = emptyList(),
    val metricLabelRes: Int = R.string.popular_measure_audible_top,
    val orderNoteRes: Int = R.string.source_sub_audible_top,
    val orderNoteArg: Int? = PopularRanking.MIN_VOTES,
    val resolvedRatings: Map<String, AttributedRating> = emptyMap(),
    val interestGenreIds: List<String> = emptyList(),
    val interestFavourites: List<org.readaloud.app.domain.model.DiscoveryFavourite> = emptyList(),
)

sealed interface SourceShelfItem {
    val key: String
    val coverUrl: String?
    val title: String
    val author: String?
    val rating: AttributedRating?

    data class External(
        val listing: ExternalListing,
        val detailMeasure: String,
        val detailRank: Int?,
    ) : SourceShelfItem {
        override val key: String get() = "ext:${listing.provider.name}:${listing.storefront}:${listing.listingId}"
        override val coverUrl: String? get() = listing.coverUrl
        override val title: String get() = listing.title
        override val author: String? get() = listing.author
        override val rating: AttributedRating? get() = listing.rating
    }

    data class Connected(val book: Book) : SourceShelfItem {
        override val key: String get() = "rec:${book.source.name}:${book.id}"
        override val coverUrl: String? get() = book.coverUrl
        override val title: String get() = book.title
        override val author: String? get() = book.author
        override val rating: AttributedRating? get() = book.rating?.let { score ->
            AttributedRating(
                provider = book.source.name,
                score = score,
                scale = 5.0,
                voteCount = book.ratingCount,
                scope = RatingScope.RECORDING,
            )
        }
    }
}

internal data class SourceMeasureLabels(
    val metricLabelRes: Int,
    val orderNoteRes: Int,
    val orderNoteArg: Int?,
)

internal sealed interface SourceChartsRawPool {
    data class Audible(val rows: List<PopularRanking.Ranked.ChartRanked>) : SourceChartsRawPool
    data class Apple(val listings: List<ExternalListing>) : SourceChartsRawPool
    data class Litres(val books: List<Book>) : SourceChartsRawPool
}

internal fun sourceShelfLabels(source: ShelfSource, measure: ShelfMeasure): SourceMeasureLabels =
    when (source) {
        ShelfSource.AUDIBLE -> when (measure) {
            ShelfMeasure.TOP_RATED -> SourceMeasureLabels(
                R.string.popular_measure_audible_top,
                R.string.source_sub_audible_top,
                PopularRanking.MIN_VOTES,
            )
            ShelfMeasure.POPULAR -> SourceMeasureLabels(
                R.string.popular_measure_audible_best,
                R.string.source_sub_audible_pop,
                null,
            )
        }
        ShelfSource.APPLE -> when (measure) {
            ShelfMeasure.TOP_RATED -> SourceMeasureLabels(
                R.string.source_top_rated_in_chart,
                R.string.source_sub_apple_top,
                PopularRanking.MIN_VOTES,
            )
            ShelfMeasure.POPULAR -> SourceMeasureLabels(
                R.string.source_chart_order,
                R.string.source_sub_apple_pop,
                null,
            )
        }
        ShelfSource.LITRES -> when (measure) {
            ShelfMeasure.TOP_RATED -> SourceMeasureLabels(
                R.string.source_top_rated_in_feed,
                R.string.source_sub_litres_top,
                PopularRanking.MIN_VOTES,
            )
            ShelfMeasure.POPULAR -> SourceMeasureLabels(
                R.string.popular_measure_litres,
                R.string.source_sub_litres_pop,
                null,
            )
        }
    }

/**
 * Pure projection from a raw source pool onto the requested shelf measure.
 * Native provider orders are never re-sorted for POPULAR; pool-only TOP_RATED
 * rankings use the shared Bayesian shrinkage order and carry no published
 * chart position (`detailRank = null`).
 */
internal fun projectSourceShelf(
    source: ShelfSource,
    measure: ShelfMeasure,
    pool: SourceChartsRawPool,
    interestGenreIds: Set<String> = emptySet(),
    ratingFor: (SourceShelfItem) -> AttributedRating? = { it.rating },
): List<SourceShelfItem> = when (source) {
    ShelfSource.AUDIBLE -> {
        val rows = (pool as SourceChartsRawPool.Audible).rows
        val wanted = when (measure) {
            ShelfMeasure.POPULAR -> PopularRanking.Measure.AUDIBLE_BESTSELLERS
            ShelfMeasure.TOP_RATED -> PopularRanking.Measure.AUDIBLE_TOP_RATED
        }
        val mapped = rows.filter { it.measure == wanted }.map { row ->
            SourceShelfItem.External(
                listing = row.listing,
                detailMeasure = row.measure.name,
                detailRank = row.feedPosition + 1,
            )
        }
        if (measure == ShelfMeasure.TOP_RATED) filterAndSortTopRated(mapped, interestGenreIds, ratingFor) else mapped
    }
    ShelfSource.APPLE -> {
        val listings = (pool as SourceChartsRawPool.Apple).listings
        when (measure) {
            ShelfMeasure.POPULAR -> listings.mapIndexed { index, listing ->
                SourceShelfItem.External(
                    listing = listing,
                    detailMeasure = PopularRanking.Measure.RATING.name,
                    detailRank = index + 1,
                )
            }
            ShelfMeasure.TOP_RATED -> filterAndSortTopRated(
                listings.map { listing ->
                    SourceShelfItem.External(
                        listing = listing,
                        detailMeasure = PopularRanking.Measure.RATING.name,
                        detailRank = null,
                    )
                },
                interestGenreIds,
                ratingFor,
            )
        }
    }
    ShelfSource.LITRES -> {
        val books = (pool as SourceChartsRawPool.Litres).books
        when (measure) {
            ShelfMeasure.POPULAR -> books.map { SourceShelfItem.Connected(it) }
            ShelfMeasure.TOP_RATED -> filterAndSortTopRated(
                books.map { SourceShelfItem.Connected(it) },
                interestGenreIds,
                ratingFor,
            )
        }
    }
}

/**
 * Source-scoped Popular / Top rated shelf and full Top by source page.
 * Caches raw fetched pools per (source, market) in memory so toggling measure
 * never re-fetches and never rewrites published chart positions.
 */
@HiltViewModel
class SourceChartsViewModel @Inject constructor(
    private val pools: DiscoverPoolRepository,
    private val settingsRepository: SettingsRepository,
    private val profileStore: DiscoveryProfileStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SourceChartsUiState())
    val uiState: StateFlow<SourceChartsUiState> = _uiState.asStateFlow()

    private val rawPools = mutableMapOf<Pair<ShelfSource, String>, SourceChartsRawPool>()
    private var topRatedInterestPool: List<PopularRanking.Ranked.ChartRanked> = emptyList()
    private var topRatedInterestJob: Job? = null
    private var lastInterestPoolKey: String? = null
    private var loadJob: Job? = null
    private var generation = 0L
    private var observedConfig = false
    private var initialSelectionRequested = false
    private var pendingInitialSource: ShelfSource? = null

    /**
     * Applies route arguments (from the full Top by source page) once. Safe to
     * call before the settings/availability flow's first emission: an unavailable
     * requested source is remembered and applied on first availability config
     * emission when enabled (otherwise dropped silently).
     */
    fun applyInitialSelection(sourceKey: String?, measureName: String?) {
        if (initialSelectionRequested) return
        initialSelectionRequested = true
        measureName?.let { name ->
            runCatching { ShelfMeasure.valueOf(name) }.getOrNull()?.let(::selectMeasure)
        }
        val requested = sourceKey?.let { key ->
            ShelfSource.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
        } ?: return
        if (requested in _uiState.value.availableSources) {
            selectSource(requested)
        } else {
            pendingInitialSource = requested
        }
    }

    init {
        viewModelScope.launch {
            combine(settingsRepository.settings, profileStore.chartsEnabled) { settings, chartsEnabled ->
                settings to chartsEnabled
            }.collect { (settings, chartsEnabled) -> onConfigChanged(settings, chartsEnabled) }
        }
    }

    fun selectSource(source: ShelfSource) {
        val current = _uiState.value
        if (source !in current.availableSources || source == current.selectedSource) return
        startLoad(source, current.market, bypassCache = false, clearItems = true)
    }

    fun selectMarket(market: String) {
        if (market !in EXTERNAL_MARKETS) return
        val current = _uiState.value
        if (current.selectedSource != ShelfSource.LITRES && current.market != market) {
            startLoad(
                source = current.selectedSource,
                market = market,
                bypassCache = false,
                clearItems = true,
                manualMarket = true,
            )
        } else {
            reprojectFromCache(marketOverride = market)
            _uiState.update { state ->
                state.copy(
                    market = market,
                    manualMarket = true,
                    resolvedRatings = projectResolvedPoolRatings(state.items, rawPools.toMap(), market),
                )
            }
        }
    }

    fun selectMeasure(measure: ShelfMeasure) {
        val current = _uiState.value
        val labels = sourceShelfLabels(current.selectedSource, measure)
        val cached = rawPools[poolKey(current.selectedSource, current.market)]
        _uiState.update { state ->
            if (cached != null) {
                val (items, resolved) = projectFor(state.selectedSource, measure, cached, state.interestGenreIds)
                state.copy(
                    measure = measure,
                    items = items,
                    metricLabelRes = labels.metricLabelRes,
                    orderNoteRes = labels.orderNoteRes,
                    orderNoteArg = labels.orderNoteArg,
                    resolvedRatings = resolved,
                )
            } else {
                state.copy(
                    measure = measure,
                    metricLabelRes = labels.metricLabelRes,
                    orderNoteRes = labels.orderNoteRes,
                    orderNoteArg = labels.orderNoteArg,
                )
            }
        }
    }

    fun refresh() {
        val current = _uiState.value
        startLoad(current.selectedSource, current.market, bypassCache = true, clearItems = true)
    }

    fun setChartsEnabled(enabled: Boolean) {
        viewModelScope.launch { profileStore.setChartsEnabled(enabled) }
    }

    private fun onConfigChanged(settings: AppSettings, chartsEnabled: Boolean) {
        val available = buildList {
            if (chartsEnabled) add(ShelfSource.AUDIBLE)
            add(ShelfSource.APPLE)
            if (DiscoveryScope.isEnabled(BookSource.LITRES, settings)) add(ShelfSource.LITRES)
        }
        val current = _uiState.value
        val pending = pendingInitialSource
        val selected = when {
            pending != null && pending in available -> {
                pendingInitialSource = null
                pending
            }
            else -> {
                if (pending != null && observedConfig) pendingInitialSource = null
                if (current.selectedSource in available) current.selectedSource else defaultSource(available)
            }
        }
        val market = if (current.manualMarket) current.market else resolveExternalMarket(settings)
        val sourceChanged = selected != current.selectedSource
        val reloadMarket = market != current.market && selected != ShelfSource.LITRES
        val interestChanged = current.interestGenreIds != settings.discoveryInterestGenreIds
        _uiState.update {
            it.copy(
                availableSources = available,
                selectedSource = selected,
                market = market,
                interestGenreIds = settings.discoveryInterestGenreIds,
                interestFavourites = settings.discoveryFavourites,
            )
        }
        syncTopRatedInterestPool(settings.discoveryInterestGenreIds, market)
        if (!observedConfig || sourceChanged || reloadMarket) {
            startLoad(selected, market, bypassCache = false, clearItems = true)
        } else if (interestChanged) {
            reprojectFromCache()
        }
        observedConfig = true
    }

    private fun startLoad(
        source: ShelfSource,
        market: String,
        bypassCache: Boolean,
        clearItems: Boolean,
        manualMarket: Boolean? = null,
    ) {
        if (source !in _uiState.value.availableSources) return
        val gen = ++generation
        loadJob?.cancel()
        val key = poolKey(source, market)
        _uiState.update { state ->
            val labels = sourceShelfLabels(source, state.measure)
            val items = if (clearItems) emptyList() else state.items
            state.copy(
                selectedSource = source,
                market = market,
                manualMarket = manualMarket ?: state.manualMarket,
                loading = true,
                error = false,
                items = items,
                metricLabelRes = labels.metricLabelRes,
                orderNoteRes = labels.orderNoteRes,
                orderNoteArg = labels.orderNoteArg,
                resolvedRatings = if (clearItems) {
                    emptyMap()
                } else {
                    projectResolvedPoolRatings(items, rawPools.toMap(), market)
                },
            )
        }
        loadJob = viewModelScope.launch {
            val cached = if (bypassCache) null else rawPools[key]
            if (cached != null) {
                if (gen == generation) applyPool(source, cached)
                return@launch
            }
            try {
                val pool: SourceChartsRawPool = when (source) {
                    ShelfSource.AUDIBLE -> SourceChartsRawPool.Audible(
                        pools.audibleNative(market, forceRefresh = bypassCache),
                    )
                    ShelfSource.APPLE -> SourceChartsRawPool.Apple(
                        pools.appleRatings(market, forceRefresh = bypassCache),
                    )
                    ShelfSource.LITRES -> SourceChartsRawPool.Litres(
                        pools.litresPopularFree(page = 0, forceRefresh = bypassCache).books,
                    )
                }
                if (gen != generation) return@launch
                if (pool.isNonEmpty()) rawPools[key] = pool
                applyPool(source, pool)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (gen == generation) {
                    _uiState.update {
                        it.copy(loading = false, error = true, items = emptyList(), resolvedRatings = emptyMap())
                    }
                }
            }
        }
    }

    private fun applyPool(source: ShelfSource, pool: SourceChartsRawPool) {
        val current = _uiState.value
        if (current.selectedSource != source || source !in current.availableSources) return
        val labels = sourceShelfLabels(source, current.measure)
        val (items, resolved) = projectFor(source, current.measure, pool, current.interestGenreIds)
        _uiState.update {
            it.copy(
                loading = false,
                error = false,
                items = items,
                metricLabelRes = labels.metricLabelRes,
                orderNoteRes = labels.orderNoteRes,
                orderNoteArg = labels.orderNoteArg,
                resolvedRatings = resolved,
            )
        }
    }

    fun saveTopRatedInterests(ids: List<String>, favourites: List<org.readaloud.app.domain.model.DiscoveryFavourite>) {
        viewModelScope.launch { settingsRepository.saveDiscoveryInterests(ids, favourites) }
    }

    private fun projectFor(
        source: ShelfSource,
        measure: ShelfMeasure,
        pool: SourceChartsRawPool,
        interestIds: List<String>,
    ): Pair<List<SourceShelfItem>, Map<String, AttributedRating>> {
        val market = _uiState.value.market
        val effectivePool = if (source == ShelfSource.AUDIBLE && measure == ShelfMeasure.TOP_RATED && pool is SourceChartsRawPool.Audible) {
            val merged = (pool.rows + topRatedInterestPool).distinctBy { it.measure.name + ":" + it.listing.listingId }
            SourceChartsRawPool.Audible(merged)
        } else pool
        val baseItems = projectSourceShelf(source, measure, effectivePool)
        val baseResolved = projectResolvedPoolRatings(baseItems, rawPools.toMap(), market)
        val items = projectSourceShelf(source, measure, effectivePool, interestIds.toSet()) { item ->
            baseResolved[item.key] ?: item.rating
        }
        val resolved = projectResolvedPoolRatings(items, rawPools.toMap(), market)
        return items to resolved
    }

    private fun reprojectFromCache(marketOverride: String? = null) {
        val current = _uiState.value
        val cached = rawPools[poolKey(current.selectedSource, current.market)] ?: return
        val (items, _) = projectFor(current.selectedSource, current.measure, cached, current.interestGenreIds)
        val labels = sourceShelfLabels(current.selectedSource, current.measure)
        _uiState.update {
            it.copy(
                items = items,
                metricLabelRes = labels.metricLabelRes,
                orderNoteRes = labels.orderNoteRes,
                orderNoteArg = labels.orderNoteArg,
                resolvedRatings = projectResolvedPoolRatings(items, rawPools.toMap(), marketOverride ?: current.market),
            )
        }
    }

    private fun syncTopRatedInterestPool(interestIds: List<String>, market: String) {
        val key = interestIds.distinct().sorted().joinToString("|") + "@" + market
        if (interestIds.isEmpty()) {
            lastInterestPoolKey = key
            topRatedInterestJob?.cancel()
            if (topRatedInterestPool.isNotEmpty()) {
                topRatedInterestPool = emptyList()
                reprojectFromCache()
            }
            return
        }
        if (lastInterestPoolKey == key) return
        lastInterestPoolKey = key
        topRatedInterestJob?.cancel()
        topRatedInterestJob = viewModelScope.launch {
            val rows = try {
                pools.audibleGenreTopRated(interestIds, market)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                emptyList()
            }
            if (lastInterestPoolKey != key) return@launch
            topRatedInterestPool = rows
            reprojectFromCache()
        }
    }

    private fun SourceChartsRawPool.isNonEmpty(): Boolean = when (this) {
        is SourceChartsRawPool.Audible -> rows.isNotEmpty()
        is SourceChartsRawPool.Apple -> listings.isNotEmpty()
        is SourceChartsRawPool.Litres -> books.isNotEmpty()
    }

    private fun poolKey(source: ShelfSource, market: String): Pair<ShelfSource, String> =
        source to (if (source == ShelfSource.LITRES) LITRES_POOL_KEY else market)

    private fun defaultSource(available: List<ShelfSource>): ShelfSource =
        if (ShelfSource.AUDIBLE in available) ShelfSource.AUDIBLE else available.first()

    private fun resolveExternalMarket(settings: AppSettings): String {
        val code = Storefronts.resolve(settings.discoveryStorefront, Locale.getDefault().country).code
        return if (code in EXTERNAL_MARKETS) code else "US"
    }

    private companion object {
        val EXTERNAL_MARKETS = setOf("US", "GB")
        const val LITRES_POOL_KEY = "LITRES"
    }
}
