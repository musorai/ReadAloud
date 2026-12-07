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
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource

// Test tags follow the Phase 7 convention: screen.control
object SearchTags {
    const val FIELD = "search.field"
    const val OPEN = "search.openButton"
    const val CLOSE = "search.closeButton"
    const val SOURCE_MENU = "search.sourceMenu"
    const val SOURCE_MENU_ITEM = "search.sourceMenuItem"
    const val SORT = "search.sortButton"
    const val SORT_ITEM = "search.sortItem"
    const val GENRE_CHIP_BAR = "search.genreChipBar"
    const val GENRE_CHIP = "search.genreChip"
    const val RESULT_ROW = "search.resultRow"
    const val BOOKMARK_TOGGLE = "search.bookmarkToggle"
    const val RETRY = "search.retry"
    const val SAVE = "search.saveButton"
    const val SAVE_NAME_FIELD = "search.saveNameField"
    const val SAVE_CONFIRM = "search.saveConfirm"
    const val ERROR_TEXT = "search.errorText"
    const val EMPTY_TEXT = "search.emptyText"
    const val ENTITY_SECTION = "search.entitySection"
    const val ENTITY_CHIP = "search.entityChip"
    const val ENTITY_FAILURE = "search.entityFailure"
    const val NO_SOURCES = "search.noSources"
    const val AUDIO_TYPE_CHIP_BAR = "search.audioTypeChipBar"
    const val AUDIO_TYPE_CHIP = "search.audioTypeChip"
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
    onEntityClick: (org.readaloud.app.domain.model.EntityRef) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Source switcher and query field live in the top bar (SearchTopBar);
        // the genre chip bar is the only row above the list.

        // Genre/section chips: horizontally scrollable, multi-select.
        // Options are source-specific: LibriVox verified genres (English) or
        // akniga sections (original Russian labels).
        val genreOptions: List<Pair<String, String>> = when (state.source) {
            BookSource.LIBRIVOX -> VERIFIED_GENRES.map { it to it }
            BookSource.AKNINGA -> AKNINGA_SECTIONS
            // The server source is list + search only (DESIGN.md non-goal);
            // an empty option list hides the chip bar below.
            BookSource.ABS_SERVER -> emptyList()
            // Internet Archive browse is collection + language scoped; no genre chips.
            BookSource.INTERNET_ARCHIVE -> emptyList()
        }
        if (genreOptions.isNotEmpty()) {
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
        }

        // IA audio-type chips (owner decision 2026-12-06): query mode only,
        // because the preference shapes the search, not the browse feed.
        // "Audiobooks" ranks tagged audiobooks first and appends untagged
        // audio; IA's metadata classifies most items only approximately.
        if (state.source == BookSource.INTERNET_ARCHIVE && state.query.isNotBlank()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchTags.AUDIO_TYPE_CHIP_BAR),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(org.readaloud.app.domain.model.IaAudioType.entries.toList()) { type ->
                    FilterChip(
                        selected = state.iaAudioType == type,
                        onClick = { viewModel.onIaAudioTypeSelected(type) },
                        label = { Text(stringResource(type.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.AUDIO_TYPE_CHIP}.$type"),
                    )
                }
            }
        }

        // Phase 12: entity groups from the active text query (only sources with
        // entity search populate this); a failing source shows a notice and the
        // rest of the results survive.
        val entityResults = state.entityResults
        if (entityResults != null && (!entityResults.isEmpty || entityResults.failures.isNotEmpty())) {
            EntitySections(
                results = entityResults,
                onEntityClick = onEntityClick,
            )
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
                    if (state.zeroSourcesEnabled) {
                        // Design 4.3: a clear manage-sources state, not a spinner.
                        Text(
                            text = stringResource(R.string.search_no_sources),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .testTag(SearchTags.NO_SOURCES),
                        )
                    } else if (state.books.isEmpty() && state.status == SearchStatus.Success) {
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
                            items = state.displayBooks(),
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
        BookCover(
            coverUrl = book.coverUrl,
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
/**
 * Phase 12: entity groups from a text query (product doc section 4.1). Chips
 * carry the provider-scoped identity; tapping one opens the entity page. A
 * failing source shows a notice instead of vanishing silently.
 */
@Composable
private fun EntitySections(
    results: org.readaloud.app.domain.model.EntitySearchResults,
    onEntityClick: (org.readaloud.app.domain.model.EntityRef) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        EntityChipRow(
            labelRes = R.string.following_type_authors,
            kind = org.readaloud.app.domain.model.EntityPageKind.AUTHOR,
            refs = results.authors,
            onEntityClick = onEntityClick,
        )
        EntityChipRow(
            labelRes = R.string.following_type_series,
            kind = org.readaloud.app.domain.model.EntityPageKind.SERIES,
            refs = results.series,
            onEntityClick = onEntityClick,
        )
        EntityChipRow(
            labelRes = R.string.following_type_narrators,
            kind = org.readaloud.app.domain.model.EntityPageKind.NARRATOR,
            refs = results.narrators,
            onEntityClick = onEntityClick,
        )
        EntityChipRow(
            labelRes = R.string.following_type_genres,
            kind = org.readaloud.app.domain.model.EntityPageKind.GENRE,
            refs = results.genres,
            onEntityClick = onEntityClick,
        )
        if (results.failures.isNotEmpty()) {
            Text(
                text = stringResource(R.string.search_entity_partial),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag(SearchTags.ENTITY_FAILURE),
            )
        }
    }
}

@Composable
private fun EntityChipRow(
    labelRes: Int,
    kind: org.readaloud.app.domain.model.EntityPageKind,
    refs: List<org.readaloud.app.domain.model.EntityRef>,
    onEntityClick: (org.readaloud.app.domain.model.EntityRef) -> Unit,
) {
    if (refs.isEmpty()) return
    Column {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 16.dp, top = 8.dp)
                .testTag("${SearchTags.ENTITY_SECTION}.${kind.name}"),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(refs) { ref ->
                FilterChip(
                    selected = false,
                    onClick = { onEntityClick(ref) },
                    label = {
                        Text(
                            text = if (ref.count > 0) "${ref.name} (${ref.count})" else ref.name,
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.testTag(
                        "${SearchTags.ENTITY_CHIP}.${kind.name}.${ref.source.name}.${ref.id}",
                    ),
                )
            }
        }
    }
}

private fun org.readaloud.app.domain.model.IaAudioType.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.IaAudioType.ALL -> R.string.search_audio_type_all
    org.readaloud.app.domain.model.IaAudioType.AUDIOBOOKS -> R.string.search_audio_type_audiobooks
    org.readaloud.app.domain.model.IaAudioType.PODCASTS -> R.string.search_audio_type_podcasts
}
