package org.readaloud.app.ui.screens.search

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import org.readaloud.app.R
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryFocus
import org.readaloud.app.domain.model.DiscoveryGenres
import org.readaloud.app.domain.model.DiscoveryMode
import org.readaloud.app.domain.model.DiscoverySort
import org.readaloud.app.domain.model.DurationFacet
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.MetadataAvailability
import org.readaloud.app.domain.model.MetadataWork
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.domain.model.SourceStatus
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.ui.components.BookCover
import org.readaloud.app.ui.components.CompactPublishedRating
import org.readaloud.app.ui.components.bookAttributedRating
import org.readaloud.app.ui.components.GENRE_LABEL_RES
import org.readaloud.app.ui.components.InterestSheet
import org.readaloud.app.ui.components.SeriesLink
import org.readaloud.app.ui.components.monogramOf
import org.readaloud.app.ui.screens.discovery.ChartsAtAGlanceModule
import org.readaloud.app.ui.screens.discovery.CollectionsMosaicsModule
import org.readaloud.app.ui.screens.discovery.DiscoverFeedViewModel
import org.readaloud.app.ui.screens.discovery.DiscoverV2Tags
import org.readaloud.app.ui.screens.discovery.FollowModuleMode
import org.readaloud.app.ui.screens.discovery.FollowUpdatesModule
import org.readaloud.app.ui.screens.discovery.GenreSpotlightModule
import org.readaloud.app.ui.screens.discovery.IntentAction
import org.readaloud.app.ui.screens.discovery.IntentTilesModule
import org.readaloud.app.ui.screens.discovery.ModuleVisibility
import org.readaloud.app.ui.screens.discovery.MosaicTarget
import org.readaloud.app.ui.screens.discovery.NewReleasesModule
import org.readaloud.app.ui.screens.discovery.PeopleSpotlightsModule
import org.readaloud.app.ui.screens.discovery.SeriesStartersModule
import org.readaloud.app.ui.screens.discovery.ShelfMeasure
import org.readaloud.app.ui.screens.discovery.ShelfSource
import org.readaloud.app.ui.screens.discovery.SourceChartsShelf
import org.readaloud.app.ui.screens.discovery.SourceChartsViewModel
import org.readaloud.app.ui.screens.discovery.SourceShelfItem
import org.readaloud.app.ui.screens.discovery.buildPeopleSpotlights
import org.readaloud.app.ui.screens.discovery.chartGlanceItems
import org.readaloud.app.ui.screens.discovery.dramaComedySourcesFor
import org.readaloud.app.ui.screens.discovery.genreModuleVisibleFor
import org.readaloud.app.ui.screens.discovery.mosaicSpecsForPools
import org.readaloud.app.ui.screens.discovery.newReleasesTargetScope
import org.readaloud.app.ui.screens.discovery.openClassicsSourcesFor
import org.readaloud.app.ui.screens.discovery.runtimeKnownSourcesFor
import org.readaloud.app.ui.screens.discovery.seriesStartersFromPools
import org.readaloud.app.ui.screens.discovery.shelfBadgeFor
import org.readaloud.app.ui.screens.discovery.visibleLandingModuleKeys

