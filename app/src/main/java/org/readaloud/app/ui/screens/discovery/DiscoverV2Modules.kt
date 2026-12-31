// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.ResolvedCardRating
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.CompactPublishedRating
import org.readaloud.app.ui.components.GENRE_LABEL_RES
import org.readaloud.app.ui.components.bookAttributedRating
import org.readaloud.app.ui.screens.search.sourceLabelRes

enum class IntentAction { UNDER_2H, CLASSICS, DRAMA_COMEDY, LIBRARY }

internal data class RuntimeLabel(val hours: Int, val minutes: Int, val isHours: Boolean)

internal fun runtimeLabelFor(durationMs: Long?): RuntimeLabel? {
    if (durationMs == null || durationMs <= 0L) return null
    val totalMin = (durationMs / 60_000L).toInt()
    if (totalMin <= 0) return null
    return if (totalMin >= 60) {
        RuntimeLabel(totalMin / 60, totalMin % 60, true)
    } else {
        RuntimeLabel(0, totalMin, false)
    }
}

@Composable
internal fun runtimeLabelText(ms: Long?): String? {
    val label = runtimeLabelFor(ms) ?: return null
    return if (label.isHours) {
        stringResource(R.string.discover_v2_runtime_hm, label.hours, label.minutes)
    } else {
        stringResource(R.string.discover_v2_runtime_m, label.minutes)
    }
}

internal fun openClassicsSourcesFor(enabled: List<BookSource>): List<BookSource> = enabled.filter {
    it != BookSource.ABS_SERVER && DiscoveryGenres.action("classics", it) != null
}

internal fun dramaComedySourcesFor(enabled: List<BookSource>): List<BookSource> = enabled.filter {
    DiscoveryGenres.action("drama_comedy", it) != null || DiscoveryGenres.action("humor", it) != null
}

internal fun runtimeKnownSourcesFor(enabled: List<BookSource>): List<BookSource> = enabled.filter {
    it == BookSource.LIBRIVOX || it == BookSource.KNIGAVUHE
}

@Composable
internal fun HeaderActionLink(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    withChevron: Boolean = true,
) {
    Row(
        modifier = Modifier
            .then(modifier)
            .height(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        if (withChevron) {
            Spacer(Modifier.width(2.dp))
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
internal fun DiscoverSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    titleExtras: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (titleExtras != null) titleExtras()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (actions != null) actions()
        }
    }
}

@Composable
internal fun GenreSpotlightModule(
    state: DiscoverFeedUiState,
    onSelectGenre: (String) -> Unit,
    onPersonalize: () -> Unit,
    onSeeAll: () -> Unit,
    onBookClick: (Book) -> Unit,
    resolvedFor: (Book) -> ResolvedCardRating?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val genreTitle = GENRE_LABEL_RES[state.activeInterestGenreId]?.let { stringResource(it) }
        ?: state.activeInterestGenreId
    Column(Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_GENRE)) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp)
                .height(14.dp),
        ) {
            Text(
                text = stringResource(
                    if (state.isColdStartInterest) {
                        R.string.discover_v2_genre_spotlight_eyebrow
                    } else {
                        R.string.discover_v2_from_interests_eyebrow
                    },
                ),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DiscoverSectionHeader(
            title = genreTitle,
            titleExtras = if (state.interestGenreIds.size > 1) {
                {
                    Box {
                        Box(
                            Modifier
                                .size(28.dp)
                                .testTag(DiscoverV2Tags.INTEREST_GENRE_DROPDOWN)
                                .clickable { menuOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            state.interestGenreIds.forEach { id ->
                                DropdownMenuItem(
                                    text = {
                                        Text(GENRE_LABEL_RES[id]?.let { stringResource(it) } ?: id)
                                    },
                                    onClick = {
                                        menuOpen = false
                                        onSelectGenre(id)
                                    },
                                )
                            }
                        }
                    }
                }
            } else {
                null
            },
            actions = {
                HeaderActionLink(
                    text = stringResource(R.string.discover_v2_personalize),
                    onClick = onPersonalize,
                    modifier = Modifier.testTag(DiscoverV2Tags.PERSONALIZE_GENRE),
                    withChevron = false,
                )
                Spacer(Modifier.width(4.dp))
                HeaderActionLink(
                    text = stringResource(R.string.home_see_all),
                    onClick = onSeeAll,
                    modifier = Modifier.testTag(DiscoverV2Tags.SEE_ALL_GENRE),
                )
            },
        )
        if (state.isColdStartInterest) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .height(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Outlined.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.discover_v2_pick_genres_strip),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().height(246.dp).padding(top = 4.dp, bottom = 8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.genreItems, key = { "${it.source.name}:${it.id}" }) { book ->
                val resolved = resolvedFor(book)
                val native = bookAttributedRating(
                    book,
                    providerLabel = stringResource(sourceLabelRes(book.source)),
                )?.takeIf { it.isPublished() }
                val displayRating = resolved?.display ?: native
                PortraitBookCard(
                    coverUrl = book.coverUrl,
                    title = book.title,
                    author = book.author,
                    bodyStyle = PortraitCardBodyStyle.SOURCE_CHIP_FIRST,
                    rating = displayRating,
                    contributorLabels = resolved?.contributors?.map { it.label }
                        ?: listOfNotNull(displayRating?.provider),
                    onClick = { onBookClick(book) },
                    modifier = Modifier.testTag(
                        DiscoverV2Tags.cardTag("genre", "${book.source.name}:${book.id}"),
                    ),
                    sourceLabel = stringResource(sourceLabelRes(book.source)),
                    sideMeta = runtimeLabelText(book.durationMs),
                    unratedFallbackText = if (book.source == BookSource.LIBRIVOX) {
                        stringResource(R.string.discover_v2_free_on_librivox)
                    } else {
                        null
                    },
                    ratingModifier = Modifier.testTag(
                        DiscoverV2Tags.cardRatingTag("genre", "${book.source.name}:${book.id}"),
                    ),
                )
            }
        }
    }
}

