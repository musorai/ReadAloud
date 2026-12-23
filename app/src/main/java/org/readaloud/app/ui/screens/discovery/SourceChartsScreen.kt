package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover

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
    const val METRIC_BUTTON = "discover.sourceCharts.metricButton"
    const val MARKET_BUTTON = "discover.sourceCharts.marketButton"
    const val PAGE_FILTER = "discover.sourceCharts.filterButton"
    const val INFO_BUTTON = "discover.sourceCharts.infoButton"
    const val INFO_DIALOG = "discover.sourceCharts.infoDialog"
    const val CLASSIC_CHARTS_ITEM = "discover.charts"

    fun rankTag(index: Int) = "discover.sourceShelf.rank.$index"
    fun cardRatingTag(index: Int) = "discover.sourceShelf.rating.$index"
    fun cardSourceTag(index: Int) = "discover.sourceShelf.sourceLabel.$index"
    fun sourceOption(source: ShelfSource) = "discover.sourceShelf.source.${source.key}"
    fun cardTag(index: Int) = "discover.sourceShelf.card.$index"
    fun sourceChip(source: ShelfSource) = "discover.sourceCharts.source.${source.key}"
    fun measureTab(measure: ShelfMeasure) = "discover.sourceCharts.measure.${measure.name}"
    fun rowTag(index: Int) = "discover.sourceCharts.row.$index"
    fun externalCoverTag(listingId: String) = "charts.cover.$listingId"
}

@Composable
fun sourceSelectorLabel(source: ShelfSource, market: String): String = when (source) {
    ShelfSource.AUDIBLE -> "Audible $market"
    ShelfSource.APPLE -> "Apple Books"
    ShelfSource.LITRES -> "Litres"
}

private fun String?.nonBlankOrNull(): String? = this?.takeIf { it.isNotBlank() }

private fun positionOf(item: SourceShelfItem): String? = when (item) {
    is SourceShelfItem.External -> item.listing.series.firstOrNull()?.position
    is SourceShelfItem.Connected -> item.book.seriesPosition
}.nonBlankOrNull()?.trim()?.trimEnd('.')

private fun hasSeries(item: SourceShelfItem): Boolean {
    val name = when (item) {
        is SourceShelfItem.External -> item.listing.series.firstOrNull()?.name
        is SourceShelfItem.Connected -> item.book.seriesName
    }
    return !name.isNullOrBlank()
}

/** Exact Bk N badge label from the approved wireframe (requires both name and position). */
@Composable
private fun bkBadgeLabel(item: SourceShelfItem): String? {
    val pos = positionOf(item) ?: return null
    if (!hasSeries(item)) return null
    return stringResource(R.string.series_bk_tag, pos)
}

/** Compact vote formatting matching wireframe fmtNum (1.4k, 14k, 1.2M). */
private fun compactVotes(votes: Int?): String? {
    val n = votes ?: return null
    return when {
        n >= 1_000_000 -> String.format(Locale.US, "%.1f", n / 1_000_000.0).removeSuffix(".0") + "M"
        n >= 10_000 -> String.format(Locale.US, "%.0f", n / 1_000.0) + "k"
        n >= 1_000 -> String.format(Locale.US, "%.1f", n / 1_000.0).removeSuffix(".0") + "k"
        else -> n.toString()
    }
}

@Composable
private fun metricButtonLabelRes(source: ShelfSource, measure: ShelfMeasure): Int = when (source) {
    ShelfSource.AUDIBLE -> when (measure) {
        ShelfMeasure.TOP_RATED -> R.string.profile_top_rated
        ShelfMeasure.POPULAR -> R.string.source_shelf_popular
    }
    ShelfSource.APPLE -> when (measure) {
        ShelfMeasure.TOP_RATED -> R.string.source_top_rated_in_chart
        ShelfMeasure.POPULAR -> R.string.source_apple_chart_short
    }
    ShelfSource.LITRES -> when (measure) {
        ShelfMeasure.TOP_RATED -> R.string.source_top_rated_in_feed
        ShelfMeasure.POPULAR -> R.string.source_popular_feed_short
    }
}

