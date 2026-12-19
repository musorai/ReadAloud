package org.readaloud.app.ui.screens.shelflist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.ShelfItem
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.screens.search.sourceLabelRes
import org.readaloud.app.ui.components.BookCover

object ShelfListTags {
    const val ROW = "shelfList.row"
    const val LOADING = "shelfList.loading"
    const val ERROR = "shelfList.error"
    const val RETRY = "shelfList.retry"
    const val EMPTY = "shelfList.empty"
    const val LOAD_MORE = "shelfList.loadMore"
}

/**
 * The full list behind a lane's "See all" (product doc section 3.4): the
 * paginated catalogue feed in a vertical list. Tapping a row opens the book;
 * scrolling to the end appends the next bounded page.
 */
@Composable
fun ShelfListScreen(
    onBookClick: (Book) -> Unit,
    viewModel: ShelfListViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    when {
        state.loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.testTag(ShelfListTags.LOADING))
            }
        }

        state.error && state.books.isEmpty() -> {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                Text(
                    text = stringResource(R.string.search_error_network),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(ShelfListTags.ERROR),
                )
                Button(
                    onClick = viewModel::retry,
                    modifier = Modifier.padding(top = 12.dp).testTag(ShelfListTags.RETRY),
                ) {
                    Text(stringResource(R.string.search_retry))
                }
            }
        }

        state.books.isEmpty() -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.search_no_results),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(ShelfListTags.EMPTY),
                )
            }
        }

        else -> {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(state.books, key = { "${it.source.name}:${it.id}" }) { book ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("${ShelfListTags.ROW}.${book.source.name}.${book.id}")
                            .clickable { onBookClick(book) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BookCover(
                            coverUrl = book.coverUrl,
                            modifier = Modifier
                                .size(width = 44.dp, height = 66.dp),
                        )
                        Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(
                                text = book.title,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = book.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            book.rating?.let { score ->
                                org.readaloud.app.ui.components.PublishedRating(
                                    rating = org.readaloud.app.domain.model.AttributedRating(
                                        provider = stringResource(sourceLabelRes(book.source)),
                                        score = score, scale = 5.0, voteCount = book.ratingCount,
                                        scope = org.readaloud.app.domain.model.RatingScope.RECORDING,
                                    ),
                                    narrator = book.narrator,
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }
                if (state.canLoadMore) {
                    item(key = "load_more") {
                        LaunchedEffectBox { viewModel.loadMore() }
                    }
                }
            }
        }
    }
}

@Composable
private fun LaunchedEffectBox(body: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { body() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .testTag(ShelfListTags.LOAD_MORE),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp))
    }
}
/** Uses the same ranked candidates as the Home preview, including storefront rows. */
@Composable
fun PopularShelfList(
    items: List<ShelfItem>,
    onBookClick: (Book) -> Unit,
    onListing: (ShelfItem) -> Unit,
) {
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.search_no_results))
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(items, key = { item ->
            item.book?.let { "${it.source}:${it.id}" }
                ?: item.externalListing?.let { "${it.provider}:${it.storefront}:${it.listingId}" }.orEmpty()
        }) { item ->
            val book = item.book
            val listing = item.externalListing
            val provider = if (book != null) stringResource(sourceLabelRes(book.source))
                else listing?.rating?.provider ?: listing?.provider?.name.orEmpty()
            Row(
                modifier = Modifier.fillMaxWidth()
                    .testTag("${ShelfListTags.ROW}.${book?.source ?: listing?.provider}.${book?.id ?: listing?.listingId}")
                    .clickable { if (book != null) onBookClick(book) else onListing(item) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookCover(coverUrl = book?.coverUrl ?: listing?.coverUrl, modifier = Modifier.size(44.dp, 66.dp))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(book?.title ?: listing?.title.orEmpty(), style = MaterialTheme.typography.titleMedium)
                    Text(book?.author ?: listing?.author.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    val rating = listing?.rating?.takeIf { it.isPublished() }
                    val score = rating?.score ?: book?.rating?.takeIf { it in 0.01..5.0 && (book.ratingCount ?: 1) > 0 }
                    if (score != null) {
                        Text(stringResource(R.string.chart_score, score, rating?.scale ?: 5.0, provider))
                        (rating?.voteCount ?: book?.ratingCount)?.let { Text(stringResource(R.string.chart_votes, it)) }
                    }
                    item.reasonLabelRes?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                }
            }
            HorizontalDivider()
        }
    }
}