@Composable
internal fun SeriesStartersModule(
    items: List<SourceShelfItem>,
    resolvedFor: (SourceShelfItem) -> ResolvedCardRating?,
    onSeeAll: () -> Unit,
    onItemClick: (SourceShelfItem) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_SERIES)) {
        DiscoverSectionHeader(
            title = stringResource(R.string.discover_v2_series_starters_title),
            actions = {
                HeaderActionLink(
                    text = stringResource(R.string.home_see_all),
                    onClick = onSeeAll,
                    modifier = Modifier.testTag(DiscoverV2Tags.SEE_ALL_SERIES),
                )
            },
        )
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) {
            Text(
                text = stringResource(R.string.discover_v2_series_sub),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(14.dp),
            )
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.key }) { item ->
                val resolved = resolvedFor(item)
                val native = item.rating?.takeIf { it.isPublished() }
                val displayRating = resolved?.display ?: native
                val seriesName = when (item) {
                    is SourceShelfItem.External -> item.listing.series.firstOrNull {
                        it.position?.trim()?.trimEnd('.') == "1"
                    }?.name ?: item.listing.series.firstOrNull()?.name.orEmpty()
                    is SourceShelfItem.Connected -> item.book.seriesName.orEmpty()
                }
                val itemKey = item.key
                PortraitBookCard(
                    coverUrl = item.coverUrl,
                    title = item.title,
                    author = item.author,
                    bodyStyle = PortraitCardBodyStyle.SERIES_LINE,
                    rating = displayRating,
                    contributorLabels = resolved?.contributors?.map { it.label }
                        ?: listOfNotNull(displayRating?.provider),
                    onClick = { onItemClick(item) },
                    modifier = Modifier.testTag(DiscoverV2Tags.cardTag("series", itemKey)),
                    badgeText = null,
                    coverPillText = stringResource(R.string.discover_v2_book1_badge),
                    seriesLine = seriesName,
                    unratedFallbackText = null,
                    ratingModifier = Modifier.testTag(DiscoverV2Tags.cardRatingTag("series", itemKey)),
                )
            }
        }
    }
}

