package org.readaloud.app.ui.screens.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.readaloud.app.R
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.GENRE_LABEL_RES
import org.readaloud.app.ui.components.SeriesLink
import org.readaloud.app.ui.screens.discovery.ShelfMeasure
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsShelf
import org.readaloud.app.ui.screens.discovery.SourceChartsViewModel
import org.readaloud.app.ui.screens.discovery.SourceShelfItem

/**
 * Discover / Search tab. Public Discover renders the A+C hybrid landing,
 * canonical category directory, entity directories and a Results surface
 * behind one persistent body search field. Private origin and SeriesSearch
 * keep their isolated private/lookup UI and legacy top-bar field.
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
    isSeriesLookup: Boolean = false,
    onOpenSourceChartsPage: (ShelfSource, ShelfMeasure) -> Unit = { _, _ -> },
    onShelfExternalItem: (SourceShelfItem.External) -> Unit = {},
    onShelfConnectedBook: (Book) -> Unit = { book -> onBookClick(book, RecordingConstraints()) },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    if (isSeriesLookup || state.privateOrigin) {
        LegacyLookupSearchContent(
            state = state,
            viewModel = viewModel,
            onBookClick = onBookClick,
            onEntityClick = onEntityClick,
            onWorkClick = onWorkClick,
            onManageSources = onManageSources,
            onExternalListingClick = onExternalListingClick,
            onSaveProfile = onSaveProfile,
        )
        return
    }

    BackHandler(enabled = state.page != DiscoverPage.LANDING) {
        viewModel.backToLanding()
    }

    val landingListState = rememberLazyListState()
    val resultsListState = rememberLazyListState()

    when (state.page) {
        DiscoverPage.LANDING -> DiscoverLandingContent(
            state = state,
            viewModel = viewModel,
            listState = landingListState,
            onManageSources = onManageSources,
            onOpenReleases = onOpenReleases,
            onOpenCharts = onOpenCharts,
            onOpenPicks = onOpenPicks,
            onOpenSourceChartsPage = onOpenSourceChartsPage,
            onShelfExternalItem = onShelfExternalItem,
            onShelfConnectedBook = onShelfConnectedBook,
        )
        DiscoverPage.CATEGORIES -> CategoryDirectoryContent(viewModel = viewModel)
        DiscoverPage.ENTITY_BROWSE -> EntityBrowseContent(
            kind = state.entityBrowseKind ?: EntityBrowseKind.SERIES,
            viewModel = viewModel,
        )
        DiscoverPage.RESULTS -> PublicResultsContent(
            state = state,
            viewModel = viewModel,
            listState = resultsListState,
            onBookClick = onBookClick,
            onEntityClick = onEntityClick,
            onWorkClick = onWorkClick,
            onManageSources = onManageSources,
            onExternalListingClick = onExternalListingClick,
            onSaveProfile = onSaveProfile,
        )
    }
    ExpansionDialogs(state = state, viewModel = viewModel)
}

// ---------------------------------------------------------------------------
// Public landing
// ---------------------------------------------------------------------------

@Composable
private fun DiscoverLandingContent(
    state: SearchUiState,
    viewModel: SearchViewModel,
    listState: LazyListState,
    onManageSources: () -> Unit,
    onOpenReleases: (() -> Unit)?,
    onOpenCharts: (() -> Unit)?,
    onOpenPicks: (() -> Unit)?,
    onOpenSourceChartsPage: (ShelfSource, ShelfMeasure) -> Unit,
    onShelfExternalItem: (SourceShelfItem.External) -> Unit,
    onShelfConnectedBook: (Book) -> Unit,
    sourceShelfViewModel: SourceChartsViewModel = hiltViewModel(),
) {
    val focusRequester = remember { FocusRequester() }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(vertical = 8.dp),
        modifier = Modifier.fillMaxSize().testTag(SearchTags.LANDING),
    ) {
        item(key = "persistent_search") {
            Column {
                PersistentSearchField(
                    query = state.query,
                    onQueryChanged = viewModel::onQueryChanged,
                    onSubmit = viewModel::onSearchSubmitted,
                    onClear = viewModel::backToLanding,
                    focusRequester = focusRequester,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                if (state.query.isBlank() && state.recentQueries.isNotEmpty()) {
                    RecentQueriesBar(state = state, viewModel = viewModel)
                }
            }
        }

        if (state.zeroSourcesEnabled) {
            item(key = "zero_sources") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.search_no_sources),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f).testTag(SearchTags.NO_SOURCES),
                    )
                    TextButton(
                        onClick = onManageSources,
                        modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES),
                    ) {
                        Text(stringResource(R.string.discover_manage_sources))
                    }
                }
            }
        }

        item(key = "browse_by") {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(
                    text = stringResource(R.string.discover_browse_by),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BrowseDestinationCard(
                        titleRes = R.string.discover_browse_categories,
                        subtitleRes = R.string.discover_browse_categories_subtitle,
                        tagSuffix = "CATEGORIES",
                        onClick = viewModel::openCategories,
                        modifier = Modifier.weight(1f),
                    )
                    BrowseDestinationCard(
                        titleRes = R.string.discover_focus_series,
                        subtitleRes = R.string.discover_browse_series_subtitle,
                        tagSuffix = "SERIES",
                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.SERIES) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BrowseDestinationCard(
                        titleRes = R.string.discover_focus_authors,
                        subtitleRes = R.string.discover_browse_authors_subtitle,
                        tagSuffix = "AUTHORS",
                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.AUTHORS) },
                        modifier = Modifier.weight(1f),
                    )
                    BrowseDestinationCard(
                        titleRes = R.string.discover_focus_narrators,
                        subtitleRes = R.string.discover_browse_narrators_subtitle,
                        tagSuffix = "NARRATORS",
                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.NARRATORS) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (onOpenPicks != null || onOpenCharts != null || (onOpenReleases != null && state.enabledSources.isNotEmpty())) {
            item(key = "secondary_links") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onOpenPicks != null) {
                        TextButton(onClick = onOpenPicks, modifier = Modifier.testTag("discover.picks")) {
                            Text(stringResource(R.string.discover_picks), maxLines = 1)
                        }
                    }
                    if (onOpenCharts != null) {
                        TextButton(onClick = onOpenCharts, modifier = Modifier.testTag("discover.charts")) {
                            Text(stringResource(R.string.discover_charts), maxLines = 1)
                        }
                    }
                    if (onOpenReleases != null && state.enabledSources.isNotEmpty()) {
                        TextButton(onClick = onOpenReleases, modifier = Modifier.testTag("discover.releases")) {
                            Text(stringResource(R.string.home_new_releases), maxLines = 1)
                        }
                    }
                }
            }
        }

        item(key = "source_shelf") {
            SourceChartsShelf(
                onOpenSourcePage = onOpenSourceChartsPage,
                onExternalItem = onShelfExternalItem,
                onConnectedBook = onShelfConnectedBook,
                viewModel = sourceShelfViewModel,
                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun BrowseDestinationCard(
    titleRes: Int,
    subtitleRes: Int,
    tagSuffix: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onClick,
        modifier = modifier.testTag("${SearchTags.BROWSE_CARD}.$tagSuffix"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(text = stringResource(titleRes), style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(subtitleRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * Persistent search field mounted in the body on public landing and Results.
 * Only the explicit leading icon action requests focus and opens the keyboard.
 * Leading icon carries SearchTags.OPEN so existing entry helpers still work.
 */
