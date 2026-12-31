// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.domain.model.isPublished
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.data.repository.DiscoverPoolRepository
import org.readaloud.app.data.repository.RatingSnapshotStore
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.ExternalProviderId
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.ResolvedCardRating
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.domain.model.Storefronts
import org.readaloud.app.domain.model.defaultProviderBrandLabel
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.DiscoveryClock

data class DiscoverCollectionUiState(
    val collectionId: String = "",
    val titleRes: Int = R.string.discover_v2_series_starters_title,
    val items: List<SourceShelfItem> = emptyList(),
    val resolvedRatings: Map<String, ResolvedCardRating> = emptyMap(),
    val isLoading: Boolean = false,
    val loadedOnce: Boolean = false,
    val unknown: Boolean = false,
)

/** Verified book-1 starters filtered to selected interests and sorted by published/resolved rating. */
internal fun seriesStartersFromPools(
    audibleRows: List<PopularRanking.Ranked.ChartRanked>,
    litresBooks: List<Book>,
    limit: Int = 50,
    interestGenreIds: Set<String> = emptySet(),
    ratingFor: (SourceShelfItem) -> org.readaloud.app.domain.model.AttributedRating? = { it.rating },
): List<SourceShelfItem> {
    if (limit <= 0) return emptyList()
    val audibleItems = audibleRows.mapNotNull { row ->
        val series = row.listing.series.firstOrNull { it.position?.trim() == "1" }
            ?: return@mapNotNull null
        val normalizedName = SeriesCrossMatcher.normalizeName(series.name)
        val seriesKey = series.id.takeIf { it.isNotBlank() }
            ?: normalizedName.takeIf { it.isNotBlank() }
            ?: "listing:${row.listing.listingId}"
        seriesKey to SourceShelfItem.External(
            listing = row.listing,
            detailMeasure = row.measure.name,
            detailRank = row.feedPosition + 1,
        )
    }.distinctBy { it.first }
        .map { it.second }
        .distinctBy { it.listing.listingId }
    val litresItems = litresBooks
        .filter { it.seriesPosition?.trim() == "1" }
        .distinctBy { book ->
            SeriesCrossMatcher.normalizeName(book.seriesName).takeIf { it.isNotBlank() } ?: book.id
        }
        .map { SourceShelfItem.Connected(it) }
    val combined = (audibleItems + litresItems).distinctBy { item ->
        val name = when (item) {
            is SourceShelfItem.External -> item.listing.series.firstOrNull { it.position?.trim() == "1" }?.name
            is SourceShelfItem.Connected -> item.book.seriesName
        }
        SeriesCrossMatcher.normalizeName(name.orEmpty()).takeIf { it.isNotBlank() } ?: item.key
    }
    return combined.asSequence()
        .filter { item ->
            val rating = ratingFor(item)?.takeIf { it.isPublished() }
                ?.takeIf { (it.voteCount ?: 0) >= org.readaloud.app.domain.model.PopularRanking.MIN_VOTES }
                ?: return@filter false
            val interestOk = when (item) {
                is SourceShelfItem.External -> org.readaloud.app.domain.model.InterestGenreMatcher.matchesListing(item.listing, interestGenreIds)
                is SourceShelfItem.Connected -> org.readaloud.app.domain.model.InterestGenreMatcher.matchesBook(item.book, interestGenreIds)
            }
            interestOk
        }
        .sortedWith(
            org.readaloud.app.domain.model.byPublishedRating { item: SourceShelfItem ->
                checkNotNull(ratingFor(item))
            },
        )
        .take(limit)
        .toList()
}

