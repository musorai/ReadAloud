package org.readaloud.app.ui.screens.search

import org.readaloud.app.ui.components.SeriesLink
import androidx.compose.foundation.border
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.R
import org.readaloud.app.domain.model.isPublished

/**
 * Search tab. The ViewModel is injected activity-scoped by the app shell so
 * the query, active genres, and results survive tab switches (its nav entry
 * gets popped when visiting other tabs).
 *
 * Layout (F7.9, M37): genre chips, IA audio chips, recents, the facet row,
 * the focus tabs, the mode bar, the coverage banner and the entity groups all
 * live INSIDE the LazyColumn (items with stable keys), so the whole screen
 * scrolls as one list instead of squeezing the results into a leftover
 * viewport. All test tags are unchanged.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit = {},
    onWorkClick: (MetadataWork) -> Unit = {},
    onManageSources: () -> Unit = {},
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onOpenReleases: (() -> Unit)? = null,
    onOpenCharts: (() -> Unit)? = null,
    onOpenPicks: (() -> Unit)? = null,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var privateLookupDialog by remember(state.privateOrigin, state.query) { mutableStateOf(false) }
    if (privateLookupDialog) {
        val title = state.query.trim()
        PrivateLookupDialog(
            title = title,
            available = state.enabledSources.filter { it != BookSource.ABS_SERVER },
            onDismiss = { privateLookupDialog = false },
            onManageSources = {
                privateLookupDialog = false
                onManageSources()
            },
            onApprove = { recipients ->
                privateLookupDialog = false
                viewModel.approvePrivateLookup(title, recipients)
            },
        )
    }

    // F7.8 (M36): load-more observes (last visible index, total item count)
    // together; the ViewModel continues pages in the BOOKS focus - there is
    // no sentinel item scrolling in the ALL preview or entity focus.
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            viewModel.onListViewportChanged(lastVisible, total)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Status overlays (loading / error / no-sources / no-match) draw after
        // the list, so they sit above it and receive taps.
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = 8.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag(SEARCH_LIST_TAG),
        ) {
            if (onOpenCharts != null && !state.privateOrigin && state.query.isBlank()) item(key = "open_charts") {
                androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onOpenPicks != null) TextButton(onClick = onOpenPicks, modifier = Modifier.testTag("discover.picks")) {
                        Text(stringResource(R.string.discover_picks))
                    }
                    TextButton(onClick = onOpenCharts, modifier = Modifier.testTag("discover.charts")) {
                        Text(stringResource(R.string.discover_charts))
                    }
                    if (onOpenReleases != null && state.enabledSources.isNotEmpty()) {
                        TextButton(onClick = onOpenReleases, modifier = Modifier.testTag("discover.releases")) {
                            Text(stringResource(R.string.home_new_releases))
                        }
                    }
                }
            }
            if (onSaveProfile != null && !state.privateOrigin &&
                (state.query.isNotBlank() || state.displayedRecordingConstraints != RecordingConstraints())
            ) item(key = "save_profile") {
                TextButton(
                    onClick = { onSaveProfile(state.displayedRecordingConstraints, state.query) },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("discover.saveProfile"),
                ) { Text(stringResource(R.string.profile_save_filters)) }
            }
            // Genre/section chips: the federated vocabulary union - every chip
            // is a real filter for at least one enabled source, so nothing is
            // offered that no catalogue can honour (unified catalogue design
            // 5.1).
            val genreOptions: List<Pair<String, String>> = state.genreOptions
            if (genreOptions.isNotEmpty()) {
                item(key = "genre_chips") {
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
            }

            // IA audio-type chips (owner decision 2026-12-06): query mode
            // only, because the preference shapes the search, not the browse
            // feed. "Audiobooks" ranks tagged audiobooks first and appends
            // untagged audio; IA's metadata classifies most items only
            // approximately.
            val iaInScope = BookSource.INTERNET_ARCHIVE in state.enabledSources &&
                (state.sourceScope.isEmpty() || BookSource.INTERNET_ARCHIVE in state.sourceScope)
            if (iaInScope && state.query.isNotBlank()) {
                item(key = "ia_chips") {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(SearchTags.AUDIO_TYPE_CHIP_BAR),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(IaAudioType.entries.toList()) { type ->
                            FilterChip(
                                selected = state.iaAudioType == type,
                                onClick = { viewModel.onIaAudioTypeSelected(type) },
                                label = { Text(stringResource(type.labelRes()), maxLines = 1) },
                                modifier = Modifier.testTag("${SearchTags.AUDIO_TYPE_CHIP}.$type"),
                            )
                        }
                    }
                }
            }

            // Recent queries (autocomplete v1: local, bounded, clearable).
            if (state.searchVisible && state.query.isBlank() && state.recentQueries.isNotEmpty()) {
                item(key = "recents") {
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
            }

            // Facet chips (design 5.3): source scope and language are
            // transient query filters - always visible, resettable, never
            // blocking.
            item(key = "facets") {
                FacetChipRow(state = state, viewModel = viewModel)
            }

            // Type tabs narrow results, never providers (design 5.2).
            if (state.query.isNotBlank()) {
                item(key = "focus_tabs") {
                    FocusTabRow(
                        focus = state.focus,
                        onFocusChanged = viewModel::onFocusChanged,
                    )
                }

                // Discovery mode header (design 5.4): availability-first by
                // default; expanded discovery is an explicit choice, never
                // automatic.
                if (!state.zeroSourcesEnabled) item(key = "mode_bar") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag(SearchTags.EXPAND_MODE_BAR),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = state.discoveryMode == DiscoveryMode.AVAILABLE,
                            onClick = {
                                viewModel.onDiscoveryModeSelected(DiscoveryMode.AVAILABLE)
                            },
                            label = {
                                Text(stringResource(R.string.discover_mode_available), maxLines = 1)
                            },
                            modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE"),
                        )
                        FilterChip(
                            selected = state.discoveryMode == DiscoveryMode.EXPANDED,
                            onClick = {
                                viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
                            },
                            label = {
                                Text(stringResource(R.string.discover_mode_expanded), maxLines = 1)
                            },
                            modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED"),
                        )
                    }
                }
            }

            if (state.privateOrigin && state.query.isNotBlank()) {
                item(key = "private_lookup") {
                    TextButton(
                        onClick = {
                            if (state.publicLookupInProgress) viewModel.retry() else privateLookupDialog = true
                        },
                        modifier = Modifier.padding(horizontal = 16.dp).testTag(SearchTags.PRIVATE_LOOKUP),
                    ) {
                        Text(
                            stringResource(
                                if (state.publicLookupInProgress) R.string.private_lookup_stop
                                else R.string.private_lookup_open,
                            ),
                        )
                    }
                }
            }

            // Federated coverage: partial results, scope explanations and
            // facet coverage notes (design 5.3/7.3). Empty never masquerades
            // as complete.
            item(key = "banner") {
                FederatedBanner(
                    state = state,
                    onRetry = viewModel::retry,
                    onManageSources = onManageSources,
                )
            }

            // Phase 12: entity groups from the active text query (only
            // sources with entity search populate this); a failing source
            // shows a notice and the rest of the results survive. Focus tabs
            // pick the groups shown.
            val entityKinds = when (state.focus) {
                DiscoveryFocus.ALL -> null
                DiscoveryFocus.BOOKS -> emptySet()
                DiscoveryFocus.AUTHORS -> setOf(EntityPageKind.AUTHOR)
                DiscoveryFocus.SERIES -> setOf(EntityPageKind.SERIES)
                DiscoveryFocus.NARRATORS -> setOf(EntityPageKind.NARRATOR)
                DiscoveryFocus.GENRES -> setOf(EntityPageKind.GENRE)
            }
            val entityResults = state.entityResults
            if (entityResults != null && (entityKinds == null || entityKinds.isNotEmpty()) &&
                (!entityResults.isEmpty || entityResults.failures.isNotEmpty())
            ) {
                item(key = "entities") {
                    EntitySections(
                        results = entityResults,
                        kinds = entityKinds ?: EntityPageKind.entries.toSet(),
                        onEntityClick = onEntityClick,
                    )
                }
            }

            // ALL shows a bounded preview with See all; entity focus shows
            // the groups above instead of books (design 5.2).
            val visibleBooks = when (state.focus) {
                DiscoveryFocus.ALL ->
                    state.displayBooks().take(BOOK_PREVIEW_LIMIT)
                DiscoveryFocus.BOOKS ->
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
                    onClick = { onBookClick(book, state.displayedRecordingConstraints) },
                    onBookmarkClick = { viewModel.toggleBookmark(book) },
                )
                if (!book.seriesName.isNullOrBlank()) {
                    Box(Modifier.padding(start = 76.dp, end = 16.dp)) { SeriesLink(book) }
                }
            }
            if (state.focus == DiscoveryFocus.ALL &&
                state.displayBooks().size > BOOK_PREVIEW_LIMIT
            ) {
                item(key = "see_all_books") {
                    TextButton(
                        onClick = {
                            viewModel.onFocusChanged(DiscoveryFocus.BOOKS)
                        },
                        modifier = Modifier.testTag(SearchTags.SEE_ALL_BOOKS),
                    ) {
                        Text(stringResource(R.string.home_see_all))
                    }
                }
            }

            // External submitted-search stream (discovery design section 3):
            // the disclosure gate, the per-query scope chips, streamed verified
            // listings, and honest pending/partial coverage.
            if (state.externalDisclosureVisible) {
                item(key = "external_disclosure") {
                    ExternalDisclosureNotice(
                        onAccept = viewModel::onExternalDisclosureAccept,
                        onConnectedOnly = viewModel::onExternalDisclosureConnectedOnly,
                        onDismiss = viewModel::onExternalDisclosureDismiss,
                    )
                }
            }
            // The scope filter stays available in Connected-only mode so the
            // listener can switch back without re-submitting (design 3).
            if (state.externalOutcomes.isNotEmpty() ||
                state.externalListings.isNotEmpty() ||
                state.externalScopeConnectedOnly
            ) {
                item(key = "external_scope") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !state.externalScopeConnectedOnly,
                            onClick = { viewModel.onExternalScopeChanged(false) },
                            label = { Text(stringResource(R.string.search_external_all_sources)) },
                            modifier = Modifier.testTag(SearchTags.EXTERNAL_SCOPE_CHIP),
                        )
                        FilterChip(
                            selected = state.externalScopeConnectedOnly,
                            onClick = { viewModel.onExternalScopeChanged(true) },
                            label = { Text(stringResource(R.string.search_external_connected_only)) },
                            modifier = Modifier.testTag(SearchTags.EXTERNAL_SCOPE_CHIP),
                        )
                    }
                }
            }
            if (!state.externalScopeConnectedOnly) {
                items(
                    items = state.externalListings,
                    key = { "ext:${it.provider.name}:${it.listingId}" },
                ) { listing ->
                    ExternalListingRow(listing, onClick = { onExternalListingClick(listing) })
                    if (listing.series.isNotEmpty()) {
                        Column(Modifier.padding(horizontal = 16.dp)) { SeriesLink(listing) }
                    }
                }
            }
            if (state.externalPending > 0) {
                item(key = "external_pending") {
                    Text(
                        text = stringResource(R.string.search_external_checking),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag(SearchTags.EXTERNAL_PENDING),
                    )
                }
            }
            if (state.externalFailures.isNotEmpty()) {
                item(key = "external_partial") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag(SearchTags.EXTERNAL_PARTIAL),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(
                                if (state.externalListings.isEmpty() &&
                                    state.externalFailures.size == state.externalOutcomes.size
                                ) {
                                    R.string.search_external_unavailable
                                } else {
                                    R.string.search_external_partial
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(
                            onClick = viewModel::retryExternalSearch,
                            modifier = Modifier.testTag(SearchTags.EXTERNAL_RETRY),
                        ) {
                            Text(stringResource(R.string.search_external_retry))
                        }
                    }
                }
            }

            // Expanded discovery (design 5.4): available matches stay first;
            // metadata-only works live in a distinct labelled section and are
            // never presented as playable.
            if (state.discoveryMode == DiscoveryMode.EXPANDED) {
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
            // The load-more affordance exists in the BOOKS focus only (F7.8):
            // the viewport observer drives the loading; after the row-less
            // append cap the spinner gives way to a manual "Load more" (B11,
            // F7.10 review).
            if (state.appendError != null) {
                // Review round 5, MAJOR 2: a failed append keeps the list and
                // names the failure in a footer with a retry that continues
                // with the kept cursors.
                item(key = "append_error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.search_append_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag(SearchTags.APPEND_ERROR),
                        )
                        TextButton(
                            onClick = viewModel::onAppendRetry,
                            modifier = Modifier.testTag("${SearchTags.LOAD_MORE}.retry"),
                        ) {
                            Text(stringResource(R.string.discover_load_more))
                        }
                    }
                }
            }
            if (state.focus == DiscoveryFocus.BOOKS && state.canLoadMore &&
                state.appendError == null
            ) {
                item(key = "load_more") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.loadMoreBlocked) {
                            TextButton(
                                onClick = viewModel::onManualLoadMore,
                                modifier = Modifier.testTag(SearchTags.LOAD_MORE),
                            ) {
                                Text(stringResource(R.string.discover_load_more))
                            }
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                        }
                    }
                }
            }
        }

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
                    // The banner renders the notice and the management action.
                    Unit
                } else if (state.books.isEmpty() && !state.pageComplete) {
                    // Review B4 remainder: an INCOMPLETE page keeps a spinner
                    // (with the "Still searching" banner line) - even when
                    // pendingSources is momentarily empty (between the last
                    // source and the entity fan-out). Never the empty state.
                    Box(
                        modifier = Modifier.align(Alignment.Center),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.testTag("search.pending"))
                    }
                } else if (state.books.isEmpty() && state.status == SearchStatus.Success &&
                    state.pageComplete
                ) {
                    // Review B4: the empty state (and the Expand prompt) only
                    // when the page is COMPLETE - while sources are still
                    // searching, the "Still searching" banner line carries the
                    // state and the list area keeps a spinner.
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.search_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag(SearchTags.EMPTY_TEXT),
                        )
                        if (state.discoveryMode == DiscoveryMode.AVAILABLE) {
                            // No-match guidance (design 5.4): the expand
                            // action is readily discoverable here; it is
                            // never taken automatically.
                            TextButton(
                                onClick = {
                                    viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED)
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
            }
        }
    }

    ExpansionDialogs(state = state, viewModel = viewModel)
}

/** One card-badge entry (mockup A): [text] + whether it renders as a
 *  warning (DRM) or as an availability/quality chip (Fragment, rating). */