@Composable
internal fun IntentTilesModule(
    supportedActions: Set<IntentAction>,
    onAction: (IntentAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_INTENT)) {
        DiscoverSectionHeader(title = stringResource(R.string.discover_v2_intent_title))
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 9.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            items(IntentAction.entries.filter { it in supportedActions }, key = { it.name }) { action ->
                val highlighted = action == IntentAction.UNDER_2H || action == IntentAction.DRAMA_COMEDY
                val contentColor = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                val key = when (action) {
                    IntentAction.UNDER_2H -> "under2h"
                    IntentAction.CLASSICS -> "classics"
                    IntentAction.DRAMA_COMEDY -> "drama"
                    IntentAction.LIBRARY -> "library"
                }
                val label = stringResource(
                    when (action) {
                        IntentAction.UNDER_2H -> R.string.discover_v2_under_2h
                        IntentAction.CLASSICS -> R.string.genre_classics
                        IntentAction.DRAMA_COMEDY -> R.string.discover_v2_drama_comedy
                        IntentAction.LIBRARY -> R.string.discover_v2_in_library
                    },
                )
                val subline = stringResource(
                    when (action) {
                        IntentAction.UNDER_2H -> R.string.discover_v2_known_runtimes
                        IntentAction.CLASSICS -> R.string.discover_v2_open_catalogues
                        IntentAction.DRAMA_COMEDY -> R.string.discover_v2_drama_sub
                        IntentAction.LIBRARY -> R.string.discover_v2_library_sub
                    },
                )
                val icon = when (action) {
                    IntentAction.UNDER_2H -> Icons.Outlined.Schedule
                    IntentAction.CLASSICS -> Icons.Outlined.MenuBook
                    IntentAction.DRAMA_COMEDY -> Icons.Outlined.Headphones
                    IntentAction.LIBRARY -> Icons.Outlined.LibraryBooks
                }
                Surface(
                    modifier = Modifier.width(150.dp).height(76.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = if (highlighted) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { onAction(action) }
                            .testTag(DiscoverV2Tags.intentTile(key))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(22.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.height(16.dp),
                            )
                            Text(
                                text = subline,
                                fontSize = 9.5.sp,
                                lineHeight = 13.sp,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp).height(13.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CollectionsMosaicsModule(
    mosaics: List<MosaicSpec>,
    onOpen: (MosaicSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_MOSAICS)) {
        DiscoverSectionHeader(title = stringResource(R.string.discover_v2_collections_title))
        if (mosaics.isEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(2) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(96.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
            }
        } else {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 9.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(mosaics, key = { it.key }) { spec ->
                    MosaicCard(spec = spec, onOpen = { onOpen(spec) })
                }
            }
        }
    }
}

@Composable
private fun MosaicCard(spec: MosaicSpec, onOpen: () -> Unit) {
    Surface(
        modifier = Modifier.width(186.dp).height(208.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .clickable(onClickLabel = stringResource(R.string.home_see_all), onClick = onOpen)
                .testTag(DiscoverV2Tags.mosaic(spec.key)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                when (spec.coverUrls.size) {
                    2, 3 -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        spec.coverUrls.forEach { url -> MosaicCoverCell(url, Modifier.weight(1f).fillMaxHeight()) }
                    }
                    else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        spec.coverUrls.take(4).chunked(2).forEach { row ->
                            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                row.forEach { url -> MosaicCoverCell(url, Modifier.weight(1f).fillMaxHeight()) }
                            }
                        }
                    }
                }
            }
            Column(Modifier.height(110.dp).padding(10.dp)) {
                Text(
                    text = stringResource(spec.kickerRes),
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(12.dp),
                )
                Text(
                    text = stringResource(spec.titleRes),
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp).height(32.dp),
                )
                Text(
                    text = stringResource(spec.subRes),
                    fontSize = 9.5.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp).height(14.dp),
                )
                Row(
                    Modifier.padding(top = 6.dp).height(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.home_see_all),
                        fontSize = 10.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun MosaicCoverCell(url: String, modifier: Modifier = Modifier) {
    Box(modifier) {
        BookCover(coverUrl = url, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun ChartsAtAGlanceModule(
    state: DiscoverFeedUiState,
    items: List<SourceShelfItem>,
    resolvedFor: (SourceShelfItem) -> ResolvedCardRating?,
    onSelectTab: (ShelfSource) -> Unit,
    onSeeAll: () -> Unit,
    onRowClick: (SourceShelfItem) -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_CHARTS_GLANCE)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .height(552.dp)
                .testTag(DiscoverV2Tags.CHARTS_GLANCE_CARD),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.discover_v2_charts_glance_title),
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    HeaderActionLink(
                        text = stringResource(R.string.home_see_all),
                        onClick = onSeeAll,
                        modifier = Modifier.testTag(DiscoverV2Tags.SEE_ALL_CHARTS_GLANCE),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp).height(48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    chartGlanceTabs(state.chartsEnabled, state.litresEnabled).forEach { source ->
                        val selected = source == state.effectiveGlanceTab
                        Box(
                            Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onSelectTab(source) }
                                .testTag(DiscoverV2Tags.chartsTab(source.key)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) {
                                        Color.Transparent
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                    },
                                ),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = when (source) {
                                            ShelfSource.LITRES -> stringResource(R.string.discover_v2_litres_tab)
                                            else -> sourceSelectorLabel(source, state.market)
                                        },
                                        fontSize = 11.5.sp,
                                        lineHeight = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().height(420.dp)) {
                    repeat(5) { slotIndex ->
                        Box(Modifier.fillMaxWidth().height(84.dp)) {
                            val item = items.getOrNull(slotIndex)
                            if (item == null) {
                                Spacer(Modifier.fillMaxSize())
                            } else {
                                ChartGlanceRow(
                                    item = item,
                                    slotIndex = slotIndex,
                                    resolved = resolvedFor(item),
                                    onClick = { onRowClick(item) },
                                )
                            }
                        }
                    }
                }
                val labels = sourceShelfLabels(state.effectiveGlanceTab, ShelfMeasure.POPULAR)
                Text(
                    text = labels.orderNoteArg?.let { stringResource(labels.orderNoteRes, it) }
                        ?: stringResource(labels.orderNoteRes),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp).height(14.dp),
                )
            }
        }
    }
}

