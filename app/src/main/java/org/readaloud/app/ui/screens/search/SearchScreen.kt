package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
    const val FILTER_SOURCES = "search.filterSources"
    const val FILTER_LANGUAGES = "search.filterLanguages"
    const val SOURCE_DIALOG = "search.sourceDialog"
    const val SOURCE_TOGGLE = "search.sourceToggle"
    const val SOURCE_RESET = "search.sourceReset"
    const val LANGUAGE_DIALOG = "search.languageDialog"
    const val LANGUAGE_TOGGLE = "search.languageToggle"
    const val FOCUS_TAB = "search.focusTab"
    const val FOCUS_TAB_BAR = "search.focusTabBar"
    const val PARTIAL_BANNER = "search.partialBanner"
    const val PARTIAL_RETRY = "search.partialRetry"
    const val SCOPE_NOTE = "search.scopeNote"
    const val MANAGE_SOURCES = "search.manageSources"
    const val COVERAGE_NOTE = "search.coverageNote"
    const val CACHE_NOTE = "search.cacheNote"
    const val SEE_ALL_BOOKS = "search.seeAllBooks"
    const val FILTER_ADVANCED = "search.filterAdvanced"
    const val FILTER_SHEET = "search.filterSheet"
    const val SORT_CHIP = "search.sortChip"
    const val NARRATION_CHIP = "search.narrationChip"
    const val DURATION_CHIP = "search.durationChip"
    const val LISTENING_CHIP = "search.listeningChip"
    const val SHELF_GENRE_CHIP = "search.sheetGenreChip"
    const val CLEAR_FACETS = "search.clearFacets"
    const val SHELF_DONE = "search.sheetDone"
    const val RECENT_BAR = "search.recentBar"
    const val RECENT_ITEM = "search.recentItem"
    const val RECENT_CLEAR = "search.recentClear"
    const val EXPAND_MODE_BAR = "search.expandModeBar"
    const val EXPAND_MODE_CHIP = "search.expandModeChip"
    const val EXPAND_ACTION = "search.expandAction"
    const val EXPANDED_SECTION = "search.expandedSection"
    const val EXPANDED_WORK = "search.expandedWork"
    const val EXPANDED_FAILURE = "search.expandedFailure"
    const val DISCLOSURE_DIALOG = "search.disclosureDialog"
    const val DISCLOSURE_ACCEPT = "search.disclosureAccept"
    const val DISCLOSURE_DISMISS = "search.disclosureDismiss"
    const val PRIVATE_DIALOG = "search.privateDialog"
    const val PRIVATE_ACCEPT = "search.privateAccept"
    const val PRIVATE_DISMISS = "search.privateDismiss"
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
    onWorkClick: (org.readaloud.app.domain.model.MetadataWork) -> Unit = {},
    onManageSources: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    Column(modifier = Modifier.fillMaxSize()) {
        // Source switcher and query field live in the top bar (SearchTopBar);
        // the genre chip bar is the only row above the list.

        // Genre/section chips: the federated vocabulary union - every chip is
        // a real filter for at least one enabled source, so nothing is offered
        // that no catalogue can honour (unified catalogue design 5.1).
        val genreOptions: List<Pair<String, String>> = state.genreOptions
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
        val iaInScope = BookSource.INTERNET_ARCHIVE in state.enabledSources &&
            (state.sourceScope.isEmpty() || BookSource.INTERNET_ARCHIVE in state.sourceScope)
        if (iaInScope && state.query.isNotBlank()) {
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

        // Recent queries (autocomplete v1: local, bounded, clearable).
        if (state.searchVisible && state.query.isBlank() && state.recentQueries.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag(SearchTags.RECENT_BAR),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.recentQueries) { recent ->
                    FilterChip(
                        selected = false,
                        onClick = { viewModel.onRecentQueryPicked(recent) },
                        label = { Text(recent, maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.RECENT_ITEM}.$recent"),
                    )
                }
                item {
                    TextButton(
                        onClick = viewModel::onClearRecentQueries,
                        modifier = Modifier.testTag(SearchTags.RECENT_CLEAR),
                    ) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        }

        // Facet chips (design 5.3): source scope and language are transient
        // query filters - always visible, resettable, never blocking.
        FacetChipRow(state = state, viewModel = viewModel)

        // Type tabs narrow results, never providers (design 5.2).
        if (state.query.isNotBlank()) {
            FocusTabRow(
                focus = state.focus,
                onFocusChanged = viewModel::onFocusChanged,
            )
        }

        // Discovery mode header (design 5.4): availability-first by default;
        // expanded discovery is an explicit choice, never automatic.
        if (state.query.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag(SearchTags.EXPAND_MODE_BAR),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = state.discoveryMode ==
                        org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
                    onClick = {
                        viewModel.onDiscoveryModeSelected(
                            org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE,
                        )
                    },
                    label = { Text(stringResource(R.string.discover_mode_available), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE"),
                )
                FilterChip(
                    selected = state.discoveryMode ==
                        org.readaloud.app.domain.model.DiscoveryMode.EXPANDED,
                    onClick = {
                        viewModel.onDiscoveryModeSelected(
                            org.readaloud.app.domain.model.DiscoveryMode.EXPANDED,
                        )
                    },
                    label = { Text(stringResource(R.string.discover_mode_expanded), maxLines = 1) },
                    modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED"),
                )
            }
        }

        // Federated coverage: partial results, scope explanations and facet
        // coverage notes (design 5.3/7.3). Empty never masquerades as complete.
        FederatedBanner(
            state = state,
            onRetry = viewModel::retry,
            onManageSources = onManageSources,
        )

        // Phase 12: entity groups from the active text query (only sources with
        // entity search populate this); a failing source shows a notice and the
        // rest of the results survive. Focus tabs pick the groups shown.
        val entityKinds = when (state.focus) {
            org.readaloud.app.domain.model.DiscoveryFocus.ALL -> null
            org.readaloud.app.domain.model.DiscoveryFocus.BOOKS -> emptySet()
            org.readaloud.app.domain.model.DiscoveryFocus.AUTHORS ->
                setOf(org.readaloud.app.domain.model.EntityPageKind.AUTHOR)
            org.readaloud.app.domain.model.DiscoveryFocus.SERIES ->
                setOf(org.readaloud.app.domain.model.EntityPageKind.SERIES)
            org.readaloud.app.domain.model.DiscoveryFocus.NARRATORS ->
                setOf(org.readaloud.app.domain.model.EntityPageKind.NARRATOR)
            org.readaloud.app.domain.model.DiscoveryFocus.GENRES ->
                setOf(org.readaloud.app.domain.model.EntityPageKind.GENRE)
        }
        val entityResults = state.entityResults
        if (entityResults != null && (entityKinds == null || entityKinds.isNotEmpty()) &&
            (!entityResults.isEmpty || entityResults.failures.isNotEmpty())
        ) {
            EntitySections(
                results = entityResults,
                kinds = entityKinds
                    ?: org.readaloud.app.domain.model.EntityPageKind.entries.toSet(),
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
                                    SearchErrorKind.RATE_LIMITED -> R.string.search_error_rate_limited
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
                                .zIndex(1f)
                                .testTag(SearchTags.NO_SOURCES),
                        )
                    } else if (state.books.isEmpty() && state.status == SearchStatus.Success) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                // Above the (empty) results list so the expand
                                // action receives the tap.
                                .zIndex(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = stringResource(R.string.search_no_results),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag(SearchTags.EMPTY_TEXT),
                            )
                            if (state.discoveryMode ==
                                org.readaloud.app.domain.model.DiscoveryMode.AVAILABLE
                            ) {
                                // No-match guidance (design 5.4): the expand
                                // action is readily discoverable here; it is
                                // never taken automatically.
                                TextButton(
                                    onClick = {
                                        viewModel.onDiscoveryModeSelected(
                                            org.readaloud.app.domain.model.DiscoveryMode.EXPANDED,
                                        )
                                    },
                                    modifier = Modifier
                                        .padding(top = 8.dp)
                                        .testTag(SearchTags.EXPAND_ACTION),
                                ) {
                                    Text(stringResource(R.string.discover_expand_action))
                                }
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        // ALL shows a bounded preview with See all; entity focus
                        // shows the groups above instead of books (design 5.2).
                        val visibleBooks = when (state.focus) {
                            org.readaloud.app.domain.model.DiscoveryFocus.ALL ->
                                state.displayBooks().take(BOOK_PREVIEW_LIMIT)
                            org.readaloud.app.domain.model.DiscoveryFocus.BOOKS ->
                                state.displayBooks()
                            else -> emptyList()
                        }
                        items(
                            items = visibleBooks,
                            key = { SearchUiState.bookmarkKey(it) },
                        ) { book ->
                            BookRow(
                                book = book,
                                isBookmarked = state.isBookmarked(book),
                                onClick = { onBookClick(book) },
                                onBookmarkClick = { viewModel.toggleBookmark(book) },
                            )
                        }
                        if (state.focus == org.readaloud.app.domain.model.DiscoveryFocus.ALL &&
                            state.displayBooks().size > BOOK_PREVIEW_LIMIT
                        ) {
                            item(key = "see_all_books") {
                                TextButton(
                                    onClick = {
                                        viewModel.onFocusChanged(
                                            org.readaloud.app.domain.model.DiscoveryFocus.BOOKS,
                                        )
                                    },
                                    modifier = Modifier.testTag(SearchTags.SEE_ALL_BOOKS),
                                ) {
                                    Text(stringResource(R.string.home_see_all))
                                }
                            }
                        }

                        // Expanded discovery (design 5.4): available matches
                        // stay first; metadata-only works live in a distinct
                        // labelled section and are never presented as playable.
                        if (state.discoveryMode ==
                            org.readaloud.app.domain.model.DiscoveryMode.EXPANDED
                        ) {
                            if (state.expandedFailed) {
                                item(key = "expanded_failure") {
                                    Text(
                                        text = stringResource(R.string.discover_expanded_failed),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier
                                            .padding(horizontal = 16.dp, vertical = 4.dp)
                                            .testTag(SearchTags.EXPANDED_FAILURE),
                                    )
                                }
                            }
                            if (state.zeroSourcesEnabled) {
                                item(key = "expanded_zero_sources") {
                                    Text(
                                        text = stringResource(R.string.discover_expanded_zero_sources),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            if (state.expandedWorks.isNotEmpty()) {
                                item(key = "expanded_section_header") {
                                    Text(
                                        text = stringResource(R.string.discover_expanded_section),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier
                                            .padding(horizontal = 16.dp, vertical = 8.dp)
                                            .testTag(SearchTags.EXPANDED_SECTION),
                                    )
                                }
                                items(
                                    items = state.expandedWorks,
                                    key = { "meta:${it.workKey}" },
                                ) { work ->
                                    MetadataWorkRow(
                                        work = work,
                                        onClick = { onWorkClick(work) },
                                    )
                                }
                            }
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

    ExpansionDialogs(state = state, viewModel = viewModel)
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
    kinds: Set<org.readaloud.app.domain.model.EntityPageKind>,
    onEntityClick: (org.readaloud.app.domain.model.EntityRef) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (org.readaloud.app.domain.model.EntityPageKind.AUTHOR in kinds) EntityChipRow(
            labelRes = R.string.following_type_authors,
            kind = org.readaloud.app.domain.model.EntityPageKind.AUTHOR,
            refs = results.authors,
            onEntityClick = onEntityClick,
        )
        if (org.readaloud.app.domain.model.EntityPageKind.SERIES in kinds) EntityChipRow(
            labelRes = R.string.following_type_series,
            kind = org.readaloud.app.domain.model.EntityPageKind.SERIES,
            refs = results.series,
            onEntityClick = onEntityClick,
        )
        if (org.readaloud.app.domain.model.EntityPageKind.NARRATOR in kinds) EntityChipRow(
            labelRes = R.string.following_type_narrators,
            kind = org.readaloud.app.domain.model.EntityPageKind.NARRATOR,
            refs = results.narrators,
            onEntityClick = onEntityClick,
        )
        if (org.readaloud.app.domain.model.EntityPageKind.GENRE in kinds) EntityChipRow(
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

/** Bounded preview of merged results in the ALL focus (design 5.2). */
private const val BOOK_PREVIEW_LIMIT = 10

/**
 * Convenience language set for the transient language facet (design 5.3);
 * the stored listening languages remain the PREFERRED default.
 */
internal val DISCOVER_LANGUAGES: List<Pair<String, String>> = listOf(
    "en" to "English",
    "de" to "Deutsch",
    "fr" to "Français",
    "ru" to "Русский",
    "es" to "Español",
)

/**
 * Exhaustive by design (review finding 4): an `else -> LibriVox` branch would
 * silently mislabel a new source in the facet dialog, the failure banner and
 * the available-recordings rows. A new BookSource breaks compilation here.
 */
internal fun sourceLabelRes(source: BookSource): Int = when (source) {
    BookSource.AKNINGA -> R.string.search_source_akniga
    BookSource.ABS_SERVER -> R.string.search_source_abs
    BookSource.INTERNET_ARCHIVE -> R.string.search_source_internet_archive
    BookSource.LIBRIVOX -> R.string.search_source_librivox
    BookSource.KNIGAVUHE -> R.string.search_source_knigavuhe
}

/** Facet chips: source scope and language, visible and resettable (design 5.3). */
@Composable
private fun FacetChipRow(state: SearchUiState, viewModel: SearchViewModel) {
    var showSources by remember { mutableStateOf(false) }
    var showLanguages by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    val facetCount = state.activeFacetCount()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = state.sourceScope.isNotEmpty(),
            onClick = { showSources = true },
            label = {
                Text(
                    text = when {
                        state.sourceScope.isEmpty() ->
                            stringResource(R.string.discover_filter_sources_all)
                        state.sourceScope.size == 1 ->
                            stringResource(sourceLabelRes(state.sourceScope[0]))
                        else ->
                            stringResource(R.string.discover_filter_sources_n, state.sourceScope.size)
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_SOURCES),
        )
        FilterChip(
            selected = state.languageMode != LanguageFacetMode.PREFERRED,
            onClick = { showLanguages = true },
            label = {
                Text(
                    text = stringResource(
                        if (state.languageMode == LanguageFacetMode.ALL) {
                            R.string.discover_languages_all
                        } else {
                            R.string.discover_filter_languages
                        },
                    ),
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_LANGUAGES),
        )
        // Advanced facets + sort live in the sheet; the chip carries the count
        // so active filters are always visible (design 5.3).
        FilterChip(
            selected = facetCount > 0,
            onClick = { showFilterSheet = true },
            label = {
                Text(
                    text = if (facetCount > 0) {
                        stringResource(R.string.discover_filters_n, facetCount)
                    } else {
                        stringResource(R.string.discover_filters)
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_ADVANCED),
        )
    }
    if (showFilterSheet) {
        FilterSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showFilterSheet = false },
        )
    }
    if (showSources) {
        SourceScopeDialog(state = state, viewModel = viewModel, onDismiss = { showSources = false })
    }
    if (showLanguages) {
        LanguageFacetDialog(state = state, viewModel = viewModel, onDismiss = { showLanguages = false })
    }
}

/**
 * Filter sheet (design 5.3): sort, narration, duration and listening-status
 * facets plus the genre vocabulary. OR within a facet, AND across facets;
 * unknown values stay explicit; Clear/Reset is one action.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SearchTags.FILTER_SHEET),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            SheetSection(R.string.discover_sort)
            ChipWrapRow {
                org.readaloud.app.domain.model.DiscoverySort.entries.forEach { sort ->
                    FilterChip(
                        selected = state.sortFacet == sort,
                        onClick = { viewModel.onSortFacetChanged(sort) },
                        label = { Text(stringResource(sort.facetLabelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.SORT_CHIP}.${sort.name}"),
                    )
                }
            }
            SheetSection(R.string.discover_narration_facet)
            ChipWrapRow {
                FilterChip(
                    selected = state.narrationFacet == null,
                    onClick = { viewModel.onNarrationFacetChanged(null) },
                    label = { Text(stringResource(R.string.discover_narration_any)) },
                    modifier = Modifier.testTag("${SearchTags.NARRATION_CHIP}.any"),
                )
                FilterChip(
                    selected = state.narrationFacet == org.readaloud.app.domain.model.NarrationType.HUMAN,
                    onClick = {
                        viewModel.onNarrationFacetChanged(
                            org.readaloud.app.domain.model.NarrationType.HUMAN,
                        )
                    },
                    label = { Text(stringResource(R.string.discover_narration_human)) },
                    modifier = Modifier.testTag("${SearchTags.NARRATION_CHIP}.human"),
                )
            }
            SheetSection(R.string.discover_duration_facet)
            ChipWrapRow {
                org.readaloud.app.domain.model.DurationFacet.entries.forEach { facet ->
                    FilterChip(
                        selected = state.durationFacet == facet,
                        onClick = { viewModel.onDurationFacetChanged(facet) },
                        label = { Text(stringResource(facet.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.DURATION_CHIP}.${facet.name}"),
                    )
                }
            }
            SheetSection(R.string.discover_listening_facet)
            ChipWrapRow {
                org.readaloud.app.domain.model.ListeningFacet.entries.forEach { facet ->
                    FilterChip(
                        selected = state.listeningFacet == facet,
                        onClick = { viewModel.onListeningFacetChanged(facet) },
                        label = { Text(stringResource(facet.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.LISTENING_CHIP}.${facet.name}"),
                    )
                }
            }
            if (state.genreOptions.isNotEmpty()) {
                SheetSection(R.string.discover_focus_genres)
                ChipWrapRow {
                    state.genreOptions.forEach { (value, label) ->
                        FilterChip(
                            selected = value in state.activeGenres,
                            onClick = { viewModel.onGenreToggled(value) },
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier.testTag("${SearchTags.SHELF_GENRE_CHIP}.$value"),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = viewModel::onClearFacets,
                    modifier = Modifier.testTag(SearchTags.CLEAR_FACETS),
                ) {
                    Text(stringResource(R.string.discover_clear_all))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(SearchTags.SHELF_DONE),
                ) {
                    Text(stringResource(R.string.discover_done))
                }
            }
        }
    }
}

@Composable
private fun SheetSection(titleRes: Int) {
    Text(
        text = stringResource(titleRes),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

/** Flowing chip rows keep every facet reachable without horizontal scrolls. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ChipWrapRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

private fun org.readaloud.app.domain.model.DiscoverySort.facetLabelRes(): Int = when (this) {
    org.readaloud.app.domain.model.DiscoverySort.RELEVANCE -> R.string.discover_sort_relevance
    org.readaloud.app.domain.model.DiscoverySort.TITLE -> R.string.discover_sort_title
    org.readaloud.app.domain.model.DiscoverySort.AUTHOR -> R.string.discover_sort_author
    org.readaloud.app.domain.model.DiscoverySort.DURATION -> R.string.discover_sort_duration
    org.readaloud.app.domain.model.DiscoverySort.RECENT -> R.string.discover_sort_recent
    org.readaloud.app.domain.model.DiscoverySort.RELEASE -> R.string.discover_sort_release
}

private fun org.readaloud.app.domain.model.DurationFacet.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.DurationFacet.ANY -> R.string.discover_duration_any
    org.readaloud.app.domain.model.DurationFacet.SHORT -> R.string.discover_duration_short
    org.readaloud.app.domain.model.DurationFacet.MEDIUM -> R.string.discover_duration_medium
    org.readaloud.app.domain.model.DurationFacet.LONG -> R.string.discover_duration_long
    org.readaloud.app.domain.model.DurationFacet.UNKNOWN -> R.string.discover_duration_unknown
}

private fun org.readaloud.app.domain.model.ListeningFacet.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.ListeningFacet.ANY -> R.string.discover_listening_any
    org.readaloud.app.domain.model.ListeningFacet.NOT_STARTED -> R.string.discover_listening_not_started
    org.readaloud.app.domain.model.ListeningFacet.IN_PROGRESS -> R.string.discover_listening_in_progress
    org.readaloud.app.domain.model.ListeningFacet.COMPLETED -> R.string.discover_listening_completed
}

@Composable
private fun SourceScopeDialog(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.discover_source_dialog_title)) },
        text = {
            Column {
                state.enabledSources.forEach { source ->
                    val included = state.sourceScope.isEmpty() || source in state.sourceScope
                    FilterChip(
                        selected = included,
                        onClick = { viewModel.onSourceScopeToggled(source, !included) },
                        label = { Text(stringResource(sourceLabelRes(source)), maxLines = 1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("${SearchTags.SOURCE_TOGGLE}.${source.name}"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.onSourceScopeReset()
                    onDismiss()
                },
                modifier = Modifier.testTag(SearchTags.SOURCE_RESET),
            ) {
                Text(stringResource(R.string.discover_reset))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.discover_done)) }
        },
        modifier = Modifier.testTag(SearchTags.SOURCE_DIALOG),
    )
}

@Composable
private fun LanguageFacetDialog(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.discover_language_dialog_title)) },
        text = {
            Column {
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.ALL,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.ALL) },
                    label = { Text(stringResource(R.string.discover_languages_all)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag("${SearchTags.LANGUAGE_TOGGLE}.all"),
                )
                FilterChip(
                    selected = state.languageMode == LanguageFacetMode.PREFERRED,
                    onClick = { viewModel.onLanguageFacetChanged(LanguageFacetMode.PREFERRED) },
                    label = { Text(stringResource(R.string.discover_languages_preferred)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .testTag("${SearchTags.LANGUAGE_TOGGLE}.preferred"),
                )
                DISCOVER_LANGUAGES.forEach { (tag, label) ->
                    val selected = state.languageMode == LanguageFacetMode.SELECTED &&
                        tag in state.languageSelected
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val current = if (state.languageMode == LanguageFacetMode.SELECTED) {
                                state.languageSelected
                            } else {
                                emptyList()
                            }
                            val updated = if (tag in current) current - tag else current + tag
                            if (updated.isEmpty()) {
                                viewModel.onLanguageFacetChanged(LanguageFacetMode.PREFERRED)
                            } else {
                                viewModel.onLanguageFacetChanged(LanguageFacetMode.SELECTED, updated)
                            }
                        },
                        label = { Text(label, maxLines = 1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("${SearchTags.LANGUAGE_TOGGLE}.$tag"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.discover_done)) }
        },
        modifier = Modifier.testTag(SearchTags.LANGUAGE_DIALOG),
    )
}

/** Type tabs: they narrow the displayed groups, never the enabled providers. */
@Composable
private fun FocusTabRow(
    focus: org.readaloud.app.domain.model.DiscoveryFocus,
    onFocusChanged: (org.readaloud.app.domain.model.DiscoveryFocus) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(SearchTags.FOCUS_TAB_BAR),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(org.readaloud.app.domain.model.DiscoveryFocus.entries.toList()) { f ->
            FilterChip(
                selected = focus == f,
                onClick = { onFocusChanged(f) },
                label = { Text(stringResource(f.labelRes()), maxLines = 1) },
                modifier = Modifier.testTag("${SearchTags.FOCUS_TAB}.${f.name}"),
            )
        }
    }
}

private fun org.readaloud.app.domain.model.DiscoveryFocus.labelRes(): Int = when (this) {
    org.readaloud.app.domain.model.DiscoveryFocus.ALL -> R.string.discover_focus_all
    org.readaloud.app.domain.model.DiscoveryFocus.BOOKS -> R.string.discover_focus_books
    org.readaloud.app.domain.model.DiscoveryFocus.AUTHORS -> R.string.discover_focus_authors
    org.readaloud.app.domain.model.DiscoveryFocus.SERIES -> R.string.discover_focus_series
    org.readaloud.app.domain.model.DiscoveryFocus.NARRATORS -> R.string.discover_focus_narrators
    org.readaloud.app.domain.model.DiscoveryFocus.GENRES -> R.string.discover_focus_genres
}

/**
 * Federated coverage banner (design 5.3/7.3): a scoped-to-disabled query is
 * explained with a manage-sources action; partial results say how many
 * sources were searched and which were unavailable, with retry; a genre the
 * sources cannot filter carries an honest coverage note. Empty never
 * masquerades as complete.
 */
@Composable
private fun FederatedBanner(
    state: SearchUiState,
    onRetry: () -> Unit,
    onManageSources: () -> Unit,
) {
    if (state.scopeNote != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.discover_scope_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .weight(1f)
                    .testTag(SearchTags.SCOPE_NOTE),
            )
            TextButton(
                onClick = onManageSources,
                modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES),
            ) {
                Text(stringResource(R.string.discover_manage_sources))
            }
        }
        return
    }
    val failures = state.outcomes.filter {
        it.status == org.readaloud.app.domain.model.SourceStatus.FAILED ||
            it.status == org.readaloud.app.domain.model.SourceStatus.TIMED_OUT ||
            it.status == org.readaloud.app.domain.model.SourceStatus.OFFLINE ||
            it.status == org.readaloud.app.domain.model.SourceStatus.RATE_LIMITED
    }
    val rateLimited = state.outcomes.filter {
        it.status == org.readaloud.app.domain.model.SourceStatus.RATE_LIMITED
    }
    val genreCoverage = state.coverageNote == "genre-coverage" && failures.isEmpty()
    if (failures.isEmpty() && !genreCoverage && !state.localFacetCoverage &&
        !state.resultsCached && !state.resultsFromCache && !state.partialSources
    ) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (genreCoverage) {
            Text(
                text = stringResource(R.string.discover_genre_coverage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.COVERAGE_NOTE),
            )
        }
        if (state.localFacetCoverage) {
            Text(
                text = stringResource(R.string.discover_local_coverage),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.local"),
            )
        }
        if (state.resultsCached) {
            // Offline honesty (design 7.4): cached results are marked, never
            // labelled confirmed live.
            Text(
                text = stringResource(R.string.discover_cached_results),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(SearchTags.CACHE_NOTE),
            )
        }
        if (state.resultsFromCache && !state.resultsCached) {
            // F5 review fix 2: cache hits while ONLINE are their own note -
            // the cached flag claimed the device was offline.
            Text(
                text = stringResource(R.string.discover_from_cache_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.CACHE_NOTE}.online"),
            )
        }
        if (state.partialSources) {
            // F5 review fix 8: a source's partial page says so.
            Text(
                text = stringResource(R.string.discover_partial_sources),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.partial"),
            )
        }
        if (rateLimited.isNotEmpty()) {
            // Review round 2, major 3: rate-limited sources are named with the
            // dedicated string (the banner's labels list them too).
            Text(
                text = stringResource(R.string.search_error_rate_limited),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${SearchTags.COVERAGE_NOTE}.ratelimited"),
            )
        }
        if (failures.isNotEmpty()) {
            val labels = failures.map { stringResource(sourceLabelRes(it.source)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        R.string.discover_partial,
                        state.outcomes.count {
                            it.status == org.readaloud.app.domain.model.SourceStatus.OK
                        },
                        state.outcomes.size,
                        labels.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(SearchTags.PARTIAL_BANNER),
                )
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag(SearchTags.PARTIAL_RETRY),
                ) {
                    Text(stringResource(R.string.search_retry))
                }
            }
        }
    }
}

/**
 * One metadata-only work in the expanded section (design 5.4): identity,
 * provenance and the honest availability label. No playback affordances.
 */
@Composable
private fun MetadataWorkRow(
    work: org.readaloud.app.domain.model.MetadataWork,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${SearchTags.EXPANDED_WORK}.${work.workKey}")
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = work.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = buildString {
            if (!work.author.isNullOrBlank()) append(work.author)
            work.firstPublishYear?.let { year ->
                if (isNotEmpty()) append(" · ")
                append(year)
            }
        }
        if (subtitle.isNotEmpty()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = stringResource(
                when (work.availability) {
                    org.readaloud.app.domain.model.MetadataAvailability.FOUND_IN_SOURCES ->
                        R.string.discover_expanded_work_none
                    org.readaloud.app.domain.model.MetadataAvailability.NONE_IN_SOURCES ->
                        R.string.discover_expanded_work_none
                    org.readaloud.app.domain.model.MetadataAvailability.UNKNOWN ->
                        R.string.discover_expanded_work_unknown
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Expanded discovery consent dialogs (design 5.4, owner decision 2026-12-07:
 * per-query consent): the one-time disclosure on first use, and the explicit
 * scope confirmation when the current scope is personal-only. Dismissing
 * either keeps the listener on available-only results.
 */
@Composable
private fun ExpansionDialogs(state: SearchUiState, viewModel: SearchViewModel) {
    if (state.showExpansionDisclosure) {
        AlertDialog(
            onDismissRequest = viewModel::onExpansionDisclosureDismiss,
            title = { Text(stringResource(R.string.discover_disclosure_title)) },
            text = { Text(stringResource(R.string.discover_disclosure_body)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::onExpansionDisclosureAccept,
                    modifier = Modifier.testTag(SearchTags.DISCLOSURE_ACCEPT),
                ) {
                    Text(stringResource(R.string.discover_disclosure_accept))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::onExpansionDisclosureDismiss,
                    modifier = Modifier.testTag(SearchTags.DISCLOSURE_DISMISS),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            modifier = Modifier.testTag(SearchTags.DISCLOSURE_DIALOG),
        )
    }
    if (state.showPrivateScopeConfirm) {
        AlertDialog(
            onDismissRequest = viewModel::onPrivateScopeDismiss,
            title = { Text(stringResource(R.string.discover_private_confirm_title)) },
            text = { Text(stringResource(R.string.discover_private_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::onPrivateScopeConfirm,
                    modifier = Modifier.testTag(SearchTags.PRIVATE_ACCEPT),
                ) {
                    Text(stringResource(R.string.discover_expand_action))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::onPrivateScopeDismiss,
                    modifier = Modifier.testTag(SearchTags.PRIVATE_DISMISS),
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
            modifier = Modifier.testTag(SearchTags.PRIVATE_DIALOG),
        )
    }
}