private data class SearchBadgeData(val text: String, val isWarning: Boolean)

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
            // The badges row (mockup A): the Fragment chip (the store's own
            // trial - Litres only), the rating (Litres/aggregated sources),
            // and the DRM flag when the source publishes it (absence is
            // UNKNOWN, never proof of non-DRM - design 3).
            val badges = buildList {
                if (book.source == BookSource.LITRES) {
                    // The Fragment chip (mockup A): the corpus static default
                    // (LI0: 30/30 trials) - every Litres card renders it
                    // unless the card carries the DRM flag (then DRM shows
                    // and the fragment is unavailable).
                    if (book.requiresDrm != true) {
                        add(SearchBadgeData(stringResource(R.string.card_badge_fragment), false))
                    } else {
                        add(SearchBadgeData(stringResource(R.string.card_badge_drm), true))
                    }
                }
                if (book.rating != null) {
                    add(SearchBadgeData(
                        stringResource(R.string.card_badge_rating, book.rating, book.ratingCount ?: 0),
                        false,
                    ))
                }
            }
            if (badges.isNotEmpty()) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    badges.forEach { badge ->
                        Text(
                            text = badge.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (badge.isWarning) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .border(
                                    1.dp,
                                    if (badge.isWarning) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(999.dp),
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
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

private fun IaAudioType.labelRes(): Int = when (this) {
    IaAudioType.ALL -> R.string.search_audio_type_all
    IaAudioType.AUDIOBOOKS -> R.string.search_audio_type_audiobooks
    IaAudioType.PODCASTS -> R.string.search_audio_type_podcasts
}

/** Bounded preview of merged results in the ALL focus (design 5.2). */
private const val BOOK_PREVIEW_LIMIT = 10

/** The results LazyColumn's own tag: tests scroll to nodes inside it. */
const val SEARCH_LIST_TAG = "search.list"

/** Type tabs: they narrow the displayed groups, never the enabled providers. */
@Composable
private fun FocusTabRow(
    focus: DiscoveryFocus,
    onFocusChanged: (DiscoveryFocus) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(SearchTags.FOCUS_TAB_BAR),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(DiscoveryFocus.entries.toList()) { f ->
            FilterChip(
                selected = focus == f,
                onClick = { onFocusChanged(f) },
                label = { Text(stringResource(f.labelRes()), maxLines = 1) },
                modifier = Modifier.testTag("${SearchTags.FOCUS_TAB}.${f.name}"),
            )
        }
    }
}

private fun DiscoveryFocus.labelRes(): Int = when (this) {
    DiscoveryFocus.ALL -> R.string.discover_focus_all
    DiscoveryFocus.BOOKS -> R.string.discover_focus_books
    DiscoveryFocus.AUTHORS -> R.string.discover_focus_authors
    DiscoveryFocus.SERIES -> R.string.discover_focus_series
    DiscoveryFocus.NARRATORS -> R.string.discover_focus_narrators
    DiscoveryFocus.GENRES -> R.string.discover_focus_genres
}


/**
 * One metadata-only work in the expanded section (design 5.4): identity,
 * provenance and the honest availability label. No playback affordances.
 */
@Composable
private fun MetadataWorkRow(
    work: MetadataWork,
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
                    MetadataAvailability.FOUND_IN_SOURCES ->
                        R.string.discover_expanded_work_none
                    MetadataAvailability.NONE_IN_SOURCES ->
                        R.string.discover_expanded_work_none
                    MetadataAvailability.UNKNOWN ->
                        R.string.discover_expanded_work_unknown
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The first-submission disclosure (discovery design section 3). Accepting
 * starts the held external query; Connected only turns the global switch
 * off; dismissing keeps this submission connected-only.
 */
@Composable
private fun ExternalDisclosureNotice(
    onAccept: () -> Unit,
    onConnectedOnly: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .padding(12.dp)
            .testTag(SearchTags.EXTERNAL_DISCLOSURE),
    ) {
        Text(
            text = stringResource(R.string.search_external_disclosure),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onAccept,
                modifier = Modifier.testTag(SearchTags.EXTERNAL_ACCEPT),
            ) {
                Text(stringResource(R.string.search_external_accept))
            }
            TextButton(
                onClick = onConnectedOnly,
                modifier = Modifier.testTag(SearchTags.EXTERNAL_CONNECTED_ONLY_CHOICE),
            ) {
                Text(stringResource(R.string.search_external_connected_only))
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(SearchTags.EXTERNAL_DISMISS),
            ) {
                Text(stringResource(R.string.search_external_dismiss))
            }
        }
    }
}

/**
 * One verified external listing (discovery design sections 3/5): provider
 * attribution, published rating with its vote count when present, fresh
 * price when published. The only action is the verified HTTPS link-out —
 * external providers never masquerade as playable.
 */
@Composable
private fun ExternalListingRow(
    listing: org.readaloud.app.domain.model.ExternalListing,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                // P5B wiring: the row opens the shared book view route; the
                // verified store link-out lives in the book view itself.
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(SearchTags.EXTERNAL_ROW),
    ) {
        Text(
            text = listing.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!listing.author.isNullOrBlank()) {
            Text(
                text = listing.author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = listing.provider.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            listing.rating?.takeIf { it.isPublished() }?.let { rating ->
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
            if (listing.price != null && listing.currency != null) {
                Text(
                    text = priceLabel(listing.price, listing.currency),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.external_listing_open),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun priceLabel(price: Double, currency: String): String = try {
    java.text.NumberFormat.getCurrencyInstance().apply {
        this.currency = java.util.Currency.getInstance(currency)
    }.format(price)
} catch (_: IllegalArgumentException) {
    "$currency $price"
}