/**
 * Discover / Search tab. Public Discover matches the approved A+C wireframe
 * (A1 landing, A2 source page, A3 category results, C3 submitted search).
 * Private origin and SeriesSearch keep their isolated lookup surface.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit = {},
    onWorkClick: (MetadataWork) -> Unit = {},
    onManageSources: () -> Unit = {},
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit = {},
    onSaveProfile: ((RecordingConstraints, String) -> Unit)? = null,
    isSeriesLookup: Boolean = false,
    onOpenSourceChartsPage: (ShelfSource, ShelfMeasure) -> Unit = { _, _ -> },
    onShelfExternalItem: (SourceShelfItem.External) -> Unit = {},
    onShelfConnectedBook: (Book) -> Unit = { book -> onBookClick(book, RecordingConstraints()) },
    onOpenLibrary: () -> Unit = {},
    onOpenCollection: (String, String?) -> Unit = { _, _ -> },
    onOpenUpdates: () -> Unit = {},
    onOpenFollowing: () -> Unit = {},
    onOpenBookById: (String, String) -> Unit = { _, _ -> },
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

    val discoverFeedViewModel: DiscoverFeedViewModel = hiltViewModel()
    val feedState by discoverFeedViewModel.uiState.collectAsStateWithLifecycle()

    BackHandler(enabled = feedState.interestSheetOpen || state.page != DiscoverPage.LANDING) {
        if (feedState.interestSheetOpen) {
            discoverFeedViewModel.dismissInterestSheet()
        } else {
            viewModel.backToLanding()
        }
    }

    val landingListState = rememberLazyListState()
    val resultsListState = rememberLazyListState()
    var filterSheetOpen by remember { mutableStateOf(false) }
    var coverageDialogOpen by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.page == DiscoverPage.LANDING || state.page == DiscoverPage.RESULTS) {
            // One persistent TextField instance across Landing -> Results so IME connection,
            // focus and full body width are never recreated on the first keystroke.
            DiscoverSearchPill(
                query = state.query,
                onQueryChanged = viewModel::onQueryChanged,
                onSubmit = viewModel::onSearchSubmitted,
                onClear = viewModel::backToLanding,
                trailing = if (state.page == DiscoverPage.RESULTS) SearchPillTrailing.CLEAR else SearchPillTrailing.FILTER,
                filterCount = state.activeFacetCount(),
                onFilterClick = { filterSheetOpen = true },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        when (state.page) {
        DiscoverPage.LANDING -> DiscoverLandingContent(
            state = state,
            viewModel = viewModel,
            discoverFeedViewModel = discoverFeedViewModel,
            listState = landingListState,
            modifier = Modifier.weight(1f),
            onManageSources = onManageSources,
            onFilterClick = { filterSheetOpen = true },
            onOpenSourceChartsPage = onOpenSourceChartsPage,
            onShelfExternalItem = onShelfExternalItem,
            onShelfConnectedBook = onShelfConnectedBook,
            onOpenLibrary = onOpenLibrary,
            onOpenCollection = onOpenCollection,
            onOpenUpdates = onOpenUpdates,
            onOpenFollowing = onOpenFollowing,
            onOpenBookById = onOpenBookById,
        )
        DiscoverPage.CATEGORIES -> CategoryDirectoryContent(viewModel = viewModel, state = state)
        DiscoverPage.ENTITY_BROWSE -> EntityBrowseContent(
            kind = state.entityBrowseKind ?: EntityBrowseKind.SERIES,
            viewModel = viewModel,
        )
        DiscoverPage.RESULTS -> PublicResultsContent(
            state = state,
            viewModel = viewModel,
            listState = resultsListState,
            modifier = Modifier.weight(1f),
            onBookClick = onBookClick,
            onEntityClick = onEntityClick,
            onWorkClick = onWorkClick,
            onManageSources = onManageSources,
            onExternalListingClick = onExternalListingClick,
            onSaveProfile = onSaveProfile,
            onFilterClick = { filterSheetOpen = true },
            onCoverageClick = { coverageDialogOpen = true },
            resolveBookRating = { book -> feedState.ratingIndex.resolveBook(book)?.display },
            resolveExternalRating = { listing -> feedState.ratingIndex.resolveListing(listing)?.display },
        )
    }

    }

    if (feedState.interestSheetOpen) {
        InterestSheet(
            selected = feedState.interestGenreIds,
            favourites = feedState.interestFavourites,
            onSave = discoverFeedViewModel::saveInterests,
            onDismiss = discoverFeedViewModel::dismissInterestSheet,
            onSkip = null,
        )
    }

    ExpansionDialogs(state = state, viewModel = viewModel)

    if (filterSheetOpen) {
        FilterSheet(
            state = state,
            viewModel = viewModel,
            onDismiss = { filterSheetOpen = false },
            onBrowseCategories = { viewModel.openCategories() },
        )
    }
    if (coverageDialogOpen) {
        CoverageDetailsDialog(state = state, onDismiss = { coverageDialogOpen = false })
    }
}

// ---------------------------------------------------------------------------
// Landing (wireframe A1 + persistent searchPillHTML)
// ---------------------------------------------------------------------------

@Composable
private fun DiscoverLandingContent(
    state: SearchUiState,
    viewModel: SearchViewModel,
    discoverFeedViewModel: DiscoverFeedViewModel,
    listState: LazyListState,
    onManageSources: () -> Unit,
    onFilterClick: () -> Unit,
    onOpenSourceChartsPage: (ShelfSource, ShelfMeasure) -> Unit,
    onShelfExternalItem: (SourceShelfItem.External) -> Unit,
    onShelfConnectedBook: (Book) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenCollection: (String, String?) -> Unit,
    onOpenUpdates: () -> Unit,
    onOpenFollowing: () -> Unit,
    onOpenBookById: (String, String) -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
) {
    val feedState by discoverFeedViewModel.uiState.collectAsStateWithLifecycle()
    Column(modifier = modifier.fillMaxWidth().testTag(SearchTags.LANDING)) {

        if (state.query.isBlank() && state.recentQueries.isNotEmpty()) {
            RecentQueriesBar(state = state, viewModel = viewModel)
        }

        // Wireframe: active filter summary line ONLY when non-default filters exist.
        if (state.activeFacetCount() > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.active_filters_summary, state.activeFacetCount()),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = viewModel::onClearFacets,
                    modifier = Modifier.testTag("search.clearActiveFilters"),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(stringResource(R.string.common_clear_short), fontSize = 12.sp)
                }
            }
        }

        if (state.zeroSourcesEnabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.search_no_sources),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).testTag(SearchTags.NO_SOURCES),
                )
                TextButton(onClick = onManageSources, modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES)) {
                    Text(stringResource(R.string.discover_manage_sources))
                }
            }
        }

        LaunchedEffect(feedState.zeroSourcesEnabled) {
            if (!feedState.zeroSourcesEnabled) discoverFeedViewModel.ensureModuleStarted("pools")
        }
        val seriesStarters = remember(feedState.audiblePool, feedState.litresPool, feedState.interestGenreIds, feedState.ratingIndex) {
            seriesStartersFromPools(
                feedState.audiblePool, feedState.litresPool, limit = 50,
                interestGenreIds = feedState.interestGenreIds.toSet(),
                ratingFor = { item -> feedState.ratingIndex.resolveShelfItem(item)?.display ?: item.rating },
            )
        }
        val peopleSpotlights = remember(
            feedState.audiblePool,
            feedState.applePool,
            feedState.litresPool,
            feedState.market,
        ) {
            buildPeopleSpotlights(
                audibleListings = feedState.audiblePool.map { it.listing },
                appleListings = feedState.applePool,
                litresBooks = feedState.litresPool,
                poolLabels = mapOf(
                    "audible" to "Audible ${feedState.market}",
                    "apple" to "Apple Books",
                    "litres" to "Litres",
                ),
            )
        }
        val moduleVisibility = ModuleVisibility(
            fullModulesEnabled = true,
            zeroSourcesEnabled = feedState.zeroSourcesEnabled,
            showGenre = genreModuleVisibleFor(feedState),
            showSeries = seriesStarters.size >= 3,
            showPeople = peopleSpotlights.isNotEmpty(),
            showNewReleases = feedState.enabledSources.isNotEmpty(),
            showFollows = feedState.followModule.mode != FollowModuleMode.HIDDEN,
        )
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 14.dp),
            modifier = Modifier.fillMaxWidth().weight(1f).testTag(DiscoverV2Tags.LIST),
        ) {
            for (key in visibleLandingModuleKeys(moduleVisibility)) {
                item(key = key, contentType = key) {
                    when (key) {
                        "browse_by" -> Box(
                            Modifier.fillMaxWidth().testTag(DiscoverV2Tags.MODULE_BROWSE_BY),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .padding(top = 6.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.discover_browse_by),
                                        fontSize = 15.sp,
                                        lineHeight = 20.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { viewModel.openCategories() }
                                            .padding(horizontal = 4.dp, vertical = 4.dp)
                                            .testTag("discover.allPaths"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.browse_all_paths),
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Icon(
                                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BrowseDestinationCard(
                                        titleRes = R.string.discover_browse_categories,
                                        subtitleRes = R.string.browse_sub_categories,
                                        imageVector = Icons.Outlined.GridView,
                                        tagSuffix = "CATEGORIES",
                                        onClick = viewModel::openCategories,
                                        modifier = Modifier.weight(1f),
                                    )
                                    BrowseDestinationCard(
                                        titleRes = R.string.discover_focus_series,
                                        subtitleRes = R.string.browse_sub_series,
                                        imageVector = Icons.Outlined.Layers,
                                        tagSuffix = "SERIES",
                                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.SERIES) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .padding(top = 8.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    BrowseDestinationCard(
                                        titleRes = R.string.discover_focus_authors,
                                        subtitleRes = R.string.browse_sub_authors,
                                        imageVector = Icons.Outlined.Person,
                                        tagSuffix = "AUTHORS",
                                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.AUTHORS) },
                                        modifier = Modifier.weight(1f),
                                    )
                                    BrowseDestinationCard(
                                        titleRes = R.string.discover_focus_narrators,
                                        subtitleRes = R.string.browse_sub_narrators,
                                        imageVector = Icons.Outlined.Mic,
                                        tagSuffix = "NARRATORS",
                                        onClick = { viewModel.openEntityBrowse(EntityBrowseKind.NARRATORS) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        "genre_spotlight" -> {
                            LaunchedEffect(Unit) {
                                discoverFeedViewModel.ensureModuleStarted("genre")
                            }
                            GenreSpotlightModule(
                                state = feedState,
                                onSelectGenre = discoverFeedViewModel::selectInterestGenre,
                                onPersonalize = discoverFeedViewModel::openInterestSheet,
                                onSeeAll = {
                                    if (feedState.activeGenreSources.isNotEmpty()) {
                                        viewModel.openWith(
                                            canonicalGenreId = feedState.activeInterestGenreId,
                                            scopedSources = feedState.activeGenreSources,
                                        )
                                    }
                                },
                                onBookClick = onShelfConnectedBook,
                                resolvedFor = { book -> feedState.ratingIndex.resolveBook(book) },
                            )
                        }

                        "follow_updates" -> FollowUpdatesModule(
                            state = feedState.followModule,
                            onSeeAll = onOpenUpdates,
                            onOpenFollowing = onOpenFollowing,
                            onRowClick = { event ->
                                onOpenBookById(event.bookId, event.bookSource.name)
                            },
                        )

                        "intent_tiles" -> {
                            val runtimeKnown = runtimeKnownSourcesFor(feedState.enabledSources)
                            val openClassics = openClassicsSourcesFor(feedState.enabledSources)
                            val dramaSources = dramaComedySourcesFor(feedState.enabledSources)
                            val supportedActions = setOfNotNull(
                                IntentAction.LIBRARY,
                                IntentAction.UNDER_2H.takeIf { runtimeKnown.isNotEmpty() },
                                IntentAction.CLASSICS.takeIf { openClassics.isNotEmpty() },
                                IntentAction.DRAMA_COMEDY.takeIf { dramaSources.isNotEmpty() },
                            )
                            IntentTilesModule(
                                supportedActions = supportedActions,
                                onAction = { action ->
                                    when (action) {
                                        IntentAction.UNDER_2H -> if (runtimeKnown.isNotEmpty()) {
                                            viewModel.openDurationResults(DurationFacet.SHORT, runtimeKnown)
                                        }
                                        IntentAction.CLASSICS -> if (openClassics.isNotEmpty()) {
                                            viewModel.openWith(
                                                canonicalGenreId = "classics",
                                                scopedSources = openClassics,
                                            )
                                        }
                                        IntentAction.DRAMA_COMEDY -> if (dramaSources.isNotEmpty()) {
                                            viewModel.openCanonicalGenres(
                                                setOf("drama_comedy", "humor"),
                                                dramaSources,
                                            )
                                        }
                                        IntentAction.LIBRARY -> onOpenLibrary()
                                    }
                                },
                            )
                        }

                        "source_shelf" -> {
                            val shelfVm: SourceChartsViewModel = hiltViewModel()
                            val shelfState by shelfVm.uiState.collectAsStateWithLifecycle()
                            SourceChartsShelf(
                                onOpenSourcePage = onOpenSourceChartsPage,
                                onExternalItem = onShelfExternalItem,
                                onConnectedBook = onShelfConnectedBook,
                                viewModel = shelfVm,
                                modifier = Modifier,
                                onEditInterests = { discoverFeedViewModel.openInterestSheet() },
                                resolveRating = { item -> feedState.ratingIndex.resolveShelfItem(item) },
                                resolveBadge = { item, index ->
                                    shelfBadgeFor(item, index, shelfState.measure)
                                },
                            )
                        }

                        "collections_mosaics" -> {
                            val mosaics = mosaicSpecsForPools(
                                classicsPool = feedState.classicsPool,
                                applePool = feedState.applePool,
                                audiblePool = feedState.audiblePool,
                                chartsEnabled = feedState.chartsEnabled,
                                openClassicsSources = openClassicsSourcesFor(feedState.enabledSources),
                            )
                            CollectionsMosaicsModule(
                                mosaics = mosaics,
                                onOpen = { spec ->
                                    when (val target = spec.target) {
                                        is MosaicTarget.CanonicalGenre -> if (target.scopedSources.isNotEmpty()) {
                                            viewModel.openWith(
                                                canonicalGenreId = target.id,
                                                scopedSources = target.scopedSources,
                                            )
                                        }
                                        is MosaicTarget.SourceChart -> onOpenSourceChartsPage(
                                            target.source,
                                            target.measure,
                                        )
                                    }
                                },
                            )
                        }

                        "series_starters" -> SeriesStartersModule(
                            items = seriesStarters.take(12),
                            resolvedFor = { item -> feedState.ratingIndex.resolveShelfItem(item) },
                            onSeeAll = { onOpenCollection("series_starters", feedState.market) },
                            onItemClick = { item ->
                                when (item) {
                                    is SourceShelfItem.External -> onShelfExternalItem(item)
                                    is SourceShelfItem.Connected -> onShelfConnectedBook(item.book)
                                }
                            },
                        )

                        "charts_glance" -> ChartsAtAGlanceModule(
                            state = feedState,
                            items = chartGlanceItems(feedState),
                            resolvedFor = { item -> feedState.ratingIndex.resolveShelfItem(item) },
                            onSelectTab = { discoverFeedViewModel.selectChartsGlanceTab(it) },
                            onSeeAll = {
                                onOpenSourceChartsPage(feedState.effectiveGlanceTab, ShelfMeasure.POPULAR)
                            },
                            onRowClick = { item ->
                                when (item) {
                                    is SourceShelfItem.External -> onShelfExternalItem(item)
                                    is SourceShelfItem.Connected -> onShelfConnectedBook(item.book)
                                }
                            },
                        )

                        "people_spotlights" -> PeopleSpotlightsModule(
                            spotlights = peopleSpotlights,
                            onPersonClick = { spot -> viewModel.openWith(query = spot.queryName) },
                            onDirectoryClick = { viewModel.openEntityBrowse(EntityBrowseKind.AUTHORS) },
                        )

                        "new_releases" -> {
                            LaunchedEffect(Unit) {
                                discoverFeedViewModel.ensureModuleStarted("new_releases")
                            }
                            NewReleasesModule(
                                state = feedState,
                                resolvedFor = { book -> feedState.ratingIndex.resolveBook(book) },
                                onSelectFilter = {
                                    discoverFeedViewModel.selectNewReleasesSourceFilter(it)
                                },
                                onSeeAll = {
                                    val scope = newReleasesTargetScope(
                                        feedState.newReleasesSourceFilter,
                                        feedState.newReleasesAvailableSources,
                                    )
                                    if (scope.isNotEmpty()) viewModel.openWith(scopedSources = scope)
                                },
                                onManageSources = onManageSources,
                                onNonFeedChartAction = {
                                    onOpenSourceChartsPage(ShelfSource.LITRES, ShelfMeasure.POPULAR)
                                },
                                onBookClick = { book -> onShelfConnectedBook(book) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseDestinationCard(
    titleRes: Int,
    subtitleRes: Int,
    imageVector: ImageVector,
    tagSuffix: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.heightIn(min = 62.dp).testTag("${SearchTags.BROWSE_CARD}.$tagSuffix"),
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                Icon(
                    imageVector = imageVector,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(titleRes),
                    fontSize = 13.sp,
                        lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    text = stringResource(subtitleRes),
                    fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun RecentQueriesBar(state: SearchUiState, viewModel: SearchViewModel) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .testTag(SearchTags.RECENT_BAR),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.recentQueries, key = { it }) { recent ->
            FilterChip(
                selected = false,
                onClick = { viewModel.onRecentQueryPicked(recent) },
                label = { Text(recent, maxLines = 1, fontSize = 11.sp) },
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
// Category directory (wireframe categoryDirectoryScreen)
// ---------------------------------------------------------------------------

private val GENRE_TILE_COLORS = listOf(
    Color(0xFFD8ECDF), Color(0xFFF4DFDB), Color(0xFFDFE8F5), Color(0xFFF3EAD4),
    Color(0xFFDCECEE), Color(0xFFEEE2F4), Color(0xFFECE1EB), Color(0xFFE3EEDB),
    Color(0xFFDCECF5), Color(0xFFF1EAD9), Color(0xFFEAE4F3), Color(0xFFF3EFD2),
    Color(0xFFF5DFE5), Color(0xFFE3E7F0), Color(0xFFF3F0D6), Color(0xFFE4ECE6),
    Color(0xFFDBEEEA),
)

@Composable
private fun PillFilterTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholderRes: Int,
    tag: String,
    onSubmit: (() -> Unit)? = null,
    submitTag: String? = null,
    modifier: Modifier = Modifier,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(26.dp))
            .height(50.dp)
            .testTag(tag),
        shape = RoundedCornerShape(25.dp),
        singleLine = true,
        leadingIcon = {
            Icon(
                Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        },
        trailingIcon = if (onSubmit != null) {
            {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(end = 6.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onSubmit)
                        .then(if (submitTag != null) Modifier.testTag(submitTag) else Modifier),
                ) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = stringResource(R.string.search_open),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        } else {
            null
        },
        placeholder = {
            Text(
                stringResource(placeholderRes),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Default),
        keyboardActions = if (onSubmit != null) {
            KeyboardActions(onSearch = { onSubmit() }, onDone = { onSubmit() })
        } else {
            KeyboardActions.Default
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun CategoryDirectoryContent(viewModel: SearchViewModel, state: SearchUiState) {
    var filter by rememberSaveable { mutableStateOf("") }
    val genres = DiscoveryGenres.ALL.map { genre ->
        genre to (GENRE_LABEL_RES[genre.id]?.let { stringResource(it) } ?: genre.id)
    }
    val filtered = genres.filter { (_, label) -> label.contains(filter.trim(), ignoreCase = true) }

    Column(modifier = Modifier.fillMaxSize().testTag(SearchTags.CATEGORY_DIRECTORY)) {
        PillFilterTextField(
            value = filter,
            onValueChange = { filter = it },
            placeholderRes = R.string.discover_categories_filter_hint,
            tag = SearchTags.CATEGORY_FILTER_FIELD,
            modifier = Modifier,
        )
        Text(
            text = stringResource(R.string.category_canonical_note),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 14.dp)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
                .background(MaterialTheme.colorScheme.surface)
                .testTag(SearchTags.CATEGORY_LIST),
        ) {
            items(filtered, key = { it.first.id }) { (genre, label) ->
                val originalIndex = DiscoveryGenres.ALL.indexOfFirst { it.id == genre.id }.coerceAtLeast(0)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.openWith(canonicalGenreId = genre.id) }
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("${SearchTags.CATEGORY_ITEM}.${genre.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(GENRE_TILE_COLORS[originalIndex % GENRE_TILE_COLORS.size]),
                    ) {
                        Icon(
                            Icons.Filled.MenuBook,
                            contentDescription = null,
                            tint = Color(0xFF223828),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = label, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            text = stringResource(R.string.category_mapped_for_n, genre.browseActions.size),
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Entity directory (wireframe entityScreen)
// ---------------------------------------------------------------------------

@Composable
private fun EntityBrowseContent(
    kind: EntityBrowseKind,
    viewModel: SearchViewModel,
    sourceShelfViewModel: SourceChartsViewModel = hiltViewModel(),
) {
    var text by rememberSaveable(kind) { mutableStateOf("") }
    val shelfState by sourceShelfViewModel.uiState.collectAsStateWithLifecycle()
    val placeholderRes = when (kind) {
        EntityBrowseKind.SERIES -> R.string.entity_placeholder_series
        EntityBrowseKind.AUTHORS -> R.string.entity_placeholder_author
        EntityBrowseKind.NARRATORS -> R.string.entity_placeholder_narrator
    }
    val subRes = when (kind) {
        EntityBrowseKind.SERIES -> R.string.entity_sub_series_wire
        EntityBrowseKind.AUTHORS -> R.string.entity_sub_author_wire
        EntityBrowseKind.NARRATORS -> R.string.entity_sub_narrator_wire
    }
    val noteRes = when (kind) {
        EntityBrowseKind.SERIES -> R.string.entity_note_series_wire
        EntityBrowseKind.AUTHORS -> R.string.entity_note_author_wire
        EntityBrowseKind.NARRATORS -> R.string.entity_note_narrator_wire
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .testTag(SearchTags.ENTITY_KIND_SWITCHER),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(EntityBrowseKind.SERIES, EntityBrowseKind.AUTHORS, EntityBrowseKind.NARRATORS).forEach { k ->
                FilterChip(
                    selected = kind == k,
                    onClick = { viewModel.openEntityBrowse(k) },
                    label = {
                        Text(
                            text = stringResource(
                                when (k) {
                                    EntityBrowseKind.SERIES -> R.string.discover_focus_series
                                    EntityBrowseKind.AUTHORS -> R.string.discover_focus_authors
                                    EntityBrowseKind.NARRATORS -> R.string.discover_focus_narrators
                                },
                            ),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        containerColor = Color.Transparent,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    modifier = Modifier.weight(1f).testTag(SearchTags.entityKindChip(k.name)),
                )
            }
        }
        PillFilterTextField(
            value = text,
            onValueChange = { text = it },
            placeholderRes = placeholderRes,
            tag = SearchTags.ENTITY_BROWSE_FIELD,
            onSubmit = { viewModel.openEntityBrowseResults(kind, text) },
            submitTag = SearchTags.ENTITY_BROWSE_SUBMIT,
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        ) {
            Text(
                text = stringResource(subRes),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Text(
            text = stringResource(R.string.start_with_suggestion),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 10.dp, bottom = 5.dp),
        )
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (topSuggestions.isNotEmpty()) {
                item(key = "suggestions_box") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surface),
                    ) {
                        topSuggestions.forEach { (name, attr) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.openEntityBrowseResults(kind, name) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                                    .testTag("${SearchTags.ENTITY_SUGGESTION}.$name"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                ) {
                                    Text(
                                        text = monogramOf(name),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Spacer(Modifier.width(11.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = name, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = attr,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                        }
                    }
                }
            }
            item(key = "entity_note") {
                Text(
                    text = stringResource(noteRes),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Public Results (A3 category results + C3 submitted search)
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
    onFilterClick: () -> Unit,
    onCoverageClick: () -> Unit,
    resolveBookRating: (Book) -> AttributedRating? = { null },
    resolveExternalRating: (org.readaloud.app.domain.model.ExternalListing) -> AttributedRating? = { null },
    modifier: Modifier = Modifier.fillMaxSize(),
) {
    var showSources by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }

    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            viewModel.onListViewportChanged(lastVisible, total)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (state.query.isNotBlank()) {
            UnderlineTypeTabRow(
                focus = state.focus,
                onFocusChanged = viewModel::onFocusChanged,
                tabs = PUBLIC_FOCUS_TABS,
            )
        }

        if (state.activeCanonicalGenreIds.isNotEmpty()) {
            CategoryCoverageCard(
                state = state,
                onInfoClick = onCoverageClick,
            )
        }

        ResultsActionBar(
            state = state,
            onOpenSources = { showSources = true },
            onOpenSort = { showSort = true },
            onOpenFilter = onFilterClick,
        )

        // One compact status subline with a Details action (C3 wireframe).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (state.languageMode == LanguageFacetMode.ALL) {
                        R.string.results_status_all_languages
                    } else {
                        R.string.results_status_default
                    },
                ),
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onCoverageClick,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 24.dp).testTag(SearchTags.RESULTS_DETAILS),
            ) {
                Text(stringResource(R.string.details_action), fontSize = 10.5.sp)
            }
        }

        if (state.activeCanonicalGenreIds.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SearchTags.CANONICAL_GENRE_BAR),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.activeCanonicalGenreIds.toList(), key = { it }) { id ->
                    FilterChip(
                        selected = true,
                        onClick = { viewModel.onCanonicalGenreToggled(id) },
                        label = {
                            Text(
                                GENRE_LABEL_RES[id]?.let { stringResource(it) } ?: id,
                                maxLines = 1,
                                fontSize = 11.sp,
                            )
                        },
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
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.activeGenres.toList(), key = { it }) { value ->
                    FilterChip(
                        selected = value in state.activeGenres,
                        onClick = { viewModel.onGenreToggled(value) },
                        label = {
                            Text(
                                state.genreOptions.firstOrNull { it.first == value }?.second ?: value,
                                maxLines = 1,
                                fontSize = 11.sp,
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
                contentPadding = PaddingValues(bottom = 10.dp),
                modifier = Modifier.fillMaxSize().testTag(SEARCH_LIST_TAG),
            ) {
                item(key = "banner") {
                    FederatedBanner(
                        state = state.copy(
                            coverageNote = if (state.coverageNote == "genre-coverage") null else state.coverageNote,
                        ),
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
                resultRowsAndSections(
                    state = state,
                    viewModel = viewModel,
                    onBookClick = onBookClick,
                    onEntityClick = onEntityClick,
                    onWorkClick = onWorkClick,
                    onExternalListingClick = onExternalListingClick,
                    onCoverageClick = onCoverageClick,
                    resolveBookRowRating = resolveBookRating,
                    resolveExternalRowRating = resolveExternalRating,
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
}

@Composable
private fun CategoryCoverageCard(state: SearchUiState, onInfoClick: () -> Unit) {
    val mappedSources = mappedSourcesForCanonicalIds(
        state.activeCanonicalGenreIds,
        state.enabledSources,
    )
    if (mappedSources.isNotEmpty()) {
        val names = mappedSources.map { stringResource(sourceLabelRes(it)) }.joinToString(", ")
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 3.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.category_support_summary, mappedSources.size, names),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onInfoClick,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.details_action),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UnderlineTypeTabRow(
    focus: DiscoveryFocus,
    onFocusChanged: (DiscoveryFocus) -> Unit,
    tabs: List<DiscoveryFocus>,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SearchTags.FOCUS_TAB_BAR),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { f ->
                val active = focus == f
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .selectable(selected = active, onClick = { onFocusChanged(f) })
                        .padding(horizontal = 2.dp)
                        .testTag("${SearchTags.FOCUS_TAB}.${f.name}"),
                ) {
                    Text(
                        text = stringResource(f.labelRes()),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                                RoundedCornerShape(3.dp),
                            ),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), thickness = 0.5.dp)
    }
}

@Composable
private fun ResultsActionBar(
    state: SearchUiState,
    onOpenSources: () -> Unit,
    onOpenSort: () -> Unit,
    onOpenFilter: () -> Unit,
) {
    val facetCount = state.activeFacetCount()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BoxedActionButton(
            text = when {
                state.sourceScope.isEmpty() -> stringResource(R.string.discover_filter_sources_all)
                state.sourceScope.size == 1 -> stringResource(sourceLabelRes(state.sourceScope[0]))
                else -> stringResource(R.string.discover_filter_sources_n, state.sourceScope.size)
            },
            onClick = onOpenSources,
            tag = SearchTags.FILTER_SOURCES,
            selectedState = state.sourceScope.isNotEmpty(),
            chevron = true,
            modifier = Modifier.weight(1.1f),
        )
        BoxedActionButton(
            text = stringResource(state.sortFacet.facetLabelRes()),
            onClick = onOpenSort,
            tag = SearchTags.SORT,
            selectedState = state.sortFacet != DiscoverySort.RELEVANCE,
            chevron = true,
            modifier = Modifier.weight(1f),
        )
        BoxedActionButton(
            text = if (facetCount > 0) {
                stringResource(R.string.discover_filter_n_short, facetCount)
            } else {
                stringResource(R.string.discover_filter_button)
            },
            onClick = onOpenFilter,
            tag = SearchTags.FILTER_ADVANCED,
            selectedState = facetCount > 0,
            chevron = false,
            modifier = Modifier.weight(0.85f),
        )
    }
}

@Composable
private fun BoxedActionButton(
    text: String,
    onClick: () -> Unit,
    tag: String,
    selectedState: Boolean,
    chevron: Boolean,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = if (selectedState) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
        modifier = modifier
            .height(36.dp)
            .semantics { selected = selectedState }
            .testTag(tag),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (chevron) Modifier.weight(1f, fill = false) else Modifier,
        )
        if (chevron) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
        }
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

@Composable
private fun CoverageDetailsDialog(state: SearchUiState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_action)) },
        text = {
            Column {
                if (state.outcomes.isNotEmpty()) {
                    for (o in state.outcomes.take(8)) {
                        Text(
                            text = stringResource(sourceLabelRes(o.source)) + ": " +
                                stringResource(sourceOutcomeNoteRes(o.status)),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 3.dp),
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.results_status_default),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.discover_done))
            }
        },
        modifier = Modifier.testTag(SearchTags.COVERAGE_DIALOG),
    )
}

// ---------------------------------------------------------------------------
// Legacy private / SeriesSearch surface (preserved for isolated lookup flows)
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
            legacyResultItems(
                state = state,
                viewModel = viewModel,
                onBookClick = onBookClick,
                onEntityClick = onEntityClick,
                onWorkClick = onWorkClick,
                onExternalListingClick = onExternalListingClick,
                onManageSources = onManageSources,
                onSaveProfile = onSaveProfile,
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
// Shared LazyListScope items + overlays
// ---------------------------------------------------------------------------

private fun entityKindsForFocus(focus: DiscoveryFocus): Set<EntityPageKind>? = when (focus) {
    DiscoveryFocus.ALL -> null
    DiscoveryFocus.BOOKS -> emptySet()
    DiscoveryFocus.AUTHORS -> setOf(EntityPageKind.AUTHOR)
    DiscoveryFocus.SERIES -> setOf(EntityPageKind.SERIES)
    DiscoveryFocus.NARRATORS -> setOf(EntityPageKind.NARRATOR)
    DiscoveryFocus.GENRES -> setOf(EntityPageKind.GENRE)
}

private fun LazyListScope.resultRowsAndSections(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onCoverageClick: () -> Unit,
    resolveBookRowRating: (Book) -> AttributedRating? = { null },
    resolveExternalRowRating: (org.readaloud.app.domain.model.ExternalListing) -> AttributedRating? = { null },
) {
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
    if (visibleBooks.isNotEmpty()) {
        item(key = "connected_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        if (state.focus == DiscoveryFocus.BOOKS) R.string.discover_focus_books else R.string.results_available_in_sources,
                    ),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.results_shown_count, visibleBooks.size),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    items(items = visibleBooks, key = { SearchUiState.bookmarkKey(it) }) { book ->
        BookRow(
            book = book,
            isBookmarked = state.isBookmarked(book),
            onClick = { onBookClick(book, state.displayedRecordingConstraints) },
            onBookmarkClick = { viewModel.toggleBookmark(book) },
            resolvedRating = remember(book.source.name, book.id, resolveBookRowRating) {
                resolveBookRowRating(book)
            },
        )
    }
    if (state.focus == DiscoveryFocus.ALL && state.displayBooks().size > BOOK_PREVIEW_LIMIT) {
        item(key = "see_all_books") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                OutlinedButton(
                    onClick = { viewModel.onFocusChanged(DiscoveryFocus.BOOKS) },
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier.testTag(SearchTags.SEE_ALL_BOOKS),
                ) {
                    Text(stringResource(R.string.home_see_all), fontSize = 12.sp)
                }
            }
        }
    }

    if (state.activeCanonicalGenreIds.isNotEmpty()) {
        val unmapped = state.enabledSources.count { source ->
            state.activeCanonicalGenreIds.none { id -> DiscoveryGenres.action(id, source) != null }
        }
        if (unmapped > 0) {
            item(key = "unmapped_genre_chip") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    OutlinedButton(
                        onClick = onCoverageClick,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("search.unmappedGenreChip"),
                    ) {
                        Text(stringResource(R.string.category_unmapped_chip, unmapped), fontSize = 11.sp)
                    }
                }
            }
        }
    }

    externalStreamItems(
        state = state,
        viewModel = viewModel,
        onExternalListingClick = onExternalListingClick,
        resolveExternalRowRating = resolveExternalRowRating,
    )
    tailResultItems(state, viewModel, onWorkClick)
}

private fun LazyListScope.legacyResultItems(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onBookClick: (Book, RecordingConstraints) -> Unit,
    onEntityClick: (EntityRef) -> Unit,
    onWorkClick: (MetadataWork) -> Unit,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    onManageSources: () -> Unit,
    onSaveProfile: ((RecordingConstraints, String) -> Unit)?,
    onOpenPrivateLookup: () -> Unit,
) {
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
                modifier = Modifier.fillMaxWidth().testTag(SearchTags.AUDIO_TYPE_CHIP_BAR),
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
        item(key = "recents") { RecentQueriesBar(state = state, viewModel = viewModel) }
    }
    if (state.query.isNotBlank()) {
        item(key = "focus_tabs") {
            LazyRow(
                modifier = Modifier.fillMaxWidth().testTag(SearchTags.FOCUS_TAB_BAR),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(DiscoveryFocus.entries.toList()) { f ->
                    FilterChip(
                        selected = state.focus == f,
                        onClick = { viewModel.onFocusChanged(f) },
                        label = { Text(stringResource(f.labelRes()), maxLines = 1) },
                        modifier = Modifier.testTag("${SearchTags.FOCUS_TAB}.${f.name}"),
                    )
                }
            }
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
                onClick = { if (state.publicLookupInProgress) viewModel.retry() else onOpenPrivateLookup() },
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
        FederatedBanner(state = state, onRetry = viewModel::retry, onManageSources = onManageSources)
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
    items(items = visibleBooks, key = { SearchUiState.bookmarkKey(it) }) { book ->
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
            ) { Text(stringResource(R.string.home_see_all)) }
        }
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
    externalStreamItems(state, viewModel, onExternalListingClick, showScopeWhenStarted = true, showInlineCta = false)
    tailResultItems(state, viewModel, onWorkClick)
}

private fun LazyListScope.externalStreamItems(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onExternalListingClick: (org.readaloud.app.domain.model.ExternalListing) -> Unit,
    showScopeWhenStarted: Boolean = true,
    showInlineCta: Boolean = true,
    resolveExternalRowRating: (org.readaloud.app.domain.model.ExternalListing) -> AttributedRating? = { null },
) {
    if (showInlineCta && state.query.isNotBlank() &&
        state.externalOutcomes.isEmpty() && state.externalListings.isEmpty() &&
        !state.externalScopeConnectedOnly && !state.externalDisclosureVisible
    ) {
        item(key = "external_inline_cta") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.external_inline_title),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(R.string.external_inline_body),
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = viewModel::onSearchSubmitted,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag(SearchTags.EXTERNAL_SEARCH_CTA),
                    ) {
                        Text(stringResource(R.string.search_open), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (state.externalOutcomes.isNotEmpty() || state.externalListings.isNotEmpty() || state.externalScopeConnectedOnly) {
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
                    label = { Text(stringResource(R.string.search_external_all_sources), fontSize = 11.sp) },
                    modifier = Modifier.testTag(SearchTags.EXTERNAL_SCOPE_CHIP),
                )
                FilterChip(
                    selected = state.externalScopeConnectedOnly,
                    onClick = { viewModel.onExternalScopeChanged(true) },
                    label = { Text(stringResource(R.string.search_external_connected_only), fontSize = 11.sp) },
                    modifier = Modifier.testTag(SearchTags.EXTERNAL_SCOPE_CHIP),
                )
            }
        }
    }
    if (!state.externalScopeConnectedOnly) {
        items(items = state.externalListings, key = { "ext:${it.provider.name}:${it.listingId}" }) { listing ->
            ExternalListingRow(
                listing = listing,
                onClick = { onExternalListingClick(listing) },
                resolvedRating = remember(listing.provider, listing.listingId, listing.storefront) {
                    resolveExternalRowRating(listing)
                },
            )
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
                        if (state.externalListings.isEmpty() && state.externalFailures.size == state.externalOutcomes.size) {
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
}

private fun LazyListScope.tailResultItems(
    state: SearchUiState,
    viewModel: SearchViewModel,
    onWorkClick: (MetadataWork) -> Unit,
) {
    if (state.discoveryMode == DiscoveryMode.EXPANDED) {
        if (state.expandedFailed) {
            item(key = "expanded_failure") {
                Text(
                    text = stringResource(R.string.discover_expanded_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag(SearchTags.EXPANDED_FAILURE),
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
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(SearchTags.EXPANDED_SECTION),
                )
            }
            items(items = state.expandedWorks, key = { "meta:${it.workKey}" }) { work ->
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
                TextButton(onClick = viewModel::onAppendRetry, modifier = Modifier.testTag("${SearchTags.LOAD_MORE}.retry")) {
                    Text(stringResource(R.string.discover_load_more))
                }
            }
        }
    }
    if (state.focus == DiscoveryFocus.BOOKS && state.canLoadMore && state.appendError == null) {
        item(key = "load_more") {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                if (state.loadMoreBlocked) {
                    TextButton(onClick = viewModel::onManualLoadMore, modifier = Modifier.testTag(SearchTags.LOAD_MORE)) {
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
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center).testTag("search.loading"))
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
                        TextButton(onClick = onManageSources, modifier = Modifier.testTag(SearchTags.MANAGE_SOURCES)) {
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
                    ) { Text(stringResource(R.string.search_retry)) }
                }
            }
        }
        else -> {
            val entityGroupVisible = run {
                val kinds = entityKindsForFocus(state.focus)
                val results = state.entityResults
                results != null && (kinds == null || kinds.isNotEmpty()) && (!results.isEmpty || results.failures.isNotEmpty())
            }
            if (state.zeroSourcesEnabled) {
                Unit
            } else if (state.books.isEmpty() && !state.pageComplete && (!guardEmptyWithEntities || !entityGroupVisible)) {
                Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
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
                        ) { Text(stringResource(R.string.discover_expand_action)) }
                    }
                }
            }
        }
    }
}

private const val BOOK_PREVIEW_LIMIT = 10

/** The results LazyColumn's own tag: tests scroll to nodes inside it. */
const val SEARCH_LIST_TAG = "search.list"

