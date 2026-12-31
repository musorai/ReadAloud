// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import org.readaloud.app.ui.components.SeriesLink
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.PopularRanking
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.repository.ExternalChartsLoader
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.screens.mybooks.libraryDate
import org.readaloud.app.util.catching

data class ChartsUiState(
    val enabled: Boolean = true,
    val loading: Boolean = true,
    val market: String = "GB",
    val rows: List<PopularRanking.Ranked.ChartRanked> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DiscoveryChartsViewModel @Inject constructor(
    private val store: DiscoveryProfileStore,
    private val charts: ExternalChartsLoader,
    savedState: SavedStateHandle,
) : ViewModel() {
    val enabled = store.chartsEnabled
    val measure = PopularRanking.Measure.entries.find { it.name == savedState.get<String>("measure") }
    private val initialMarket = savedState.get<String>("market")?.takeIf { it == "GB" || it == "US" } ?: "GB"
    private val market = MutableStateFlow(savedState.get<String>("selectedMarket") ?: initialMarket)
    private val stateHandle = savedState
    private val refresh = MutableStateFlow(0)
    val state = combine(store.chartsEnabled, market, refresh) { enabled, selected, _ -> enabled to selected }
        .flatMapLatest { (enabled, selected) ->
            flow {
                emit(ChartsUiState(enabled, enabled, selected))
                if (enabled) {
                    val rows = catching { charts.loadNative(selected) }.getOrDefault(emptyList())
                    emit(ChartsUiState(true, false, selected, rows))
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChartsUiState())

    fun select(market: String) {
        stateHandle["selectedMarket"] = market
        this.market.value = market
    }
    fun refresh() { refresh.value++ }
    fun toggle(enabled: Boolean) {
        viewModelScope.launch { store.setChartsEnabled(enabled) }
    }
}

@Composable
fun DiscoveryChartsScreen(
    onListing: (PopularRanking.Ranked.ChartRanked) -> Unit,
    onManageSources: () -> Unit = {},
    viewModel: DiscoveryChartsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selectedRows = state.rows.filter { viewModel.measure == null || it.measure == viewModel.measure }
    var showBest by rememberSaveable { mutableIntStateOf(10) }
    var showRated by rememberSaveable { mutableIntStateOf(10) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "chartsControls") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("GB" to R.string.chart_market_gb, "US" to R.string.chart_market_us).forEach { (market, label) ->
                    FilterChip(selected = state.market == market, onClick = {
                        showBest = 10
                        showRated = 10
                        viewModel.select(market)
                    }, label = { Text(stringResource(label)) })
                }
                TextButton(onClick = { viewModel.toggle(!state.enabled) }, modifier = Modifier.testTag("charts.audible")) {
                    Text(stringResource(if (state.enabled) R.string.chart_disable_audible else R.string.chart_enable_audible))
                }
            }
        }
        if (state.loading) item { CircularProgressIndicator() }
        if (!state.enabled) item {
            Text(stringResource(R.string.chart_disabled))
            TextButton(onClick = onManageSources) { Text(stringResource(R.string.settings_discovery_sources)) }
        }
        if (state.enabled && !state.loading && selectedRows.isEmpty()) item {
            Text(stringResource(R.string.chart_unavailable))
            TextButton(onClick = viewModel::refresh) { Text(stringResource(R.string.common_retry)) }
        }
        if (state.enabled && !state.loading) {
            for ((measure, limit) in listOf(
                PopularRanking.Measure.AUDIBLE_BESTSELLERS to showBest,
                PopularRanking.Measure.AUDIBLE_TOP_RATED to showRated,
            )) {
                val rows = selectedRows.filter { it.measure == measure }
                if (rows.isEmpty()) continue
                item(key = measure.name) {
                    Text(stringResource(chartTitle(measure)), style = MaterialTheme.typography.titleLarge)
                    if (measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS) {
                        Text(stringResource(R.string.chart_bestsellers_order))
                    } else {
                        Text(stringResource(R.string.profile_top_order, PopularRanking.MIN_VOTES))
                    }
                    rows.first().observedAt?.let { Text(stringResource(R.string.chart_checked, libraryDate(it))) }
                }
                items(rows.take(limit), key = { "${measure.name}:${it.listing.provider.name}:${it.listing.listingId}" }) { row ->
                    val listing = row.listing
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onListing(row) }.padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BookCover(
                            coverUrl = listing.coverUrl,
                            modifier = Modifier.size(width = 54.dp, height = 76.dp)
                                .testTag("charts.cover.${listing.listingId}"),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(listing.title,
                                style = MaterialTheme.typography.titleMedium)
                            listing.author?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            SeriesLink(listing)
                            val rating = listing.rating?.takeIf { it.isPublished() }
                            if (rating != null) {
                                org.readaloud.app.ui.components.PublishedRating(rating, listing.narrator, detailed = true)
                            } else {
                                Text(stringResource(R.string.chart_no_published_rating),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (limit < rows.size) item(key = "${measure.name}.more") {
                    TextButton(onClick = {
                        if (measure == PopularRanking.Measure.AUDIBLE_BESTSELLERS) showBest += 10 else showRated += 10
                    }) { Text(stringResource(R.string.chart_more)) }
                }
            }
        }
    }
}

internal fun chartTitle(measure: PopularRanking.Measure) = when (measure) {
    PopularRanking.Measure.AUDIBLE_BESTSELLERS -> R.string.popular_measure_audible_best
    PopularRanking.Measure.AUDIBLE_TOP_RATED -> R.string.popular_measure_audible_top
    PopularRanking.Measure.FEED_POPULARITY -> R.string.popular_measure_litres
    PopularRanking.Measure.LISTENERS -> R.string.popular_measure_listeners
    PopularRanking.Measure.RATING -> R.string.popular_measure_rating
}