@Composable
private fun sourceSubline(state: SourceChartsUiState): String = stringResource(
    state.orderNoteRes,
    *listOfNotNull(state.orderNoteArg).toTypedArray(),
)

/**
 * Wireframe coverRailHTML: underline switch tabs [Top rated] [Popular] on the
 * left and one compact [Audible US v] selector pill on the right on the SAME
 * row, followed by one short caption line and a clean 2:3 cover rail.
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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(SourceChartsTags.SHELF),
    ) {
        // .shelf-switch: one row, underline text tabs left + outlined selector pill right.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                UnderlineSwitchTab(
                    label = stringResource(R.string.profile_top_rated),
                    selected = state.measure == ShelfMeasure.TOP_RATED,
                    onClick = { viewModel.selectMeasure(ShelfMeasure.TOP_RATED) },
                    tag = SourceChartsTags.MEASURE_TOP_RATED,
                )
                UnderlineSwitchTab(
                    label = stringResource(R.string.source_shelf_popular),
                    selected = state.measure == ShelfMeasure.POPULAR,
                    onClick = { viewModel.selectMeasure(ShelfMeasure.POPULAR) },
                    tag = SourceChartsTags.MEASURE_POPULAR,
                )
            }

            Box {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .testTag(SourceChartsTags.SOURCE_BUTTON)
                        .clickable { menuOpen = true },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        Text(
                            text = sourceSelectorLabel(state.selectedSource, state.market),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    state.availableSources.forEach { source ->
                        DropdownMenuItem(
                            text = { Text(sourceSelectorLabel(source, state.market)) },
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

        // One concise caption line + inline See all on the same row (no extra vertical band).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sourceSubline(state),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = { onOpenSourcePage(state.selectedSource, state.measure) },
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .testTag(SourceChartsTags.SEE_ALL),
            ) {
                Text(
                    stringResource(R.string.home_see_all),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        when {
            state.loading -> Box(
                modifier = Modifier.fillMaxWidth().height(220.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.testTag(SourceChartsTags.LOADING))
            }
            state.error -> Row(
                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.source_shelf_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(SourceChartsTags.ERROR),
                )
                TextButton(
                    onClick = viewModel::refresh,
                    modifier = Modifier.testTag(SourceChartsTags.RETRY),
                ) { Text(stringResource(R.string.common_retry)) }
            }
            state.items.isEmpty() -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.source_shelf_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag(SourceChartsTags.EMPTY),
                )
                TextButton(
                    onClick = viewModel::refresh,
                    modifier = Modifier.testTag(SourceChartsTags.RETRY),
                ) { Text(stringResource(R.string.common_retry)) }
            }
            else -> LazyRow(
                state = rememberLazyListState(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 6.dp)
                    .testTag(SourceChartsTags.SHELF_LIST),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                itemsIndexed(
                    items = state.items.take(SHELF_CARD_LIMIT),
                    key = { _, item -> item.key },
                ) { index, item ->
                    ShelfCoverCard(
                        index = index,
                        item = item,
                        state = state,
                        onClick = { openShelfItem(item, onExternalItem, onConnectedBook) },
                    )
                }
            }
        }
    }
}

private const val SHELF_CARD_LIMIT = 12

@Composable
private fun UnderlineSwitchTab(label: String, selected: Boolean, onClick: () -> Unit, tag: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .widthIn(min = 48.dp)
            .width(IntrinsicSize.Max)
            .selectable(selected = selected, onClick = onClick)
            .testTag(tag),
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .background(
                    if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    RoundedCornerShape(3.dp),
                ),
        )
    }
}

@Composable
private fun ShelfCoverCard(
    index: Int,
    item: SourceShelfItem,
    state: SourceChartsUiState,
    onClick: () -> Unit,
) {
    val coverTag = when (item) {
        is SourceShelfItem.External -> SourceChartsTags.externalCoverTag(item.listing.listingId)
        is SourceShelfItem.Connected -> "charts.cover.rec.${item.book.source.name}.${item.book.id}"
    }
    val bk = bkBadgeLabel(item)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
        modifier = Modifier
            .width(125.dp)
            .testTag(SourceChartsTags.cardTag(index)),
    ) {
        Column(
            modifier = Modifier.clickable(onClick = onClick),
        ) {
            Box(modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                BookCover(
                    coverUrl = item.coverUrl,
                    modifier = Modifier.fillMaxSize().testTag(coverTag),
                )
                // .rank-badge: top-left dark badge.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .widthIn(min = 23.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xDB0F1410))
                        .testTag(SourceChartsTags.rankTag(index)),
                ) {
                    Text(
                        text = "${index + 1}",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 5.dp),
                    )
                }
                // .series-badge-cover: bottom-left Bk N badge on the cover.
                if (bk != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xDB141E17))
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                            .testTag(SourceChartsTags.SERIES_TAG),
                    ) {
                        Text(
                            text = bk,
                            color = Color(0xFFD8F2D5),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Column(modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 8.dp)) {
                Text(
                    text = item.title,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.heightIn(min = 29.dp),
                )
                if (!item.author.isNullOrBlank()) {
                    Text(
                        text = item.author.orEmpty(),
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                ShelfCardMetric(item = item, measure = state.measure, index = index)
                Text(
                    text = if (state.selectedSource == ShelfSource.LITRES) {
                        stringResource(R.string.source_litres_free)
                    } else {
                        sourceSelectorLabel(state.selectedSource, state.market)
                    },
                    fontSize = 9.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp).testTag(SourceChartsTags.cardSourceTag(index)),
                )
            }
        }
    }
}

@Composable
private fun ShelfCardMetric(item: SourceShelfItem, measure: ShelfMeasure, index: Int) {
    val published = item.rating?.takeIf { it.isPublished() }
    if (published != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp).testTag(SourceChartsTags.cardRatingTag(index)),
        ) {
            Icon(
                Icons.Filled.Star,
                contentDescription = null,
                tint = Color(0xFFF0BE5B),
                modifier = Modifier.size(12.dp),
            )
            Spacer(Modifier.width(2.dp))
            val scoreText = String.format(LocalConfiguration.current.locales[0], "%.1f", published.score)
            val votesText = compactVotes(published.voteCount)
            Text(
                text = if (votesText != null) "$scoreText ($votesText)" else scoreText,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Text(
            text = if (measure == ShelfMeasure.POPULAR) {
                stringResource(R.string.card_rank_position, index + 1)
            } else {
                stringResource(R.string.card_no_rating_yet)
            },
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(top = 4.dp).testTag(SourceChartsTags.cardRatingTag(index)),
        )
    }
}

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

/**
 * Top by source app bar per A2 wireframe: back + title + info action (opens
 * provenance dialog with classic Audible charts link, never a banner wall).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SourceChartsTopBar(
    onBack: () -> Unit,
    onOpenClassicCharts: () -> Unit,
) {
    var infoOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text(stringResource(R.string.discover_top_by_source)) },
        navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.testTag("nav.back")) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.nav_back),
                )
            }
        },
        actions = {
            IconButton(
                onClick = { infoOpen = true },
                modifier = Modifier.testTag(SourceChartsTags.INFO_BUTTON),
            ) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = stringResource(R.string.discover_rating_details),
                )
            }
        },
    )
    if (infoOpen) {
        AlertDialog(
            onDismissRequest = { infoOpen = false },
            title = { Text(stringResource(R.string.discover_top_by_source)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.source_sub_audible_top, org.readaloud.app.domain.model.PopularRanking.MIN_VOTES) +
                            "\n" + stringResource(R.string.source_sub_audible_pop) +
                            "\n" + stringResource(R.string.source_sub_apple_pop) +
                            "\n" + stringResource(R.string.source_sub_litres_pop),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(
                        onClick = {
                            infoOpen = false
                            onOpenClassicCharts()
                        },
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .testTag(SourceChartsTags.CLASSIC_CHARTS_ITEM),
                    ) {
                        Text(stringResource(R.string.classic_audible_charts))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { infoOpen = false }) {
                    Text(stringResource(R.string.discover_done))
                }
            },
            modifier = Modifier.testTag(SourceChartsTags.INFO_DIALOG),
        )
    }
}

/**
 * Full Top by source page per A2 + Option C ranked rows:
 * one fitted source chip row, one boxed action row (metric v | market v | Filter),
 * one concise caption line, and rank-gutter rows with Bk N tags and star ratings.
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
    var metricMenuOpen by remember { mutableStateOf(false) }
    var marketMenuOpen by remember { mutableStateOf(false) }
    var filterDialogOpen by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(SourceChartsTags.PAGE_LIST),
        contentPadding = PaddingValues(vertical = 6.dp),
    ) {
        item(key = "controls") {
            Column {
                // .chip-strip: fitted single row of compact source chips.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.availableSources.forEach { source ->
                        FilterChip(
                            selected = state.selectedSource == source,
                            onClick = { viewModel.selectSource(source) },
                            label = {
                                Text(
                                    sourceSelectorLabel(source, state.market),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp,
                                )
                            },
                            modifier = Modifier.heightIn(min = 32.dp).testTag(SourceChartsTags.sourceChip(source)),
                        )
                    }
                }

                // .action-bar: boxed dropdown buttons [Top rated v] [US market v] [Filter].
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1.25f)) {
                        WireActionButton(
                            text = stringResource(metricButtonLabelRes(state.selectedSource, state.measure)),
                            onClick = { metricMenuOpen = true },
                            leadingIcon = null,
                            tag = SourceChartsTags.METRIC_BUTTON,
                        )
                        DropdownMenu(expanded = metricMenuOpen, onDismissRequest = { metricMenuOpen = false }) {
                            listOf(ShelfMeasure.TOP_RATED, ShelfMeasure.POPULAR).forEach { m ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(metricButtonLabelRes(state.selectedSource, m))) },
                                    onClick = {
                                        metricMenuOpen = false
                                        viewModel.selectMeasure(m)
                                    },
                                    modifier = Modifier.testTag(SourceChartsTags.measureTab(m)),
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        if (state.selectedSource != ShelfSource.LITRES) {
                            WireActionButton(
                                text = stringResource(R.string.market_label_short, state.market),
                                onClick = { marketMenuOpen = true },
                                leadingIcon = null,
                                tag = SourceChartsTags.MARKET_BUTTON,
                            )
                            DropdownMenu(expanded = marketMenuOpen, onDismissRequest = { marketMenuOpen = false }) {
                                listOf("US", "GB").forEach { code ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.market_label_short, code)) },
                                        onClick = {
                                            marketMenuOpen = false
                                            viewModel.selectMarket(code)
                                        },
                                        modifier = Modifier.testTag(
                                            if (code == "US") SourceChartsTags.MARKET_US else SourceChartsTags.MARKET_GB,
                                        ),
                                    )
                                }
                            }
                        } else {
                            WireActionButton(
                                text = stringResource(R.string.free_feed_short),
                                onClick = { filterDialogOpen = true },
                                leadingIcon = null,
                                tag = SourceChartsTags.MARKET_BUTTON,
                            )
                        }
                    }
                    WireActionButton(
                        text = stringResource(R.string.discover_filter_button),
                        onClick = { filterDialogOpen = true },
                        leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        tag = SourceChartsTags.PAGE_FILTER,
                        modifier = Modifier.weight(0.85f),
                        chevron = false,
                    )
                }

                Text(
                    text = sourceSubline(state),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
                )
            }
        }

        when {
            state.loading -> item(key = "loading") {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.testTag(SourceChartsTags.LOADING))
                }
            }
            state.error -> item(key = "error") {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.source_shelf_error),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag(SourceChartsTags.ERROR),
                    )
                    TextButton(onClick = viewModel::refresh, modifier = Modifier.testTag(SourceChartsTags.RETRY)) {
                        Text(stringResource(R.string.common_retry))
                    }
                }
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
                    onClick = { openShelfItem(item, onExternalItem, onConnectedBook) },
                )
            }
        }
    }

    if (filterDialogOpen) {
        AlertDialog(
            onDismissRequest = { filterDialogOpen = false },
            title = { Text(stringResource(R.string.discover_filter_button)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.discover_filter_sources),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                        state.availableSources.forEach { source ->
                            FilterChip(
                                selected = state.selectedSource == source,
                                onClick = { viewModel.selectSource(source) },
                                label = { Text(sourceSelectorLabel(source, state.market), fontSize = 11.sp, maxLines = 1) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = state.measure == ShelfMeasure.TOP_RATED,
                            onClick = { viewModel.selectMeasure(ShelfMeasure.TOP_RATED) },
                            label = { Text(stringResource(R.string.profile_top_rated), maxLines = 1) },
                        )
                        FilterChip(
                            selected = state.measure == ShelfMeasure.POPULAR,
                            onClick = { viewModel.selectMeasure(ShelfMeasure.POPULAR) },
                            label = { Text(stringResource(R.string.source_shelf_popular), maxLines = 1) },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { filterDialogOpen = false }) {
                    Text(stringResource(R.string.discover_done))
                }
            },
        )
    }
}

@Composable
private fun WireActionButton(
    text: String,
    onClick: () -> Unit,
    leadingIcon: (@Composable () -> Unit)?,
    tag: String,
    modifier: Modifier = Modifier,
    chevron: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        modifier = modifier.height(38.dp).testTag(tag),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (chevron) {
        Spacer(Modifier.width(2.dp))
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
        )
        }
    }
}

@Composable
private fun SourceRankedRow(
    index: Int,
    item: SourceShelfItem,
    onClick: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 88.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag(SourceChartsTags.rowTag(index)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${index + 1}",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = if (index < 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(22.dp),
            )
            Spacer(Modifier.width(9.dp))
            val coverTag = when (item) {
                is SourceShelfItem.External -> SourceChartsTags.externalCoverTag(item.listing.listingId)
                is SourceShelfItem.Connected -> "charts.cover.rec.${item.book.source.name}.${item.book.id}"
            }
            BookCover(
                coverUrl = item.coverUrl,
                modifier = Modifier
                    .width(48.dp)
                    .height(72.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .testTag(coverTag),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    fontSize = 13.5.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!item.author.isNullOrBlank()) {
                    Text(
                        text = item.author.orEmpty(),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    val bk = bkBadgeLabel(item)
                    if (bk != null) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = bk,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                    }
                    PublishedMetaLine(item = item, index = index)
                }
            }
            Spacer(Modifier.width(6.dp))
            if (item is SourceShelfItem.External) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(28.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = stringResource(R.string.external_listing_open),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                    Text(
                        text = stringResource(R.string.open_short),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Icon(
                    Icons.Filled.BookmarkBorder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun PublishedMetaLine(item: SourceShelfItem, index: Int) {
    val published = item.rating?.takeIf { it.isPublished() }
    if (published != null) {
        val score = String.format(LocalConfiguration.current.locales[0], "%.1f", published.score)
        val text = published.voteCount?.let { votes ->
            stringResource(R.string.source_rating_votes, score, String.format(LocalConfiguration.current.locales[0], "%,d", votes))
        } ?: stringResource(R.string.rating_score_only, score)
        Text(
            text = text,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        Text(
            text = stringResource(R.string.card_rank_position, index + 1),
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
