// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.ResolvedCardRating
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.CompactPublishedRating

@Composable
fun DiscoverCollectionScreen(
    collectionId: String,
    market: String?,
    onExternalItem: (SourceShelfItem.External) -> Unit,
    onConnectedBook: (Book) -> Unit,
    viewModel: DiscoverCollectionViewModel = hiltViewModel(),
) {
    LaunchedEffect(collectionId, market) {
        viewModel.open(collectionId, market)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Column(modifier = Modifier.fillMaxSize().testTag(DiscoverV2Tags.COLLECTION_ROOT)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "provenance") {
                Text(
                    text = stringResource(R.string.discover_v2_series_sub),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (state.unknown) {
                item(key = "unknown") {
                    Text(
                        text = stringResource(R.string.discover_v2_collection_unknown),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            if (state.isLoading && !state.loadedOnce) {
                item(key = "loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
            items(state.items, key = { it.key }) { item ->
                CollectionRow(
                    item = item,
                    resolvedRating = state.resolvedRatings[item.key],
                    onClick = {
                        when (item) {
                            is SourceShelfItem.External -> onExternalItem(item)
                            is SourceShelfItem.Connected -> onConnectedBook(item.book)
                        }
                    },
                )
            }
            item(key = "footer") {
                Text(
                    text = pluralStringResource(
                        R.plurals.discover_v2_collection_footer_count,
                        state.items.size,
                        state.items.size,
                    ),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun CollectionRow(
    item: SourceShelfItem,
    resolvedRating: ResolvedCardRating?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 92.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(DiscoverV2Tags.cardTag("collection", item.key)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCover(
            coverUrl = item.coverUrl,
            modifier = Modifier
                .width(48.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(7.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!item.author.isNullOrBlank()) {
                Text(
                    text = item.author.orEmpty(),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.discover_v2_book1_badge),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                collectionSeriesName(item)?.let { seriesName ->
                    Text(
                        text = seriesName,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val shown = resolvedRating?.display ?: item.rating?.takeIf { it.isPublished() }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 3.dp),
            ) {
                CompactPublishedRating(
                    rating = shown,
                    fontSize = 10.5.sp,
                    modifier = Modifier.testTag(DiscoverV2Tags.cardRatingTag("collection", item.key)),
                )
                if (shown?.scope == RatingScope.WORK) {
                    Text(
                        text = stringResource(R.string.discover_v2_book_rating_short),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun collectionSeriesName(item: SourceShelfItem): String? = when (item) {
    is SourceShelfItem.External -> item.listing.series
        .firstOrNull { it.position?.trim() == "1" }
        ?.name
        ?.takeIf { it.isNotBlank() }
    is SourceShelfItem.Connected -> item.book.seriesName?.takeIf { it.isNotBlank() }
}