@Composable
private fun PersistentSearchField(
    query: String,
    onQueryChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChanged,
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .testTag(SearchTags.FIELD),
        singleLine = true,
        leadingIcon = {
            IconButton(
                onClick = {
                    focusRequester.requestFocus()
                    keyboard?.show()
                },
                modifier = Modifier.testTag(SearchTags.OPEN),
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = stringResource(R.string.search_open),
                )
            }
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.testTag(SearchTags.CLOSE),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.discover_clear_query),
                    )
                }
            }
        },
        placeholder = { Text(stringResource(R.string.search_hint)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = { onSubmit() },
            onGo = { onSubmit() },
            onDone = { onSubmit() },
        ),
    )
}

@Composable
private fun RecentQueriesBar(state: SearchUiState, viewModel: SearchViewModel) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag(SearchTags.RECENT_BAR),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.recentQueries, key = { it }) { recent ->
            FilterChip(
                selected = false,
                onClick = { viewModel.onRecentQueryPicked(recent) },
                label = { Text(recent, maxLines = 1) },
                modifier = Modifier.testTag("${SearchTags.RECENT_ITEM}.$recent"),
            )
        }
        item(key = "clear") {
            TextButton(
                onClick = viewModel::onClearRecentQueries,
                modifier = Modifier.testTag(SearchTags.RECENT_CLEAR),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Directories
// ---------------------------------------------------------------------------

@Composable
private fun CategoryDirectoryContent(viewModel: SearchViewModel) {
    var filter by rememberSaveable { mutableStateOf("") }
    val genres = DiscoveryGenres.ALL.map { genre ->
        genre to (GENRE_LABEL_RES[genre.id]?.let { stringResource(it) } ?: genre.id)
    }
    val filtered = genres.filter { (_, label) -> label.contains(filter.trim(), ignoreCase = true) }

    Column(modifier = Modifier.fillMaxSize().testTag(SearchTags.CATEGORY_DIRECTORY)) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag(SearchTags.CATEGORY_FILTER_FIELD),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.discover_categories_filter_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        )
        Text(
            text = stringResource(R.string.discover_categories_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f).testTag(SearchTags.CATEGORY_LIST)) {
            items(filtered, key = { it.first.id }) { (genre, label) ->
                val mappedNames = genre.browseActions.keys
                    .map { stringResource(sourceLabelRes(it)) }
                    .joinToString(", ")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.openWith(canonicalGenreId = genre.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("${SearchTags.CATEGORY_ITEM}.${genre.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = label, style = MaterialTheme.typography.titleSmall)
                        if (mappedNames.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.discover_category_mapped_sources, mappedNames),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun EntityBrowseContent(
    kind: EntityBrowseKind,
    viewModel: SearchViewModel,
    sourceShelfViewModel: SourceChartsViewModel = hiltViewModel(),
) {
    var text by rememberSaveable(kind) { mutableStateOf("") }
    val shelfState by sourceShelfViewModel.uiState.collectAsStateWithLifecycle()
    val hintRes = when (kind) {
        EntityBrowseKind.SERIES -> R.string.discover_entity_browse_hint_series
        EntityBrowseKind.AUTHORS -> R.string.discover_entity_browse_hint_authors
        EntityBrowseKind.NARRATORS -> R.string.discover_entity_browse_hint_narrators
    }

    val suggestions = mutableListOf<Pair<String, String>>()
    val seen = mutableSetOf<String>()
    for (item in shelfState.items) {
        val attr = when (item) {
            is SourceShelfItem.External -> item.listing.provider.displayName
            is SourceShelfItem.Connected -> stringResource(sourceLabelRes(item.book.source))
        }
        val candidates: List<String?> = when (item) {
            is SourceShelfItem.External -> when (kind) {
                EntityBrowseKind.SERIES -> item.listing.series.map { it.name }
                EntityBrowseKind.AUTHORS -> listOf(item.listing.author)
                EntityBrowseKind.NARRATORS -> listOf(item.listing.narrator)
            }
            is SourceShelfItem.Connected -> listOf(
                when (kind) {
                    EntityBrowseKind.SERIES -> item.book.seriesName
                    EntityBrowseKind.AUTHORS -> item.book.author
                    EntityBrowseKind.NARRATORS -> item.book.narrator
                },
            )
        }
        for (candidate in candidates) {
            val clean = candidate?.trim().orEmpty()
            if (clean.isNotEmpty() && seen.add(clean.lowercase())) {
                suggestions.add(clean to attr)
            }
        }
    }
    val topSuggestions = suggestions.take(12)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            .testTag(SearchTags.ENTITY_BROWSE_PAGE),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f).testTag(SearchTags.ENTITY_BROWSE_FIELD),
                singleLine = true,
                placeholder = { Text(stringResource(hintRes)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { viewModel.openEntityBrowseResults(kind, text) },
                    onDone = { viewModel.openEntityBrowseResults(kind, text) },
                ),
            )
            OutlinedButton(
                onClick = { viewModel.openEntityBrowseResults(kind, text) },
                modifier = Modifier.testTag(SearchTags.ENTITY_BROWSE_SUBMIT),
            ) {
                Text(stringResource(R.string.search_open))
            }
        }
        Text(
            text = stringResource(R.string.discover_entity_browse_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (topSuggestions.isNotEmpty()) {
            Text(
                text = stringResource(R.string.discover_entity_suggestions_title),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 16.dp, bottom = 6.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(topSuggestions, key = { it.first }) { (name, attr) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.openEntityBrowseResults(kind, name) }
                            .padding(vertical = 10.dp)
                            .testTag("${SearchTags.ENTITY_SUGGESTION}.$name"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                text = attr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Results
// ---------------------------------------------------------------------------

private val PUBLIC_FOCUS_TABS = listOf(
    DiscoveryFocus.ALL,
    DiscoveryFocus.BOOKS,
    DiscoveryFocus.AUTHORS,
    DiscoveryFocus.SERIES,
    DiscoveryFocus.NARRATORS,
)

@Composable
private fun PublicResultsContent(
    state: SearchUiState,
    viewModel: SearchViewModel,
    listState: LazyListState,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onManageSources: () -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)?,
) {
    val focusRequester = remember { FocusRequester() }
    var showSources by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }

    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            viewModel.onListViewportChanged(lastVisible, total)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PersistentSearchField(
            query = state.query,
            onQueryChanged = viewModel::onQueryChanged,
            onSubmit = viewModel::onSearchSubmitted,
            onClear = viewModel::backToLanding,
            focusRequester = focusRequester,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        if (state.query.isNotBlank()) {
            FocusTabRow(
                focus = state.focus,
                onFocusChanged = viewModel::onFocusChanged,
                tabs = PUBLIC_FOCUS_TABS,
            )
        }

        ResultsActionBar(
            state = state,
            onOpenSources = { showSources = true },
            onOpenSort = { showSort = true },
            onOpenFilter = { showFilterSheet = true },
        )

        if (state.activeCanonicalGenreIds.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchTags.CANONICAL_GENRE_BAR),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.activeCanonicalGenreIds.toList(), key = { it }) { id ->
                    FilterChip(
                        selected = true,
                        onClick = { viewModel.onCanonicalGenreToggled(id) },
                        label = { Text(GENRE_LABEL_RES[id]?.let { stringResource(it) } ?: id, maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.CANONICAL_GENRE_CHIP}.$id"),
                    )
                }
            }
        }
        if (state.activeGenres.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchTags.GENRE_CHIP_BAR),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.activeGenres.toList(), key = { it }) { value ->
                    FilterChip(
                        selected = value in state.activeGenres,
                        onClick = { viewModel.onGenreToggled(value) },
                        label = {
                            Text(
                                state.genreOptions.firstOrNull { it.first == value }?.second ?: value,
                                maxLines = 1,
                            )
                        },
                        modifier = Modifier.testTag("${SearchTags.GENRE_CHIP}.$value"),
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.fillMaxSize().testTag(SEARCH_LIST_TAG),
            ) {
                if (onSaveProfile != null &&
                    (state.query.isNotBlank() || state.displayedRecordingConstraints != RecordingConstraints())
                ) {
                    item(key = "save_profile") {
                        TextButton(
                            onClick = { onSaveProfile(state.displayedRecordingConstraints, state.query) },
                            modifier = Modifier.padding(horizontal = 16.dp).testTag("discover.saveProfile"),
                        ) { Text(stringResource(R.string.profile_save_filters)) }
                    }
                }
                publicBannerAndBody(
                    state = state,
                    viewModel = viewModel,
                    onBookClick = onBookClick,
                    onEntityClick = onEntityClick,
                    onWorkClick = onWorkClick,
                    onExternalListingClick = onExternalListingClick,
                    onManageSources = onManageSources,
                    onSaveProfile = onSaveProfile,
                )
            }
            SearchStatusOverlays(
                state = state,
                viewModel = viewModel,
                guardEmptyWithEntities = true,
                onManageSources = onManageSources,
                onBrowseCategories = { viewModel.openCategories() },
            )
        }
    }

    if (showSources) {
        SourceScopeDialog(state = state, viewModel = viewModel, onDismiss = { showSources = false })
    }
    if (showSort) {
        SortDialog(state = state, viewModel = viewModel, onDismiss = { showSort = false })
    }
    if (showFilterSheet) {
        FilterSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { showFilterSheet = false },
            onBrowseCategories = { viewModel.openCategories() },
        )
    }
}

@Composable
private fun ResultsActionBar(
    state: SearchUiState,
    onOpenSources: () -> Unit,
    onOpenSort: () -> Unit,
    onOpenFilter: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = state.sourceScope.isNotEmpty(),
            onClick = onOpenSources,
            label = {
                Text(
                    text = when {
                        state.sourceScope.isEmpty() -> stringResource(R.string.discover_filter_sources_all)
                        state.sourceScope.size == 1 -> stringResource(sourceLabelRes(state.sourceScope[0]))
                        else -> stringResource(R.string.discover_filter_sources_n, state.sourceScope.size)
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.FILTER_SOURCES),
        )
        FilterChip(
            selected = state.sortFacet != DiscoverySort.RELEVANCE,
            onClick = onOpenSort,
            label = {
                Text(
                    if (state.sortFacet == DiscoverySort.RELEVANCE) {
                        stringResource(R.string.search_sort)
                    } else {
                        stringResource(state.sortFacet.facetLabelRes())
                    },
                    maxLines = 1,
                )
            },
            modifier = Modifier.testTag(SearchTags.SORT),
        )
        val facetCount = state.activeFacetCount()
        FilterChip(
            selected = facetCount > 0,
            onClick = onOpenFilter,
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
}

@Composable
private fun SortDialog(state: SearchUiState, viewModel: SearchViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.discover_sort)) },
        text = {
            Column {
                DiscoverySort.entries.forEach { sort ->
                    FilterChip(
                        selected = state.sortFacet == sort,
                        onClick = {
                            viewModel.onSortFacetChanged(sort)
                            onDismiss()
                        },
                        label = { Text(stringResource(sort.facetLabelRes())) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .testTag("${SearchTags.SORT_CHIP}.${sort.name}"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.discover_done))
            }
        },
        modifier = Modifier.testTag(SearchTags.SORT_DIALOG),
    )
}

// ---------------------------------------------------------------------------
// Legacy private / SeriesSearch surface
// ---------------------------------------------------------------------------

@Composable
private fun LegacyLookupSearchContent(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onManageSources: () -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)?,
) {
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
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = 8.dp),
            modifier = Modifier.fillMaxSize().testTag(SEARCH_LIST_TAG),
        ) {
            item(key = "facets") {
                FacetChipRow(state = state, viewModel = viewModel)
            }
            legacyAndPublicResultItems(
                state = state,
                viewModel = viewModel,
                onBookClick = onBookClick,
                onEntityClick = onEntityClick,
                onWorkClick = onWorkClick,
                onExternalListingClick = onExternalListingClick,
                onManageSources = onManageSources,
                onSaveProfile = onSaveProfile,
                includeLegacyChips = true,
                onOpenPrivateLookup = { privateLookupDialog = true },
            )
        }
        SearchStatusOverlays(
            state = state,
            viewModel = viewModel,
            guardEmptyWithEntities = false,
            onManageSources = onManageSources,
            onBrowseCategories = { viewModel.openCategories() },
        )
    }
    ExpansionDialogs(state = state, viewModel = viewModel)
}