@Composable
private fun BoxedTagPill(
    text: String,
    background: Color,
    foreground: Color,
    borderColor: Color? = null,
) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = background,
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Text(
            text = text,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun BookRow(
    book: Book,
    isBookmarked: Boolean,
    onClick: () -> Unit,
    onBookmarkClick: () -> Unit,
    resolvedRating: AttributedRating? = null,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp)
                .testTag("${SearchTags.RESULT_ROW}.${book.source.name}.${book.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(
                coverUrl = book.coverUrl,
                modifier = Modifier
                    .width(48.dp)
                    .height(72.dp)
                    .clip(RoundedCornerShape(7.dp)),
            )
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    fontSize = 13.5.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = book.author,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    BoxedTagPill(
                        text = stringResource(sourceLabelRes(book.source)),
                        background = MaterialTheme.colorScheme.surfaceVariant,
                        foreground = MaterialTheme.colorScheme.onSurface,
                        borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    val pos = book.seriesPosition?.trim()?.trimEnd('.')
                    if (pos != null && !book.seriesName.isNullOrBlank()) {
                        BoxedTagPill(
                            text = stringResource(R.string.series_bk_tag, pos),
                            background = MaterialTheme.colorScheme.primaryContainer,
                            foreground = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    val publishedRating = bookAttributedRating(
                        book,
                        stringResource(sourceLabelRes(book.source)),
                    )
                    val ratingToShow = resolvedRating?.takeIf { it.isPublished() } ?: publishedRating
                    if (ratingToShow != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CompactPublishedRating(
                                rating = ratingToShow,
                                fontSize = 10.sp,
                                modifier = Modifier.testTag("${SearchTags.ROW_RATING}.${book.source.name}.${book.id}"),
                            )
                            if (ratingToShow.scope == RatingScope.WORK) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.discover_v2_book_rating_short),
                                    fontSize = 9.5.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.results_playable),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
            IconButton(
                onClick = onBookmarkClick,
                modifier = Modifier.size(34.dp).testTag("${SearchTags.BOOKMARK_TOGGLE}.${book.source.name}.${book.id}"),
            ) {
                Icon(
                    imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                    contentDescription = stringResource(
                        if (isBookmarked) R.string.search_remove_bookmark else R.string.search_add_bookmark,
                    ),
                    tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 75.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )
    }
}

@Composable
private fun MetadataWorkRow(work: MetadataWork, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${SearchTags.EXPANDED_WORK}.${work.workKey}")
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(text = work.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val subtitle = buildString {
            if (!work.author.isNullOrBlank()) append(work.author)
            work.firstPublishYear?.let { year ->
                if (isNotEmpty()) append(" · ")
                append(year)
            }
        }
        if (subtitle.isNotEmpty()) {
            Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
private fun ExternalDisclosureNotice(onAccept: () -> Unit, onConnectedOnly: () -> Unit, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(12.dp)
            .testTag(SearchTags.EXTERNAL_DISCLOSURE),
    ) {
        Text(text = stringResource(R.string.search_external_disclosure), style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAccept, modifier = Modifier.testTag(SearchTags.EXTERNAL_ACCEPT)) {
                Text(stringResource(R.string.search_external_accept))
            }
            TextButton(onClick = onConnectedOnly, modifier = Modifier.testTag(SearchTags.EXTERNAL_CONNECTED_ONLY_CHOICE)) {
                Text(stringResource(R.string.search_external_connected_only))
            }
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(SearchTags.EXTERNAL_DISMISS)) {
                Text(stringResource(R.string.search_external_dismiss))
            }
        }
    }
}

@Composable
private fun ExternalListingRow(
    listing: org.readaloud.app.domain.model.ExternalListing,
    onClick: () -> Unit,
    resolvedRating: AttributedRating? = null,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 9.dp)
                .testTag(SearchTags.EXTERNAL_ROW),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(
                coverUrl = listing.coverUrl,
                modifier = Modifier.width(48.dp).height(72.dp).clip(RoundedCornerShape(7.dp)),
            )
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = listing.title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!listing.author.isNullOrBlank()) {
                    Text(text = listing.author, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    BoxedTagPill(
                        text = listing.provider.displayName,
                        background = MaterialTheme.colorScheme.surfaceVariant,
                        foreground = MaterialTheme.colorScheme.onSurface,
                    )
                    val shownRating = resolvedRating?.takeIf { it.isPublished() }
                        ?: listing.rating?.takeIf { it.isPublished() }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CompactPublishedRating(rating = shownRating, fontSize = 10.sp)
                        if (shownRating?.scope == RatingScope.WORK) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.discover_v2_book_rating_short),
                                fontSize = 9.5.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Icon(
                Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = stringResource(R.string.external_listing_open),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        HorizontalDivider(modifier = Modifier.padding(start = 75.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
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
