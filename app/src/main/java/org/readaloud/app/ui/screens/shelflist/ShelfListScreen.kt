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