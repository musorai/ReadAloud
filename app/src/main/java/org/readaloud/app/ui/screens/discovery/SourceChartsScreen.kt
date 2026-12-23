package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.screens.search.sourceLabelRes

object SourceChartsTags {
    const val SHELF = "discover.sourceShelf"
    const val SHELF_LIST = "discover.sourceShelf.list"
    const val SOURCE_BUTTON = "discover.sourceShelf.source"
    const val MEASURE_POPULAR = "discover.sourceShelf.measure.POPULAR"
    const val MEASURE_TOP_RATED = "discover.sourceShelf.measure.TOP_RATED"
    const val SEE_ALL = "discover.sourceShelf.seeAll"
    const val LOADING = "sourceShelf.loading"
    const val EMPTY = "sourceShelf.empty"
    const val ERROR = "sourceShelf.error"
    const val RETRY = "sourceShelf.retry"
    const val ENABLE_AUDIBLE = "sourceShelf.enableAudible"
    const val SERIES_TAG = "discover.seriesTag"
    const val PAGE_LIST = "discover.sourceCharts.list"
    const val MARKET_US = "discover.sourceCharts.market.US"
    const val MARKET_GB = "discover.sourceCharts.market.GB"

    fun sourceOption(source: ShelfSource) = "discover.sourceShelf.source.${source.key}"
    fun cardTag(index: Int) = "discover.sourceShelf.card.$index"
    fun sourceChip(source: ShelfSource) = "discover.sourceCharts.source.${source.key}"
    fun measureTab(measure: ShelfMeasure) = "discover.sourceCharts.measure.${measure.name}"
    fun rowTag(index: Int) = "discover.sourceCharts.row.$index"
    fun externalCoverTag(listingId: String) = "charts.cover.$listingId"
}

fun sourceShelfTitle(source: ShelfSource): String = when (source) {
    ShelfSource.AUDIBLE -> "Audible"
    ShelfSource.APPLE -> "Apple Books"
    ShelfSource.LITRES -> "Litres"
}

private fun String?.cleanOrNull(): String? = this?.takeIf { it.isNotBlank() }

/**
 * Compact landing shelf over the selected source's native feed. Measure switches
 * project from the ViewModel's raw pool cache without re-fetching.
 */
@Composable
fun SourceChartsShelf(
    onOpenSourcePage: (ShelfSource, ShelfMeasure) -> Unit,
    onExternalItem: (SourceShelfItem.External) -> Unit,
    onConnectedBook: (Book) -> Unit,
    viewModel: SourceChartsViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }

    Card(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(SourceChartsTags.SHELF)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.discover_top_by_source),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    TextButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.testTag(SourceChartsTags.SOURCE_BUTTON),
                    ) {
                        Text(sourceShelfTitle(state.selectedSource), maxLines = 1)
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        state.availableSources.forEach { source ->
                            DropdownMenuItem(
                                text = { Text(sourceShelfTitle(source)) },
                                onClick = {
                                    menuOpen = false
                                    viewModel.selectSource(source)
                                },
                                modifier = Modifier.testTag(SourceChartsTags.sourceOption(source)),
                            )
                        }
                        if (ShelfSource.AUDIBLE !in state.availableSources) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.chart_enable_audible)) },
                                onClick = {
                                    menuOpen = false
                                    viewModel.setChartsEnabled(true)
                                },
                                modifier = Modifier.testTag(SourceChartsTags.ENABLE_AUDIBLE),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.measure == ShelfMeasure.POPULAR,
                        onClick = { viewModel.selectMeasure(ShelfMeasure.POPULAR) },
                        label = { Text(stringResource(R.string.source_shelf_popular), maxLines = 1) },
                        modifier = Modifier.testTag(SourceChartsTags.MEASURE_POPULAR),
                    )
                    FilterChip(
                        selected = state.measure == ShelfMeasure.TOP_RATED,
                        onClick = { viewModel.selectMeasure(ShelfMeasure.TOP_RATED) },
                        label = { Text(stringResource(R.string.profile_top_rated), maxLines = 1) },
                        modifier = Modifier.testTag(SourceChartsTags.MEASURE_TOP_RATED),
                    )
                }
                TextButton(
                    onClick = { onOpenSourcePage(state.selectedSource, state.measure) },
                    modifier = Modifier.testTag(SourceChartsTags.SEE_ALL),
                ) {
                    Text(stringResource(R.string.home_see_all), maxLines = 1)
                }
            }

            SourceMeasureHeader(state)

            when {
                state.loading -> Box(
                    modifier = Modifier.fillMaxWidth().height(150.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.testTag(SourceChartsTags.LOADING))
                }
                state.error -> ShelfMessage(
                    textRes = R.string.source_shelf_error,
                    tag = SourceChartsTags.ERROR,
                    onRetry = viewModel::refresh,
                )
                state.items.isEmpty() -> Text(
                    text = stringResource(R.string.source_shelf_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp).testTag(SourceChartsTags.EMPTY),
                )
                else -> LazyRow(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(SourceChartsTags.SHELF_LIST),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(
                        items = state.items.take(SHELF_CARD_LIMIT),
                        key = { _, item -> item.key },
                    ) { index, item ->
                        ShelfCoverCard(
                            index = index,
                            item = item,
                            onClick = { openShelfItem(item, onExternalItem, onConnectedBook) },
                        )
                    }
                }
            }
        }
    }
}

