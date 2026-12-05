package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource

// Test tags follow the Phase 7 convention: screen.control
object SearchTags {
    const val SOURCE_CHIP = "search.sourceChip"
    const val SOURCE_CHIP_AKNINGA = "search.sourceChipAkniga"
    const val FIELD = "search.field"
    const val GENRE_CHIP_BAR = "search.genreChipBar"
    const val GENRE_CHIP = "search.genreChip"
    const val RESULT_ROW = "search.resultRow"
    const val BOOKMARK_TOGGLE = "search.bookmarkToggle"
    const val RETRY = "search.retry"
    const val ERROR_TEXT = "search.errorText"
    const val EMPTY_TEXT = "search.emptyText"
}

/**
 * Search tab. The ViewModel is injected activity-scoped by the app shell so
 * the query, active genres, and results survive tab switches (its nav entry
 * gets popped when visiting other tabs).
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onBookClick: (Book) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Source selector - akniga chip disabled until Phase 5
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.source == BookSource.LIBRIVOX,
                onClick = { viewModel.onSourceSelected(BookSource.LIBRIVOX) },
                label = { Text(stringResource(R.string.search_source_librivox)) },
                modifier = Modifier.testTag("${SearchTags.SOURCE_CHIP}.librivox"),
            )
            FilterChip(
                selected = state.source == BookSource.AKNINGA,
                onClick = { viewModel.onSourceSelected(BookSource.AKNINGA) },
                label = { Text(stringResource(R.string.search_source_akniga)) },
                modifier = Modifier.testTag(SearchTags.SOURCE_CHIP_AKNINGA),
            )
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::onQueryChanged,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag(SearchTags.FIELD),
            singleLine = true,
            label = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        )

        // Genre/section chips: horizontally scrollable, multi-select.
        // Options are source-specific: LibriVox verified genres (English) or
        // akniga sections (original Russian labels).
        val genreOptions: List<Pair<String, String>> = when (state.source) {
            BookSource.LIBRIVOX -> VERIFIED_GENRES.map { it to it }
            BookSource.AKNINGA -> AKNINGA_SECTIONS
        }
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SearchTags.GENRE_CHIP_BAR),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(genreOptions) { (value, label) ->
                FilterChip(
                    selected = value in state.activeGenres,
                    onClick = { viewModel.onGenreToggled(value) },
                    label = { Text(label, maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.GENRE_CHIP}.$value"),
                )
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when (state.status) {
                SearchStatus.Loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .testTag("search.loading"),
                    )
                }

                SearchStatus.Error -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(
                                when (state.errorKind) {
                                    SearchErrorKind.NETWORK -> R.string.search_error_network
                                    else -> R.string.search_error_generic
                                }
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag(SearchTags.ERROR_TEXT),
                        )
                        Button(
                            onClick = viewModel::retry,
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .testTag(SearchTags.RETRY),
                        ) {
                            Text(stringResource(R.string.search_retry))
                        }
                    }
                }

                else -> {
                    if (state.books.isEmpty() && state.status == SearchStatus.Success) {
                        Text(
                            text = stringResource(R.string.search_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .testTag(SearchTags.EMPTY_TEXT),
                        )
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            items = state.books,
                            key = { SearchUiState.bookmarkKey(it) },
                        ) { book ->
                            BookRow(
                                book = book,
                                isBookmarked = state.isBookmarked(book),
                                onClick = { onBookClick(book) },
                                onBookmarkClick = { viewModel.toggleBookmark(book) },
                            )
                        }
                        if (state.canLoadMore) {
                            item(key = "load_more") {
                                LaunchedEffect(Unit) { viewModel.loadMore() }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookRow(
    book: Book,
    isBookmarked: Boolean,
    onClick: () -> Unit,
    onBookmarkClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${SearchTags.RESULT_ROW}.${book.source.name}.${book.id}")
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = book.coverUrl,
            contentDescription = null,
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(6.dp)),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = book.author,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            book.genre?.let { genre ->
                Text(
                    text = genre,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onBookmarkClick,
            modifier = Modifier.testTag("${SearchTags.BOOKMARK_TOGGLE}.${book.source.name}.${book.id}"),
        ) {
            Icon(
                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                contentDescription = stringResource(
                    if (isBookmarked) R.string.search_remove_bookmark else R.string.search_add_bookmark
                ),
                tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}