@HiltViewModel
class DiscoverCollectionViewModel @Inject constructor(
    private val pools: DiscoverPoolRepository,
    private val snapshots: RatingSnapshotStore,
    private val settingsRepository: SettingsRepository,
    private val profileStore: DiscoveryProfileStore,
    private val clock: DiscoveryClock,
) : ViewModel() {

    private data class RequestedArgs(val collectionId: String, val market: String?)
    private data class ConfigKey(val settings: AppSettings, val chartsEnabled: Boolean)

    private val _uiState = MutableStateFlow(DiscoverCollectionUiState())
    val uiState: StateFlow<DiscoverCollectionUiState> = _uiState.asStateFlow()

    private var lastRequestedArgs: RequestedArgs? = null
    private var latestConfig: ConfigKey? = null
    private var activeConfigKey: ConfigKey? = null
    private var loadJob: Job? = null
    private var generation = 0L

    init {
        viewModelScope.launch {
            combine(settingsRepository.settings, profileStore.chartsEnabled) { settings, chartsEnabled ->
                ConfigKey(settings, chartsEnabled)
            }.distinctUntilChanged().collect { config ->
                latestConfig = config
                val args = lastRequestedArgs ?: return@collect
                if (args.collectionId !in knownCollectionIds) return@collect
                if (activeConfigKey != config) startLoad(args, config)
            }
        }
    }

    /** Safe to repeat from composition for the same route and active configuration. */
    fun open(collectionId: String, market: String?) {
        val args = RequestedArgs(collectionId, market)
        if (lastRequestedArgs == args) return
        lastRequestedArgs = args
        activeConfigKey = null
        loadJob?.cancel()
        generation++
        if (collectionId !in knownCollectionIds) {
            _uiState.update {
                it.copy(
                    collectionId = collectionId,
                    items = emptyList(),
                    resolvedRatings = emptyMap(),
                    isLoading = false,
                    loadedOnce = true,
                    unknown = true,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                collectionId = collectionId,
                items = emptyList(),
                resolvedRatings = emptyMap(),
                isLoading = true,
                unknown = false,
            )
        }
        latestConfig?.let { startLoad(args, it) }
    }

    private fun startLoad(args: RequestedArgs, config: ConfigKey) {
        activeConfigKey = config
        val gen = ++generation
        loadJob?.cancel()
        _uiState.update {
            it.copy(
                collectionId = args.collectionId,
                items = emptyList(),
                resolvedRatings = emptyMap(),
                isLoading = true,
                unknown = false,
            )
        }
        loadJob = viewModelScope.launch {
            val settings = config.settings
            val chartsEnabled = config.chartsEnabled
            val resolvedMarket = resolveMarket(args.market, settings)
            val audibleRows = if (chartsEnabled) {
                try {
                    pools.audibleNative(resolvedMarket)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val litresBooks = if (DiscoveryScope.isEnabled(BookSource.LITRES, settings)) {
                try {
                    pools.litresPopularFree(page = 0).books
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val stored = try {
                snapshots.freshForProviders(snapshotMarkets(settings, chartsEnabled))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                emptyList()
            }
            val candidates = buildRatingCandidates(
                audibleRows = audibleRows,
                appleListings = emptyList(),
                litresBooks = litresBooks,
                extraBooks = emptyList(),
                snapshotEntries = stored,
                market = resolvedMarket,
                isSourceEnabled = { providerId ->
                    isProviderEnabled(providerId, settings, chartsEnabled)
                },
                litresLabel = defaultProviderBrandLabel(BookSource.LITRES.name, "RU"),
                audiosNowEpochMs = clock.nowEpochMs(),
            )
            val index = RatingIndex.build(candidates)
            val items = seriesStartersFromPools(
                audibleRows, litresBooks, limit = 50,
                interestGenreIds = settings.discoveryInterestGenreIds.toSet(),
                ratingFor = { item -> index.resolveShelfItem(item)?.display ?: item.rating },
            )
            val resolvedRatings = buildMap {
                for (item in items) {
                    index.resolveShelfItem(item)?.let { put(item.key, it) }
                }
            }
            if (gen != generation) return@launch
            _uiState.update {
                it.copy(
                    collectionId = args.collectionId,
                    items = items,
                    resolvedRatings = resolvedRatings,
                    isLoading = false,
                    loadedOnce = true,
                    unknown = false,
                )
            }
        }
    }

    private fun resolveMarket(explicitMarket: String?, settings: AppSettings): String {
        if (explicitMarket != null) return if (explicitMarket.uppercase(Locale.ROOT) == "GB") "GB" else "US"
        val code = Storefronts.resolve(settings.discoveryStorefront, Locale.getDefault().country).code
        return if (code == "GB") "GB" else "US"
    }

    private fun snapshotMarkets(settings: AppSettings, chartsEnabled: Boolean): Map<String, Set<String>> =
        buildMap {
            if (chartsEnabled) put(ExternalProviderId.AUDIBLE.name, setOf("US", "GB"))
            put(ExternalProviderId.APPLE_BOOKS.name, setOf("US", "GB"))
            listOf(BookSource.LITRES, BookSource.KNIGAVUHE, BookSource.AKNINGA).forEach { source ->
                if (DiscoveryScope.isEnabled(source, settings)) put(source.name, setOf("RU"))
            }
        }

    private fun isProviderEnabled(
        providerId: String,
        settings: AppSettings,
        chartsEnabled: Boolean,
    ): Boolean = when (providerId) {
        ExternalProviderId.AUDIBLE.name -> chartsEnabled
        ExternalProviderId.APPLE_BOOKS.name -> true
        else -> BookSource.entries.firstOrNull { it.name == providerId }
            ?.let { DiscoveryScope.isEnabled(it, settings) } == true
    }

    private companion object {
        val knownCollectionIds = setOf("series_starters")
    }
}