// ---------------------------------------------------------------------------
// Shared LazyListScope results items + status overlays
// ---------------------------------------------------------------------------

private fun entityKindsForFocus(focus: DiscoveryFocus): Set<EntityPageKind>? = when (focus) {
    DiscoveryFocus.ALL -> null
    DiscoveryFocus.BOOKS -> emptySet()
    DiscoveryFocus.AUTHORS -> setOf(EntityPageKind.AUTHOR)
    DiscoveryFocus.SERIES -> setOf(EntityPageKind.SERIES)
    DiscoveryFocus.NARRATORS -> setOf(EntityPageKind.NARRATOR)
    DiscoveryFocus.GENRES -> setOf(EntityPageKind.GENRE)
}

private fun LazyListScope.publicBannerAndBody(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onManageSources: () -> Unit,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)?,
) = legacyAndPublicResultItems(
    state = state,
    viewModel = viewModel,
    onBookClick = onBookClick,
    onEntityClick = onEntityClick,
    onWorkClick = onWorkClick,
    onExternalListingClick = onExternalListingClick,
    onManageSources = onManageSources,
    onSaveProfile = onSaveProfile,
    includeLegacyChips = false,
    onOpenPrivateLookup = {},
)

private fun LazyListScope.legacyAndPublicResultItems(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onManageSources: () -> Unit,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)?,
    includeLegacyChips: Boolean,
    onOpenPrivateLookup: () -> Unit,
) {
    if (includeLegacyChips) {
        if (onSaveProfile != null && !state.privateOrigin &&
            (state.query.isNotBlank() || state.displayedRecordingConstraints != RecordingConstraints())
        ) {
            item(key = "save_profile") {
                TextButton(
                    onClick = { onSaveProfile(state.displayedRecordingConstraints, state.query) },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("discover.saveProfile"),
                ) { Text(stringResource(R.string.profile_save_filters)) }
            }
        }
        if (state.genreOptions.isNotEmpty()) {
            item(key = "genre_chips") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().testTag(SearchTags.GENRE_CHIP_BAR),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.genreOptions) { (value, label) ->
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
                            label = { Text(stringResource(iaAudioTypeLabelRes(type)), maxLines = 1) },
                            modifier = Modifier.testTag("${SearchTags.AUDIO_TYPE_CHIP}.$type"),
                        )
                    }
                }
            }
        }
        if (state.searchVisible && state.query.isBlank() && state.recentQueries.isNotEmpty()) {
            item(key = "recents") {
                RecentQueriesBar(state = state, viewModel = viewModel)
            }
        }
        if (state.query.isNotBlank()) {
            item(key = "focus_tabs") {
                FocusTabRow(
                    focus = state.focus,
                    onFocusChanged = viewModel::onFocusChanged,
                    tabs = DiscoveryFocus.entries,
                )
            }
            if (!state.zeroSourcesEnabled) {
                item(key = "mode_bar") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag(SearchTags.EXPAND_MODE_BAR),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = state.discoveryMode == DiscoveryMode.AVAILABLE,
                            onClick = { viewModel.onDiscoveryModeSelected(DiscoveryMode.AVAILABLE) },
                            label = { Text(stringResource(R.string.discover_mode_available), maxLines = 1) },
                            modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.AVAILABLE"),
                        )
                        FilterChip(
                            selected = state.discoveryMode == DiscoveryMode.EXPANDED,
                            onClick = { viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED) },
                            label = { Text(stringResource(R.string.discover_mode_expanded), maxLines = 1) },
                            modifier = Modifier.testTag("${SearchTags.EXPAND_MODE_CHIP}.EXPANDED"),
                        )
                    }
                }
            }
        }
        if (state.privateOrigin && state.query.isNotBlank()) {
            item(key = "private_lookup") {
                TextButton(
                    onClick = {
                        if (state.publicLookupInProgress) viewModel.retry() else onOpenPrivateLookup()
                    },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag(SearchTags.PRIVATE_LOOKUP),
                ) {
                    Text(
                        stringResource(
                            if (state.publicLookupInProgress) R.string.private_lookup_stop else R.string.private_lookup_open,
                        ),
                    )
                }
            }
        }
        item(key = "banner") {
            FederatedBanner(
                state = state,
                onRetry = viewModel::retry,
                onManageSources = onManageSources,
            )
        }
    } else {
        item(key = "banner") {
            FederatedBanner(
                state = state,
                onRetry = viewModel::retry,
                onManageSources = onManageSources,
            )
        }
        if (state.externalDisclosureVisible) {
            item(key = "external_disclosure") {
                ExternalDisclosureNotice(
                    onAccept = viewModel::onExternalDisclosureAccept,
                    onConnectedOnly = viewModel::onExternalDisclosureConnectedOnly,
                    onDismiss = viewModel::onExternalDisclosureDismiss,
                )
            }
        }
    }

    val entityKinds = entityKindsForFocus(state.focus)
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

    val visibleBooks = when (state.focus) {
        DiscoveryFocus.ALL -> state.displayBooks().take(BOOK_PREVIEW_LIMIT)
        DiscoveryFocus.BOOKS -> state.displayBooks()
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
            Box(Modifier.padding(start = 68.dp, end = 16.dp)) { SeriesLink(book) }
        }
    }
    if (state.focus == DiscoveryFocus.ALL && state.displayBooks().size > BOOK_PREVIEW_LIMIT) {
        item(key = "see_all_books") {
            TextButton(
                onClick = { viewModel.onFocusChanged(DiscoveryFocus.BOOKS) },
                modifier = Modifier.testTag(SearchTags.SEE_ALL_BOOKS),
            ) {
                Text(stringResource(R.string.home_see_all))
            }
        }
    }

    if (includeLegacyChips && state.externalDisclosureVisible) {
        item(key = "external_disclosure") {
            ExternalDisclosureNotice(
                onAccept = viewModel::onExternalDisclosureAccept,
                onConnectedOnly = viewModel::onExternalDisclosureConnectedOnly,
                onDismiss = viewModel::onExternalDisclosureDismiss,
            )
        }
    }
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
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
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
                MetadataWorkRow(work = work, onClick = { onWorkClick(work) })
            }
        }
    }
    if (state.appendError != null) {
        item(key = "append_error") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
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
    if (state.focus == DiscoveryFocus.BOOKS && state.canLoadMore && state.appendError == null) {
        item(key = "load_more") {
            Box(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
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

@Composable
private fun BoxScope.SearchStatusOverlays(
    state: SearchUiState,
    viewModel: SearchViewModel,
    guardEmptyWithEntities: Boolean,
    onManageSources: () -> Unit,
    onBrowseCategories: () -> Unit,
) {
    when (state.status) {
        SearchStatus.Loading -> {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).testTag("search.loading"),
            )
        }
        SearchStatus.Error -> {
            if (state.activeCanonicalGenreIds.isNotEmpty() &&
                state.outcomes.isNotEmpty() &&
                state.outcomes.all { it.status == SourceStatus.UNSUPPORTED }
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp).testTag(SearchTags.CATEGORY_UNSUPPORTED),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.discover_category_unsupported_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.discover_category_unsupported_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = onManageSources,
                            modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES),
                        ) {
                            Text(stringResource(R.string.discover_manage_sources))
                        }
                        TextButton(onClick = onBrowseCategories) {
                            Text(stringResource(R.string.discover_filter_browse_categories))
                        }
                    }
                }
            } else {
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
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag(SearchTags.ERROR_TEXT),
                    )
                    Button(
                        onClick = viewModel::retry,
                        modifier = Modifier.padding(top = 12.dp).testTag(SearchTags.RETRY),
                    ) {
                        Text(stringResource(R.string.search_retry))
                    }
                }
            }
        }
        else -> {
            val entityGroupVisible = run {
                val kinds = entityKindsForFocus(state.focus)
                val results = state.entityResults
                results != null && (kinds == null || kinds.isNotEmpty()) &&
                    (!results.isEmpty || results.failures.isNotEmpty())
            }
            if (state.zeroSourcesEnabled) {
                Unit
            } else if (state.books.isEmpty() && !state.pageComplete &&
                (!guardEmptyWithEntities || !entityGroupVisible)
            ) {
                Box(
                    modifier = Modifier.align(Alignment.Center),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.testTag("search.pending"))
                }
            } else if (state.books.isEmpty() && state.status == SearchStatus.Success && state.pageComplete &&
                (!guardEmptyWithEntities || !entityGroupVisible)
            ) {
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
                        TextButton(
                            onClick = { viewModel.onDiscoveryModeSelected(DiscoveryMode.EXPANDED) },
                            modifier = Modifier.padding(top = 8.dp).testTag(SearchTags.EXPAND_ACTION),
                        ) {
                            Text(stringResource(R.string.discover_expand_action))
                        }
                    }
                }
            }
        }
    }
}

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
                .width(48.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(4.dp)),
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
            Text(
                text = stringResource(sourceLabelRes(book.source)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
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
            val badges = buildList {
                if (book.source == BookSource.LITRES) {
                    if (book.requiresDrm != true) {
                        add(SearchBadgeData(stringResource(R.string.card_badge_fragment), false))
                    } else {
                        add(SearchBadgeData(stringResource(R.string.card_badge_drm), true))
                    }
                }
                if (book.rating != null) {
                    add(
                        SearchBadgeData(
                            stringResource(R.string.card_badge_rating, book.rating, book.ratingCount ?: 0),
                            false,
                        ),
                    )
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
                    if (isBookmarked) R.string.search_remove_bookmark else R.string.search_add_bookmark,
                ),
                tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val BOOK_PREVIEW_LIMIT = 10

/** The results LazyColumn's own tag: tests scroll to nodes inside it. */
const val SEARCH_LIST_TAG = "search.list"

@Composable
private fun FocusTabRow(
    focus: DiscoveryFocus,
    onFocusChanged: (DiscoveryFocus) -> Unit,
    tabs: List<DiscoveryFocus>,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(SearchTags.FOCUS_TAB_BAR),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(tabs) { f ->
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
                    MetadataAvailability.FOUND_IN_SOURCES -> R.string.discover_expanded_work_none
                    MetadataAvailability.NONE_IN_SOURCES -> R.string.discover_expanded_work_none
                    MetadataAvailability.UNKNOWN -> R.string.discover_expanded_work_unknown
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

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

@Composable
private fun ExternalListingRow(
    listing: org.readaloud.app.domain.model.ExternalListing,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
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