private const val SHELF_CARD_LIMIT = 20

private fun openShelfItem(
    item: SourceShelfItem,
    onExternalItem: (SourceShelfItem.External) -> Unit,
    onConnectedBook: (Book) -> Unit,
) {
    when (item) {
        is SourceShelfItem.External -> onExternalItem(item)
        is SourceShelfItem.Connected -> onConnectedBook(item.book)
    }
}

@Composable
private fun ShelfCoverCard(index: Int, item: SourceShelfItem, onClick: () -> Unit) {
    val coverTag = when (item) {
        is SourceShelfItem.External -> SourceChartsTags.externalCoverTag(item.listing.listingId)
        is SourceShelfItem.Connected -> "charts.cover.rec.${item.book.source.name}.${item.book.id}"
    }
    Column(
        modifier = Modifier
            .width(108.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .testTag(SourceChartsTags.cardTag(index)),
    ) {
        Box(modifier = Modifier.width(108.dp).height(162.dp)) {
            BookCover(
                coverUrl = item.coverUrl,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).testTag(coverTag),
            )
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
            ) {
                Text(
                    text = "${index + 1}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = item.title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (!item.author.isNullOrBlank()) {
            Text(
                text = item.author.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ShelfSeriesTag(item)
    }
}

@Composable
private fun ShelfSeriesTag(item: SourceShelfItem) {
    val (name, position) = when (item) {
        is SourceShelfItem.External -> item.listing.series.firstOrNull()?.name to item.listing.series.firstOrNull()?.position
        is SourceShelfItem.Connected -> item.book.seriesName to item.book.seriesPosition
    }
    val cleanName = name.cleanOrNull() ?: return
    SeriesPill(name = cleanName, position = position.cleanOrNull())
}

@Composable
private fun SeriesPill(name: String, position: String?) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(4.dp),
        modifier = Modifier.padding(top = 4.dp).testTag(SourceChartsTags.SERIES_TAG),
    ) {
        Text(
            text = if (position != null) "$name · $position" else name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SourceMeasureHeader(state: SourceChartsUiState) {
    Text(
        text = stringResource(state.metricLabelRes),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 6.dp),
    )
    Text(
        text = state.orderNoteArg?.let { stringResource(state.orderNoteRes, it) }
            ?: stringResource(state.orderNoteRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ShelfMessage(textRes: Int, tag: String, onRetry: () -> Unit) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(tag),
        )
        TextButton(onClick = onRetry, modifier = Modifier.testTag(SourceChartsTags.RETRY)) {
            Text(stringResource(R.string.common_retry))
        }
    }
}

/**
 * Full Top by source page: source, measure and US/GB market controls over ranked
 * rows. Native positions are only passed as published detail ranks; pool-only
 * orders pass null rank to the detail page.
 */
@Composable
fun SourceChartsScreen(
    initialSourceKey: String?,
    initialMeasureName: String?,
    onExternalItem: (SourceShelfItem.External) -> Unit,
    onConnectedBook: (Book) -> Unit,
    viewModel: SourceChartsViewModel = hiltViewModel(),
) {
    LaunchedEffect(viewModel) {
        viewModel.applyInitialSelection(initialSourceKey, initialMeasureName)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(SourceChartsTags.PAGE_LIST),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "source_controls") {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.availableSources.forEach { source ->
                        FilterChip(
                            selected = state.selectedSource == source,
                            onClick = { viewModel.selectSource(source) },
                            label = { Text(sourceShelfTitle(source), maxLines = 1) },
                            modifier = Modifier.testTag(SourceChartsTags.sourceChip(source)),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.measure == ShelfMeasure.POPULAR,
                        onClick = { viewModel.selectMeasure(ShelfMeasure.POPULAR) },
                        label = { Text(stringResource(R.string.source_shelf_popular), maxLines = 1) },
                        modifier = Modifier.testTag(SourceChartsTags.measureTab(ShelfMeasure.POPULAR)),
                    )
                    FilterChip(
                        selected = state.measure == ShelfMeasure.TOP_RATED,
                        onClick = { viewModel.selectMeasure(ShelfMeasure.TOP_RATED) },
                        label = { Text(stringResource(R.string.profile_top_rated), maxLines = 1) },
                        modifier = Modifier.testTag(SourceChartsTags.measureTab(ShelfMeasure.TOP_RATED)),
                    )
                }
                if (state.selectedSource != ShelfSource.LITRES) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = state.market == "US",
                            onClick = { viewModel.selectMarket("US") },
                            label = { Text(stringResource(R.string.chart_market_us)) },
                            modifier = Modifier.testTag(SourceChartsTags.MARKET_US),
                        )
                        FilterChip(
                            selected = state.market == "GB",
                            onClick = { viewModel.selectMarket("GB") },
                            label = { Text(stringResource(R.string.chart_market_gb)) },
                            modifier = Modifier.testTag(SourceChartsTags.MARKET_GB),
                        )
                    }
                }
                SourceMeasureHeader(state)
                if (ShelfSource.AUDIBLE !in state.availableSources) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.source_audible_disabled_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { viewModel.setChartsEnabled(true) },
                            modifier = Modifier.testTag(SourceChartsTags.ENABLE_AUDIBLE),
                        ) {
                            Text(stringResource(R.string.chart_enable_audible))
                        }
                    }
                }
            }
        }

        when {
            state.loading -> item(key = "loading") {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag(SourceChartsTags.LOADING))
                }
            }
            state.error -> item(key = "error") {
                ShelfMessage(
                    textRes = R.string.source_shelf_error,
                    tag = SourceChartsTags.ERROR,
                    onRetry = viewModel::refresh,
                )
            }
            state.items.isEmpty() -> item(key = "empty") {
                Text(
                    text = stringResource(R.string.source_shelf_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp).testTag(SourceChartsTags.EMPTY),
                )
            }
            else -> itemsIndexed(
                items = state.items,
                key = { _, item -> item.key },
            ) { index, item ->
                SourceRankedRow(
                    index = index,
                    item = item,
                    measureLabelRes = state.metricLabelRes,
                    onClick = { openShelfItem(item, onExternalItem, onConnectedBook) },
                )
            }
        }
    }
}