@Composable
private fun ChartGlanceRow(
    item: SourceShelfItem,
    slotIndex: Int,
    resolved: ResolvedCardRating?,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxSize().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = glanceRankNumber(item, slotIndex).toString(),
            fontSize = 17.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Bold,
            color = if (slotIndex < 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.width(28.dp),
        )
        Box(Modifier.size(width = 42.dp, height = 62.dp)) {
            BookCover(
                coverUrl = item.coverUrl,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(
                text = item.title,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(15.dp),
            )
            Box(Modifier.height(14.dp)) {
                if (!item.author.isNullOrBlank()) {
                    Text(
                        text = item.author.orEmpty(),
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                Modifier.height(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                bkBadgeLabel(item)?.let {
                    Text(
                        text = it,
                        fontSize = 9.5.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                val rating = resolved?.display ?: item.rating?.takeIf { it.isPublished() }
                CompactPublishedRating(rating = rating, fontSize = 10.sp)
                if (rating?.scope == RatingScope.WORK) {
                    Text(
                        text = " · " + stringResource(R.string.discover_v2_book_rating_short),
                        fontSize = 9.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        Icon(
            if (item is SourceShelfItem.External) {
                Icons.AutoMirrored.Filled.OpenInNew
            } else {
                Icons.AutoMirrored.Filled.KeyboardArrowRight
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
internal fun NewReleasesModule(
    state: DiscoverFeedUiState,
    resolvedFor: (Book) -> ResolvedCardRating?,
    onSelectFilter: (BookSource?) -> Unit,
    onSeeAll: () -> Unit,
    onManageSources: () -> Unit,
    onNonFeedChartAction: () -> Unit,
    onBookClick: (Book) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_NEW_RELEASES)) {
        DiscoverSectionHeader(
            title = stringResource(R.string.home_new_releases),
            actions = if (newReleasesTargetScope(
                    state.newReleasesSourceFilter,
                    state.newReleasesAvailableSources,
                ).isNotEmpty()
            ) {
                {
                    HeaderActionLink(
                        text = stringResource(R.string.home_see_all),
                        onClick = onSeeAll,
                        modifier = Modifier.testTag(DiscoverV2Tags.SEE_ALL_NEW_RELEASES),
                    )
                }
            } else {
                null
            },
        )
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(32.dp)) {
            val selected = state.newReleasesSourceFilter
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .height(28.dp)
                    .testTag(DiscoverV2Tags.NEW_RELEASE_SOURCE_PILL)
                    .clickable { expanded = true },
            ) {
                Row(
                    Modifier.padding(start = 10.dp, end = 8.dp).fillMaxHeight(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (selected == null) {
                            stringResource(R.string.discover_filter_sources_all)
                        } else {
                            stringResource(sourceLabelRes(selected))
                        },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.testTag(DiscoverV2Tags.NEW_RELEASES_MENU),
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(R.string.discover_filter_sources_all),
                            lineHeight = 16.sp,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelectFilter(null)
                    },
                    modifier = Modifier.testTag(DiscoverV2Tags.newReleaseOption("all")),
                )
                state.enabledSources.forEach { source ->
                    DropdownMenuItem(
                        text = { Text(stringResource(sourceLabelRes(source)), lineHeight = 16.sp) },
                        onClick = {
                            expanded = false
                            onSelectFilter(source)
                        },
                        modifier = Modifier.testTag(DiscoverV2Tags.newReleaseOption(source.name)),
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.discover_manage_sources), lineHeight = 16.sp) },
                    onClick = {
                        expanded = false
                        onManageSources()
                    },
                    modifier = Modifier.testTag(DiscoverV2Tags.NEW_RELEASE_MANAGE),
                )
            }
        }

        val nonFeedFilter = state.newReleasesSourceFilter != null &&
            state.newReleasesSourceFilter !in state.newReleasesAvailableSources
        when {
            nonFeedFilter -> Box(
                Modifier.fillMaxWidth().height(246.dp).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.discover_v2_no_release_feed),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeaderActionLink(
                            text = stringResource(R.string.discover_manage_sources),
                            onClick = onManageSources,
                            modifier = Modifier.testTag(DiscoverV2Tags.NEW_RELEASE_MANAGE_ACTION),
                        )
                        if (state.newReleasesSourceFilter == BookSource.LITRES) {
                            HeaderActionLink(
                                text = stringResource(R.string.source_shelf_popular),
                                onClick = onNonFeedChartAction,
                                withChevron = true,
                            )
                        }
                    }
                }
            }
            state.newReleasesItems.isNotEmpty() -> LazyRow(
                Modifier.fillMaxWidth().height(246.dp).padding(top = 4.dp, bottom = 8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.newReleasesItems, key = { "${it.source.name}:${it.id}" }) { book ->
                    val resolved = resolvedFor(book)
                    val native = bookAttributedRating(book, stringResource(sourceLabelRes(book.source)))
                        ?.takeIf { it.isPublished() }
                    val displayRating = resolved?.display ?: native
                    PortraitBookCard(
                        coverUrl = book.coverUrl,
                        title = book.title,
                        author = book.author,
                        bodyStyle = PortraitCardBodyStyle.SOURCE_CHIP_FIRST,
                        rating = displayRating,
                        contributorLabels = resolved?.contributors?.map { it.label }
                            ?: listOfNotNull(displayRating?.provider),
                        onClick = { onBookClick(book) },
                        modifier = Modifier.testTag(
                            DiscoverV2Tags.cardTag("newReleases", "${book.source.name}:${book.id}"),
                        ),
                        sourceLabel = stringResource(sourceLabelRes(book.source)),
                        sideMeta = runtimeLabelText(book.durationMs),
                        unratedFallbackText = if (book.source == BookSource.LIBRIVOX) {
                            stringResource(R.string.discover_v2_free_on_librivox)
                        } else {
                            null
                        },
                        ratingModifier = Modifier.testTag(
                            DiscoverV2Tags.cardRatingTag("newReleases", "${book.source.name}:${book.id}"),
                        ),
                    )
                }
            }
            else -> Box(
                Modifier.fillMaxWidth().height(246.dp).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(R.string.discover_v2_empty_source_page),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