@Composable
private fun SourceRankedRow(
    index: Int,
    item: SourceShelfItem,
    measureLabelRes: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp)
            .testTag(SourceChartsTags.rowTag(index)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "${(item as? SourceShelfItem.External)?.detailRank ?: (index + 1)}",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(24.dp),
        )
        val coverTag = when (item) {
            is SourceShelfItem.External -> SourceChartsTags.externalCoverTag(item.listing.listingId)
            is SourceShelfItem.Connected -> "charts.cover.rec.${item.book.source.name}.${item.book.id}"
        }
        BookCover(
            coverUrl = item.coverUrl,
            modifier = Modifier.width(48.dp).height(72.dp).clip(RoundedCornerShape(4.dp)).testTag(coverTag),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!item.author.isNullOrBlank()) {
                Text(
                    text = item.author.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val sourceText = when (item) {
                is SourceShelfItem.External -> "${item.listing.provider.displayName} · ${item.listing.storefront}"
                is SourceShelfItem.Connected -> stringResource(sourceLabelRes(item.book.source))
            }
            Text(
                text = "$sourceText · " + stringResource(measureLabelRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            item.rating?.takeIf { it.isPublished() }?.let { rating -> RatingLine(rating) }
            ShelfSeriesTag(item)
        }
        Icon(
            imageVector = if (item is SourceShelfItem.External) {
                Icons.AutoMirrored.Filled.OpenInNew
            } else {
                Icons.Filled.BookmarkBorder
            },
            contentDescription = if (item is SourceShelfItem.External) {
                stringResource(R.string.external_listing_open)
            } else {
                null
            },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun RatingLine(rating: AttributedRating) {
    val votes = rating.voteCount
    Text(
        text = if (votes != null) {
            String.format("★ %.1f · %,d", rating.score, votes)
        } else {
            String.format("★ %.1f", rating.score)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
